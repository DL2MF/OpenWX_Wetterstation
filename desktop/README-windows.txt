Wetterstation for Windows 64-bit
=============================

Start: Wetterstation.exe (no installation needed; the Java runtime is in runtime\).

Data:  %LOCALAPPDATA%\Wetterstation   (settings, logs\wetterstation.log, history\*.csv)

SDR drivers (once per receiver)
-------------------------------
RTL-SDR: needs the WinUSB driver. Run Zadig (https://zadig.akeo.ie/), Options > List All
Devices, pick "Bulk-In, Interface (Interface 0)" / your RTL2832U, driver WinUSB,
"Replace Driver". Use WinUSB only.
Airspy R2 / Mini: normally installs WinUSB by itself.

Only one program can use a receiver at a time: close PhoenixSDR, SDR# etc. first.
Without a receiver: Settings > Data > Demo sensors.
