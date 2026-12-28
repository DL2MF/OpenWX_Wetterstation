#include "sweep.h"

#include <algorithm>
#include <cmath>

namespace phx {

SweepSpectrum::SweepSpectrum(double startHz, double stopHz, double sampleRate, size_t fftSize,
                             unsigned averages, double usableFraction)
    : start_(std::min(startHz, stopHz)),
      stop_(std::max(startHz, stopHz)),
      rate_(sampleRate),
      fft_(fftSize),
      averages_(std::max(1u, averages)),
      usable_(std::clamp(usableFraction, 0.2, 0.95)),
      binHz_(sampleRate / static_cast<double>(fftSize)),
      fftEngine_(fftSize),
      window_(fftSize),
      block_(fftSize),
      sum_(fftSize, 0.0f) {
    double s = 0.0;
    for (size_t i = 0; i < fftSize; ++i) {
        const double x = 2.0 * kPi * static_cast<double>(i) / static_cast<double>(fftSize - 1);
        const double w = 0.35875 - 0.48829 * std::cos(x) + 0.14128 * std::cos(2 * x) - 0.01168 * std::cos(3 * x);
        window_[i] = static_cast<float>(w);
        s += w;
    }
    norm_ = static_cast<float>(1.0 / (s * s));

    // Hop centres: each hop covers `usable` of the window, edge to edge.
    const double step = rate_ * usable_;
    if (stop_ - start_ < step) {
        hops_.push_back((start_ + stop_) * 0.5);
    } else {
        for (double c = start_ + step * 0.5; c - step * 0.5 < stop_; c += step) hops_.push_back(c);
    }
    const size_t bins = static_cast<size_t>(std::ceil((stop_ - start_) / binHz_)) + 1;
    band_.assign(bins, -200.0f);
    lin_.assign(bins, -1.0f);         // < 0: no data yet
    hopFloor_.assign(hops_.size(), -200.0f);
}

void SweepSpectrum::beginHop(size_t i) {
    hop_ = std::min(i, hops_.size() - 1);
    collecting_ = true;
    filled_ = 0;
    blocks_ = 0;
    std::fill(sum_.begin(), sum_.end(), 0.0f);
}

bool SweepSpectrum::push(const cf32* iq, size_t count) {
    if (!collecting_) return false;
    size_t pos = 0;
    while (pos < count && collecting_) {
        const size_t n = std::min(count - pos, fft_ - filled_);
        std::copy(iq + pos, iq + pos + n, block_.begin() + static_cast<long>(filled_));
        filled_ += n;
        pos += n;
        if (filled_ == fft_) {
            for (size_t k = 0; k < fft_; ++k) block_[k] *= window_[k];
            fftEngine_.forward(block_.data());
            for (size_t k = 0; k < fft_; ++k) sum_[k] += std::norm(block_[k]);
            filled_ = 0;
            if (++blocks_ >= averages_) {
                finishHop();
                collecting_ = false;
                return true;
            }
        }
    }
    return false;
}

void SweepSpectrum::finishHop() {
    const double center = hops_[hop_];
    const size_t half = fft_ / 2;
    const float scale = norm_ / static_cast<float>(blocks_);
    // Centre part of the window only: the edges roll off in the SDR's filters.
    const size_t keep = static_cast<size_t>(static_cast<double>(fft_) * usable_);
    const size_t first = half - keep / 2;
    std::lock_guard<std::mutex> lock(lock_);
    std::vector<float> db;
    db.reserve(keep);
    std::vector<size_t> notched;
    for (size_t j = 0; j < keep; ++j) {
        const size_t disp = first + j;                 // display order bin
        const size_t src = (disp + half) % fft_;       // FFT order
        const float p = sum_[src] * scale + 1e-20f;
        const double f = center - rate_ * 0.5 + (static_cast<double>(disp) + 0.5) * binHz_;
        if (f < start_ || f >= stop_) continue;
        const size_t idx = static_cast<size_t>((f - start_) / binHz_);
        if (idx >= band_.size()) continue;
        if (notchHalf_ > 0.0 && std::abs(f - (center + notchOffset_)) <= notchHalf_) {
            notched.push_back(idx);
            continue;
        }
        float& l = lin_[idx];
        l = l < 0.0f ? p : l + alpha_ * (p - l);
        band_[idx] = 10.0f * std::log10(l);
        db.push_back(band_[idx]);
    }
    float floorDb = -200.0f;
    if (!db.empty()) {
        std::nth_element(db.begin(), db.begin() + static_cast<long>(db.size() / 2), db.end());
        floorDb = db[db.size() / 2];
    }
    for (size_t idx : notched) {
        lin_[idx] = std::pow(10.0f, floorDb / 10.0f);
        band_[idx] = floorDb;
    }
    hopFloor_[hop_] = floorDb;
    hopsDone_.fetch_add(1);
    if (hop_ + 1 == hops_.size()) sweeps_.fetch_add(1);
}

uint64_t SweepSpectrum::read(float* out, size_t outCount, double fromHz, double toHz) const {
    std::lock_guard<std::mutex> lock(lock_);
    const double n = static_cast<double>(band_.size());
    const double b0 = (fromHz - start_) / binHz_;
    const double per = (toHz - fromHz) / binHz_ / static_cast<double>(outCount);
    for (size_t p = 0; p < outCount; ++p) {
        const double lo = b0 + per * static_cast<double>(p);
        const double hi = lo + per;
        if (hi <= 0.0 || lo >= n) {
            out[p] = -200.0f;
            continue;
        }
        if (per >= 1.0) {
            const size_t i0 = static_cast<size_t>(std::max(0.0, lo));
            const size_t i1 = std::min(band_.size(), std::max(i0 + 1, static_cast<size_t>(std::ceil(hi))));
            float m = -200.0f;
            for (size_t i = i0; i < i1; ++i) m = std::max(m, shown(i));
            out[p] = m;
        } else {
            const size_t i = std::min(band_.size() - 1, static_cast<size_t>(std::max(0.0, (lo + hi) * 0.5)));
            out[p] = shown(i);
        }
    }
    return sweeps_.load();
}

float SweepSpectrum::noiseFloorDb() const {
    std::lock_guard<std::mutex> lock(lock_);
    std::vector<float> f;
    for (float v : hopFloor_)
        if (v > -199.0f) f.push_back(v);
    if (f.empty()) return -200.0f;
    std::nth_element(f.begin(), f.begin() + static_cast<long>(f.size() / 2), f.end());
    return f[f.size() / 2];
}

std::vector<SweepSignal> SweepSpectrum::signals(float thresholdDb, double mergeHz) const {
    std::lock_guard<std::mutex> lock(lock_);
    std::vector<SweepSignal> out;
    const double step = rate_ * usable_;
    const size_t gapBins = static_cast<size_t>(std::max(1.0, mergeHz / binHz_));
    bool in = false;
    SweepSignal cur{};
    size_t lastAbove = 0;
    for (size_t i = 0; i < band_.size(); ++i) {
        const double f = start_ + (static_cast<double>(i) + 0.5) * binHz_;
        // Local floor: the hop this bin was measured in.
        size_t h = static_cast<size_t>(std::max(0.0, (f - (hops_.front() - step * 0.5)) / step));
        h = std::min(h, hopFloor_.size() - 1);
        const float floorDb = hopFloor_[h];
        const float v = shown(i);
        const bool above = v > -199.0f && floorDb > -199.0f && v - floorDb >= thresholdDb;
        if (above) {
            if (!in) {
                in = true;
                cur = SweepSignal{f - binHz_ * 0.5, f + binHz_ * 0.5, f, v, v - floorDb};
            } else {
                cur.stopHz = f + binHz_ * 0.5;
                if (v > cur.peakDb) {
                    cur.peakDb = v;
                    cur.peakHz = f;
                    cur.snrDb = v - floorDb;
                }
            }
            lastAbove = i;
        } else if (in && i - lastAbove > gapBins) {
            out.push_back(cur);
            in = false;
        }
    }
    if (in) out.push_back(cur);
    return out;
}

float SweepSpectrum::floorAt(size_t i) const {
    if (hopFloor_.empty() || hops_.empty()) return -200.0f;
    const double step = rate_ * usable_;
    const double f = start_ + (static_cast<double>(i) + 0.5) * binHz_;
    size_t h = static_cast<size_t>(std::max(0.0, (f - (hops_.front() - step * 0.5)) / step));
    h = std::min(h, hopFloor_.size() - 1);
    return hopFloor_[h];
}

float SweepSpectrum::shown(size_t i) const {
    const float v = band_[i];
    if (!diff_ || i >= ref_.size() || v <= -199.0f || ref_[i] <= -199.0f) return v;
    // what rose above the reference, drawn on the local floor: steady carriers sink into the floor
    const float fl = floorAt(i);
    return (fl > -199.0f ? fl : ref_[i]) + std::max(0.0f, v - ref_[i]);
}

bool SweepSpectrum::setDiff(bool on) {
    std::lock_guard<std::mutex> lock(lock_);
    if (!on) {
        diff_ = false;
        ref_.clear();
        return true;
    }
    if (sweeps_.load() == 0) return false;
    ref_ = band_;
    diff_ = true;
    return true;
}
}  // namespace phx

namespace phx {

// --- HackRF firmware sweep ------------------------------------------------------

void SweepSpectrum::placeSlice(size_t firstBin, size_t bins) {
    // `block_` holds the FFT of the block (FFT order); display bin d is FFT bin (d + N/2) % N.
    const size_t half = fft_ / 2;
    fwDb_.clear();
    double sliceMid = 0.0;
    for (size_t j = 0; j < bins; ++j) {
        const size_t disp = firstBin + j;
        const size_t src = (disp + half) % fft_;
        const float p = std::norm(block_[src]) * norm_ + 1e-20f;
        const double f = fwLo_ - rate_ * 0.5 + (static_cast<double>(disp) + 0.5) * binHz_;
        if (j == bins / 2) sliceMid = f;
        if (f < start_ || f >= stop_) continue;
        const size_t idx = static_cast<size_t>((f - start_) / binHz_);
        if (idx >= band_.size()) continue;
        float& l = lin_[idx];
        l = l < 0.0f ? p : l + alpha_ * (p - l);
        band_[idx] = 10.0f * std::log10(l);
        fwDb_.push_back(band_[idx]);
    }
    if (fwDb_.empty() || hops_.empty()) return;
    std::nth_element(fwDb_.begin(), fwDb_.begin() + static_cast<long>(fwDb_.size() / 2), fwDb_.end());
    const double step = rate_ * usable_;
    const double h = (sliceMid - (hops_.front() - step * 0.5)) / step;
    if (h < 0.0) return;
    const size_t hi = std::min(hopFloor_.size() - 1, static_cast<size_t>(h));
    hopFloor_[hi] = fwDb_[fwDb_.size() / 2];
}

int SweepSpectrum::pushFirmwareBlocks(const uint8_t* data, size_t bytes, double offsetHz, double firstStepHz) {
    constexpr size_t kBlock = 16384;
    if (fft_ * 2 + 16 > kBlock) return 0;
    int ret = 0;
    for (size_t off = 0; off + kBlock <= bytes; off += kBlock) {
        const uint8_t* b = data + off;
        if (b[0] != 0x7F || b[1] != 0x7F) continue;
        uint64_t f = 0;
        for (int k = 7; k >= 0; --k) f = (f << 8) | b[2 + k];
        const double stepHz = static_cast<double>(f);
        // IQ: the last fft_ samples of the block (as hackrf_sweep)
        const auto* iq = reinterpret_cast<const int8_t*>(b + kBlock - fft_ * 2);
        for (size_t k = 0; k < fft_; ++k)
            block_[k] = cf32(static_cast<float>(iq[2 * k]) / 128.0f, static_cast<float>(iq[2 * k + 1]) / 128.0f) * window_[k];
        fftEngine_.forward(block_.data());
        {
            std::lock_guard<std::mutex> lock(lock_);
            fwLo_ = stepHz + offsetHz;
            const size_t q = fft_ / 4;
            placeSlice(fft_ / 8, q);           // LO - 3fs/8 .. LO - fs/8
            placeSlice(fft_ * 5 / 8, q);       // LO + fs/8 .. LO + 3fs/8
        }
        hopsDone_.fetch_add(2);
        if (ret == 0) ret = 1;
        if (std::abs(stepHz - firstStepHz) < 1.0) {
            if (fwSeenOther_) {
                sweeps_.fetch_add(1);
                ret = 2;
            }
            fwSeenOther_ = false;
        } else {
            fwSeenOther_ = true;
        }
    }
    return ret;
}

}  // namespace phx
