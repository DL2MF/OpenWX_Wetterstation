#pragma once

#include <atomic>
#include <condition_variable>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "decode/ism_rx.h"
#include "dsp/decimator.h"
#include "dsp/demo_source.h"
#include "dsp/real_to_iq.h"
#include "dsp/spectrum.h"
#include "dsp/sweep.h"

namespace phx {

// One receive chain: raw device samples in, IQ, rtl_433 sensor decoding and a
// live spectrum (its frame counter shows the stream is running). The device
// thread pushes; the app reads decoded messages.
class Pipeline {
public:
    ~Pipeline();

    // `decimation` (power of two) narrows the live spectrum to sampleRate / decimation.
    void configure(double sampleRate, size_t fftSize, unsigned averages, double fps, unsigned decimation = 1);

    // Airspy: little-endian 16-bit words with 12-bit offset-binary samples.
    // Returns true when a new spectrum frame was published.
    bool pushAirspy(const uint8_t* data, size_t bytes);

    // ISM sensors (rtl_433) at `freqHz` while the window covers it.
    bool setIsm(bool on, double centerHz, double freqHz);
    unsigned ismDevices();
    // Decoded messages newer than `afterId`, JSON array.
    std::string messagesJson(long long afterId);

    // RTL-SDR: interleaved unsigned 8-bit I/Q.
    bool pushU8(const uint8_t* data, size_t bytes);
    bool sweepPushU8(const uint8_t* data, size_t bytes);

    // Synthetic samples for the window around `centerHz`.
    bool pushDemo(size_t count, double centerHz);

    uint64_t frameId() const;

    // --- wideband sweep -------------------------------------------------
    void configureSweep(double startHz, double stopHz, double sampleRate, size_t fftSize, unsigned averages,
                        double usable, unsigned history = 8);
    std::shared_ptr<SweepSpectrum> sweep() const;
    void sweepBegin(size_t hop);
    // Raw Airspy data of the current hop; with collect=false it only primes
    // the IQ converter (settling time after a retune). True: hop complete.
    bool sweepPushAirspy(const uint8_t* data, size_t bytes, bool collect);
    // Airspy packed 12-bit stream (CMD_SET_PACKING 1) for pushAirspy / sweepPushAirspy.
    void setAirspyPacking(bool on);
    bool sweepPushDemo(size_t count);

private:
    bool pushIq(const cf32* iq, size_t count);

    mutable std::mutex lock_;

    // Live Airspy stream: the USB reader only converts to IQ and queues the
    // block; a worker thread runs spectrum and decoder, so the reader thread
    // never stalls the stream.
    void enqueue(std::vector<cf32>&& block);
    void workerLoop();
    bool frameChanged();
    std::mutex convLock_;                       // realToIq_ (reader thread vs configure)
    std::mutex qLock_;
    std::condition_variable qWake_;
    std::deque<std::vector<cf32>> queue_;
    std::vector<std::vector<cf32>> free_;
    std::thread worker_;
    bool quit_ = false;
    std::atomic<uint64_t> lastFrameReported_{0};
    std::atomic<uint64_t> dropped_{0};
    double rate_ = 6e6;
    RealToIq realToIq_;
    bool packed_ = false;                       // under convLock_
    AirspyUnpacker unpacker_;
    std::vector<uint16_t> unpacked_;
    // Airspy raw (16-bit words or packed) -> IQ into `out` (resized); returns IQ samples. convLock_ held.
    size_t airspyToIq(const uint8_t* data, size_t bytes, std::vector<cf32>& out);
    Decimator decimator_;
    IsmRx ism_{[this](const std::string& j) { addMessage("ISM", j); }};
    bool ismOn_ = false;
    double ismCenter_ = 0, ismFreq_ = 0;
    struct Message { long long id; long long ms; std::string type; std::string text; };
    std::mutex msgLock_;
    std::deque<Message> messages_;
    long long nextMsgId_ = 1;
    void addMessage(const std::string& type, const std::string& text);
    std::shared_ptr<Spectrum> spectrum_;   // swapped under specLock_, used under lock_
    mutable std::mutex specLock_;
    std::shared_ptr<Spectrum> current() const;
    std::unique_ptr<DemoSource> demo_;
    std::shared_ptr<SweepSpectrum> sweep_;     // swapped under specLock_
    size_t sweepHop_ = 0;
    std::vector<cf32> iq_;
    cf32 dcU8_{0.0f, 0.0f};                    // running DC of the RTL stream
    size_t convertU8(const uint8_t* data, size_t bytes);
};

}  // namespace phx
