#import <CoreFoundation/CoreFoundation.h>
#include <stdbool.h>

// IOKit power-source functions. The IOKit headers are not part of the iOS
// SDK, so the three entry points used here are declared manually; the
// symbols themselves ship in IOKit.framework on iOS and are linked via
// the iospower cinterop def (linkerOpts = -framework IOKit).
extern CFTypeRef IOPSCopyPowerSourcesInfo(void);
extern CFArrayRef IOPSCopyPowerSourcesList(CFTypeRef blob);
extern CFDictionaryRef IOPSGetPowerSourceDescription(CFTypeRef blob, CFTypeRef ps);

// Description dictionary keys (kIOPS* constants from IOPSKeys.h).
static CFStringRef const kNuvioIOPSTypeKey = CFSTR("Type");
static CFStringRef const kNuvioIOPSInternalBatteryType = CFSTR("InternalBattery");
static CFStringRef const kNuvioIOPSCurrentCapacityKey = CFSTR("Current Capacity");
static CFStringRef const kNuvioIOPSMaxCapacityKey = CFSTR("Max Capacity");
static CFStringRef const kNuvioIOPSIsChargingKey = CFSTR("Is Charging");
static CFStringRef const kNuvioIOPSPowerSourceStateKey = CFSTR("Power Source State");
static CFStringRef const kNuvioIOPSACPowerValue = CFSTR("AC Power");

// Copies the internal-battery description dictionary, or NULL when there is
// no internal battery (simulator) or IOKit reports nothing. Caller releases.
static CFDictionaryRef NuvioCopyInternalBatteryDescription(void) {
    CFTypeRef blob = IOPSCopyPowerSourcesInfo();
    if (blob == NULL) {
        return NULL;
    }
    CFArrayRef sources = IOPSCopyPowerSourcesList(blob);
    CFDictionaryRef result = NULL;
    if (sources != NULL) {
        CFIndex count = CFArrayGetCount(sources);
        for (CFIndex i = 0; i < count; i++) {
            CFTypeRef source = CFArrayGetValueAtIndex(sources, i);
            CFDictionaryRef description = IOPSGetPowerSourceDescription(blob, source);
            if (description == NULL) {
                continue;
            }
            CFStringRef type = CFDictionaryGetValue(description, kNuvioIOPSTypeKey);
            if (type != NULL && CFEqual(type, kNuvioIOPSInternalBatteryType)) {
                result = (CFDictionaryRef)CFRetain(description);
                break;
            }
        }
        CFRelease(sources);
    }
    CFRelease(blob);
    return result;
}

static bool NuvioReadInt(CFDictionaryRef description, CFStringRef key, int *outValue) {
    CFNumberRef number = CFDictionaryGetValue(description, key);
    if (number == NULL || CFGetTypeID(number) != CFNumberGetTypeID()) {
        return false;
    }
    return CFNumberGetValue(number, kCFNumberIntType, outValue);
}

int NuvioIOPowerSourceBatteryPercent(void) {
    CFDictionaryRef description = NuvioCopyInternalBatteryDescription();
    if (description == NULL) {
        return -1;
    }
    int percent = -1;
    int currentCapacity = 0;
    int maxCapacity = 0;
    if (NuvioReadInt(description, kNuvioIOPSCurrentCapacityKey, &currentCapacity) &&
        NuvioReadInt(description, kNuvioIOPSMaxCapacityKey, &maxCapacity) &&
        maxCapacity > 0) {
        percent = (int)((currentCapacity * 100.0 / maxCapacity) + 0.5);
        if (percent < 0) {
            percent = 0;
        } else if (percent > 100) {
            percent = 100;
        }
    }
    CFRelease(description);
    return percent;
}

int NuvioIOPowerSourceBatteryCharging(void) {
    CFDictionaryRef description = NuvioCopyInternalBatteryDescription();
    if (description == NULL) {
        return -1;
    }
    int charging = -1;
    CFBooleanRef isCharging = CFDictionaryGetValue(description, kNuvioIOPSIsChargingKey);
    if (isCharging != NULL && CFGetTypeID(isCharging) == CFBooleanGetTypeID()) {
        charging = CFBooleanGetValue(isCharging) ? 1 : 0;
        // A full battery on AC reports Is Charging = false; treat AC power
        // with a full charge as charging so the icon matches UIDevice's
        // "full" state instead of looking like it is draining.
        if (charging == 0) {
            CFStringRef state = CFDictionaryGetValue(description, kNuvioIOPSPowerSourceStateKey);
            int currentCapacity = 0;
            int maxCapacity = 0;
            if (state != NULL && CFEqual(state, kNuvioIOPSACPowerValue) &&
                NuvioReadInt(description, kNuvioIOPSCurrentCapacityKey, &currentCapacity) &&
                NuvioReadInt(description, kNuvioIOPSMaxCapacityKey, &maxCapacity) &&
                maxCapacity > 0 && currentCapacity >= maxCapacity) {
                charging = 1;
            }
        }
    }
    CFRelease(description);
    return charging;
}
