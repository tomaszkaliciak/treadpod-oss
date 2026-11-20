# TreadPod Pi footpod

A Raspberry Pi 5 that acts as a Bluetooth running footpod, so the COROS watch shows live treadmill pace. The TreadPod iPhone app sends the speed you tap; the Pi turns it into a standard footpod signal once a second.

```
iPhone (TreadPod) --control service--> Raspberry Pi --RSC footpod--> COROS watch
```

The phone can't be the footpod itself because the watch refuses a second connection to the phone it's paired with. See [the protocol notes](../docs/coros-protocol.md).

## What it does

- Advertises as **TreadPod** with the standard Running Speed and Cadence service (`0x1814`).
- Sends an RSC Measurement every second: speed, cadence (170 while moving, 0 when stopped) and total distance. Distance is counted on the Pi from the speed and only ever grows, since watches read it as a running total.
- Takes commands from the phone over the TreadPod control service.
- Keeps the last speed if the phone disconnects, since the belt is still moving.

## Control service

Service `0C4A0001-ED83-436F-9057-82D1F677073A`. All numbers little-endian. Mirrored in the iOS app's `PodProtocol.swift`.

| Characteristic | UUID | Properties | Format |
|---|---|---|---|
| Command | `0C4A0002-...` | write, write without response | `01 <uint16 speed, 1/256 m/s>` sets speed; `02 <int16 incline, 0.1 %>` sets incline |
| State | `0C4A0003-...` | read, notify (every second) | `<version 1> <flags> <uint16 speed, 1/256 m/s> <uint32 distance, 0.1 m>`; flags bit 0 = watch reads the footpod, bit 1 = watch reads treadmill data |

## Treadmill data with incline (experiment)

`--treadmill` also offers the standard Fitness Machine service (0x1826) as a treadmill: Treadmill Data (0x2ACD, every second: speed in 0.01 km/h, total distance in m, incline in 0.1 %, ramp angle), Feature, Supported Speed and Inclination Range, and a Control Point that accepts request control, reset, start and stop and answers "not supported" to set-target requests. The phone sends the tapped incline with command `02`.

The question is whether the APEX Pro takes incline from it. It probes 0x1826 when looking for sensors and has a Treadmill Slope data field. Watch the log for `Treadmill data subscribed`, the phone's pod pill for `POD · INCLINE`, and the watch's Treadmill Slope field. Off by default so the plain footpod isn't affected.

Speed uses the same units as the RSC Measurement, so the Pi passes it straight through.

## Run it on a Mac (no Pi needed)

bless uses CoreBluetooth on macOS, so the Mac can stand in for the Pi while testing the iPhone side.

```bash
python3 -m venv .venv
.venv/bin/pip install -e .
.venv/bin/treadpod-pod            # add --mph 6 to test the watch without the phone, --treadmill --incline 5 to try incline, -v for Bluetooth details
```

Terminal needs Bluetooth permission (System Settings > Privacy & Security > Bluetooth). The Mac must not be the phone the watch is paired with, which it isn't.

## Install on the Pi

Raspberry Pi OS (Bookworm or later), with the official 27 W power supply. Full walkthrough, including copying the code over with rsync instead of cloning, in the [testing plan](docs/testing-plan.md).

```bash
git clone <this repo> treadpod
cd treadpod/pi-pod
./deploy/install.sh
journalctl -u treadpod-pod -f
```

The service starts on boot and restarts if it crashes.

## Tests

```bash
python3 -m unittest
```

Protocol encoding and distance math only; no Bluetooth needed.

## Hardware testing

Step-by-step setup, watch pairing and phone checks: [docs/testing-plan.md](docs/testing-plan.md).
