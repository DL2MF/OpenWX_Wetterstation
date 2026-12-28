#pragma once

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

struct rtlsdr_dev;

namespace phx {

class Pipeline;

// An RTL2832U dongle through librtlsdr, opened from the file descriptor
// Android's UsbManager gives the app (usb_adopt.c, as in OpenWXDroid).
// Streams into a Pipeline: live (spectrum) or sweep (hopping, retunes on
// their own thread so the USB transfers never stall).
class RtlDevice {
public:
    ~RtlDevice();

    std::string open(int fd);          // empty on success, else the error
    void close();

    const std::string& description() const { return description_; }
    const std::vector<int>& gains() const { return gains_; }   // tenths of dB

    bool setFrequency(uint32_t hz);
    bool setSampleRate(uint32_t rate);
    void setGain(int tenthsDb);        // < 0: tuner AGC
    void setBiasTee(bool on);

    bool startLive(Pipeline* p);
    bool startSweep(Pipeline* p, std::vector<double> centers, uint32_t rate, double settleMs);
    void stop();

    // Set when the stream ended by itself (dongle removed, USB error).
    bool failed() const { return failed_.load(); }

private:
    static void onSamples(unsigned char* buf, uint32_t len, void* ctx);
    void sweepBuffer(const unsigned char* buf, uint32_t len);
    void tunerLoop();

    rtlsdr_dev* dev_ = nullptr;
    std::string description_;
    std::vector<int> gains_;

    Pipeline* pipe_ = nullptr;
    bool sweep_ = false;
    std::thread reader_;
    std::atomic<bool> stopping_{false};
    std::atomic<bool> readerDone_{true};
    std::atomic<bool> failed_{false};

    // sweep state (reader thread) and the tuner thread's hand-over
    std::vector<double> centers_;
    size_t hop_ = 0;
    uint64_t received_ = 0;
    uint64_t discard_ = 0;
    uint64_t inFlight_ = 0;
    uint64_t settle_ = 0;
    bool tuning_ = false;
    std::thread tuner_;
    std::mutex tuneLock_;
    std::condition_variable tuneWake_;
    bool tuneRequest_ = false;
    std::atomic<bool> tuneDone_{false};
    std::atomic<bool> tuneOk_{true};
    uint32_t tuneHz_ = 0;
    bool tunerQuit_ = false;
};

}  // namespace phx
