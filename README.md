<img width="1467" height="290" alt="grafik" src="https://github.com/user-attachments/assets/1b529e32-8ffb-4267-b00e-332094b769d6" />


# OpenWX Wetterstation

Dashboard for wireless weather sensors on **Android** and **Windows**. A software defined radio
(RTL-SDR stick or Airspy R2 / Mini) receives the 433 MHz and 868 MHz sensors of ordinary weather
stations and thermometers, [rtl_433](https://github.com/merbanan/rtl_433) decodes them, and the app
shows temperature, humidity, wind, rain and more, with charts and a sensor list.

Part of the OpenWX family ([OpenWX.de](https://openwx.de)), built on the PhoenixSDR core.

## Features

- **Dashboard:** main sensor, wind, humidity and rain tiles; temperature, humidity, wind and rain
  charts over 24 h, 3 days or 7 days; only live sensors with plausible values are shown.
- **Sensors:** every received sensor with signal strength, search and sorting, names, rooms,
  dashboard priority and manufacturer filter.
- **Locations:** stored places, set by hand or from the device position; sensors are tagged with
  the place they were received at.
- **Decoder:** the raw rtl_433 messages with device type identification.
- **Sweep:** spectrum sweep to find sensors and interference.
- **Web WX:** Open-Meteo weather as a backup when no sensor is in range.
- Runs 24/7: foreground service on Android, 8 days of history in memory, monthly CSV files on disk.

<img width="1649" height="887" alt="grafik" src="https://github.com/user-attachments/assets/870c1ddf-4957-461b-9831-f59370ac3351" />


## Receivers and platforms

| | Android 9+ (USB-OTG) | Windows 10/11 64-bit |
|---|---|---|
| RTL-SDR (RTL2832U) | yes | yes, WinUSB driver via [Zadig](https://zadig.akeo.ie/) |
| Airspy R2 / Mini | yes | yes (WinUSB) |

Without a receiver, *Settings > Data > Demo sensors* shows synthetic sensors.

## Building

Requirements: Android Studio (its JBR as `JAVA_HOME`), Android SDK 35, NDK 27.0.12077973, CMake 3.22.1.

```
gradlew :app:assembleRelease        # Android APK: app/build/outputs/apk/release
gradlew :app:compileKotlinDesktop   # Windows code check
```

Windows app: build the native DSP library with Visual Studio 2022 Build Tools, then the portable folder:

```
powershell -ExecutionPolicy Bypass -File desktop\native\build_native_win.ps1
gradlew :app:windowsPortable        # build/windows/Wetterstation
```

`gradlew :app:screenshots` renders every screen offscreen with the demo sensors into `build/screenshots`.

## Project layout

- `app/src/commonMain` – engine, sensor model and Compose UI shared by Android and Windows
- `app/src/main` – Android: activity, service, USB, location; `app/src/main/cpp` – native DSP core and rtl_433
- `app/src/desktopMain` – Windows: window, WinUSB, platform
- `desktop/` – Windows launcher, native build script, README for the portable app

See [CHANGELOG.md](CHANGELOG.md) for the versions.

## Licence

Copyright © 2026 Meinhard F. Guenther, DL2MF. Free software under the
[GNU General Public License v2 or later](LICENSE).

Third-party components, each under its own licence (see the files in `app/src/main/cpp/third_party`
and the Credits dialog in the app): rtl_433 (GPL-2.0-or-later), librtlsdr (GPL-2.0-or-later),
libusb (LGPL-2.1-or-later), Kotlin, Compose Multiplatform and AndroidX
(Apache-2.0), org.json. Weather data of Web WX: [Open-Meteo.com](https://open-meteo.com) (CC BY 4.0).

## Made with AI

OpenWX Wetterstation was written with Claude, an AI model by Anthropic, working in Claude Code,
reusing the PhoenixSDR code base. Meinhard F. Guenther, DL2MF, set the goals and the user interface
and directs the work.
