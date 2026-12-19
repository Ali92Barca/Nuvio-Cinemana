#pragma once

// Battery readings from IOKit power sources, finer-grained than
// UIDevice.batteryLevel (which rounds to 5% steps). Implemented in
// iosApp/iosApp/IOPowerBridge.m; see PlayerDeviceStatus.ios.kt for the
// UIDevice fallback used when these report "unknown".

/** Internal battery charge 0..100, or -1 when unavailable (e.g. simulator). */
int NuvioIOPowerSourceBatteryPercent(void);

/** 1 when charging/full on AC, 0 when discharging, -1 when unknown. */
int NuvioIOPowerSourceBatteryCharging(void);
