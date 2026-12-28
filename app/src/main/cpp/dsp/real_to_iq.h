#pragma once

#include <vector>

#include "types.h"

namespace phx {

// The Airspy ADC delivers a real 12-bit stream at twice the IQ rate with the
// wanted band centred on a quarter of the ADC rate. Shifting by -fs/4 is a
// sign pattern on every sample; the even (I) samples then pass a half-band
// low-pass, of which only every second tap is non-zero, and the odd (Q)
// samples are delayed to the half-band's centre tap. The result is complex
// IQ at half the ADC rate, centred on the tuned frequency, with no DC spike.
class RealToIq {
public:
    // `halfTaps`: non-zero outer taps of the half-band filter (24 -> 47 taps).
    explicit RealToIq(int halfTaps = 24);

    void reset();

    // `count` raw samples (offset binary, 0..4095) -> count / 2 IQ samples.
    // `count` must be even.
    void process(const uint16_t* raw, size_t count, cf32* out);

private:
    std::vector<float> taps_;      // the non-zero outer taps (even indices of the full filter)
    float centre_ = 0.5f;          // centre tap
    std::vector<float> history_;   // last taps_.size()-1 shifted I samples, then the block
    std::vector<float> delay_;     // Q delay line
    std::vector<float> q_;         // scratch: delayed Q of the current block
    size_t delayPos_ = 0;
    float dc_ = 0.0f;
    unsigned phase_ = 0;           // input sample index modulo 4
};

// Airspy packed mode (CMD_SET_PACKING 1): 8 samples of 12 bits in 12 bytes,
// read as three little-endian 32-bit words (as libairspy's unpack_samples).
inline void unpackAirspy12(const uint8_t* p, uint16_t* o) {
    const uint32_t w0 = static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
                        (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
    const uint32_t w1 = static_cast<uint32_t>(p[4]) | (static_cast<uint32_t>(p[5]) << 8) |
                        (static_cast<uint32_t>(p[6]) << 16) | (static_cast<uint32_t>(p[7]) << 24);
    const uint32_t w2 = static_cast<uint32_t>(p[8]) | (static_cast<uint32_t>(p[9]) << 8) |
                        (static_cast<uint32_t>(p[10]) << 16) | (static_cast<uint32_t>(p[11]) << 24);
    o[0] = static_cast<uint16_t>((w0 >> 20) & 0xfff);
    o[1] = static_cast<uint16_t>((w0 >> 8) & 0xfff);
    o[2] = static_cast<uint16_t>(((w0 & 0xff) << 4) | ((w1 >> 28) & 0xf));
    o[3] = static_cast<uint16_t>((w1 & 0xfff0000) >> 16);
    o[4] = static_cast<uint16_t>((w1 & 0xfff0) >> 4);
    o[5] = static_cast<uint16_t>(((w1 & 0xf) << 8) | ((w2 & 0xff000000) >> 24));
    o[6] = static_cast<uint16_t>((w2 >> 12) & 0xfff);
    o[7] = static_cast<uint16_t>(w2 & 0xfff);
}

// Packed Airspy stream -> 16-bit samples; bytes that do not fill a 12-byte
// group wait for the next buffer.
class AirspyUnpacker {
public:
    void reset() { carryN_ = 0; }
    // Writes the samples to `out` (resized); returns their count (a multiple of 8).
    size_t unpack(const uint8_t* data, size_t bytes, std::vector<uint16_t>& out) {
        out.resize(((carryN_ + bytes) / 12) * 8);
        size_t o = 0, pos = 0;
        if (carryN_ > 0) {
            const size_t need = 12 - carryN_;
            if (bytes < need) {
                for (size_t i = 0; i < bytes; ++i) carry_[carryN_++] = data[i];
                return 0;
            }
            for (size_t i = 0; i < need; ++i) carry_[carryN_ + i] = data[i];
            unpackAirspy12(carry_, out.data());
            o = 8;
            pos = need;
            carryN_ = 0;
        }
        for (; pos + 12 <= bytes; pos += 12, o += 8) unpackAirspy12(data + pos, out.data() + o);
        for (; pos < bytes; ++pos) carry_[carryN_++] = data[pos];
        out.resize(o);
        return o;
    }

private:
    uint8_t carry_[12] = {};
    size_t carryN_ = 0;
};

}  // namespace phx
