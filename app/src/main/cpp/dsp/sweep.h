#pragma once

#include <atomic>
#include <mutex>
#include <vector>

#include "fft.h"
#include "types.h"

namespace phx {

// A signal found in the swept band: a run of bins standing above the local
// noise floor.
struct SweepSignal {
    double startHz;
    double stopHz;
    double peakHz;
    float peakDb;
    float snrDb;
};

// Wideband sweep: the tuner hops across [startHz, stopHz] in steps of the
// usable part of one SDR window; every hop contributes the averaged power
// spectrum of its centre part to one band-wide array. Readout resamples any
// frequency range of that array to screen points (peak per point).
class SweepSpectrum {
public:
    SweepSpectrum(double startHz, double stopHz, double sampleRate, size_t fftSize, unsigned averages,
                  double usableFraction);

    // Each bin is averaged over the last ~n sweeps (exponential, power):
    // noise flattens, weak continuous signals (a distant sonde) stand out.
    void setHistory(unsigned n) { alpha_ = 1.0f / static_cast<float>(n < 1 ? 1 : n); }
    // A receiver artefact at a fixed offset from each hop centre (the Airspy
    // HF+ LO at +5 kHz): those bins get the hop's floor instead.
    void setNotch(double offsetHz, double halfWidthHz) { notchOffset_ = offsetHz; notchHalf_ = halfWidthHz; }

    // Differential mode: on = keep the band as it is now as the reference; from then on read() and
    // signals() show only what rose above it (local floor + level over the reference). Off = normal.
    // Returns false when there is no complete sweep to take as the reference yet.
    bool setDiff(bool on);
    bool diff() const { return diff_; }

    // HackRF firmware sweep (as hackrf_sweep): raw 16384-byte blocks, each "7F 7F" + the step's
    // frequency (8 bytes LE) + IQ. The LO sits at that frequency + `offsetHz`; the two quarter-band
    // slices [LO - 3fs/8, LO - fs/8] and [LO + fs/8, LO + 3fs/8] (DC and the filter edges stay out)
    // go into the band by frequency. Returns 0 = nothing placed, 1 = slices placed, 2 = a sweep completed.
    int pushFirmwareBlocks(const uint8_t* data, size_t bytes, double offsetHz, double firstStepHz);

    size_t hopCount() const { return hops_.size(); }
    double hopCenter(size_t i) const { return hops_[i]; }
    double startHz() const { return start_; }
    double stopHz() const { return stop_; }

    // Starts collecting for hop `i` (discarding a partial block).
    void beginHop(size_t i);
    // IQ of the current hop. True when the hop is complete (its averages are
    // in the band array); further samples are ignored until the next beginHop.
    bool push(const cf32* iq, size_t count);

    // Band power over [fromHz, toHz) at `outCount` points, dBFS; points with
    // no data yet read -200. Returns the number of completed sweeps.
    uint64_t read(float* out, size_t outCount, double fromHz, double toHz) const;

    // Signals of the last complete data, at least `thresholdDb` above the
    // local floor; runs closer than `mergeHz` are merged.
    std::vector<SweepSignal> signals(float thresholdDb, double mergeHz) const;

    float noiseFloorDb() const;
    uint64_t sweeps() const { return sweeps_.load(); }
    uint64_t hopsDone() const { return hopsDone_.load(); }

private:
    void finishHop();
    void placeSlice(size_t firstBin, size_t bins);   // lock held
    std::vector<float> fwDb_;          // firmware sweep: scratch
    double fwLo_ = 0.0;
    bool fwSeenOther_ = false;

    double start_, stop_, rate_;
    size_t fft_;
    unsigned averages_;
    double usable_;
    double binHz_;
    std::vector<double> hops_;
    Fft fftEngine_;
    std::vector<float> window_;
    float norm_;

    // current hop
    size_t hop_ = 0;
    bool collecting_ = false;
    std::vector<cf32> block_;
    size_t filled_ = 0;
    unsigned blocks_ = 0;
    std::vector<float> sum_;

    mutable std::mutex lock_;
    std::vector<float> band_;          // dB per band bin (averaged over sweeps)
    std::vector<float> lin_;           // the same as linear power, for the average
    float alpha_ = 1.0f / 8.0f;
    double notchOffset_ = 0.0;
    double notchHalf_ = 0.0;
    std::vector<float> hopFloor_;      // median dB per hop
    std::vector<float> ref_;           // differential mode: band_ when it was switched on
    bool diff_ = false;
    float floorAt(size_t i) const;     // local floor of band bin i (its hop), lock held
    float shown(size_t i) const;       // band_[i], or the differential value, lock held
    std::atomic<uint64_t> sweeps_{0};
    std::atomic<uint64_t> hopsDone_{0};
};

}  // namespace phx
