#include "usb_adopt.h"

#include <stdint.h>
#include <stdlib.h>

#include <libusb.h>

// One dongle at a time: rtlsdr_open() runs on one thread, under the lock
// RtlSource holds around it.
static int adoptFd = -1;
static libusb_context* adoptContext = NULL;
static libusb_device_handle* adoptHandle = NULL;

void owx_usb_adopt_fd(int fd) {
    adoptFd = fd;
}

int owx_libusb_init(libusb_context** ctx) {
    if (adoptFd < 0) {
        return libusb_init(ctx);
    }

    // No bus scan: an app may not open /dev/bus/usb, and libusb would fail
    // trying. Must be set before the context exists.
    libusb_set_option(NULL, LIBUSB_OPTION_NO_DEVICE_DISCOVERY);

    libusb_context* context = NULL;
    int r = libusb_init(&context);
    if (r != LIBUSB_SUCCESS) {
        return r;
    }

    libusb_device_handle* handle = NULL;
    r = libusb_wrap_sys_device(context, (intptr_t)adoptFd, &handle);
    adoptFd = -1;
    if (r != LIBUSB_SUCCESS) {
        libusb_exit(context);
        return r;
    }

    adoptContext = context;
    adoptHandle = handle;
    if (ctx != NULL) {
        *ctx = context;
    }
    return LIBUSB_SUCCESS;
}

ssize_t owx_libusb_get_device_list(libusb_context* ctx, libusb_device*** list) {
    if (adoptHandle == NULL || ctx != adoptContext) {
        return libusb_get_device_list(ctx, list);
    }

    // The wrapped device alone, in a list libusb_free_device_list() can free.
    libusb_device** devices = (libusb_device**)calloc(2, sizeof(libusb_device*));
    if (devices == NULL) {
        return LIBUSB_ERROR_NO_MEM;
    }
    devices[0] = libusb_ref_device(libusb_get_device(adoptHandle));
    *list = devices;
    return 1;
}

int owx_libusb_open(libusb_device* dev, libusb_device_handle** handle) {
    if (adoptHandle != NULL && dev == libusb_get_device(adoptHandle)) {
        *handle = adoptHandle;
        return LIBUSB_SUCCESS;
    }
    return libusb_open(dev, handle);
}

void owx_libusb_close(libusb_device_handle* handle) {
    if (handle != NULL && handle == adoptHandle) {
        // The descriptor stays open: it belongs to Android's
        // UsbDeviceConnection, which closes it.
        adoptHandle = NULL;
        adoptContext = NULL;
    }
    libusb_close(handle);
}
