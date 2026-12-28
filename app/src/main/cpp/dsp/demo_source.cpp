#include "demo_source.h"

#include <algorithm>
#include <cmath>

namespace phx {

namespace {

constexpr size_t kChunk = 64;          // modulation is updated every 64 samples
constexpr float kNoise = 0.0025f;      // noise standard deviation per I/Q

uint32_t hash32(uint32_t x) {
    x ^= x >> 16;
    x *= 0x7feb352du;
    x ^= x >> 15;
    x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

}  // namespace

DemoSource::DemoSource(double sampleRate) : rate_(sampleRate) {
    auto add = [this](double mhz, Kind k, float db, double dev, double tone, double period, double duty) {
        Signal s;
        s.hz = mhz * 1e6;
        s.kind = k;
        s.levelDb = db;
        s.deviation = dev;
        s.toneHz = tone;
        s.burstPeriod = period;
        s.duty = duty;
        signals_.push_back(s);
    };
    // Broadcast FM
    for (double f : {88.4, 91.3, 94.8, 99.2, 101.7, 104.1, 106.6})
        add(f, Kind::Fm, -32.0f - static_cast<float>(std::fmod(f * 7.0, 15.0)), 60e3, 1700.0, 0, 1);
    // VHF air band (AM voice traffic)
    for (double f : {118.700, 121.500, 124.025, 127.350, 132.100})
        add(f, Kind::Am, -48.0f, 0.8, 900.0, 12.0, 0.35);
    // 138-144 MHz AM
    for (double f : {138.450, 139.875, 141.225, 142.600, 143.300})
        add(f, Kind::Am, -52.0f, 0.8, 700.0, 15.0, 0.3);
    // 2 m amateur band: SSB, beacons, FM channels
    add(144.050, Kind::Carrier, -60.0f, 0, 0, 3.0, 0.7);
    add(144.300, Kind::Usb, -55.0f, 0, 1200.0, 9.0, 0.5);
    add(144.390, Kind::Usb, -58.0f, 0, 800.0, 7.0, 0.4);
    add(144.800, Kind::Fm, -44.0f, 3.5e3, 1700.0, 6.0, 0.08);
    add(145.500, Kind::Fm, -40.0f, 5e3, 1000.0, 20.0, 0.3);
    add(145.6125, Kind::Fm, -50.0f, 5e3, 1500.0, 25.0, 0.5);
    add(145.775, Kind::Fm, -46.0f, 5e3, 1200.0, 18.0, 0.25);
    // UHF military air band
    for (double f : {243.000, 251.950, 264.700, 282.800, 300.125, 315.350, 336.475, 362.300, 377.150})
        add(f, Kind::Am, -50.0f, 0.8, 800.0, 14.0, 0.3);
    // Radiosondes (narrow FM, continuous), ISM bursts
    add(402.700, Kind::Fm, -56.0f, 2.4e3, 2400.0, 0, 1);
    add(404.500, Kind::Fm, -60.0f, 2.4e3, 2400.0, 0, 1);
    add(433.920, Kind::Fm, -45.0f, 20e3, 3000.0, 5.0, 0.1);
}

float DemoSource::gauss() {
    // Sum of four uniforms: close enough to Gaussian for a noise floor.
    float s = 0.0f;
    for (int i = 0; i < 4; ++i) {
        rng_ ^= rng_ << 13;
        rng_ ^= rng_ >> 17;
        rng_ ^= rng_ << 5;
        s += static_cast<float>(rng_) * (1.0f / 4294967296.0f);
    }
    return (s - 2.0f) * 1.7320508f;
}

bool DemoSource::burstOn(size_t idx, const Signal& s) const {
    if (s.burstPeriod <= 0) return true;
    const double slot = std::floor(t_ / s.burstPeriod);
    const uint32_t h = hash32(static_cast<uint32_t>(slot) * 2654435761u + static_cast<uint32_t>(idx) * 40503u);
    if ((h & 0xffff) / 65536.0 >= s.duty) return false;
    // Transmit for the first 40-90 % of the slot.
    const double frac = t_ / s.burstPeriod - slot;
    return frac < 0.4 + 0.5 * ((h >> 16) & 0xff) / 255.0;
}

void DemoSource::generate(cf32* out, size_t count, double centerHz) {
    for (size_t i = 0; i < count; ++i) out[i] = cf32(gauss() * kNoise, gauss() * kNoise);

    const double half = rate_ * 0.5;
    const double dt = 1.0 / rate_;
    for (size_t idx = 0; idx < signals_.size(); ++idx) {
        Signal& s = signals_[idx];
        const double off = s.hz - centerHz;
        if (std::fabs(off) > half * 0.98) continue;
        const float amp = std::pow(10.0f, s.levelDb / 20.0f);
        for (size_t c = 0; c < count; c += kChunk) {
            const size_t n = std::min(kChunk, count - c);
            const double tChunk = t_ + static_cast<double>(c) * dt;
            (void)tChunk;
            const bool on = burstOn(idx, s);
            const float mod = static_cast<float>(std::sin(s.modPhase));
            s.modPhase += 2.0 * kPi * s.toneHz * static_cast<double>(n) * dt;
            if (s.modPhase > 2.0 * kPi) s.modPhase -= 2.0 * kPi;
            double f = off;
            float a = on ? amp : 0.0f;
            switch (s.kind) {
                case Kind::Carrier: break;
                case Kind::Am: a *= 0.6f * (1.0f + static_cast<float>(s.deviation) * mod); break;
                case Kind::Fm: f += s.deviation * mod; break;
                case Kind::Usb: f += s.toneHz * (1.0 + 0.6 * mod); break;
            }
            const double w = 2.0 * kPi * f * dt;
            const cf32 step(static_cast<float>(std::cos(w)), static_cast<float>(std::sin(w)));
            cf32 p = s.phasor;
            if (a > 0.0f) {
                for (size_t k = 0; k < n; ++k) {
                    out[c + k] += p * a;
                    p *= step;
                }
            } else {
                // Keep the carrier phase running while silent.
                const cf32 jump(static_cast<float>(std::cos(w * n)), static_cast<float>(std::sin(w * n)));
                p *= jump;
            }
            s.phasor = p / std::abs(p);
        }
    }

    // A weak carrier drifting slowly around 433.5 MHz (+-1 MHz).
    {
        const double hz = 433.5e6 + std::sin(sweepPhase_) * 1e6;
        const double off = hz - centerHz;
        sweepPhase_ += 2.0 * kPi * 0.01 * static_cast<double>(count) * dt;
        if (std::fabs(off) < half * 0.98) {
            const double w = 2.0 * kPi * off * dt;
            const cf32 step(static_cast<float>(std::cos(w)), static_cast<float>(std::sin(w)));
            cf32 p = sweepPhasor_;
            const float a = std::pow(10.0f, -66.0f / 20.0f);
            for (size_t i = 0; i < count; ++i) {
                out[i] += p * a;
                p *= step;
            }
            sweepPhasor_ = p / std::abs(p);
        }
    }

    t_ += static_cast<double>(count) * dt;
}

}  // namespace phx
