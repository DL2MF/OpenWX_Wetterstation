#include "spectrum.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

namespace phx {

namespace {

// 10 log10(p) to about 0.3 dB from the float's exponent and mantissa: the
// persistence layer needs one per column and FFT.
inline float fastDb(float p) {
    uint32_t i;
    std::memcpy(&i, &p, sizeof i);
    const float log2 = static_cast<float>(i) * 1.1920928955078125e-7f - 126.94269504f;
    return 3.0102999566f * log2;
}

constexpr float kDecay = 0.94f;     // persistence per display frame (25 frames/s: ~0.7 s)

}  // namespace

Spectrum::Spectrum(size_t fftSize, unsigned averages, double sampleRate, double fps)
    : size_(fftSize),
      rate_(sampleRate),
      frameSamples_(static_cast<size_t>(std::max(1.0, sampleRate / std::max(1.0, fps)))),
      fft_(fftSize),
      window_(fftSize),
      buf_(fftSize),
      work_(fftSize),
      stride_(fftSize / 2),
      sum_(fftSize, 0.0f),
      max_(fftSize, 0.0f),
      frame_(fftSize, -150.0f),
      frameMax_(fftSize, -150.0f) {
    (void)averages;   // every FFT of a frame is averaged now (gapless)
    // 4-term Blackman-Harris: low sidelobes, so weak carriers next to strong
    // ones stay visible.
    double s = 0.0;
    for (size_t i = 0; i < fftSize; ++i) {
        const double x = 2.0 * kPi * static_cast<double>(i) / static_cast<double>(fftSize - 1);
        const double w = 0.35875 - 0.48829 * std::cos(x) + 0.14128 * std::cos(2 * x) - 0.01168 * std::cos(3 * x);
        window_[i] = static_cast<float>(w);
        s += w;
    }
    norm_ = static_cast<float>(1.0 / (s * s));
    if (frameSamples_ < fftSize) frameSamples_ = fftSize;
    cols_ = std::min(fftSize, kMaxCols);
    binsPerCol_ = std::max<size_t>(1, fftSize / cols_);
    updateStride();
}

void Spectrum::setOptions(double overlap, double maxSpectraPerSec, bool persistence) {
    overlap_ = std::clamp(overlap, 0.0, 0.75);
    maxSps_ = std::max(0.0, maxSpectraPerSec);
    updateStride();
    if (persistence && !persist_.load()) {
        std::lock_guard<std::mutex> l(persistLock_);
        hist_.assign(cols_ * kLevels, 0.0f);
    }
    persist_ = persistence;
}

void Spectrum::updateStride() {
    double s = static_cast<double>(size_) * (1.0 - overlap_);
    if (maxSps_ > 0.0) s = std::max(s, rate_ / maxSps_);
    s *= stretch_;
    stride_ = static_cast<size_t>(std::max(1.0, std::round(s)));
}

void Spectrum::push(const cf32* iq, size_t count) {
    size_t pos = 0;
    while (pos < count) {
        size_t n;
        if (skip_ > 0) {
            n = std::min(skip_, count - pos);
            skip_ -= n;
        } else {
            n = std::min(count - pos, size_ - fill_);
            std::copy(iq + pos, iq + pos + n, buf_.begin() + static_cast<long>(fill_));
            fill_ += n;
        }
        pos += n;
        frameDone_ += n;
        if (fill_ == size_) {
            transform();
            if (stride_ < size_) {
                // keep the overlapping tail for the next block
                std::memmove(buf_.data(), buf_.data() + stride_, (size_ - stride_) * sizeof(cf32));
                fill_ = size_ - stride_;
            } else {
                fill_ = 0;
                skip_ = stride_ - size_;
            }
        }
        if (frameDone_ >= frameSamples_) {
            finishFrame();
            frameDone_ -= frameSamples_;
        }
    }
}

void Spectrum::transform() {
    const auto t0 = std::chrono::steady_clock::now();
    for (size_t i = 0; i < size_; ++i) work_[i] = buf_[i] * window_[i];
    fft_.forward(work_.data());
    float* sum = sum_.data();
    float* mx = max_.data();
    if (blocks_ == 0) {
        for (size_t i = 0; i < size_; ++i) {
            const float p = std::norm(work_[i]);
            sum[i] = p;
            mx[i] = p;
        }
    } else {
        for (size_t i = 0; i < size_; ++i) {
            const float p = std::norm(work_[i]);
            sum[i] += p;
            if (p > mx[i]) mx[i] = p;
        }
    }
    ++blocks_;
    if (persist_.load(std::memory_order_relaxed)) {
        // one level per column (peak of its bins) and FFT
        std::lock_guard<std::mutex> l(persistLock_);
        if (hist_.size() == cols_ * kLevels) {
            const size_t half = size_ / 2;
            for (size_t c = 0; c < cols_; ++c) {
                float p = 0.0f;
                const size_t d0 = c * binsPerCol_;
                for (size_t k = 0; k < binsPerCol_; ++k) {
                    const size_t src = (d0 + k + half) % size_;   // display order -> FFT order
                    p = std::max(p, std::norm(work_[src]));
                }
                const float db = fastDb(p * norm_ + 1e-20f);
                const int lvl = std::clamp(static_cast<int>(-db), 0, static_cast<int>(kLevels) - 1);
                hist_[c * kLevels + static_cast<size_t>(lvl)] += 1.0f;
            }
        }
    }
    fftNs_ += static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now() - t0).count());
}

void Spectrum::finishFrame() {
    const double frameSec = static_cast<double>(frameSamples_) / rate_;
    // achieved spectra/s (smoothed) and the CPU guard
    const double sps = static_cast<double>(blocks_) / frameSec;
    const double prev = sps_.load(std::memory_order_relaxed);
    sps_.store(prev <= 0.0 ? sps : prev + 0.1 * (sps - prev), std::memory_order_relaxed);
    total_.fetch_add(blocks_, std::memory_order_relaxed);
    const double load = static_cast<double>(fftNs_) / (frameSec * 1e9);
    fftNs_ = 0;
    if (load > 0.5) {
        stretch_ = std::min(64.0, stretch_ * 1.25);
        updateStride();
    } else if (load < 0.25 && stretch_ > 1.0) {
        stretch_ = std::max(1.0, stretch_ / 1.1);
        updateStride();
    }
    if (blocks_ == 0) return;
    const float scale = norm_ / static_cast<float>(blocks_);
    const size_t half = size_ / 2;
    {
        std::lock_guard<std::mutex> lock(frameLock_);
        for (size_t i = 0; i < size_; ++i) {
            // FFT order is 0..+fs/2, -fs/2..0; display order is -fs/2..+fs/2.
            const size_t src = (i + half) % size_;
            frame_[i] = 10.0f * std::log10(sum_[src] * scale + 1e-20f);
            frameMax_[i] = 10.0f * std::log10(max_[src] * norm_ + 1e-20f);
        }
    }
    if (persist_.load(std::memory_order_relaxed)) {
        std::lock_guard<std::mutex> l(persistLock_);
        for (auto& v : hist_) v *= kDecay;
        // a level hit by every FFT settles at blocks / (1 - decay)
        histNorm_ += 0.2f * (static_cast<float>(blocks_) / (1.0f - kDecay) - histNorm_);
    }
    blocks_ = 0;
    frameId_.fetch_add(1, std::memory_order_acq_rel);
}

uint64_t Spectrum::read(float* out, size_t outCount, double startFrac, double endFrac, int kind) const {
    std::lock_guard<std::mutex> lock(frameLock_);
    const std::vector<float>& src = kind == 1 ? frameMax_ : frame_;
    const double n = static_cast<double>(size_);
    startFrac = std::clamp(startFrac, 0.0, 1.0);
    endFrac = std::clamp(endFrac, startFrac + 1e-9, 1.0);
    const double b0 = startFrac * n;
    const double per = (endFrac - startFrac) * n / static_cast<double>(outCount);
    for (size_t p = 0; p < outCount; ++p) {
        const double lo = b0 + per * static_cast<double>(p);
        const double hi = lo + per;
        if (per >= 1.0) {
            const size_t i0 = std::min(size_ - 1, static_cast<size_t>(lo));
            const size_t i1 = std::max(i0 + 1, std::min(size_, static_cast<size_t>(std::ceil(hi))));
            float m = -200.0f;
            for (size_t i = i0; i < i1; ++i) m = std::max(m, src[i]);
            out[p] = m;
        } else {
            // Zoomed in past one bin per point: interpolate.
            const double c = std::clamp((lo + hi) * 0.5 - 0.5, 0.0, n - 1.0);
            const size_t i = static_cast<size_t>(c);
            const size_t j = std::min(size_ - 1, i + 1);
            const float f = static_cast<float>(c - static_cast<double>(i));
            out[p] = src[i] * (1.0f - f) + src[j] * f;
        }
    }
    return frameId_.load(std::memory_order_acquire);
}

uint64_t Spectrum::readPersistence(uint8_t* out, size_t cols, size_t rows, double startFrac, double endFrac,
                                   float topDb, float rangeDb) const {
    std::memset(out, 0, cols * rows);
    if (!persist_.load() || cols == 0 || rows == 0) return 0;
    std::lock_guard<std::mutex> l(persistLock_);
    if (hist_.size() != cols_ * kLevels) return 0;
    startFrac = std::clamp(startFrac, 0.0, 1.0);
    endFrac = std::clamp(endFrac, startFrac + 1e-9, 1.0);
    const double nc = static_cast<double>(cols_);
    const double c0 = startFrac * nc;
    const double perCol = (endFrac - startFrac) * nc / static_cast<double>(cols);
    const double dbPerRow = static_cast<double>(rangeDb) / static_cast<double>(rows);
    const float inv = 1.0f / std::max(1.0f, histNorm_);
    for (size_t r = 0; r < rows; ++r) {
        // levels: level k holds dBFS in (-k-1, -k]
        const double dbHi = topDb - dbPerRow * static_cast<double>(r);
        const double dbLo = dbHi - dbPerRow;
        int l0 = static_cast<int>(std::floor(-dbHi));
        int l1 = static_cast<int>(std::ceil(-dbLo));
        if (l1 <= 0 || l0 >= static_cast<int>(kLevels)) continue;
        l0 = std::max(0, l0);
        l1 = std::min(static_cast<int>(kLevels), std::max(l1, l0 + 1));
        uint8_t* row = out + r * cols;
        for (size_t c = 0; c < cols; ++c) {
            const double lo = c0 + perCol * static_cast<double>(c);
            const size_t i0 = std::min(cols_ - 1, static_cast<size_t>(lo));
            const size_t i1 = std::max(i0 + 1, std::min(cols_, static_cast<size_t>(std::ceil(lo + perCol))));
            float m = 0.0f;
            for (size_t i = i0; i < i1; ++i) {
                const float* h = hist_.data() + i * kLevels;
                for (int k = l0; k < l1; ++k) m = std::max(m, h[k]);
            }
            if (m <= 0.0f) continue;
            // square root: levels seen now and then stay visible next to steady ones
            const float v = std::sqrt(std::min(1.0f, m * inv));
            row[c] = static_cast<uint8_t>(std::min(255.0f, 8.0f + v * 247.0f));
        }
    }
    return frameId_.load(std::memory_order_acquire);
}

}  // namespace phx
