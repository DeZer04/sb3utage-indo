#pragma once

#include <cstdint>
#include <vector>

// Device readings for the performance overlay (settings_overlay.cpp) and the fps log (vi.cpp),
// refreshed at most once a second; callable from any thread. A value the system does not expose to apps (most of sysfs on some phones) stays unknown:
// -1 for numbers, 0 for byte counts.
struct SystemStats {
    float processCpuPercent = -1.0f;  // this process, of all cores together
    int cores = 0;
    std::vector<int> clusterMHz;      // current clock of each CPU cluster (cpufreq policy)
    float cpuTempC = -1.0f;           // hottest CPU sensor
    int gpuBusyPercent = -1;
    int gpuMHz = -1;
    float gpuTempC = -1.0f;
    uint64_t appRamBytes = 0;
    uint64_t ramAvailableBytes = 0;
    uint64_t ramTotalBytes = 0;
    int batteryPercent = -1;
    float batteryTempC = -1.0f;
};

SystemStats SampleSystemStats();

// Battery from the host (Android's BatteryManager): many phones deny the power_supply sysfs files.
void SetHostBattery(int percent, float tempC);
// Its charger (0 none, -1 unknown), voltage and current now, sent every few seconds; TakeHostPower gives the last charger and
// voltage and the mean current since it was asked before (0: nothing came).
struct HostPower {
    int plugged = -1;
    int milliVolt = -1;
    int64_t current = 0;
};
void SetHostPower(int plugged, int milliVolt, int64_t current);
HostPower TakeHostPower();
