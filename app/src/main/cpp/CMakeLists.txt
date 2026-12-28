cmake_minimum_required(VERSION 3.22.1)
project(phoenixdsp C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(TP ${CMAKE_CURRENT_SOURCE_DIR}/third_party)

# --- libusb 1.0.27 (LGPL-2.1), as its android/jni/libusb.mk builds it -------
add_library(phx_libusb STATIC
    ${TP}/libusb/libusb/core.c
    ${TP}/libusb/libusb/descriptor.c
    ${TP}/libusb/libusb/hotplug.c
    ${TP}/libusb/libusb/io.c
    ${TP}/libusb/libusb/sync.c
    ${TP}/libusb/libusb/strerror.c
    ${TP}/libusb/libusb/os/linux_usbfs.c
    ${TP}/libusb/libusb/os/events_posix.c
    ${TP}/libusb/libusb/os/threads_posix.c
    ${TP}/libusb/libusb/os/linux_netlink.c
)
target_include_directories(phx_libusb
    PRIVATE ${TP}/libusb/android ${TP}/libusb/libusb/os
    PUBLIC ${TP}/libusb/libusb)
target_compile_options(phx_libusb PRIVATE -fvisibility=hidden -pthread -w)
target_link_libraries(phx_libusb PUBLIC log)

# --- librtlsdr (RTL-SDR Blog 1.3.6, GPL-2.0+), opened from the Android fd ----
# Its four libusb calls that find and open a device are renamed to the
# owx_ versions in sdr_rtl/usb_adopt.c (from OpenWXDroid).
file(GLOB PHX_RTL_TUNERS ${TP}/rtlsdr/src/tuner_*.c)
add_library(phx_rtlsdr STATIC
    ${TP}/rtlsdr/src/librtlsdr.c
    ${PHX_RTL_TUNERS}
    sdr_rtl/usb_adopt.c
)
target_include_directories(phx_rtlsdr PUBLIC ${TP}/rtlsdr/include sdr_rtl)
target_compile_definitions(phx_rtlsdr PUBLIC rtlsdr_STATIC)
target_compile_options(phx_rtlsdr PRIVATE -w)
set_source_files_properties(${TP}/rtlsdr/src/librtlsdr.c PROPERTIES COMPILE_DEFINITIONS
    "libusb_init=owx_libusb_init;libusb_get_device_list=owx_libusb_get_device_list;libusb_open=owx_libusb_open;libusb_close=owx_libusb_close")
target_link_libraries(phx_rtlsdr PUBLIC phx_libusb)

# --- rtl_433 (GPL-2.0-or-later): pulse detection and 240 device decoders --------
# Only the decoding part; rtl_433's SDR, file and network code is not used.
file(GLOB RTL433_DEVICES ${TP}/rtl433/src/devices/*.c)
add_library(rtl433 STATIC
    ${TP}/rtl433/src/abuf.c
    ${TP}/rtl433/src/bit_util.c
    ${TP}/rtl433/src/bitbuffer.c
    ${TP}/rtl433/src/data.c
    ${TP}/rtl433/src/decoder_util.c
    ${TP}/rtl433/src/list.c
    ${TP}/rtl433/src/logger.c
    ${TP}/rtl433/src/pulse_analyzer.c
    ${TP}/rtl433/src/pulse_data.c
    ${TP}/rtl433/src/pulse_detect.c
    ${TP}/rtl433/src/pulse_detect_fsk.c
    ${TP}/rtl433/src/pulse_slicer.c
    ${TP}/rtl433/src/baseband.c
    ${TP}/rtl433/src/r_util.c
    ${TP}/rtl433/src/compat_time.c
    ${TP}/rtl433/src/fileformat.c
    ${TP}/rtl433/src/rfraw.c
    ${RTL433_DEVICES}
    decode/rtl433_bridge.c
)
target_include_directories(rtl433 PUBLIC ${TP}/rtl433/include)
target_compile_options(rtl433 PRIVATE -w -O2 -std=gnu99)
target_link_libraries(rtl433 PUBLIC m)

# --- PhoenixSDR DSP core ------------------------------------------------------
add_library(phoenixdsp SHARED
    jni_bridge.cpp
    pipeline.cpp
    dsp/real_to_iq.cpp
    dsp/fft.cpp
    dsp/spectrum.cpp
    dsp/demo_source.cpp
    dsp/sweep.cpp
    dsp/decimator.cpp
    sdr_rtl/rtl_device.cpp
    decode/ism_rx.cpp
)

target_include_directories(phoenixdsp PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(phoenixdsp PRIVATE -O3 -ffast-math -Wall -Wextra -Wno-unused-parameter)
target_link_libraries(phoenixdsp phx_rtlsdr rtl433 android log)
