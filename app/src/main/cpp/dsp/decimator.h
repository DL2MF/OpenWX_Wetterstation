#pragma once

#include <vector>

#include "types.h"

namespace phx {

// Complex decimation by a power of two as a cascade of half-band stages
// (each: low-pass to a quarter of its input rate, keep every second sample).
// Used to narrow the live view: span = rate / factor, finer resolution.
class Decimator {
public:
    explicit Decimator(unsigned factor = 1);

    unsigned factor() const { return factor_; }
    void reset();

    // Returns the number of output samples written to `out` (in place allowed).
    size_t process(const cf32* in, size_t count, cf32* out);

private:
    struct Stage {
        std::vector<cf32> history;   // last taps-1 inputs, then the block
        bool odd = false;            // phase of the 2:1 selection
    };

    size_t runStage(Stage& st, const cf32* in, size_t count, cf32* out);

    unsigned factor_;
    std::vector<float> taps_;        // full half-band filter (odd length)
    std::vector<Stage> stages_;
    std::vector<cf32> scratch_;
};

}  // namespace phx
