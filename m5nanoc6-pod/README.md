# TreadPod M5NanoC6 Footpod

Firmware for the **M5Stack NanoC6** (ESP32-C6) that acts as an external BLE footpod (`0x1814`) for the COROS watch and receives speed from the TreadPod Android app.

## How to flash (simplest way)

### Option A: VS Code + PlatformIO (clickable)
1. Install the **PlatformIO IDE** extension in VS Code.
2. Open this folder (`m5nanoc6-pod/`).
3. Connect the M5NanoC6 to your computer with a USB-C cable.
4. Click **Upload** (the arrow `→` icon on the bottom PlatformIO bar).

### Option B: Terminal (PlatformIO CLI)
```bash
cd m5nanoc6-pod
pio run -t upload
```

## RGB LED colors on the M5NanoC6
- **Blue:** waiting for connection
- **Cyan:** phone with TreadPod connected, waiting for watch
- **Green (solid):** watch connected (speed `0.0 km/h`)
- **Green (pulsing):** active run (sending speed > 0 to the watch)

A short press of the button on the M5NanoC6 resets the speed to `0.0 km/h` in an emergency.
