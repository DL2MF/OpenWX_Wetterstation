// Windows desktop only: USB device list for the Kotlin UsbHub (libusb, WinUSB backend).
// Each entry "vid:pid:bus:address:usable" in hex/decimal; usable = 1 when libusb can
// open it (WinUSB driver bound), 0 otherwise (other driver: needs Zadig, or in use).
#include <jni.h>
#include <libusb.h>
#include <windows.h>

#include <cstdio>
#include <string>
#include <vector>

extern "C" JNIEXPORT jobjectArray JNICALL
Java_de_phoenixsdr_desktop_WinUsb_nativeList(JNIEnv* env, jclass, jboolean probe) {
    std::vector<std::string> out;
    libusb_context* ctx = nullptr;
    if (libusb_init(&ctx) == LIBUSB_SUCCESS) {
        libusb_device** list = nullptr;
        const ssize_t n = libusb_get_device_list(ctx, &list);
        for (ssize_t i = 0; i < n; i++) {
            libusb_device_descriptor d{};
            if (libusb_get_device_descriptor(list[i], &d) != LIBUSB_SUCCESS) continue;
            int usable = -1;
            if (probe) {
                libusb_device_handle* h = nullptr;
                usable = libusb_open(list[i], &h) == LIBUSB_SUCCESS ? 1 : 0;
                if (h) libusb_close(h);
            }
            char buf[64];
            std::snprintf(buf, sizeof buf, "%04x:%04x:%d:%d:%d", d.idVendor, d.idProduct,
                          libusb_get_bus_number(list[i]), libusb_get_device_address(list[i]), usable);
            out.emplace_back(buf);
        }
        if (list) libusb_free_device_list(list, 1);
        libusb_exit(ctx);
    }
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(out.size()), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < out.size(); i++) env->SetObjectArrayElement(arr, static_cast<jsize>(i), env->NewStringUTF(out[i].c_str()));
    return arr;
}

// Keeps Windows awake while receiving or while scan jobs are scheduled (display may sleep).
extern "C" JNIEXPORT void JNICALL
Java_de_phoenixsdr_desktop_Win32_nativeKeepAwake(JNIEnv*, jclass, jboolean on) {
    SetThreadExecutionState(on ? (ES_CONTINUOUS | ES_SYSTEM_REQUIRED) : ES_CONTINUOUS);
}