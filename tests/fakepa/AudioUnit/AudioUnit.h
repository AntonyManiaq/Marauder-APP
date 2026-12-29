/* Stand-in for Apple's header, only for compiling tests/fakepa on Linux against the REAL pa_mac_core.h:
   the few Apple types that header mentions. */
#ifndef FAKE_AUDIOUNIT_H
#define FAKE_AUDIOUNIT_H
#include <stdbool.h>
#include <stdint.h>
typedef int32_t SInt32;
typedef uint32_t UInt32;
typedef UInt32 AudioDeviceID;
#endif
