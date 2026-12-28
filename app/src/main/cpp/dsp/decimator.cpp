#include "decimator.h"

#include <algorithm>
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

// Kaiser-windowed half-band, 31 taps: about 80 dB stop band, passband to
// ~0.4 of the output rate (the spectrum view shows the centre 100 %; its
// outer edges show the roll-off).
std::vector<float> halfBand(int n) {
    std::vector<float> h(n);
    const int mid = n / 2;
    const double beta = 8.0, i0b = besselI0(beta);
    double sum = 0.0;
    for (int k = 0; k < n; ++k) {
        const int m = k - mid;
        const double r = static_cast<double>(m) / mid;
        const double w = besselI0(beta * std::sqrt(std::max(0.0, 1.0 - r * r))) / i0b;
        const double ideal = m == 0 ? 0.5 : std::sin(kPi * m / 2.0) / (kPi * m);
        h[k] = static_cast<float>(ideal * w);
        sum += h[k];
    }
    for (auto& t : h) t = static_cast<float>(t / sum);
    return h;
}

}  // namespace

Decimator::Decimator(unsigned factor) : factor_(std::max(1u, factor)), taps_(halfBand(31)) {
    unsigned f = factor_;
    while (f > 1) {
        stages_.emplace_back();
        f >>= 1;
    }
    reset();
}

void Decimator::reset() {
    for (auto& s : stages_) {
        s.history.assign(taps_.size() - 1, cf32(0, 0));
        s.odd = false;
    }
}

size_t Decimator::runStage(Stage& st, const cf32* in, size_t count, cf32* out) {
    const size_t keep = taps_.size() - 1;
    st.history.resize(keep + count);
    std::copy(in, in + count, st.history.begin() + static_cast<long>(keep));
    const cf32* h = st.history.data();
    const float* t = taps_.data();
    const size_t nt = taps_.size();
    const size_t mid = nt / 2;
    size_t n = 0;
    // Output for input index i uses history[i .. i+nt-1]; take every second.
    for (size_t i = st.odd ? 1 : 0; i < count; i += 2) {
        const cf32* x = h + i;
        float re = t[mid] * x[mid].real(), im = t[mid] * x[mid].imag();
        for (size_t j = 0; j < mid; j += 2) {        // odd offsets from the centre are the non-zero taps
            const size_t a = mid - 1 - j, b = mid + 1 + j;
            re += t[a] * (x[a].real() + x[b].real());
            im += t[a] * (x[a].imag() + x[b].imag());
        }
        out[n++] = cf32(re, im);
    }
    // Phase of the next block: where the 2:1 stride continues.
    st.odd = ((st.odd ? 1u : 0u) + count) & 1u;
    std::memmove(st.history.data(), st.history.data() + count, keep * sizeof(cf32));
    st.history.resize(keep);
    return n;
}

size_t Decimator::process(const cf32* in, size_t count, cf32* out) {
    if (stages_.empty()) {
        if (out != in) std::copy(in, in + count, out);
        return count;
    }
    if (scratch_.size() < count) scratch_.resize(count);
    const cf32* src = in;
    size_t n = count;
    for (size_t s = 0; s < stages_.size(); ++s) {
        cf32* dst = (s + 1 == stages_.size()) ? out : scratch_.data();
        // in-place safe: output index <= input index / 2
        n = runStage(stages_[s], src, n, dst);
        src = dst;
    }
    return n;
}

}  // namespace phx
