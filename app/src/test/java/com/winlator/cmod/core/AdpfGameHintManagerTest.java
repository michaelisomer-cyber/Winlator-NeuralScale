package com.winlator.cmod.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class AdpfGameHintManagerTest {

    @Test
    public void computeTargetDurationNs_mapsUncappedAndCappedTargets() {
        assertEquals(16_666_666L, AdpfGameHintManager.computeTargetDurationNs(0));
        assertEquals(16_666_666L, AdpfGameHintManager.computeTargetDurationNs(-1));
        assertEquals(33_333_333L, AdpfGameHintManager.computeTargetDurationNs(30));
        assertEquals(25_000_000L, AdpfGameHintManager.computeTargetDurationNs(40));
        assertEquals(16_666_666L, AdpfGameHintManager.computeTargetDurationNs(60));
        assertEquals(1_000_000_000L / 144, AdpfGameHintManager.computeTargetDurationNs(240));
        assertEquals(1_000_000_000L / 15, AdpfGameHintManager.computeTargetDurationNs(5));
    }

    @Test
    public void computeActualDurationNs_clampsValidFpsAndIgnoresInvalid() {
        assertEquals(0L, AdpfGameHintManager.computeActualDurationNs(0f));
        assertEquals(0L, AdpfGameHintManager.computeActualDurationNs(Float.NaN));
        assertEquals(25_000_000L, AdpfGameHintManager.computeActualDurationNs(40.0f));
        assertEquals(AdpfGameHintManager.MIN_WORK_DURATION_NS, AdpfGameHintManager.computeActualDurationNs(500.0f));
        assertEquals(AdpfGameHintManager.MAX_WORK_DURATION_NS, AdpfGameHintManager.computeActualDurationNs(2.0f));
    }
}
