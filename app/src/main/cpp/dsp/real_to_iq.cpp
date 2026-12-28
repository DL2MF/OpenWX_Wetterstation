#include "real_to_iq.h"

#include <cmath>
#include <cstring>

namespace phx {

namespace {

double besselI0(double x) {
    double sum = 1.0, term = 1.0;
    for (int k = 1; k < 50; ++k) {
        term *= (x / (2.0 * k)) * (x / (2.0 * k));
        sum += term;
        if (term < 1e-12 * sum) break;
    }
    return sum;
}

constexpr float kDcAlpha = 0.01f;   // DC tracking of the real ADC stream
constexpr float kScale = 1.0f / 2048.0f;

}  // namespace

RealToIq::RealToIq(int halfTaps) {
    // Full half-band filter: N = 2 * halfTaps - 1 taps, centre m = 0 is 0.5,
    // even m != 0 are zero, odd m are sin(pi m / 2) / (pi m), Kaiser windowed.
    const int n = 2 * halfTaps - 1;
    const int mid = n / 2;
    const double beta = 8.0;
    const double i0b = besselI0(beta);
    taps_.resize(halfTaps);
    double sum = 0.0;
    for (int i = 0; i < halfTaps; ++i) {
        const int k = 2 * i;          // index into the full filter
        const int m = k - mid;        // odd
        const double r = static_cast<double>(k - mid) / mid;
        const double w = besselI0(beta * std::sqrt(std::max(0.0, 1.0 - r * r))) / i0b;
        const double h = std::sin(kPi * m / 2.0) / (kPi * m) * w;
        taps_[i] = static_cast<float>(h);
        sum += h;
    }
    // DC gain of the full filter must be 1: outer taps sum to 0.5.
    for (auto& t : taps_) t = static_cast<float>(t * 0.5 / sum);
    centre_ = 0.5f;
    delay_.assign(halfTaps / 2, 0.0f);
    reset();
}

void RealToIq::reset() {
    history_.assign(taps_.size() - 1, 0.0f);
    std::fill(delay_.begin(), delay_.end(), 0.0f);
    delayPos_ = 0;
    dc_ = 0.0f;
    phase_ = 0;
}

void RealToIq::process(const uint16_t* raw, size_t count, cf32* out) {
    const size_t pairs = count / 2;
    const size_t keep = taps_.size() - 1;
    history_.resize(keep + pairs);
    float* hist = history_.data();
    float* iIn = hist + keep;

    // DC removal and the -fs/4 shift: signs -1, -1, +1, +1 by position
    // modulo 4 (the odd samples carry the centre tap's 0.5 as well).
    float dc = dc_;
    unsigned ph = phase_;
    const size_t dlen = delay_.size();
    size_t dpos = delayPos_;
    float* dl = delay_.data();
    if (q_.size() < pairs) q_.resize(pairs);
    float* q = q_.data();
    for (size_t k = 0; k < pairs; ++k) {
        float a = (static_cast<float>(raw[2 * k]) - 2048.0f) * kScale;
        a -= dc;
        dc += kDcAlpha * a;
        float b = (static_cast<float>(raw[2 * k + 1]) - 2048.0f) * kScale;
        b -= dc;
        dc += kDcAlpha * b;
        const float sign = (ph & 2) ? 1.0f : -1.0f;
        iIn[k] = sign * a;
        const float qv = sign * b * centre_;
        q[k] = dl[dpos];
        dl[dpos] = qv;
        if (++dpos >= dlen) dpos = 0;
        ph = (ph + 2) & 3;
    }
    dc_ = dc;
    phase_ = ph;
    delayPos_ = dpos;

    // Half-band on the I samples (only the non-zero taps).
    const size_t nt = taps_.size();
    const float* t = taps_.data();
    for (size_t k = 0; k < pairs; ++k) {
        const float* x = hist + k;
        float acc = 0.0f;
        for (size_t j = 0; j < nt; ++j) acc += t[j] * x[j];
        out[k] = cf32(acc, q[k]);
    }

    // Keep the tail for the next block.
    std::memmove(hist, hist + pairs, keep * sizeof(float));
    history_.resize(keep);
}

}  // namespace phx
