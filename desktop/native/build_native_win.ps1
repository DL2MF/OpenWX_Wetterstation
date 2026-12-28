# Build phoenixdsp.dll (Windows x64) with Visual Studio 2022 Build Tools.
#
#   powershell -ExecutionPolicy Bypass -File desktop\native\build_native_win.ps1
#
# Output: desktop\native\out\phoenixdsp.dll + libusb-1.0.dll
param([string]$Config = 'Release')
$ErrorActionPreference = 'Stop'
$Here = $PSScriptRoot
$Build = Join-Path $Here 'build'
$Out = Join-Path $Here 'out'
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }
New-Item -ItemType Directory -Force $Build, $Out | Out-Null
# jni.h: Android Studio's JBR ships without headers; any JDK's include\ works (JNI is stable)
$JdkHome = @($env:JAVA_HOME) + @(Get-ChildItem 'C:\Program Files\Java', 'C:\Program Files\Eclipse Adoptium', "$env:USERPROFILE\.gradle\jdks" -Directory -ErrorAction SilentlyContinue | ForEach-Object FullName) |
    Where-Object { $_ -and (Test-Path (Join-Path $_ 'include\jni.h')) } | Select-Object -First 1
if (-not $JdkHome) { throw 'no JDK with include\jni.h found (set JAVA_HOME to a JDK)' }

# Import library for the prebuilt libusb-1.0.dll (exports -> .def -> .lib)
$Vs = & "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe" -latest -products * -property installationPath
$Msvc = Get-ChildItem "$Vs\VC\Tools\MSVC" | Sort-Object Name | Select-Object -Last 1
$Bin = Join-Path $Msvc.FullName 'bin\Hostx64\x64'
$Implib = Join-Path $Build 'libusb-1.0.lib'
if (-not (Test-Path $Implib)) {
    $exports = & "$Bin\dumpbin.exe" /exports (Join-Path $Here 'prebuilt\libusb-1.0.dll')
    $names = $exports | ForEach-Object { if ($_ -match '^\s+\d+\s+[0-9A-F]+\s+[0-9A-F]{8}\s+(\S+)') { $Matches[1] } }
    $def = @('LIBRARY libusb-1.0.dll', 'EXPORTS') + $names
    $DefFile = Join-Path $Build 'libusb-1.0.def'
    Set-Content -Encoding ascii $DefFile $def
    & "$Bin\lib.exe" /nologo /machine:x64 "/def:$DefFile" "/out:$Implib"
    if ($LASTEXITCODE -ne 0) { throw 'lib.exe failed' }
}

# MSVC environment (INCLUDE, LIB, PATH) for clang-cl + link.exe
$envDump = cmd /c "`"$Vs\VC\Auxiliary\Build\vcvars64.bat`" >nul && set"
foreach ($line in $envDump) { if ($line -match '^([^=]+)=(.*)$') { Set-Item -Path "env:$($Matches[1])" -Value $Matches[2] } }

$Ndk = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\ndk" | Sort-Object Name | Select-Object -Last 1
$ClangCl = (Join-Path $Ndk.FullName 'toolchains\llvm\prebuilt\windows-x86_64\bin\clang-cl.exe') -replace '\\','/'
$Ninja = Get-Command ninja -ErrorAction SilentlyContinue
$Gen = if ($Ninja) { 'Ninja' } else { 'NMake Makefiles' }

& cmake -S $Here -B $Build -G $Gen "-DCMAKE_BUILD_TYPE=$Config" "-DCMAKE_C_COMPILER=$ClangCl" "-DCMAKE_CXX_COMPILER=$ClangCl" "-DJAVA_HOME=$($JdkHome -replace '\\','/')"
if ($LASTEXITCODE -ne 0) { throw 'cmake configure failed' }
& cmake --build $Build --target phoenixdsp Wetterstation
if ($LASTEXITCODE -ne 0) { throw 'build failed' }
Copy-Item (Join-Path $Build 'phoenixdsp.dll') $Out -Force
Copy-Item (Join-Path $Build 'Wetterstation.exe') $Out -Force
Copy-Item (Join-Path $Here 'prebuilt\libusb-1.0.dll') $Out -Force
Get-ChildItem $Out | Format-Table Name, Length
