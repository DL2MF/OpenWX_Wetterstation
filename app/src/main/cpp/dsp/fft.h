#pragma once

#include <vector>

#include "types.h"

namespace phx {

// In-place iterative radix-2 complex FFT of a fixed power-of-two size.
class Fft {
public:
    explicit Fft(size_t size);
    size_t size() const { return size_; }
    void forward(cf32* data) const;

private:
    size_t size_;
    std::vector<cf32> twiddle_;
    // twiddles of every stage, contiguous (stage len: entries [len/2 - 1, len - 1)): no strided reads
    std::vector<float> stageRe_, stageIm_;
    std::vector<uint32_t> bitrev_;
};

}  // namespace phx
