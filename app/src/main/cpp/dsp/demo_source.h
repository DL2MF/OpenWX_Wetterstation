#pragma once

#include <vector>

#include "types.h"

namespace phx {

// Synthetic band activity for testing without hardware: a noise floor plus
// carriers, AM / FM / SSB-like signals at fixed real-world frequencies, some
// of them transmitting in bursts like voice traffic. Only the signals inside
// the current window are generated.
class DemoSource {
public:
    explicit DemoSource(double sampleRate);

    // `count` complex samples for the window centred on `centerHz`.
    void generate(cf32* out, size_t count, double centerHz);

    double seconds() const { return t_; }

private:
    enum class Kind { Carrier, Am, Fm, Usb };
    struct Signal {
        double hz;
        Kind kind;
        float levelDb;
        double deviation;      // FM deviation / AM depth
        double toneHz;         // modulation tone
        double burstPeriod;    // 0 = continuous
        double duty;
        // state
        cf32 phasor{1.0f, 0.0f};
        double modPhase = 0.0;
    };

    float gauss();
    bool burstOn(size_t idx, const Signal& s) const;

    double rate_;
    double t_ = 0.0;
    uint32_t rng_ = 0x12345678u;
    double sweepPhase_ = 0.0;
    cf32 sweepPhasor_{1.0f, 0.0f};
    std::vector<Signal> signals_;
};

}  // namespace phx
