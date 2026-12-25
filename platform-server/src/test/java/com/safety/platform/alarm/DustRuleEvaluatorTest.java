package com.safety.platform.alarm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DustRuleEvaluatorTest {
    private static final long COOLDOWN = 120_000L;

    @Test
    void belowThresholdResetsStreak() {
        var d = DustRuleEvaluator.evaluate(1, null, false, 149.99, 150, 2, 1000, COOLDOWN);
        assertEquals(0, d.streak());
        assertFalse(d.createAlarm());
    }

    @Test
    void exactlyThresholdCountsAsHigh() {
        var d = DustRuleEvaluator.evaluate(0, null, false, 150.0, 150, 2, 1000, COOLDOWN);
        assertEquals(1, d.streak());
        assertFalse(d.createAlarm());
    }

    @Test
    void twoConsecutiveHighSamplesCreateAlarmAndResetStreak() {
        var first = DustRuleEvaluator.evaluate(0, null, false, 180, 150, 2, 1000, COOLDOWN);
        assertEquals(1, first.streak());
        var second = DustRuleEvaluator.evaluate(first.streak(), null, false, 190, 150, 2, 2000, COOLDOWN);
        assertEquals(0, second.streak());
        assertTrue(second.createAlarm());
    }

    @Test
    void activeAlarmSuppressesAndResetsStreak() {
        var d = DustRuleEvaluator.evaluate(1, null, true, 500, 150, 2, 1000, COOLDOWN);
        assertEquals(0, d.streak());
        assertFalse(d.createAlarm());
    }

    @Test
    void cooldownIsMeasuredFromLastAlarmCreationAndIgnoresSamples() {
        long created = 10_000L;
        var blocked = DustRuleEvaluator.evaluate(1, created, false, 200, 150, 2, created + COOLDOWN - 1, COOLDOWN);
        assertEquals(0, blocked.streak());
        assertFalse(blocked.createAlarm());

        long afterCooldown = created + COOLDOWN;
        var fresh1 = DustRuleEvaluator.evaluate(0, created, false, 200, 150, 2, afterCooldown, COOLDOWN);
        assertEquals(1, fresh1.streak());
        assertFalse(fresh1.createAlarm());
        var fresh2 = DustRuleEvaluator.evaluate(1, created, false, 200, 150, 2, afterCooldown + 1000, COOLDOWN);
        assertTrue(fresh2.createAlarm());
    }

    @Test
    void afterCloseNeedsFreshSamples() {
        // Even long after creation, a single fresh high sample is not enough.
        var onlyOne = DustRuleEvaluator.evaluate(0, 0L, false, 200, 150, 2, 1_000_000L, COOLDOWN);
        assertEquals(1, onlyOne.streak());
        assertFalse(onlyOne.createAlarm());
    }
}
