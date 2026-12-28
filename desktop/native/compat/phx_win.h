#pragma once
// Force-included into every Windows translation unit (/FI): POSIX bits the
// shared sources use that the Windows C runtime names differently.
#include <time.h>

#ifdef __cplusplus
extern "C++" {
static inline struct tm* gmtime_r(const time_t* t, struct tm* out) { return gmtime_s(out, t) == 0 ? out : nullptr; }
static inline struct tm* localtime_r(const time_t* t, struct tm* out) { return localtime_s(out, t) == 0 ? out : nullptr; }
}
#else
static __inline struct tm* gmtime_r(const time_t* t, struct tm* out) { return gmtime_s(out, t) == 0 ? out : 0; }
static __inline struct tm* localtime_r(const time_t* t, struct tm* out) { return localtime_s(out, t) == 0 ? out : 0; }
#endif
