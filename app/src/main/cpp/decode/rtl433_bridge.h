#pragma once

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

struct rtl433_bridge;
typedef void (*rtl433_sink)(void *ctx, const char *json);

// rtl_433's default-enabled device decoders on a channel of `samp_rate`
// (250 kHz or more works best). `iq` is interleaved float I/Q, full scale 1.
struct rtl433_bridge *rtl433_create(unsigned samp_rate, rtl433_sink sink, void *ctx);
void rtl433_free(struct rtl433_bridge *b);
void rtl433_process(struct rtl433_bridge *b, float const *iq, size_t n);
unsigned rtl433_device_count(struct rtl433_bridge *b);
// The sensor frequency picks rtl_433's FSK pulse detector (new one above 800 MHz).
void rtl433_set_frequency(struct rtl433_bridge *b, double hz);

#ifdef __cplusplus
}
#endif
