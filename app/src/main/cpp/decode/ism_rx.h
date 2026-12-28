#pragma once

#include <functional>
#include <string>
#include <vector>

#include "dsp/decimator.h"
#include "dsp/types.h"

struct rtl433_bridge;

namespace phx {

// ISM sensor reception (433.92 MHz, 868.3 MHz ...) with the rtl_433
// decoders: mix the sensor frequency to 0 Hz, decimate to 250-500 kHz,
// hand envelope and FM to rtl_433. Runs on the live stream while the
// window covers the frequency.
class IsmRx {
public:
    using Sink = std::function<void(const std::string& json)>;

    explicit IsmRx(Sink sink);
    ~IsmRx();

    // False (and off) when `freqHz` is outside the window.
    bool configure(double rate, double centerHz, double freqHz);
    void stop();
    bool active() const { return bridge_ != nullptr; }
    unsigned devices() const;
    void push(const cf32* iq, size_t count);

private:
    static void onJson(void* ctx, const char* json);

    Sink sink_;
    rtl433_bridge* bridge_ = nullptr;
    Decimator decim_;
    cf32 osc_{1.0f, 0.0f}, step_{1.0f, 0.0f};
    std::vector<cf32> work_;
};

}  // namespace phx
