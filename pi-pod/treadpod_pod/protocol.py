"""Bluetooth wire formats: the RSC footpod the watch reads, and the control service the phone writes.

Everything here is plain bytes in and out, so it can be tested without Bluetooth.
"""

from __future__ import annotations

import math
import struct
from dataclasses import dataclass


def bluetooth_uuid(short: int) -> str:
    """Full 128-bit form of a 16-bit Bluetooth SIG UUID."""
    return f"0000{short:04x}-0000-1000-8000-00805f9b34fb"


# Running Speed and Cadence (the footpod the watch pairs with).
RSC_SERVICE = bluetooth_uuid(0x1814)
RSC_MEASUREMENT = bluetooth_uuid(0x2A53)
RSC_FEATURE = bluetooth_uuid(0x2A54)
SENSOR_LOCATION = bluetooth_uuid(0x2A5D)

RSC_FEATURE_VALUE = bytes([0x02, 0x00])  # total distance supported
SENSOR_LOCATION_VALUE = bytes([0x02])  # in shoe

# Fitness Machine (FTMS), treadmill profile: speed, distance and incline. Optional (`--treadmill`).
# The APEX Pro probes 0x1826 when looking for sensors; whether it takes incline from it is the experiment.
FTMS_SERVICE = bluetooth_uuid(0x1826)
FTMS_FEATURE = bluetooth_uuid(0x2ACC)
TREADMILL_DATA = bluetooth_uuid(0x2ACD)
SUPPORTED_SPEED_RANGE = bluetooth_uuid(0x2AD4)
SUPPORTED_INCLINATION_RANGE = bluetooth_uuid(0x2AD5)
FTMS_CONTROL_POINT = bluetooth_uuid(0x2AD9)

# Features: total distance (bit 2) and inclination (bit 3). No target settings: the treadmill can't be controlled.
FTMS_FEATURE_VALUE = struct.pack("<II", 0b1100, 0)
MIN_INCLINE_PERCENT = 0.0
MAX_INCLINE_PERCENT = 15.0
# Speed range 0 to 35.4 km/h (22 mph) by 0.1; incline range 0 to 15 % by 0.5. Units 0.01 km/h and 0.1 %.
SUPPORTED_SPEED_RANGE_VALUE = struct.pack("<HHH", 0, 3540, 10)
SUPPORTED_INCLINATION_RANGE_VALUE = struct.pack("<hhH", 0, 150, 5)

# Control point: the only requests answered with success are taking control, reset, start and stop.
# Everything else (set target speed or incline) is "not supported", since the treadmill has no motor control.
CONTROL_POINT_RESPONSE = 0x80
CONTROL_POINT_SUCCESS = 0x01
CONTROL_POINT_NOT_SUPPORTED = 0x02
CONTROL_POINT_ACCEPTED = {0x00, 0x01, 0x07, 0x08}  # request control, reset, start or resume, stop or pause

# TreadPod control service (the phone talks to the pod). Mirrored in the iOS app's PodProtocol.swift.
CONTROL_SERVICE = "0c4a0001-ed83-436f-9057-82d1f677073a"
CONTROL_COMMAND = "0c4a0002-ed83-436f-9057-82d1f677073a"  # phone writes commands
CONTROL_STATE = "0c4a0003-ed83-436f-9057-82d1f677073a"  # phone reads / subscribes

COMMAND_SET_SPEED = 0x01  # 01 <uint16 LE speed, 1/256 m/s>
COMMAND_SET_INCLINE = 0x02  # 02 <int16 LE incline, 0.1 % grade>

STATE_VERSION = 1
STATE_FLAG_WATCH_SUBSCRIBED = 0x01
STATE_FLAG_TREADMILL_SUBSCRIBED = 0x02

METERS_PER_SECOND_PER_MPH = 0.44704


def normalize_uuid(uuid: str) -> str:
    """Lower-case 128-bit UUID. Accepts the 4-hex short form macOS reports ("2A53")."""
    uuid = uuid.strip().lower()
    if len(uuid) == 4:
        return bluetooth_uuid(int(uuid, 16))
    return uuid


def short_uuid(uuid: str) -> str:
    """The 4-hex form of a Bluetooth SIG UUID ("2A53"); other UUIDs unchanged."""
    full = normalize_uuid(uuid)
    if full.startswith("0000") and full.endswith("-0000-1000-8000-00805f9b34fb"):
        return full[4:8].upper()
    return uuid


def encode_rsc_measurement(meters_per_second: float, cadence: int, total_distance_meters: float) -> bytes:
    """RSC Measurement 0x2A53, little-endian: flags, speed (1/256 m/s), cadence (steps/min), distance (0.1 m)."""
    flags = 0x02  # total distance present
    speed = _clamp(round(max(meters_per_second, 0) * 256), 0xFFFF)
    distance = _clamp(int(max(total_distance_meters, 0) * 10), 0xFFFFFFFF)
    return struct.pack("<BHBI", flags, speed, _clamp(cadence, 0xFF), distance)


def encode_treadmill_data(meters_per_second: float, total_distance_meters: float, incline_percent: float) -> bytes:
    """Treadmill Data 0x2ACD: flags, instantaneous speed (0.01 km/h), total distance (uint24, m),
    inclination (sint16, 0.1 %) and ramp angle (sint16, 0.1 degree)."""
    flags = 0b1100  # total distance and inclination present; bit 0 clear means speed is present
    speed = _clamp(round(max(meters_per_second, 0) * 3.6 * 100), 0xFFFF)
    distance = _clamp(int(max(total_distance_meters, 0)), 0xFFFFFF)
    incline = max(min(round(incline_percent * 10), 0x7FFF), -0x7FFF)
    ramp = round(math.degrees(math.atan(incline_percent / 100)) * 10)
    return struct.pack("<HH", flags, speed) + distance.to_bytes(3, "little") + struct.pack("<hh", incline, ramp)


def control_point_response(request: bytes) -> bytes | None:
    """The indication answering a write to the FTMS control point, or None for an empty write."""
    if not request:
        return None
    opcode = request[0]
    result = CONTROL_POINT_SUCCESS if opcode in CONTROL_POINT_ACCEPTED else CONTROL_POINT_NOT_SUPPORTED
    return bytes([CONTROL_POINT_RESPONSE, opcode, result])


@dataclass(frozen=True)
class SetSpeed:
    meters_per_second: float


@dataclass(frozen=True)
class SetIncline:
    percent: float


Command = SetSpeed | SetIncline


def decode_command(data: bytes) -> Command | None:
    """Parses a write to the command characteristic. Returns None for anything malformed or unknown."""
    if not data:
        return None
    match data[0]:
        case 0x01 if len(data) == 3:
            (raw,) = struct.unpack_from("<H", data, 1)
            return SetSpeed(raw / 256)
        case 0x02 if len(data) == 3:
            (raw,) = struct.unpack_from("<h", data, 1)
            return SetIncline(raw / 10)
        case _:
            return None


def encode_set_speed(meters_per_second: float) -> bytes:
    return struct.pack("<BH", COMMAND_SET_SPEED, _clamp(round(max(meters_per_second, 0) * 256), 0xFFFF))


def encode_set_incline(percent: float) -> bytes:
    return struct.pack("<Bh", COMMAND_SET_INCLINE, max(min(round(percent * 10), 0x7FFF), -0x7FFF))


def encode_state(watch_subscribed: bool, meters_per_second: float, total_distance_meters: float,
                 treadmill_subscribed: bool = False) -> bytes:
    """State characteristic: version, flags, speed (uint16, 1/256 m/s), total distance (uint32, 0.1 m).
    Flags: bit 0 the watch reads the footpod, bit 1 the watch reads treadmill data."""
    flags = STATE_FLAG_WATCH_SUBSCRIBED if watch_subscribed else 0
    if treadmill_subscribed:
        flags |= STATE_FLAG_TREADMILL_SUBSCRIBED
    speed = _clamp(round(max(meters_per_second, 0) * 256), 0xFFFF)
    distance = _clamp(int(max(total_distance_meters, 0) * 10), 0xFFFFFFFF)
    return struct.pack("<BBHI", STATE_VERSION, flags, speed, distance)


def _clamp(value: int, upper: int) -> int:
    return min(max(int(value), 0), upper)
