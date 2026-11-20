# COROS watch protocol notes

What TreadPod knows about the COROS watch's private Bluetooth protocol. Learned by listening to a COROS APEX Pro (firmware V 3.0808.0) with TreadPod's watch inspector, and from PacketLogger captures of the COROS app (Apple's iOS Bluetooth logging profile). Other models and firmware may differ.

TreadPod only listens. It never sends guessed commands to the watch. If you experiment, do it with care: settings are whole-file writes, and a bad write could leave the watch in a bad state.

## Connection

- iOS shares the watch's existing connection with the COROS app: `CBCentralManager.retrieveConnectedPeripherals(withServices:)` returns the watch (probe with `180A`), and `connect` attaches without a second link. No pairing, and notifications keep working.
- Command channel service `6E400001-B5A3-F393-E0A9-77656C6F6F70`: notify `6E400003-...6F70` (watch to phone), write `6E400002-...6F70` (phone to watch, write without response).
- Bulk file channel `6E400001-B5A3-F393-E0A9-E50E24DCCA9E` with the same characteristic pattern.
- Standard Heart Rate `180D`, RSC `1814` and CSC `1816` exist but send nothing, even when subscribed.

## Framing

`[command][parts remaining][body...][check]`

- Long messages are split; the parts byte counts down to 0.
- Check byte = sum of all bytes after the first, mod 256.

## Live data and status (command `0d`)

`0d 00 06 <body length> <protobuf body> <check>`. The phone acks each with `0d 00`.

- Body field 1: timestamp, ms since **2014-01-01 00:00 UTC** (add 1,388,534,400,000 for Unix ms).
- **Live data** (field 5): repeated items `{1: id, 2: zigzag value}`, or `{1: id, 4: 1}` when the field has no value yet.
  - The stream carries the fields on the watch's data screen for the activity. With only heart rate on screen, only item 42 is sent.
  - item 42: heart rate, bpm
  - item 2: activity time, ms. Stops while paused (moving time). Only sent when Activity Time is on the data screen.
  - item 5: lap time, ms. Resets on each lap.
  - item 6: distance, cm (the watch's own estimate)
  - item 7: lap distance
  - item 49: treadmill slope, percent (0 is sent as no value). Can only be changed on the watch while paused.
  - item 61: time of day, ms since local midnight
  - items 9, 12, 15: cadence, pace and lap pace (not yet told apart)
  - The live message's own field 1 is its type: 1 for the usual data, **4 for a lap**. A lap message has field 4 = `{1: 8, 2: finished lap number, 3: lap duration ms, 4: items}`. Sent once per lap pressed on the watch.
- **Status events** (field 2): field 3 = state (**2 recording, 3 paused, 4 finished**), field 4 = activity start timestamp. Sent on every state change, and once a second after the run finishes. They arrive without the live stream.
- The live stream (once a second) only runs after the COROS app has been opened during the run, and continues until the run ends. If the COROS app stays in the background it sends the watch a command (`a6`) about every two minutes that interrupts the stream, so TreadPod asks you to swipe COROS away once heart rate arrives.

## Other commands seen

| Command | Purpose |
|---|---|
| `a5` | Session handshake when the COROS app connects (looks like challenge/response) |
| `a6` | Protobuf requests, mostly acks of status event types 1, 6, 7, 8, 10; the watch acks with `a6 00 01 01` |
| `bd` | Live data setting. `bd 00 00 00` reads it; `bd 00 01 03 00 00 00 00 04` sets it (accepted from a third-party app but doesn't start the stream without the COROS session) |
| `a7 00 <id> <id>` | Queries |
| `7c <file>` / `7d` | Read a file from the watch (data on the bulk channel) |
| `78 <file>` | Write a file to the watch. Settings are whole-file writes (data screens live in file `0x39`) |
| `b0`, `9e`, `b8`, `c4`, `a8`, `90`/`91`, `8b`, `08` | Feature list, sport modes, settings, status block, phone info, time sync |
| `09 00` | Sync signal from the watch; the COROS app echoes it |
| `9a 00 01 01` | Seen once from the watch while the slope was being edited; meaning unknown |

No command for speed, pace, laps or incline exists in the COROS app's traffic, so none of those can be sent to the watch live.

## Why the phone can't be the footpod

The phone paired with the watch can't also act as its footpod: the watch refuses a second connection to the same phone (pairing fails with Retry(62)). A commercial footpod app fails the same way. A separate device works, which is what the [Raspberry Pi footpod](../pi-pod/README.md) is for.

## Footpod reference

What the watch expects from a running footpod:

- Advertise service `0x1814` with a local name. The watch looks each sensor service up by its 16-bit UUID, so it must be published in short form.
- **RSC Measurement `0x2A53`**, notify, every 1 s. Little-endian:
  - flags (1 byte) = `0x02` (total distance present)
  - speed (uint16), 1/256 m/s (mph x 0.44704 = m/s)
  - cadence (uint8), steps/min
  - total distance (uint32), 0.1 m. Must only grow.
- **RSC Feature `0x2A54`**, read = `0x02 0x00`.
- **Sensor Location `0x2A5D`**, read = `0x02`.

The APEX Pro probes Fitness Machine (`0x1826`) too, but only subscribes to the footpod and doesn't take treadmill data or incline from it.

## Run file format

Runs are saved in the app's Documents folder (Files > TreadPod > Runs). Shared runs use the format `treadpod-run-v1`: the raw events (speed, incline, lap, recording, paused, finished) and heart-rate samples, plus computed totals and laps, with units in field names (`distanceMiles`, `paceSecondsPerMile`, `averageHeartRateBpm`). Missing values are written as `null`. Only time while the watch was recording counts toward totals and laps.
