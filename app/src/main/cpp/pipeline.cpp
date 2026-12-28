#include "pipeline.h"

#include <algorithm>

#include <chrono>
#include <cmath>
#include <cstring>

namespace phx {

Pipeline::~Pipeline() {
    {
        std::lock_guard<std::mutex> q(qLock_);
        quit_ = true;
    }
    qWake_.notify_all();
    if (worker_.joinable()) worker_.join();
}

void Pipeline::enqueue(std::vector<cf32>&& block) {
    {
        std::lock_guard<std::mutex> q(qLock_);
        if (!worker_.joinable()) worker_ = std::thread([this] { workerLoop(); });
        // about 1.5 s at 6 MSPS: only a stalled worker drops data
        if (queue_.size() >= 512) {
            queue_.pop_front();
            dropped_.fetch_add(1);
        }
        queue_.push_back(std::move(block));
    }
    qWake_.notify_one();
}

void Pipeline::workerLoop() {
    std::unique_lock<std::mutex> q(qLock_);
    while (true) {
        qWake_.wait(q, [this] { return quit_ || !queue_.empty(); });
        if (quit_) return;
        std::vector<cf32> blk = std::move(queue_.front());
        queue_.pop_front();
        q.unlock();
        {
            std::lock_guard<std::mutex> l(lock_);
            pushIq(blk.data(), blk.size());
        }
        q.lock();
        if (free_.size() < 64) free_.push_back(std::move(blk));
    }
}

bool Pipeline::frameChanged() {
    const uint64_t id = frameId();
    return lastFrameReported_.exchange(id) != id;
}

void Pipeline::configure(double sampleRate, size_t fftSize, unsigned averages, double fps, unsigned decimation) {
    {
        // blocks queued at the old settings are dropped
        std::lock_guard<std::mutex> q(qLock_);
        queue_.clear();
    }
    std::lock_guard<std::mutex> lock(lock_);
    std::lock_guard<std::mutex> conv(convLock_);
    const bool rateChanged = sampleRate != rate_ || !demo_;
    rate_ = sampleRate;
    realToIq_.reset();
    unpacker_.reset();
    decimator_ = Decimator(decimation);
    auto s = std::make_shared<Spectrum>(fftSize, averages, sampleRate / decimator_.factor(), fps);
    {
        std::lock_guard<std::mutex> sl(specLock_);
        spectrum_ = s;
    }
    if (rateChanged) demo_ = std::make_unique<DemoSource>(sampleRate);
    if (ismOn_) ism_.configure(rate_, ismCenter_, ismFreq_);
}

void Pipeline::addMessage(const std::string& type, const std::string& text) {
    using namespace std::chrono;
    const long long ms = duration_cast<milliseconds>(system_clock::now().time_since_epoch()).count();
    std::lock_guard<std::mutex> l(msgLock_);
    messages_.push_back({nextMsgId_++, ms, type, text});
    while (messages_.size() > 2000) messages_.pop_front();
}

std::string Pipeline::messagesJson(long long afterId) {
    std::lock_guard<std::mutex> l(msgLock_);
    std::string s = "[";
    for (const auto& m : messages_) {
        if (m.id <= afterId) continue;
        std::string t;
        for (char c : m.text) {
            if (c == '"' || c == '\\') t += '\\';
            if (static_cast<unsigned char>(c) >= 0x20) t += c;
        }
        s += "{\"id\":" + std::to_string(m.id) + ",\"ms\":" + std::to_string(m.ms) + ",\"type\":\"" + m.type +
             "\",\"text\":\"" + t + "\"},";
    }
    if (s.size() > 1) s.pop_back();
    return s + "]";
}

bool Pipeline::setIsm(bool on, double centerHz, double freqHz) {
    std::lock_guard<std::mutex> lock(lock_);
    ismOn_ = on;
    ismCenter_ = centerHz;
    ismFreq_ = freqHz;
    if (!on) {
        ism_.stop();
        return false;
    }
    return ism_.configure(rate_, centerHz, freqHz);
}

unsigned Pipeline::ismDevices() {
    std::lock_guard<std::mutex> lock(lock_);
    return ism_.devices();
}

bool Pipeline::pushIq(const cf32* iq, size_t count) {
    if (!spectrum_) return false;
    if (ism_.active()) ism_.push(iq, count);
    // Decimation works in place on the pipeline's own buffer.
    const size_t n = decimator_.process(iq, count, const_cast<cf32*>(iq));
    const uint64_t before = spectrum_->frameId();
    spectrum_->push(iq, n);
    return spectrum_->frameId() != before;
}

size_t Pipeline::airspyToIq(const uint8_t* data, size_t bytes, std::vector<cf32>& out) {
    if (packed_) {
        const size_t n = unpacker_.unpack(data, bytes, unpacked_);
        if (n == 0) return 0;
        out.resize(n / 2);
        realToIq_.process(unpacked_.data(), n, out.data());
        return n / 2;
    }
    const size_t words = (bytes / 2) & ~size_t{1};
    if (words == 0) return 0;
    out.resize(words / 2);
    // USB data is little-endian and so is every Android ABI: read in place.
    realToIq_.process(reinterpret_cast<const uint16_t*>(data), words, out.data());
    return words / 2;
}

void Pipeline::setAirspyPacking(bool on) {
    std::lock_guard<std::mutex> conv(convLock_);
    if (packed_ != on) realToIq_.reset();
    packed_ = on;
    unpacker_.reset();
}

bool Pipeline::pushAirspy(const uint8_t* data, size_t bytes) {
    if (bytes < 2) return false;
    std::vector<cf32> blk;
    {
        std::lock_guard<std::mutex> q(qLock_);
        if (!free_.empty()) {
            blk = std::move(free_.back());
            free_.pop_back();
        }
    }
    size_t n;
    {
        std::lock_guard<std::mutex> conv(convLock_);
        n = airspyToIq(data, bytes, blk);
    }
    if (n == 0) return false;
    enqueue(std::move(blk));
    return frameChanged();
}

bool Pipeline::pushDemo(size_t count, double centerHz) {
    std::lock_guard<std::mutex> lock(lock_);
    if (!demo_) return false;
    if (iq_.size() < count) iq_.resize(count);
    demo_->generate(iq_.data(), count, centerHz);
    return pushIq(iq_.data(), count);
}

std::shared_ptr<Spectrum> Pipeline::current() const {
    std::lock_guard<std::mutex> sl(specLock_);
    return spectrum_;
}

uint64_t Pipeline::frameId() const {
    auto s = current();
    return s ? s->frameId() : 0;
}

size_t Pipeline::convertU8(const uint8_t* data, size_t bytes) {
    const size_t n = bytes / 2;
    if (iq_.size() < n) iq_.resize(n);
    // The RTL2832U DC offset shows as a spike at the centre: track and remove it.
    cf32 dc = dcU8_;
    constexpr float a = 1e-4f;
    for (size_t i = 0; i < n; ++i) {
        const cf32 v((static_cast<float>(data[2 * i]) - 127.5f) / 128.0f,
                     (static_cast<float>(data[2 * i + 1]) - 127.5f) / 128.0f);
        dc += a * (v - dc);
        iq_[i] = v - dc;
    }
    dcU8_ = dc;
    return n;
}

bool Pipeline::pushU8(const uint8_t* data, size_t bytes) {
    std::lock_guard<std::mutex> lock(lock_);
    const size_t n = convertU8(data, bytes);
    return n > 0 && pushIq(iq_.data(), n);
}

bool Pipeline::sweepPushU8(const uint8_t* data, size_t bytes) {
    std::lock_guard<std::mutex> lock(lock_);
    if (!sweep_) return false;
    const size_t n = convertU8(data, bytes);
    return sweep_->push(iq_.data(), n);
}

void Pipeline::configureSweep(double startHz, double stopHz, double sampleRate, size_t fftSize, unsigned averages,
                              double usable, unsigned history) {
    std::lock_guard<std::mutex> lock(lock_);
    if (sampleRate != rate_ || !demo_) demo_ = std::make_unique<DemoSource>(sampleRate);
    rate_ = sampleRate;
    { std::lock_guard<std::mutex> conv(convLock_); realToIq_.reset(); unpacker_.reset(); }
    auto s = std::make_shared<SweepSpectrum>(startHz, stopHz, sampleRate, fftSize, averages, usable);
    s->setHistory(history);
    std::lock_guard<std::mutex> sl(specLock_);
    sweep_ = s;
}

std::shared_ptr<SweepSpectrum> Pipeline::sweep() const {
    std::lock_guard<std::mutex> sl(specLock_);
    return sweep_;
}

void Pipeline::sweepBegin(size_t hop) {
    std::lock_guard<std::mutex> lock(lock_);
    sweepHop_ = hop;
    if (sweep_) sweep_->beginHop(hop);
}

bool Pipeline::sweepPushAirspy(const uint8_t* data, size_t bytes, bool collect) {
    std::lock_guard<std::mutex> lock(lock_);
    if (bytes < 2 || !sweep_) return false;
    size_t n;
    { std::lock_guard<std::mutex> conv(convLock_); n = airspyToIq(data, bytes, iq_); }
    return collect && n > 0 && sweep_->push(iq_.data(), n);
}

bool Pipeline::sweepPushDemo(size_t count) {
    std::lock_guard<std::mutex> lock(lock_);
    if (!sweep_ || !demo_) return false;
    if (iq_.size() < count) iq_.resize(count);
    demo_->generate(iq_.data(), count, sweep_->hopCenter(sweepHop_));
    return sweep_->push(iq_.data(), count);
}

}  // namespace phx
