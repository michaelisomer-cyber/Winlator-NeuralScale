package com.winlator.cmod.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RootThermalBalancerTest {

    @Test
    public void allowlist_acceptsPillar1And2RamNodesAndRejectsUnsafePaths() {
        assertTrue(RootThermalBalancer.isAllowedWritePath("/sys/class/kgsl/kgsl-3d0/min_clock_mhz"));
        assertTrue(RootThermalBalancer.isAllowedWritePath("/sys/class/kgsl/kgsl-3d0/min_pwrlevel"));
        assertTrue(RootThermalBalancer.isAllowedWritePath("/sys/class/kgsl/kgsl-3d0/devfreq/min_freq"));
        assertTrue(RootThermalBalancer.isAllowedWritePath("/sys/devices/system/cpu/cpufreq/policy0/walt/hispeed_load"));
        assertTrue(RootThermalBalancer.isAllowedWritePath("/sys/devices/system/cpu/cpufreq/policy0/walt/hispeed_freq"));
        assertTrue(RootThermalBalancer.isAllowedWritePath("/sys/devices/system/cpu/cpufreq/policy6/walt/hispeed_load"));

        assertFalse(RootThermalBalancer.isAllowedWritePath("/system/bin/su"));
        assertFalse(RootThermalBalancer.isAllowedWritePath("/vendor/etc/thermal-engine.conf"));
        assertFalse(RootThermalBalancer.isAllowedWritePath("/sys/class/thermal/thermal_zone0/trip_point_0_temp"));
        assertFalse(RootThermalBalancer.isAllowedWritePath("/sys/class/kgsl/kgsl-3d0/../../etc/passwd"));
        assertFalse(RootThermalBalancer.isAllowedWritePath("/sys/class/kgsl/kgsl-3d0/min_clock_mhz;rm"));
    }

    @Test
    public void waltHispeedFreq_snapsToExpectedPerfSteps() {
        long[] perfStepsKhz = {
                787200L, 1113600L, 1286400L, 1478400L, 1670400L,
                1900800L, 2188800L, 2611200L, 3033600L, 3628800L
        };
        long maxKhz = perfStepsKhz[perfStepsKhz.length - 1];
        assertEquals(1900800L, RootThermalBalancer.nearestFreqKhz(perfStepsKhz, Math.round(maxKhz * 0.524)));
        assertEquals(1670400L, RootThermalBalancer.nearestFreqKhz(perfStepsKhz, Math.round(maxKhz * 0.460)));
    }

    @Test
    public void gpuDemandFloor_selectsModeCeilingsAndDirectJumpStep() {
        long[] adreno840Hz = {
                160_000_000L, 250_000_000L, 380_000_000L, 461_000_000L,
                578_000_000L, 646_000_000L, 726_000_000L, 826_000_000L,
                910_000_000L, 1_000_000_000L, 1_050_000_000L, 1_200_000_000L
        };
        long maxHz = adreno840Hz[adreno840Hz.length - 1];

        // Balanced mode (~70% ceiling -> 826 MHz)
        int balIdx = RootThermalBalancer.highestStepAtOrBelowHz(adreno840Hz, (long) (maxHz * 0.70));
        assertEquals(826_000_000L, adreno840Hz[balIdx]);

        // Max mode (~88% ceiling -> 1050 MHz)
        int maxIdx = RootThermalBalancer.highestStepAtOrBelowHz(adreno840Hz, (long) (maxHz * 0.88));
        assertEquals(1_050_000_000L, adreno840Hz[maxIdx]);

        // Direct jump from lazy 646 MHz skips straight to 726 MHz (instead of ramping from 160 MHz)
        int jumpIdx = RootThermalBalancer.nextStepAboveHz(adreno840Hz, 646_000_000L);
        assertEquals(726_000_000L, adreno840Hz[jumpIdx]);
    }
}
