# Wetterstation – architecture proposal (draft for review)

## What PhoenixSDR already gives us
- **Stack:** Kotlin Multiplatform, one `:app` module, Compose Multiplatform 1.8.2 (Kotlin 2.1.21, AGP 8.8.2).
  `commonMain` = engine + UI shared by Android and Windows; `androidMain`; `desktopMain` (Compose Desktop, JBR).
- **Native core:** C/C++ DSP (`app/src/main/cpp`), NDK on Android, clang-cl → `phoenixdsp.dll` on Windows (JNI).
- **433/868 MHz decoding is already there:** rtl_433 25.02 (241 device decoders, GPL-2.0+) via
  `decode/rtl433_bridge.c` + `ism_rx.cpp`, emitting JSON per sensor message.
- **SDR drivers:** librtlsdr (native), Airspy R2/Mini + HackRF (Kotlin over `UsbPort`: Android USB host / libusb-WinUSB on Windows).
- **UI pieces:** `AppShell.kt` (navigation rail sidebar + status bar + About), `CreditsDialog.kt`,
  `SweepScreen.kt` + `dsp/sweep.cpp`, `DecodersScreen.kt` (already shows weather/TPMS KPIs), theme, gauges, web server.

## Proposed architecture
Same KMP layout, slimmed down (fork, not a shared library – PhoenixSDR stays untouched):

```
Wetterstation/
  app/src/commonMain   de.wetterstation
    sdr/        SdrSource, RtlSdrDevice, AirspyDevice (copied, trimmed)
    dsp/        NativeDsp (JNI: IQ in -> ISM channel -> rtl_433 JSON out, + sweep)
    sensors/    SensorRegistry (id/model/channel -> named sensor, last values, battery, RSSI)
                Normalizer (rtl_433 JSON -> Measurement: temp, hum, pressure, wind, gust, dir, rain, UV, lux, lightning)
    store/      History (per sensor, 1 min aggregates, 13 months; JSON-lines/CSV per month, export)
    ui/         AppShell (sidebar), Dashboard (tiles + charts), Sensors (pairing/rename/hide),
                Sweep (find active ISM sensors 433.92 / 868.3 / 868.95 MHz), Decoders (plugin list on/off), Settings, About
    web/        optional LAN dashboard (Windows serves, phone/browser views)
  app/src/androidMain  USB-OTG permission, foreground service for 24/7 RX
  app/src/desktopMain  Windows main, WinUSB port, tray icon, autostart
  app/src/main/cpp     only: rtlsdr, libusb, rtl433 (+bridge), ism_rx, sweep, fft, decimator
```

- **"Decoder plugins"** = rtl_433 protocol groups selectable in the UI (weather stations, thermo/hygro, rain, wind,
  lightning, soil, pool, TPMS off by default) – fewer decoders = less CPU and fewer false hits.
- **Data flow:** SDR → native ISM channel(s) → rtl_433 JSON → Normalizer → SensorRegistry → StateFlow → Dashboard / History / Web.
- **Same dashboard design on both:** all screens in `commonMain`; wide layout (sidebar) on Windows/tablet, bottom bar on phone.
- **English UI default**, German as second language.
- **Licence:** GPL-2.0-or-later (inherits rtl_433/librtlsdr, like PhoenixSDR).

## Decisions (defaults taken 2026-12-07, can be changed)
1. 433 + 868 MHz: time-slicing on one SDR (Settings > Bands, time per band 15-300 s, default 45 s).
2. Android: standalone receiver with its own USB-OTG SDR; same screens as Windows.
3. History: plain monthly CSV files (`%LOCALAPPDATA%\Wetterstation\history`), never deleted by the app.

## Build
- Windows native core: `desktop\native\build_native_win.ps1` (phoenixdsp.dll, Wetterstation.exe)
- Run: `gradlew :app:run` (demo sensors: env `WX_DEMO=true`); portable: `gradlew :app:windowsPortable`
- Android: `gradlew :app:assembleDebug`
- Screens offscreen: `gradlew :app:screenshots` (build/screenshots)
- JNI classes stay in `de.phoenixsdr.*` (native core binds to those names); the app is `de.wetterstation.*`.
