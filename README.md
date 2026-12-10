# Bluetti Monitor

An Android monitor for Bluetti power stations, ported from
[Bluetti Monitor for Linux, Windows and macOS](https://github.com/TerseSquirrel/bluetti-desktop). It talks to the station
directly over Bluetooth LE, like the BLUETTI app does. No cloud, no account.

Requires **Android 12 or newer**.

<p align="center">
  <img src="docs/screenshot-light.png" alt="Dashboard in the light theme: an Elite 200 V2 at 76%, charging from 412 W of solar while powering 286 W of AC" width="300">
  &nbsp;
  <img src="docs/screenshot-dark.png" alt="The same dashboard in the dark theme" width="300">
</p>
<p align="center"><sub>Rendered from the app's own UI code with sample readings (see <code>ScreenshotTest.kt</code>). On a phone the colors follow your wallpaper.</sub></p>

- **Dashboard:** battery level, power in (grid, solar/DC) and out (AC, DC/USB) as an animated
  power-flow diagram, time to full/empty, AC mode, charging mode, and the AC and DC output switches
  (turning one off asks first).
- **History:** input, output and battery level over 15 minutes, 1 hour or 24 hours. Touch and drag
  to read the values at a point in time. Saved on the phone, so the 24 h chart survives restarts.
- **Background monitoring:** stays connected after you leave the app, with a notification showing
  battery level and power, plus *Refresh* and *Stop* actions (the PC app's tray icon). It can be
  turned off in Settings, and then the app disconnects whenever it is closed.
- **Details:** every field the station reports (grid voltage, eco mode, battery range, firmware...).
- **Registers:** read raw Modbus registers to explore what your model reports (read-only).
- **Log:** connection and Bluetooth traffic, which you can copy or share for bug reports.
- **Encrypted stations** (Elite 200 V2, AC180, AC70 and other newer firmware) are supported,
  including the output switches.
- Reconnects automatically if the station goes out of range or restarts, and waits for Bluetooth to
  come back on if it is turned off.

Unofficial, not affiliated with BLUETTI.

**Close the BLUETTI app first.** A station accepts only one Bluetooth connection at a time.

## Download

Get `bluetti-android-<version>.apk` from the
[latest release](https://github.com/TerseSquirrel/bluetti-android/releases/latest) on your
phone and open it. Android asks you to allow installing apps from your browser or file manager the
first time; allow it, then tap **Install**. Later releases install over it and keep your settings and
history.

The app isn't on Google Play. Play Protect may warn that it doesn't recognize the developer;
choose **Install anyway**.

## Permissions

- **Nearby devices** (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`): finds and connects to the station.
  Scans are declared `neverForLocation`, so no location permission is needed.
- **Notifications:** the background-monitoring notification and Bluetooth alerts.
- **Foreground service (connected device):** keeps the connection open in the background.

## Supported stations

The same as Bluetti Monitor for Linux, Windows and macOS: **Elite 200 V2** was tested on hardware. These should work (register
maps from [bluetti-bt-lib](https://github.com/Patrick762/bluetti-bt-lib)): AC2A, AC2P, AC50B, AC60,
AC60P, AC70, AC70P, AC180, AC180P, AC180T, AC200L, AC200M, AC200PL, AC300, AC500, AP300, EB3A, EL10,
Elite 30 V2, Elite 100 V2, EP500, EP500P, EP600, EP760, EP800, EP2000, Handsfree 1.

## Build

Needs JDK 17 or newer and the Android SDK (platform 35). With Android Studio, open the folder and run.
From the command line, point `local.properties` at the SDK (`sdk.dir=/path/to/Android/Sdk`), then:

```bash
./gradlew testDebugUnitTest              # protocol, crypto and simulated-station tests
./gradlew assembleDebug                  # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug                   # onto a connected phone (USB debugging on)
```

## Releases

Pushing a tag that starts with `v` (for example `git tag v0.2.0 && git push origin v0.2.0`) builds a
signed release APK and publishes it as a GitHub release. The version name comes from the tag and the
version code from the workflow run number, so every release can update the one before it.
`.github/workflows/build.yml` also runs the tests and lint, and builds an APK, on every push and pull
request.

Release APKs are signed with a key stored in the repository's Actions secrets
(`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`). Pull requests from
forks don't get the secrets and build an unsigned APK.

## Tests

```bash
./gradlew testDebugUnitTest
```

The unit tests run on the JVM with no phone or Bluetooth. They include the full ECDH/ECDSA key
exchange against simulated plain and encrypted stations, and test vectors produced by the Python
implementation (`tools/gen_vectors.py`) so the Kotlin crypto matches what real stations expect.

The README screenshots are rendered by `ScreenshotTest.kt` (Robolectric), which is left out of normal
runs. To regenerate `docs/screenshot-*.png` after changing the UI:

```bash
./gradlew testDebugUnitTest --tests '*ScreenshotTest' -PrecordScreenshots --rerun
```

## How it works

Bluetti stations speak Modbus over GATT: requests are written to characteristic `FF02`, and
responses arrive as notifications on `FF01`. Newer firmware first runs a key exchange (challenge,
then signed P-256 public keys, then ECDH) and wraps every frame in AES-CBC.

- `protocol/`: pure Kotlin, no Android dependencies, unit-tested on the JVM.
  - `StationClient.kt`: one persistent connection; reassembles fragments, runs the handshake,
    matches responses to requests. All state lives on one single-threaded dispatcher.
  - `Encryption.kt`: the key exchange and AES framing, using the platform's JCA providers.
  - `Fields.kt`, `Devices.kt`, `GeneratedDevices.kt`: register maps. `GeneratedDevices.kt` is
    generated from bluetti-bt-lib by `tools/gen_devices.py`; don't edit it by hand.
  - `Reading.kt`, `History.kt`: merged register reads, time to full/empty, the 24 h history.
- `ble/`: Android scanning (filtered by address when reconnecting, so it also works with the screen
  off) and the GATT transport (one operation at a time, MTU 517, Android 12 and 13+ APIs).
- `monitor/StationMonitor.kt`: polls, reconnects with backoff, and exposes state flows.
- `monitor/MonitorService.kt`: the foreground service and its notification.
- `ui/`: Jetpack Compose, Material 3 with dynamic color. The power-flow diagram, chart and icons are
  drawn in code, ported from the PC app.

To regenerate the register maps after updating bluetti-bt-lib (from the PC app's venv):

```bash
../bluetti-desktop/.venv/bin/python tools/gen_devices.py > app/src/main/java/dev/tersesquirrel/bluetti/protocol/GeneratedDevices.kt
```

## Credits and license

GPL-2.0-or-later (see `LICENSE`). A port of Bluetti Monitor for Linux, Windows and macOS, which is based on
[bluetti-mac](https://github.com/boglab33/bluetti-mac) (GPL-2.0-or-later), Copyright (C) 2026
Bohdan Labudiak (boglab33) and bluetti-mac contributors. Register maps and the encryption handshake
come from [bluetti-bt-lib](https://github.com/Patrick762/bluetti-bt-lib) (MIT), which builds on
[bluetti_mqtt](https://github.com/nhurman/bluetti_mqtt) (MIT); their notices are in `NOTICE`. The
AndroidX, Jetpack Compose, Kotlin and kotlinx.coroutines libraries are under the Apache License 2.0
(`LICENSE-APACHE-2.0.txt`). All three files are bundled into the app and shown under
Settings › About › Open-source licenses.
