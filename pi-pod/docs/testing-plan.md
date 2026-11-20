# Pi footpod testing plan

Work through the stages in order. Each stage checks one link in the chain before the next one depends on it:

```
iPhone (TreadPod app) --control service--> Raspberry Pi --footpod--> COROS APEX Pro
```

Tick boxes as you go.

## What you need

- Raspberry Pi 5, the official 27 W USB-C power supply, a microSD card (16 GB or more) and a case.
- The Mac, with this repo cloned at `~/Developer/treadpod/pi-pod`.
- iPhone with the latest TreadPod build from `ios/` installed.
- **nRF Connect** (free, Nordic Semiconductor) on the iPhone. It shows what the Pi advertises and can write to it by hand, so you can test the Pi without the TreadPod app.
- The APEX Pro, charged.

Speeds for hand testing. Write these bytes to the Command characteristic in nRF Connect:

| mph | Pace on the watch | Bytes to write |
|---|---|---|
| 0 | stopped | `010000` |
| 6.0 | 10:00 /mi | `01AF02` |
| 8.0 | 7:30 /mi | `019403` |
| 10.0 | 6:00 /mi | `017804` |

## Stage 0: rehearse with the Mac (no Pi needed)

The same code runs on the Mac, so you can answer the biggest question today: will the APEX Pro accept a footpod from another device while it stays paired to the phone?

1. Set up and start it:
   ```bash
   cd ~/Developer/treadpod/pi-pod
   python3 -m venv .venv
   .venv/bin/pip install -e .
   .venv/bin/treadpod-pod --mph 6
   ```
   If macOS asks, allow Terminal to use Bluetooth (System Settings > Privacy & Security > Bluetooth). You should see `Advertising as TreadPod`.
2. **Watch:** add a foot pod sensor the same way you did in the earlier phone footpod test (Settings > Accessories > Add, foot pod). Pick "TreadPod".
   - [ ] The watch finds TreadPod and pairs.
   - [ ] The Mac log says `Watch subscribed`.
   - [ ] The watch stays connected to the phone (notifications still arrive, TreadPod's watch link still works).
3. **Watch run:** start an Indoor Run.
   - [ ] Pace shows about 10:00 /mi while standing still.
4. **Phone link:** stop the program (Ctrl+C), restart it without `--mph`, then in TreadPod open Settings and turn on **Send speed to Pi footpod**.
   - [ ] The pill on the run screen goes FINDING POD, then POD · NO WATCH or POD.
   - [ ] Tapping speed buttons logs `Speed 7.0 mph` and so on in Terminal.
   - [ ] The watch pace follows the taps within a second or two.

If step 2 fails, stop here: the Pi would likely fail the same way. Remove the Mac from the watch's sensors when you're done so it doesn't grab the Pi's place.

## Stage 1: set up the Pi

1. **Flash the card** with Raspberry Pi Imager on the Mac:
   - Device: Raspberry Pi 5. OS: Raspberry Pi OS Lite (64-bit).
   - Edit settings: hostname `treadpod`, your username and password, your Wi-Fi, and on the Services tab enable SSH with public-key auth (paste your Mac's key).
2. **Boot** the Pi with the 27 W supply and wait a minute or two.
3. **Connect** from the Mac:
   ```bash
   ssh <username>@treadpod.local
   ```
4. **Update and check Bluetooth** on the Pi:
   ```bash
   sudo apt update && sudo apt full-upgrade -y
   rfkill list bluetooth            # "Soft blocked: no". If yes: sudo rfkill unblock bluetooth
   bluetoothctl show | grep -E "Name|Powered"   # Powered: yes
   ```
   - [ ] Bluetooth is powered and not blocked.

## Stage 2: install the footpod on the Pi

1. **Copy the code** from the Mac. This avoids setting up GitHub access on the Pi, and the same command pushes later changes:
   ```bash
   rsync -av --delete --exclude .venv --exclude __pycache__ --exclude '*.egg-info' --exclude .git \
     ~/Developer/treadpod/pi-pod/ <username>@treadpod.local:pi-pod/
   ```
2. **Install** on the Pi:
   ```bash
   cd ~/pi-pod
   python3 -m unittest            # 10 tests, no Bluetooth needed
   ./deploy/install.sh
   journalctl -u treadpod-pod -f
   ```
   - [ ] Tests pass.
   - [ ] The log shows `Advertising as TreadPod`.
   - [ ] `systemctl status treadpod-pod` says active (running).
3. **Check from the phone** with nRF Connect: Scanner tab, look for TreadPod.
   - [ ] TreadPod shows in the scan, advertising service `0x1814`.
   - [ ] Connect. Both services are listed: Running Speed and Cadence, and `0C4A0001-...`.
   - [ ] Reading the State characteristic (`0C4A0003`) returns 8 bytes starting `01`.
   - [ ] Writing `01AF02` to Command (`0C4A0002`) logs `Speed 6.0 mph` on the Pi.
   - [ ] Disconnect nRF Connect when done. The Pi keeps advertising.

To update the Pi later: rsync again, then `sudo systemctl restart treadpod-pod` (rerun `./deploy/install.sh` only if `pyproject.toml` changed).

## Stage 3: pair the watch with the Pi

1. Remove the Mac's TreadPod from the watch's sensors if it's still there.
2. Add a foot pod on the watch and pick TreadPod (the Pi's name is also TreadPod).
   - [ ] The watch pairs. The Pi log says `Watch subscribed`.
   - [ ] The watch keeps its phone connection.
3. Set a speed by hand: in nRF Connect connect to TreadPod and write `01AF02`. Start an Indoor Run on the watch.
   - [ ] Pace shows about 10:00 /mi.
   - [ ] Write `019403`: pace moves to about 7:30 /mi.
   - [ ] Write `010000`: pace drops to stopped.
4. Discard the test run on the watch.

## Stage 4: hook the phone up through TreadPod

1. Close nRF Connect (or disconnect it) so only TreadPod talks to the Pi.
2. In TreadPod, Settings > **Send speed to Pi footpod** on.
   - [ ] The pill shows POD once the watch is subscribed, or POD · NO WATCH before that.
3. **Both orders**, since the Pi may stop advertising after its first connection:
   - [ ] Phone connected first, then start a run on the watch: the watch still connects to the Pi.
   - [ ] Watch connected first, then open TreadPod: the phone still connects.
4. Start an Indoor Run on the watch, open COROS once for heart rate as usual, then tap speeds in TreadPod.
   - [ ] Each tap logs on the Pi and the watch pace follows within about a second.
   - [ ] REST and RESUME change the watch pace.
   - [ ] TreadPod's heart rate and pause tracking still work as before.

## Stage 5: robustness

Each of these during a short run on the watch:

- [ ] **Phone screen locked** for a minute: speed taps after unlocking still reach the Pi; the pill comes back to POD.
- [ ] **TreadPod in the background** (switch to another app): same.
- [ ] **Pi restarted** (`sudo reboot`): the watch shows the pod lost, then reconnects; the phone pill goes POD CONNECTING, then POD, and sends the current speed again. Note how long it takes.
- [ ] **Phone walked out of range** and back: the Pi keeps the last speed while it's gone.
- [ ] **Cold start:** unplug the Pi, plug it in, time how long until the watch connects. That's how early to power it before a run.

## Stage 6: real treadmill run

A normal run with the Pi on.

- [ ] Watch pace matches the treadmill console all run.
- [ ] Watch auto-pause when the belt stops: what does the watch do with the pod at 0 vs the last tapped speed? (TreadPod keeps sending your tapped speed until you change it.)
- [ ] After the run, compare total distance: watch, TreadPod's summary, the Pi (`journalctl` shows speeds, the State characteristic shows total distance), and the treadmill console.
- [ ] Does the watch's saved activity use the pod's pace and distance? If so, the after-run merge has less to fix.

## Troubleshooting

| Symptom | Try |
|---|---|
| `Could not locate bluetooth adapter` | `sudo rfkill unblock bluetooth`, `sudo systemctl restart bluetooth`, then restart the service. |
| D-Bus `AccessDenied` in the log | The user isn't in the `bluetooth` group yet: `groups` to check, then reboot. |
| Not in nRF Connect's scan | `journalctl -u treadpod-pod -n 50` for errors; `sudo btmgmt info` should list `advertising` in current settings. |
| Watch can't find it, nRF Connect can | Remove old TreadPod sensors on the watch (Mac or phone) and add again. |
| Second device can't find the Pi once one is connected | The Pi stopped advertising after the first connection. The fix goes in `server.py` (re-register the advertisement after a connection). |
| Pill stuck on FINDING POD | Check TreadPod has Bluetooth permission. Force-quit and reopen TreadPod (it skips devices that lacked the control service, until relaunch). |
| Watch pace jumps or reads 0 | Run in the foreground with details: `sudo systemctl stop treadpod-pod`, then `~/pi-pod/.venv/bin/treadpod-pod -v`. |

Logs on the Pi: `journalctl -u treadpod-pod -f`. Logs from TreadPod: Console.app on the Mac with the phone attached, filter on subsystem set to your bundle ID (`com.example.treadpod` by default), category `pi-pod`.
