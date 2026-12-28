#pragma once
// POSIX <strings.h> on Windows (used by owx Arduino.h and rtl_433).
#include <string.h>
#ifndef strcasecmp
#define strcasecmp _stricmp
#endif
#ifndef strncasecmp
#define strncasecmp _strnicmp
#endif
