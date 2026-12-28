#include "rtl_device.h"

#include <rtl-sdr.h>

#include <algorithm>
#include <chrono>
#include <cstdlib>

#include "pipeline.h"

extern "C" {
#include "usb_adopt.h"
}

namespace phx {

namespace {

std::mutex openLock;   // usb_adopt.c holds one descriptor at a time

const char* tunerName(enum rtlsdr_tuner t) {
    switch (t) {
        case RTLSDR_TUNER_E4000: return "E4000";
        case RTLSDR_TUNER_FC0012: return "FC0012";
        case RTLSDR_TUNER_FC0013: return "FC0013";
        case RTLSDR_TUNER_FC2580: return "FC2580";
        case RTLSDR_TUNER_R820T: return "R820T";
        case RTLSDR_TUNER_R828D: return "R828D";
        default: return "unknown tuner";
    }
}

// Live: 12 x 256 KiB (about 55 ms each at 2.4 MSPS), as OpenWXDroid.
constexpr uint32_t LIVE_BUFFERS = 12;
constexpr uint32_t LIVE_LENGTH = 16 * 32 * 512;
// Sweep: little data in flight, so each retune costs little: 4 x 16 KiB.
constexpr uint32_t SWEEP_BUFFERS = 4;
constexpr uint32_t SWEEP_LENGTH = 16384;

}  // namespace

RtlDevice::~RtlDevice() { close(); }

std::string RtlDevice::open(int fd) {
    close();
    {
        std::lock_guard<std::mutex> lock(openLock);
        owx_usb_adopt_fd(fd);
        const int r = rtlsdr_open(&dev_, 0);
        owx_usb_adopt_fd(-1);
        if (r < 0 || dev_ == nullptr) {
            dev_ = nullptr;
            return "rtlsdr_open failed (" + std::to_string(r) + ")";
        }
    }
    description_ = std::string("RTL2832U · ") + tunerName(rtlsdr_get_tuner_type(dev_));
    char vendor[256] = {}, product[256] = {}, serial[256] = {};
    if (rtlsdr_get_usb_strings(dev_, vendor, product, serial) == 0 && product[0] != '\0')
        description_ = std::string(product) + " · " + tunerName(rtlsdr_get_tuner_type(dev_));
    const int n = rtlsdr_get_tuner_gains(dev_, nullptr);
    if (n > 0) {
        gains_.resize(static_cast<size_t>(n));
        rtlsdr_get_tuner_gains(dev_, gains_.data());
    }
    rtlsdr_set_agc_mode(dev_, 0);
    rtlsdr_reset_buffer(dev_);
    return {};
}

void RtlDevice::close() {
    stop();
    if (dev_ != nullptr) {
        rtlsdr_set_bias_tee(dev_, 0);
        rtlsdr_close(dev_);
        dev_ = nullptr;
    }
    gains_.clear();
}

bool RtlDevice::setFrequency(uint32_t hz) { return dev_ && rtlsdr_set_center_freq(dev_, hz) >= 0; }
bool RtlDevice::setSampleRate(uint32_t rate) { return dev_ && rtlsdr_set_sample_rate(dev_, rate) >= 0; }
void RtlDevice::setBiasTee(bool on) {
    if (dev_) rtlsdr_set_bias_tee(dev_, on ? 1 : 0);
}

void RtlDevice::setGain(int tenthsDb) {
    if (!dev_) return;
    if (tenthsDb < 0 || gains_.empty()) {
        rtlsdr_set_tuner_gain_mode(dev_, 0);
        return;
    }
    rtlsdr_set_tuner_gain_mode(dev_, 1);
    const int g = *std::min_element(gains_.begin(), gains_.end(),
                                    [tenthsDb](int a, int b) { return std::abs(a - tenthsDb) < std::abs(b - tenthsDb); });
    rtlsdr_set_tuner_gain(dev_, g);
}

bool RtlDevice::startLive(Pipeline* p) {
    if (!dev_ || reader_.joinable()) return false;
    pipe_ = p;
    sweep_ = false;
    stopping_ = false;
    failed_ = false;
    readerDone_ = false;
    rtlsdr_reset_buffer(dev_);
    reader_ = std::thread([this] {
        rtlsdr_read_async(dev_, &RtlDevice::onSamples, this, LIVE_BUFFERS, LIVE_LENGTH);
        readerDone_ = true;
        if (!stopping_) failed_ = true;
    });
    return true;
}

bool RtlDevice::startSweep(Pipeline* p, std::vector<double> centers, uint32_t rate, double settleMs) {
    if (!dev_ || reader_.joinable() || centers.empty()) return false;
    pipe_ = p;
    sweep_ = true;
    centers_ = std::move(centers);
    inFlight_ = static_cast<uint64_t>(SWEEP_BUFFERS) * SWEEP_LENGTH;
    settle_ = static_cast<uint64_t>(settleMs / 1000.0 * rate * 2.0);   // 2 bytes per IQ sample
    stopping_ = false;
    failed_ = false;
    readerDone_ = false;
    tunerQuit_ = false;
    // Reset before the tuner thread exists: two control transfers at once can
    // interleave the tuner's I2C writes.
    rtlsdr_reset_buffer(dev_);
    tuner_ = std::thread([this] { tunerLoop(); });
    // first hop
    hop_ = 0;
    tuning_ = true;
    tuneDone_ = false;
    {
        std::lock_guard<std::mutex> l(tuneLock_);
        tuneHz_ = static_cast<uint32_t>(centers_[0]);
        tuneRequest_ = true;
    }
    tuneWake_.notify_one();
    reader_ = std::thread([this] {
        rtlsdr_read_async(dev_, &RtlDevice::onSamples, this, SWEEP_BUFFERS, SWEEP_LENGTH);
        readerDone_ = true;
        if (!stopping_) failed_ = true;
    });
    return true;
}

void RtlDevice::tunerLoop() {
    std::unique_lock<std::mutex> l(tuneLock_);
    while (true) {
        tuneWake_.wait(l, [this] { return tuneRequest_ || tunerQuit_; });
        if (tunerQuit_) return;
        tuneRequest_ = false;
        const uint32_t hz = tuneHz_;
        l.unlock();
        bool ok = false;
        for (int attempt = 0; attempt < 3 && !ok; ++attempt) ok = rtlsdr_set_center_freq(dev_, hz) >= 0;
        tuneOk_ = ok;
        tuneDone_ = true;
        l.lock();
    }
}

void RtlDevice::stop() {
    if (reader_.joinable()) {
        stopping_ = true;
        // cancel_async only takes once read_async streams: ask until it returned.
        while (!readerDone_) {
            if (dev_) rtlsdr_cancel_async(dev_);
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
        }
        reader_.join();
    }
    if (tuner_.joinable()) {
        {
            std::lock_guard<std::mutex> l(tuneLock_);
            tunerQuit_ = true;
        }
        tuneWake_.notify_one();
        tuner_.join();
    }
}

void RtlDevice::onSamples(unsigned char* buf, uint32_t len, void* ctx) {
    auto* self = static_cast<RtlDevice*>(ctx);
    if (self->stopping_) return;
    if (self->sweep_) self->sweepBuffer(buf, len);
    else self->pipe_->pushU8(buf, len);
}

void RtlDevice::sweepBuffer(const unsigned char* buf, uint32_t len) {
    if (tuning_) {
        if (!tuneDone_) return;
        if (!tuneOk_) {
            failed_ = true;
            stopping_ = true;
            rtlsdr_cancel_async(dev_);
            return;
        }
        tuning_ = false;
        pipe_->sweepBegin(hop_);
        received_ = 0;
        discard_ = inFlight_ + settle_;
        return;
    }
    if (received_ < discard_) {
        received_ += len;
        return;
    }
    received_ += len;
    if (pipe_->sweepPushU8(buf, len)) {
        hop_ = hop_ + 1 >= centers_.size() ? 0 : hop_ + 1;
        tuning_ = true;
        tuneDone_ = false;
        {
            std::lock_guard<std::mutex> l(tuneLock_);
            tuneHz_ = static_cast<uint32_t>(centers_[hop_]);
            tuneRequest_ = true;
        }
        tuneWake_.notify_one();
    }
}

}  // namespace phx
