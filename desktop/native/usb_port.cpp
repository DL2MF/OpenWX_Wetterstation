// Windows desktop only: a USB device for the shared Kotlin drivers (Airspy, HackRF),
// on libusb with the WinUSB backend. Control transfers, clear-halt, and a queue of
// bulk IN transfers into Java direct ByteBuffers, as Android's UsbRequest queue does:
//   next() waits for a finished transfer, resubmit() queues it again, cancel() reaps all.
#include <jni.h>
#include <libusb.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace {

struct Port {
    libusb_context* ctx = nullptr;
    libusb_device_handle* h = nullptr;
    std::thread events;
    std::atomic<bool> run{true};
};

struct Queue;

struct Xfer {
    Queue* q = nullptr;
    int index = 0;
    libusb_transfer* t = nullptr;
    bool inFlight = false;
};

struct Queue {
    Port* port = nullptr;
    std::vector<Xfer> xfers;
    std::mutex m;
    std::condition_variable cv;
    std::deque<int> done;          // finished transfer indexes, oldest first
    std::vector<int> length;       // bytes received per transfer
    std::vector<int> status;       // libusb_transfer_status per transfer
    int inFlight = 0;
    bool cancelling = false;
    int lastFailed = -1;          // index of the transfer the last failed next() returned
};

void LIBUSB_CALL onTransfer(libusb_transfer* t) {
    auto* x = static_cast<Xfer*>(t->user_data);
    Queue* q = x->q;
    std::lock_guard<std::mutex> lock(q->m);
    x->inFlight = false;
    q->inFlight--;
    q->length[x->index] = t->actual_length;
    q->status[x->index] = t->status;
    if (!q->cancelling) q->done.push_back(x->index);
    q->cv.notify_all();
}

Port* port(jlong h) { return reinterpret_cast<Port*>(h); }
Queue* queue(jlong h) { return reinterpret_cast<Queue*>(h); }

}  // namespace

extern "C" {

// Opens the device at bus.address, claims interface 0. Returns the handle, 0 on failure.
JNIEXPORT jlong JNICALL
Java_de_phoenixsdr_desktop_WinUsbPort_nativeOpen(JNIEnv*, jclass, jint vid, jint pid, jint bus, jint address) {
    auto* p = new Port();
    if (libusb_init(&p->ctx) != LIBUSB_SUCCESS) { delete p; return 0; }
    libusb_device** list = nullptr;
    const ssize_t n = libusb_get_device_list(p->ctx, &list);
    for (ssize_t i = 0; i < n && !p->h; i++) {
        libusb_device_descriptor d{};
        if (libusb_get_device_descriptor(list[i], &d) != LIBUSB_SUCCESS) continue;
        if (d.idVendor != vid || d.idProduct != pid) continue;
        if (bus >= 0 && (libusb_get_bus_number(list[i]) != bus || libusb_get_device_address(list[i]) != address)) continue;
        if (libusb_open(list[i], &p->h) != LIBUSB_SUCCESS) p->h = nullptr;
    }
    if (list) libusb_free_device_list(list, 1);
    if (!p->h || libusb_claim_interface(p->h, 0) != LIBUSB_SUCCESS) {
        if (p->h) libusb_close(p->h);
        libusb_exit(p->ctx);
        delete p;
        return 0;
    }
    p->events = std::thread([p] {
        timeval tv{0, 100000};
        while (p->run.load()) libusb_handle_events_timeout_completed(p->ctx, &tv, nullptr);
    });
    return reinterpret_cast<jlong>(p);
}

JNIEXPORT void JNICALL
Java_de_phoenixsdr_desktop_WinUsbPort_nativeClose(JNIEnv*, jclass, jlong h) {
    Port* p = port(h);
    if (!p) return;
    libusb_release_interface(p->h, 0);
    libusb_close(p->h);          // wakes handle_events
    p->run = false;
    if (p->events.joinable()) p->events.join();
    libusb_exit(p->ctx);
    delete p;
}

// Control transfer; data is read (IN) or written (OUT) in place. Returns bytes or a libusb error (< 0).
JNIEXPORT jint JNICALL
Java_de_phoenixsdr_desktop_WinUsbPort_nativeControl(JNIEnv* env, jclass, jlong h, jint type, jint request, jint value,
                                                    jint index, jbyteArray data, jint length, jint timeoutMs) {
    std::vector<unsigned char> buf(static_cast<size_t>(length > 0 ? length : 0));
    if (data && length > 0 && !(type & 0x80)) env->GetByteArrayRegion(data, 0, length, reinterpret_cast<jbyte*>(buf.data()));
    const int r = libusb_control_transfer(port(h)->h, static_cast<uint8_t>(type), static_cast<uint8_t>(request),
                                          static_cast<uint16_t>(value), static_cast<uint16_t>(index),
                                          buf.empty() ? nullptr : buf.data(), static_cast<uint16_t>(length), static_cast<unsigned>(timeoutMs));
    if (data && r > 0 && (type & 0x80)) env->SetByteArrayRegion(data, 0, r, reinterpret_cast<const jbyte*>(buf.data()));
    return r;
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_desktop_WinUsbPort_nativeClearHalt(JNIEnv*, jclass, jlong h, jint endpoint) {
    return libusb_clear_halt(port(h)->h, static_cast<unsigned char>(endpoint)) == LIBUSB_SUCCESS ? JNI_TRUE : JNI_FALSE;
}

// A queue of bulk IN transfers into the given direct buffers (not yet submitted: nativeQueueStart). 0 on failure.
JNIEXPORT jlong JNICALL
Java_de_phoenixsdr_desktop_WinUsbPort_nativeQueueOpen(JNIEnv* env, jclass, jlong h, jint endpoint, jobjectArray buffers) {
    const jsize n = env->GetArrayLength(buffers);
    auto* q = new Queue();
    q->port = port(h);
    q->xfers.resize(static_cast<size_t>(n));
    q->length.assign(static_cast<size_t>(n), 0);
    q->status.assign(static_cast<size_t>(n), 0);
    for (jsize i = 0; i < n; i++) {
        jobject b = env->GetObjectArrayElement(buffers, i);
        auto* addr = static_cast<unsigned char*>(env->GetDirectBufferAddress(b));
        const auto cap = static_cast<int>(env->GetDirectBufferCapacity(b));
        env->DeleteLocalRef(b);
        Xfer& x = q->xfers[static_cast<size_t>(i)];
        x.q = q;
        x.index = i;
        x.t = libusb_alloc_transfer(0);
        libusb_fill_bulk_transfer(x.t, q->port->h, static_cast<unsigned char>(endpoint), addr, cap, onTransfer, &x, 0);
    }
    return reinterpret_cast<jlong>(q);
}

// Submits every transfer of the queue (after the device was told to stream, as libairspy does).
// Returns how many are in flight.
JNIEXPORT jint JNICALL
Java_de_phoenixsdr_desktop_WinUsbPort_nativeQueueStart(JNIEnv*, jclass, jlong qh) {
    Queue* q = queue(qh);
    std::lock_guard<std::mutex> lock(q->m);
    for (auto& x : q->xfers) {
        if (x.inFlight || libusb_submit_transfer(x.t) != LIBUSB_SUCCESS) continue;
        x.inFlight = true;
        q->inFlight++;
    }
    return q->inFlight;
}

// Last libusb_submit_transfer error of nativeQueueResubmit (0 = none).
static int lastSubmitError = 0;
JNIEXPORT jint JNICALL
Java_de_phoenixsdr_desktop_WinUsbPort_nativeLastSubmitError(JNIEnv*, jclass) { return lastSubmitError; }

// Next finished transfer: (index << 32) | bytes; -1 timeout; -(100 + libusb_transfer_status) on a failed transfer.
JNIEXPORT jlong JNICALL
Java_de_phoenixsdr_desktop_WinUsbPort_nativeQueueNext(JNIEnv*, jclass, jlong qh, jint timeoutMs) {
    Queue* q = queue(qh);
    std::unique_lock<std::mutex> lock(q->m);
    if (!q->cv.wait_for(lock, std::chrono::milliseconds(timeoutMs), [q] { return !q->done.empty(); })) return -1;
    const int i = q->done.front();
    q->done.pop_front();
    if (q->status[static_cast<size_t>(i)] != LIBUSB_TRANSFER_COMPLETED) {
        q->lastFailed = i;
        return -(100 + q->status[static_cast<size_t>(i)]);
    }
    return (static_cast<jlong>(i) << 32) | static_cast<jlong>(q->length[static_cast<size_t>(i)]);
}

JNIEXPORT jboolean JNICALL
Java_de_phoenixsdr_desktop_WinUsbPort_nativeQueueResubmit(JNIEnv*, jclass, jlong qh, jint index) {
    Queue* q = queue(qh);
    std::lock_guard<std::mutex> lock(q->m);
    Xfer& x = q->xfers[static_cast<size_t>(index)];
    if (q->cancelling || x.inFlight) return JNI_FALSE;
    // A stalled endpoint takes no new transfer until it is cleared (libusb on WinUSB resets the pipe).
    if (q->status[static_cast<size_t>(index)] == LIBUSB_TRANSFER_STALL) libusb_clear_halt(q->port->h, x.t->endpoint);
    int r = libusb_submit_transfer(x.t);
    if (r != LIBUSB_SUCCESS) { libusb_clear_halt(q->port->h, x.t->endpoint); r = libusb_submit_transfer(x.t); }
    lastSubmitError = r;
    if (r != LIBUSB_SUCCESS) return JNI_FALSE;
    x.inFlight = true;
    q->inFlight++;
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_de_phoenixsdr_desktop_WinUsbPort_nativeQueueLastFailed(JNIEnv*, jclass, jlong qh) {
    Queue* q = queue(qh);
    std::lock_guard<std::mutex> lock(q->m);
    return q->lastFailed;
}

// Cancels every transfer still in flight, waits until all are back (max ~1 s), frees the queue.
JNIEXPORT jint JNICALL
Java_de_phoenixsdr_desktop_WinUsbPort_nativeQueueClose(JNIEnv*, jclass, jlong qh) {
    Queue* q = queue(qh);
    {
        std::lock_guard<std::mutex> lock(q->m);
        q->cancelling = true;
        for (auto& x : q->xfers) if (x.inFlight) libusb_cancel_transfer(x.t);
    }
    std::unique_lock<std::mutex> lock(q->m);
    q->cv.wait_for(lock, std::chrono::milliseconds(1000), [q] { return q->inFlight == 0; });
    const int left = q->inFlight;
    lock.unlock();
    if (left == 0) {
        for (auto& x : q->xfers) libusb_free_transfer(x.t);
        delete q;
    }   // else: leak rather than free transfers libusb still holds
    return left;
}

}  // extern "C"
