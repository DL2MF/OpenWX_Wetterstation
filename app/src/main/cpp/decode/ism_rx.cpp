#include "ism_rx.h"

#include <cmath>

#include "rtl433_bridge.h"

namespace phx {

IsmRx::IsmRx(Sink sink) : sink_(std::move(sink)) {}

IsmRx::~IsmRx() { stop(); }

void IsmRx::onJson(void* ctx, const char* json) {
    auto* self = static_cast<IsmRx*>(ctx);
    if (self->sink_) self->sink_(json);
}

bool IsmRx::configure(double rate, double centerHz, double freqHz) {
    stop();
    const double offset = freqHz - centerHz;
    if (std::fabs(offset) > rate * 0.45) return false;
    // Largest power-of-two decimation keeping >= 250 kHz (rtl_433's usual rate).
    unsigned factor = 1;
    while (rate / (factor * 2) >= 250e3 && factor < 64) factor *= 2;
    decim_ = Decimator(factor);
    const double w = -2.0 * kPi * offset / rate;
    step_ = cf32(static_cast<float>(std::cos(w)), static_cast<float>(std::sin(w)));
    osc_ = cf32(1.0f, 0.0f);
    bridge_ = rtl433_create(static_cast<unsigned>(std::lround(rate / factor)), &IsmRx::onJson, this);
    rtl433_set_frequency(bridge_, freqHz);
    return bridge_ != nullptr;
}

void IsmRx::stop() {
    if (bridge_) rtl433_free(bridge_);
    bridge_ = nullptr;
}

unsigned IsmRx::devices() const { return bridge_ ? rtl433_device_count(bridge_) : 0; }

void IsmRx::push(const cf32* iq, size_t count) {
    if (!bridge_) return;
    if (work_.size() < count) work_.resize(count);
    cf32 o = osc_;
    for (size_t i = 0; i < count; ++i) {
        work_[i] = iq[i] * o;
        o *= step_;
    }
    osc_ = o / std::abs(o);
    const size_t n = decim_.process(work_.data(), count, work_.data());
    rtl433_process(bridge_, reinterpret_cast<const float*>(work_.data()), n);
}

}  // namespace phx
