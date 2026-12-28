#include "fft.h"

#include <cmath>
#include <utility>

namespace phx {

Fft::Fft(size_t size) : size_(size), twiddle_(size / 2), bitrev_(size) {
    for (size_t i = 0; i < size / 2; ++i) {
        const double a = -2.0 * kPi * static_cast<double>(i) / static_cast<double>(size);
        twiddle_[i] = cf32(static_cast<float>(std::cos(a)), static_cast<float>(std::sin(a)));
    }
    unsigned bits = 0;
    while ((size_t{1} << bits) < size) ++bits;
    for (size_t i = 0; i < size; ++i) {
        uint32_t r = 0;
        for (unsigned b = 0; b < bits; ++b)
            if (i & (size_t{1} << b)) r |= 1u << (bits - 1 - b);
        bitrev_[i] = r;
    }
    stageRe_.assign(size > 1 ? size - 1 : 1, 0.0f);
    stageIm_.assign(size > 1 ? size - 1 : 1, 0.0f);
    for (size_t len = 2; len <= size; len <<= 1) {
        const size_t half = len >> 1, step = size / len;
        for (size_t k = 0; k < half; ++k) {
            stageRe_[half - 1 + k] = twiddle_[k * step].real();
            stageIm_[half - 1 + k] = twiddle_[k * step].imag();
        }
    }
}

void Fft::forward(cf32* data) const {
    const size_t n = size_;
    for (size_t i = 0; i < n; ++i) {
        const size_t j = bitrev_[i];
        if (j > i) std::swap(data[i], data[j]);
    }
    for (size_t len = 2; len <= n; len <<= 1) {
        const size_t half = len >> 1;
        const float* wr = stageRe_.data() + (half - 1);
        const float* wi = stageIm_.data() + (half - 1);
        float* d = reinterpret_cast<float*>(data);
        for (size_t start = 0; start < n; start += len) {
            float* a = d + 2 * start;
            float* b = a + 2 * half;
            for (size_t k = 0; k < half; ++k) {
                // Plain complex multiply (no NaN/Inf special cases), contiguous twiddles.
                const float br = b[2 * k], bi = b[2 * k + 1];
                const float tr = br * wr[k] - bi * wi[k];
                const float ti = br * wi[k] + bi * wr[k];
                const float ar = a[2 * k], ai = a[2 * k + 1];
                a[2 * k] = ar + tr;
                a[2 * k + 1] = ai + ti;
                b[2 * k] = ar - tr;
                b[2 * k + 1] = ai - ti;
            }
        }
    }
}

}  // namespace phx
