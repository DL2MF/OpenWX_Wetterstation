#pragma once

#include <atomic>
#include <mutex>
#include <vector>

#include "fft.h"
#include "types.h"

namespace phx {

// Power spectrum of the whole passband for the live display, gapless: every
// sample goes through the FFT, blocks overlap by 0 / 50 / 75 % (Blackman-
// Harris window, so 50 % overlap weights every sample). Per display frame
// (sampleRate / fps samples) three results per bin are kept:
//   - the average power of all FFTs of the frame (read(.., kind 0), as before),
//   - the maximum of the frame (max-hold, read(.., kind 1)),
//   - a persistence histogram (columns x 1 dB levels, hit counts that decay
//     from frame to frame) for a polychrome "how often was this level seen"
//     layer (readPersistence, only while switched on).
// CPU guard: the FFT rate is capped by `maxSpectraPerSec` (0 = no cap) and,
// when the FFTs take more than about half of real time, the block stride
// grows by itself: then fewer spectra per second, but the USB stream never
// waits for the display.
class Spectrum {
public:
    Spectrum(size_t fftSize, unsigned averages, double sampleRate, double fps);

    // overlap 0..0.75, cap in spectra/s (0: none), persistence layer on / off.
    void setOptions(double overlap, double maxSpectraPerSec, bool persistence);

    void push(const cf32* iq, size_t count);

    // Latest frame resampled to `outCount` points over the bin range
    // [startFrac, endFrac) of the full span (0..1); several bins per point
    // keep their peak. kind 0 = average, 1 = max of the frame.
    // Returns the frame number (0 = none yet).
    uint64_t read(float* out, size_t outCount, double startFrac, double endFrac, int kind = 0) const;

    // Persistence over [startFrac, endFrac): `rows` x `cols` intensities 0..255,
    // row 0 = topDb, the last row = topDb - rangeDb, row by row. 0 when off.
    uint64_t readPersistence(uint8_t* out, size_t cols, size_t rows, double startFrac, double endFrac, float topDb,
                             float rangeDb) const;

    uint64_t frameId() const { return frameId_.load(std::memory_order_acquire); }
    size_t size() const { return size_; }
    // FFTs per second over the last frames (what was actually computed).
    double spectraPerSec() const { return sps_.load(std::memory_order_relaxed); }
    // Total FFTs computed since configuration.
    uint64_t spectraTotal() const { return total_.load(std::memory_order_relaxed); }

    static constexpr size_t kLevels = 160;     // persistence: 0 .. -159 dBFS, 1 dB per level
    static constexpr size_t kMaxCols = 2048;   // persistence columns over the full span

private:
    void transform();
    void finishFrame();
    void updateStride();

    size_t size_;
    double rate_;
    size_t frameSamples_;
    Fft fft_;
    std::vector<float> window_;
    float norm_ = 1.0f;              // 1 / (sum of window)^2: a full-scale tone reads 0 dBFS

    // input: the newest size_ samples (or fewer while filling)
    std::vector<cf32> buf_;
    std::vector<cf32> work_;
    size_t fill_ = 0;
    size_t skip_ = 0;                // samples to pass over (only with a cap above the overlap stride)
    size_t stride_;                  // samples between FFT starts
    double overlap_ = 0.5;
    double maxSps_ = 0.0;
    double stretch_ = 1.0;           // CPU guard: > 1 = longer stride than wanted

    std::vector<float> sum_;
    std::vector<float> max_;
    unsigned blocks_ = 0;            // FFTs summed in this frame
    size_t frameDone_ = 0;           // samples consumed in this frame
    uint64_t fftNs_ = 0;             // time spent in FFTs in this frame

    mutable std::mutex frameLock_;
    std::vector<float> frame_;       // published dB frame (average)
    std::vector<float> frameMax_;    // published dB frame (max)
    std::atomic<uint64_t> frameId_{0};
    std::atomic<double> sps_{0.0};
    std::atomic<uint64_t> total_{0};

    // persistence
    std::atomic<bool> persist_{false};
    size_t cols_;
    size_t binsPerCol_;
    mutable std::mutex persistLock_;
    std::vector<float> hist_;        // cols_ x kLevels
    float histNorm_ = 1.0f;          // steady-state count of a level hit by every FFT
};

}  // namespace phx
