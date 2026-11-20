"""The footpod's state: current speed and the distance covered at that speed. No Bluetooth here."""

from __future__ import annotations

from dataclasses import dataclass

from . import protocol

RUNNING_CADENCE = 170
# Longest gap counted toward distance, so a stalled loop doesn't add a jump.
MAX_TICK_SECONDS = 2.0
# Highest speed accepted from the phone (about 22 mph).
MAX_METERS_PER_SECOND = 10.0


@dataclass
class Pod:
    meters_per_second: float = 0.0
    total_distance_meters: float = 0.0
    incline_percent: float = 0.0

    @property
    def cadence(self) -> int:
        return RUNNING_CADENCE if self.meters_per_second > 0 else 0

    def apply(self, command: protocol.Command) -> None:
        match command:
            case protocol.SetSpeed(meters_per_second=speed):
                self.meters_per_second = min(max(speed, 0.0), MAX_METERS_PER_SECOND)
            case protocol.SetIncline(percent=percent):
                self.incline_percent = min(max(percent, protocol.MIN_INCLINE_PERCENT), protocol.MAX_INCLINE_PERCENT)

    def advance(self, seconds: float) -> None:
        """Adds the distance covered over `seconds` at the current speed."""
        seconds = min(max(seconds, 0.0), MAX_TICK_SECONDS)
        self.total_distance_meters += self.meters_per_second * seconds

    def measurement(self) -> bytes:
        return protocol.encode_rsc_measurement(self.meters_per_second, self.cadence, self.total_distance_meters)

    def treadmill_data(self) -> bytes:
        return protocol.encode_treadmill_data(self.meters_per_second, self.total_distance_meters, self.incline_percent)

    def state(self, watch_subscribed: bool, treadmill_subscribed: bool = False) -> bytes:
        return protocol.encode_state(
            watch_subscribed, self.meters_per_second, self.total_distance_meters, treadmill_subscribed)
