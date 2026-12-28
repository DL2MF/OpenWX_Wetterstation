// Runs the rtl_433 device decoders (GPL-2.0-or-later, github.com/merbanan/rtl_433)
// on a narrow channel: envelope and FM discriminator in, decoded sensor
// messages out as JSON. The parts of rtl_433 that drive an SDR, files or
// network outputs are not used; the two demod dispatchers below are copies
// of run_ook_demods() / run_fsk_demods() from rtl_433's r_api.c.

#include "rtl433_bridge.h"

#include <limits.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "baseband.h"
#include "data.h"
#include "list.h"
#include "pulse_data.h"
#include "pulse_detect.h"
#include "pulse_slicer.h"
#include "r_device.h"
#include "rtl_433_devices.h"

// rtl_433_devices.h declares every decoder; their definitions are const
// (read-only memory): this code only copies them.

struct rtl433_bridge {
    list_t devs;
    pulse_detect_t *detect;
    pulse_data_t pulses;
    pulse_data_t fsk_pulses;
    demodfm_state_t fm;
    unsigned samp_rate;
    unsigned long long offset;
    int16_t *am;
    uint16_t *mag;
    filter_state_t lowpass;
    unsigned fpdm;               // FSK pulse detector: old below 800 MHz, new above (as rtl_433 auto)
    int16_t *fmbuf;
    int16_t *cs16;
    size_t cap;
    rtl433_sink sink;
    void *ctx;
    // rtl_433's automatic level (-Y autolevel): the detection level follows the noise
    float min_level, min_level_auto, noise_level;
    // signal of the package being decoded (rtl_433 -M level: rssi / snr / noise, dB)
    float rssi_db, snr_db, noise_db;
};

/// As rtl_433.c calc_rssi_snr() for magnitude input (CS16): levels relative to full scale.
static void calc_rssi_snr(struct rtl433_bridge *b, pulse_data_t const *p)
{
    float hi = p->ook_high_estimate > 0 ? (float)p->ook_high_estimate : 1.0f;
    float lo = p->ook_low_estimate > 0 ? (float)p->ook_low_estimate : 1.0f;
    b->rssi_db = 10.0f * log10f(hi) * 2.0f - 84.2884f;
    b->noise_db = 10.0f * log10f(lo) * 2.0f - 84.2884f;
    b->snr_db = 10.0f * log10f(hi / lo) * 2.0f;
}

static void output_handler(r_device *decoder, data_t *data)
{
    struct rtl433_bridge *b = decoder->output_ctx;
    char buf[2048];
    // signal level of the package, as rtl_433 -M level reports it
    data = data_dbl(data, "rssi", "RSSI", "%.1f dB", b->rssi_db);
    data = data_dbl(data, "snr", "SNR", "%.1f dB", b->snr_db);
    data = data_dbl(data, "noise", "Noise", "%.1f dB", b->noise_db);
    // Every decoder puts its "model" first; the JSON is all we pass on.
    data_print_jsons(data, buf, sizeof(buf));
    if (b->sink) b->sink(b->ctx, buf);
    data_free(data);
}

static void log_handler(r_device *decoder, int level, data_t *data)
{
    (void)decoder;
    (void)level;
    data_free(data);
}

static int run_ook(list_t *r_devs, pulse_data_t *pulse_data)
{
    int p_events = 0;
    unsigned next_priority = 0;
    for (unsigned priority = 0; !p_events && priority < UINT_MAX; priority = next_priority) {
        next_priority = UINT_MAX;
        for (void **iter = r_devs->elems; iter && *iter; ++iter) {
            r_device *r_dev = *iter;
            if (r_dev->priority > priority && r_dev->priority < next_priority) next_priority = r_dev->priority;
            if (r_dev->priority != priority) continue;
            switch (r_dev->modulation) {
            case OOK_PULSE_PCM: p_events += pulse_slicer_pcm(pulse_data, r_dev); break;
            case OOK_PULSE_PPM: p_events += pulse_slicer_ppm(pulse_data, r_dev); break;
            case OOK_PULSE_PWM: p_events += pulse_slicer_pwm(pulse_data, r_dev); break;
            case OOK_PULSE_MANCHESTER_ZEROBIT: p_events += pulse_slicer_manchester_zerobit(pulse_data, r_dev); break;
            case OOK_PULSE_PIWM_RAW: p_events += pulse_slicer_piwm_raw(pulse_data, r_dev); break;
            case OOK_PULSE_PIWM_DC: p_events += pulse_slicer_piwm_dc(pulse_data, r_dev); break;
            case OOK_PULSE_DMC: p_events += pulse_slicer_dmc(pulse_data, r_dev); break;
            case OOK_PULSE_PWM_OSV1: p_events += pulse_slicer_osv1(pulse_data, r_dev); break;
            case OOK_PULSE_NRZS: p_events += pulse_slicer_nrzs(pulse_data, r_dev); break;
            default: break;
            }
        }
    }
    return p_events;
}

static int run_fsk(list_t *r_devs, pulse_data_t *fsk_pulse_data)
{
    int p_events = 0;
    unsigned next_priority = 0;
    for (unsigned priority = 0; !p_events && priority < UINT_MAX; priority = next_priority) {
        next_priority = UINT_MAX;
        for (void **iter = r_devs->elems; iter && *iter; ++iter) {
            r_device *r_dev = *iter;
            if (r_dev->priority > priority && r_dev->priority < next_priority) next_priority = r_dev->priority;
            if (r_dev->priority != priority) continue;
            switch (r_dev->modulation) {
            case FSK_PULSE_PCM: p_events += pulse_slicer_pcm(fsk_pulse_data, r_dev); break;
            case FSK_PULSE_PWM: p_events += pulse_slicer_pwm(fsk_pulse_data, r_dev); break;
            case FSK_PULSE_MANCHESTER_ZEROBIT: p_events += pulse_slicer_manchester_zerobit(fsk_pulse_data, r_dev); break;
            default: break;
            }
        }
    }
    return p_events;
}

struct rtl433_bridge *rtl433_create(unsigned samp_rate, rtl433_sink sink, void *ctx)
{
    struct rtl433_bridge *b = calloc(1, sizeof(*b));
    if (!b) return NULL;
    b->samp_rate = samp_rate;
    b->sink = sink;
    b->ctx = ctx;
    baseband_init();
    list_ensure_size(&b->devs, 300);

    r_device const *all[] = {
#define DECL(name) &name,
        DEVICES
#undef DECL
    };
    unsigned num = 0;
    for (size_t i = 0; i < sizeof(all) / sizeof(all[0]); ++i) {
        r_device const *d = all[i];
        ++num;                               // the decoders are const (read-only): number the copies
        if (d->disabled) continue;          // as rtl_433's default set
        r_device *p;
        if (d->create_fn) {
            p = d->create_fn(NULL);
            if (!p) continue;
        }
        else {
            p = malloc(sizeof(*p));
            if (!p) continue;
            *p = *d;
        }
        p->protocol_num = num;
        p->verbose = 0;
        p->verbose_bits = 0;
        p->log_fn = log_handler;
        p->output_fn = output_handler;
        p->output_ctx = b;
        list_push(&b->devs, p);
    }
    b->detect = pulse_detect_create();
    // rtl_433 defaults (minlevel -12.1 dB, min SNR 9 dB) with autolevel on: an
    // Airspy has no AGC pushing bursts towards full scale, so the detection
    // level has to come down to the noise floor.
    b->min_level = -12.1442f;
    b->min_level_auto = b->min_level;
    b->noise_level = b->min_level - 3.0f;
    pulse_detect_set_levels(b->detect, 1, 0.0f, b->min_level, 9.0f, 0);
    return b;
}

void rtl433_free(struct rtl433_bridge *b)
{
    if (!b) return;
    for (void **iter = b->devs.elems; iter && *iter; ++iter) free(*iter);
    list_free_elems(&b->devs, NULL);
    pulse_detect_free(b->detect);
    free(b->am);
    free(b->mag);
    free(b->fmbuf);
    free(b->cs16);
    free(b);
}

unsigned rtl433_device_count(struct rtl433_bridge *b) { return b ? (unsigned)b->devs.len : 0; }

void rtl433_set_frequency(struct rtl433_bridge *b, double hz)
{
    if (b) b->fpdm = hz > 800e6 ? 1 : 0;   // FSK_PULSE_DETECT_NEW above FSK_PULSE_DETECTOR_LIMIT
}

void rtl433_process(struct rtl433_bridge *b, float const *iq, size_t n)
{
    if (!b || n == 0) return;
    if (n > b->cap) {
        free(b->am);
        free(b->mag);
        free(b->fmbuf);
        free(b->cs16);
        b->mag = malloc(n * sizeof(uint16_t));
        b->am = malloc(n * sizeof(int16_t));
        b->fmbuf = malloc(n * sizeof(int16_t));
        b->cs16 = malloc(2 * n * sizeof(int16_t));
        b->cap = (b->am && b->mag && b->fmbuf && b->cs16) ? n : 0;
        if (!b->cap) return;
    }
    // Scale to cs16 (the Airspy channel sits well below full scale: x2 of full
    // scale keeps the noise well above zero) and take rtl_433's magnitude.
    for (size_t i = 0; i < n; ++i) {
        float re = iq[2 * i] * 65536.0f, im = iq[2 * i + 1] * 65536.0f;
        if (re > 32767.f) re = 32767.f;
        if (re < -32768.f) re = -32768.f;
        if (im > 32767.f) im = 32767.f;
        if (im < -32768.f) im = -32768.f;
        b->cs16[2 * i] = (int16_t)re;
        b->cs16[2 * i + 1] = (int16_t)im;
    }
    const float avg_db = magnitude_est_cs16(b->cs16, b->mag, (uint32_t)n);
    // As rtl_433: the envelope is low-pass filtered before the pulse detector.
    baseband_low_pass_filter(b->mag, b->am, (uint32_t)n, &b->lowpass);
    baseband_demod_FM_cs16(b->cs16, b->fmbuf, n, b->samp_rate, b->fpdm ? 0.2f : 0.1f, &b->fm);

    // Noise tracking and automatic level, as rtl_433.c does per frame.
    const int noise_only = avg_db < b->noise_level + 3.0f;
    if (noise_only) {
        b->noise_level = (b->noise_level * 7 + avg_db) / 8;
        if (b->noise_level < b->min_level - 3.0f && fabsf(b->min_level_auto - b->noise_level - 3.0f) > 1.0f) {
            b->min_level_auto = b->noise_level + 3.0f;
            pulse_detect_set_levels(b->detect, 1, 0.0f, b->min_level_auto, 9.0f, 0);
        }
    } else {
        b->noise_level = (b->noise_level * 31 + avg_db) / 32;
    }

    int status;
    while ((status = pulse_detect_package(b->detect, b->am, b->fmbuf, (int)n, b->samp_rate, b->offset,
                                          &b->pulses, &b->fsk_pulses, b->fpdm)) != 0) {
        if (status == PULSE_DATA_OOK) {
            calc_rssi_snr(b, &b->pulses);
            run_ook(&b->devs, &b->pulses);
        }
        else if (status == PULSE_DATA_FSK) {
            calc_rssi_snr(b, &b->fsk_pulses);
            run_fsk(&b->devs, &b->fsk_pulses);
        }
    }
    b->offset += n;
}
