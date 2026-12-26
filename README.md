# TreadPod

An iPhone companion for treadmill runs with a COROS watch. You tap your speed, incline and laps on the phone while TreadPod reads live heart rate and pause state from the watch, so you never have to pause the watch to change speed.

<p>
  <img src="docs/screenshots/ready.png" width="200" alt="Ready screen">
  <img src="docs/screenshots/run.png" width="200" alt="Run screen">
  <img src="docs/screenshots/intervals.png" width="200" alt="Intervals">
  <img src="docs/screenshots/summary.png" width="200" alt="Run summary">
</p>

## The problem

Old treadmills have no Bluetooth, so the watch can't read the belt speed. It guesses pace from wrist motion, which is often wrong. COROS lets you set the treadmill speed by hand, but to change it you pause the run, open a menu, adjust and resume.

## How it works

1. TreadPod attaches to the watch over the Bluetooth connection the phone already has with it. No extra pairing, and notifications keep working.
2. It reads the watch's live data: heart rate, run timer, laps, and whether the run is recording, paused or finished. Everything in TreadPod pauses when the watch pauses.
3. You tap preset speeds, +/- 0.1 mph, incline, laps and rest. Lap average heart rate is the big number, with current heart rate in its zone color.
4. Runs are saved on the phone. Each has a summary with charts, time in zones and a lap table, and can be shared as JSON or a text summary.

TreadPod also runs interval workouts (spoken cues, speed changes on its own) and imports structured workouts from a COROS share link.

### Live pace on the watch (optional)

The phone paired with the watch can't also be its footpod. A Raspberry Pi 5 can: TreadPod sends it the speed you tap, and it broadcasts a standard Bluetooth footpod signal the watch reads. See [pi-pod/](pi-pod/README.md).

```
iPhone (TreadPod) --control service--> Raspberry Pi --RSC footpod--> COROS watch
```

## Android app and ESP32 footpod (this fork)

This fork also adds:

- `android/` — Android app (Jetpack Compose). Sets treadmill speed and incline and bridges to the M5NanoC6 footpod so the watch can read belt speed without pausing the COROS app on your phone.
- `m5nanoc6-pod/` — Firmware for the M5Stack NanoC6 (ESP32-C6). Acts as an external BLE footpod (`0x1814`) for the COROS watch and receives speed from the TreadPod Android app. See [m5nanoc6-pod/README.md](m5nanoc6-pod/README.md).

### How iOS, Android and the Pi/ESP32 footpod differ

- **iOS** — the iPhone is paired with the COROS watch, so TreadPod on iOS reads the watch's live heart rate and pause state directly (see "How it works"). The phone can't also be the watch's footpod, which is why a separate device (Raspberry Pi, or the ESP32 below) broadcasts the footpod signal.
- **Android** — Unlike iOS (which shares a single system-level BLE connection across apps via `retrieveConnectedPeripherals`), Android gives each app an isolated GATT client, and the COROS watch only accepts one active phone connection at a time. Since the COROS app holds that connection in the background, a second app cannot attach to it or read the watch's live heart rate. For display and run summaries on the phone, the Android app reads an external BLE heart rate strap directly (while the watch tracks heart rate independently). Separately, the app sends the tapped speed to the M5NanoC6 footpod, which broadcasts a standard RSC footpod signal to the watch.
- **Raspberry Pi (`pi-pod/`)** — another way to fill the footpod role: a Pi 5 advertises the RSC footpod service and relays speed from the phone to the watch.

Android screenshots will be added in a separate update after the New Year.

## Status

Personal project, used on real treadmill runs with a COROS APEX Pro. Other COROS models may work but are untested. Units are mph only.

Not done yet: merging the tapped speeds, laps and incline into the watch's FIT file after the run.

## Live heart rate

The watch only streams live data after the COROS app has been opened during the run. TreadPod includes an "Open COROS" shortcut that opens COROS, waits 15 seconds and comes back; TreadPod runs it when the watch starts recording. Once heart rate arrives, swipe COROS away, or it interrupts the stream every couple of minutes.

## Build

Needs Xcode 26 or later, [XcodeGen](https://github.com/yonaskolb/XcodeGen) and an iPhone on iOS 18 or later. The simulator has no Bluetooth, so it only runs the demo modes below.

```bash
cd ios
cat > Config/Local.xcconfig <<EOF
DEVELOPMENT_TEAM = YOURTEAMID
TREADPOD_BUNDLE_ID = com.yourname.treadpod
EOF
xcodegen
open TreadPod.xcodeproj
```

If you change the bundle ID, rebuild the shortcut so it returns to your build:

```bash
python3 tools/make_open_coros_shortcut.py /tmp/unsigned.shortcut com.yourname.treadpod
shortcuts sign --mode anyone --input /tmp/unsigned.shortcut --output "TreadPod/Resources/Open COROS.shortcut"
```

Demo modes (Debug builds, pass as launch arguments): `-demo` runs with a fake watch, `-demoReady` stops at the ready screen, `-demoIntervals` adds a short interval plan, `-demoSummary` opens a sample run summary.

## Tests

```bash
cd ios && xcodebuild test -project TreadPod.xcodeproj -scheme TreadPod -destination 'platform=iOS Simulator,name=iPhone 17'
cd pi-pod && python3 -m unittest
```

## Layout

| Folder | What it is |
|---|---|
| `ios/` | iPhone app (SwiftUI) with a share extension for COROS workout links, tests, and a Mac footpod test tool in `tools/` |
| `android/` | Android app (Compose) that sets speed/incline and bridges to the M5NanoC6 footpod |
| `m5nanoc6-pod/` | ESP32-C6 (M5Stack NanoC6) BLE footpod firmware (C++, PlatformIO) |
| `pi-pod/` | Raspberry Pi footpod (Python, bless) |
| `docs/coros-protocol.md` | What's known about the COROS watch's Bluetooth protocol, the footpod format and the run file format |

## Disclaimer

TreadPod is not affiliated with or endorsed by COROS. It reads the watch's private Bluetooth protocol, learned by observation, and imports workouts through an undocumented COROS endpoint. Either can change with a firmware or app update. During a run TreadPod only listens to the watch. The debug watch inspector has two buttons that each send one command captured from the COROS app; nothing else is ever written to the watch.

## License

[MIT](LICENSE)
