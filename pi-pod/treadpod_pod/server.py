"""Bluetooth side: advertises the footpod, sends a measurement every second, takes speed from the phone.

Runs on a Raspberry Pi (BlueZ) and on a Mac (CoreBluetooth) through the bless library.
"""

from __future__ import annotations

import asyncio
import logging
import sys
import time

from bless import BlessServer, GATTAttributePermissions, GATTCharacteristicProperties

from . import protocol
from .pod import Pod

log = logging.getLogger("treadpod-pod")

TICK_SECONDS = 1.0


def _use_short_uuids_on_macos() -> None:
    """bless builds CoreBluetooth UUIDs from the full 128-bit string, so macOS publishes 0x1814 and 0x2A53 as
    16-byte UUIDs. The watch searches for the 2-byte form and finds nothing (seen in a PacketLogger capture).
    Give bless a CBUUID factory that uses the short form for Bluetooth SIG UUIDs. BlueZ shortens them itself."""
    if sys.platform != "darwin":
        return
    import bless.backends.corebluetooth.characteristic as cb_characteristic
    import bless.backends.corebluetooth.service as cb_service
    from CoreBluetooth import CBUUID

    class ShortCBUUID:
        @staticmethod
        def alloc():
            return ShortCBUUID

        @staticmethod
        def initWithString_(uuid: str):
            return CBUUID.UUIDWithString_(protocol.short_uuid(uuid))

    cb_service.CBUUID = ShortCBUUID
    cb_characteristic.CBUUID = ShortCBUUID
    # bless reads a service's UUID back from CoreBluetooth and expects the full form for its lookups.
    cb_service.BlessGATTServiceCoreBluetooth.uuid = property(
        lambda self: protocol.normalize_uuid(self._cb_service.UUID().UUIDString())
        if self._cb_service is not None else self._uuid)


async def _drop_leftover_connections() -> None:
    """On BlueZ the Bluetooth link outlives this program. After a restart the watch and phone stay connected
    to the old services and never get readings again (tested 2026-11-19: no notifications for 30 s and no
    disconnect). Disconnecting them at startup makes both reconnect to the new services; the phone sends the
    speed again when it does."""
    if sys.platform != "linux":
        return
    try:
        from dbus_next.aio import MessageBus
        from dbus_next.constants import BusType

        bus = await MessageBus(bus_type=BusType.SYSTEM).connect()
        try:
            root = bus.get_proxy_object("org.bluez", "/", await bus.introspect("org.bluez", "/"))
            objects = await root.get_interface("org.freedesktop.DBus.ObjectManager").call_get_managed_objects()
            for path, interfaces in objects.items():
                device = interfaces.get("org.bluez.Device1")
                if device is None or not device.get("Connected") or not device["Connected"].value:
                    continue
                name = device["Alias"].value if "Alias" in device else path
                log.info("Disconnecting %s left over from before the restart", name)
                proxy = bus.get_proxy_object("org.bluez", path, await bus.introspect("org.bluez", path))
                await proxy.get_interface("org.bluez.Device1").call_disconnect()
        finally:
            bus.disconnect()
    except Exception as error:  # noqa: BLE001 - a failure here must not stop the footpod
        log.warning("Couldn't drop leftover connections: %s", error)


class PodServer:
    def __init__(self, pod: Pod, name: str = "TreadPod", adapter: str | None = None, treadmill: bool = False):
        self.pod = pod
        self.name = name
        self.adapter = adapter
        # Also offer the Fitness Machine treadmill service (speed and incline). Off by default, so the
        # plain footpod that is known to work isn't affected.
        self.treadmill = treadmill
        self.server: BlessServer | None = None
        self.loop: asyncio.AbstractEventLoop | None = None
        self._watch_was_subscribed = False
        self._treadmill_was_subscribed = False

    async def run(self) -> None:
        _use_short_uuids_on_macos()
        await _drop_leftover_connections()
        self.loop = asyncio.get_running_loop()
        kwargs = {"adapter": self.adapter} if self.adapter else {}
        server = BlessServer(name=self.name, loop=self.loop, **kwargs)
        server.read_request_func = self._on_read
        server.write_request_func = self._on_write
        self.server = server

        # BlueZ advertises only the first service, so the footpod service goes first for the watch.
        notify = GATTCharacteristicProperties.notify
        read = GATTCharacteristicProperties.read
        readable = GATTAttributePermissions.readable
        await server.add_new_service(protocol.RSC_SERVICE)
        await server.add_new_characteristic(
            protocol.RSC_SERVICE, protocol.RSC_MEASUREMENT, notify, None, readable)
        # Fixed values, so macOS answers reads itself.
        await server.add_new_characteristic(
            protocol.RSC_SERVICE, protocol.RSC_FEATURE, read, bytearray(protocol.RSC_FEATURE_VALUE), readable)
        await server.add_new_characteristic(
            protocol.RSC_SERVICE, protocol.SENSOR_LOCATION, read, bytearray(protocol.SENSOR_LOCATION_VALUE), readable)

        if self.treadmill:
            await server.add_new_service(protocol.FTMS_SERVICE)
            await server.add_new_characteristic(
                protocol.FTMS_SERVICE, protocol.FTMS_FEATURE, read, bytearray(protocol.FTMS_FEATURE_VALUE), readable)
            await server.add_new_characteristic(
                protocol.FTMS_SERVICE, protocol.TREADMILL_DATA, notify, None, readable)
            await server.add_new_characteristic(
                protocol.FTMS_SERVICE, protocol.SUPPORTED_SPEED_RANGE, read,
                bytearray(protocol.SUPPORTED_SPEED_RANGE_VALUE), readable)
            await server.add_new_characteristic(
                protocol.FTMS_SERVICE, protocol.SUPPORTED_INCLINATION_RANGE, read,
                bytearray(protocol.SUPPORTED_INCLINATION_RANGE_VALUE), readable)
            await server.add_new_characteristic(
                protocol.FTMS_SERVICE, protocol.FTMS_CONTROL_POINT,
                GATTCharacteristicProperties.write | GATTCharacteristicProperties.indicate,
                None, GATTAttributePermissions.writeable)

        await server.add_new_service(protocol.CONTROL_SERVICE)
        await server.add_new_characteristic(
            protocol.CONTROL_SERVICE, protocol.CONTROL_COMMAND,
            GATTCharacteristicProperties.write | GATTCharacteristicProperties.write_without_response,
            None, GATTAttributePermissions.writeable)
        await server.add_new_characteristic(
            protocol.CONTROL_SERVICE, protocol.CONTROL_STATE, read | notify, None, readable)
        # bless on BlueZ registers every service after the first as secondary, which service discovery
        # doesn't list, so the phone couldn't find the control service. Make them all primary.
        for service in server.services.values():
            if (gatt := getattr(service, "gatt", None)) is not None and hasattr(gatt, "_primary"):
                gatt._primary = True

        await server.start()
        await self._advertise_footpod_only()
        log.info("Advertising as %s. Pair it from the watch as a footpod%s.", self.name,
                 " (treadmill data with incline is on)" if self.treadmill else "")
        try:
            await self._tick_forever()
        finally:
            await server.stop()

    async def _advertise_footpod_only(self) -> None:
        """On macOS, bless advertises every service. With the name, that overflows the 31-byte packet and the
        watch may not see the footpod service. Advertise only the footpod service, as BlueZ already does.
        The phone finds the control service after connecting."""
        delegate = getattr(self.server, "peripheral_manager_delegate", None)
        if delegate is None:
            return
        from CoreBluetooth import CBUUID, CBAdvertisementDataLocalNameKey, CBAdvertisementDataServiceUUIDsKey

        await delegate.stop_advertising()
        await delegate.start_advertising({
            CBAdvertisementDataLocalNameKey: self.name,
            CBAdvertisementDataServiceUUIDsKey: [CBUUID.UUIDWithString_(uuid)
                                                 for uuid in (["1814", "1826"] if self.treadmill else ["1814"])],
        })

    async def _tick_forever(self) -> None:
        last = time.monotonic()
        while True:
            await asyncio.sleep(TICK_SECONDS)
            now = time.monotonic()
            self.pod.advance(now - last)
            last = now
            self._publish()

    def _publish(self) -> None:
        assert self.server is not None
        watch = self.watch_subscribed()
        if watch != self._watch_was_subscribed:
            log.info("Watch %s", "subscribed" if watch else "unsubscribed")
            self._watch_was_subscribed = watch
        treadmill = self.treadmill and self._subscribed_to(protocol.TREADMILL_DATA)
        if treadmill != self._treadmill_was_subscribed:
            log.info("Treadmill data %s", "subscribed" if treadmill else "unsubscribed")
            self._treadmill_was_subscribed = treadmill
        self._set(protocol.RSC_SERVICE, protocol.RSC_MEASUREMENT, self.pod.measurement())
        if self.treadmill:
            self._set(protocol.FTMS_SERVICE, protocol.TREADMILL_DATA, self.pod.treadmill_data())
        self._set(protocol.CONTROL_SERVICE, protocol.CONTROL_STATE, self.pod.state(watch, treadmill))

    def _set(self, service: str, characteristic: str, value: bytes) -> None:
        assert self.server is not None
        self.server.get_characteristic(characteristic).value = bytearray(value)
        self.server.update_value(service, characteristic)

    def watch_subscribed(self) -> bool:
        """True while something (the watch) is subscribed to speed measurements."""
        return self._subscribed_to(protocol.RSC_MEASUREMENT)

    def _subscribed_to(self, characteristic: str) -> bool:
        server = self.server
        if server is None:
            return False
        if (app := getattr(server, "app", None)) is not None:  # BlueZ
            uuids = list(app.subscribed_characteristics)
        elif (delegate := getattr(server, "peripheral_manager_delegate", None)) is not None:  # macOS
            uuids = [uuid for subs in delegate._central_subscriptions.values() for uuid in subs]
        else:
            return False
        return any(protocol.normalize_uuid(str(uuid)) == characteristic for uuid in uuids)

    # bless callbacks. On macOS these arrive on another thread, so hand them to the event loop.

    def _on_read(self, characteristic, **kwargs) -> bytearray:
        return characteristic.value or bytearray()

    def _on_write(self, characteristic, value, **kwargs) -> None:
        uuid = protocol.normalize_uuid(str(characteristic.uuid))
        if uuid == protocol.FTMS_CONTROL_POINT:
            log.info("Fitness machine control point: %s", bytes(value).hex())
            if (response := protocol.control_point_response(bytes(value))) is not None:
                assert self.loop is not None
                self.loop.call_soon_threadsafe(
                    self._set, protocol.FTMS_SERVICE, protocol.FTMS_CONTROL_POINT, response)
            return
        if uuid != protocol.CONTROL_COMMAND:
            return
        command = protocol.decode_command(bytes(value))
        if command is None:
            log.warning("Ignored malformed command %s", bytes(value).hex())
            return
        assert self.loop is not None
        self.loop.call_soon_threadsafe(self._apply, command)

    def _apply(self, command: protocol.Command) -> None:
        self.pod.apply(command)
        match command:
            case protocol.SetSpeed():
                log.info("Speed %.1f mph", self.pod.meters_per_second / protocol.METERS_PER_SECOND_PER_MPH)
            case protocol.SetIncline():
                log.info("Incline %.1f%%", self.pod.incline_percent)
