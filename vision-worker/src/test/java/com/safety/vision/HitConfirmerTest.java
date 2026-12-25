package com.safety.vision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class HitConfirmerTest {

    @Test
    void confirmsAfterThreeHitsWithinWindow() {
        HitConfirmer confirmer = new HitConfirmer(5000, 3, 30000);
        assertFalse(confirmer.recordHit(0));
        assertFalse(confirmer.recordHit(1000));
        assertTrue(confirmer.recordHit(2000));
        assertEquals(2000L, confirmer.lastConfirmedAt());
        assertEquals(0, confirmer.hitsInWindow());
    }

    @Test
    void slidingWindowPrunesOldHits() {
        HitConfirmer confirmer = new HitConfirmer(5000, 3, 30000);
        assertFalse(confirmer.recordHit(0));
        assertFalse(confirmer.recordHit(3000));
        // Cutoff at 5001 - 5000 = 1, so the hit at 0 is pruned; two hits (3000, 5001) remain.
        assertFalse(confirmer.recordHit(5001));
        assertEquals(2, confirmer.hitsInWindow());
        // 6000 - 3000 = 3000 <= 5000, so 3000, 5001 and 6000 are all inside the window.
        assertTrue(confirmer.recordHit(6000));
        assertEquals(6000L, confirmer.lastConfirmedAt());
    }

    @Test
    void windowBoundaryIsInclusive() {
        HitConfirmer confirmer = new HitConfirmer(5000, 3, 30000);
        assertFalse(confirmer.recordHit(1000));
        assertFalse(confirmer.recordHit(3000));
        // 6000 - 1000 == 5000 -> still inside the window.
        assertTrue(confirmer.recordHit(6000));
    }

    @Test
    void hitsSpreadBeyondWindowDoNotConfirm() {
        HitConfirmer confirmer = new HitConfirmer(5000, 3, 30000);
        assertFalse(confirmer.recordHit(0));
        assertFalse(confirmer.recordHit(2500));
        assertFalse(confirmer.recordHit(5001)); // hit at 0 pruned (cutoff = 1)
        assertEquals(2, confirmer.hitsInWindow());
        assertNull(confirmer.lastConfirmedAt());
    }

    @Test
    void cooldownSuppressesRepeatedConfirmationAndIgnoresHits() {
        HitConfirmer confirmer = new HitConfirmer(5000, 3, 30000);
        assertFalse(confirmer.recordHit(1000));
        assertFalse(confirmer.recordHit(2000));
        assertTrue(confirmer.recordHit(3000));
        assertEquals(3000L, confirmer.lastConfirmedAt());

        // During cooldown every hit is ignored, even a long burst.
        for (long t = 3001; t < 33000; t += 500) {
            assertFalse(confirmer.recordHit(t), "should be suppressed at " + t);
            assertEquals(0, confirmer.hitsInWindow(), "hits during cooldown must not accumulate");
        }
        assertEquals(3000L, confirmer.lastConfirmedAt());
    }

    @Test
    void freshHitsRequiredAfterCooldownExpires() {
        HitConfirmer confirmer = new HitConfirmer(5000, 3, 30000);
        assertFalse(confirmer.recordHit(0));
        assertFalse(confirmer.recordHit(100));
        assertTrue(confirmer.recordHit(200)); // confirmed at 200

        // One hit exactly at cooldown boundary does not confirm.
        long afterCooldown = 200 + 30000;
        assertFalse(confirmer.recordHit(afterCooldown));
        // Cooldown is over; two more fresh hits inside the window confirm.
        assertFalse(confirmer.recordHit(afterCooldown + 1000));
        assertTrue(confirmer.recordHit(afterCooldown + 2000));
        assertEquals(afterCooldown + 2000, confirmer.lastConfirmedAt());
    }

    @Test
    void cooldownBoundaryAllowsConfirmationAtExactCooldown() {
        HitConfirmer confirmer = new HitConfirmer(5000, 3, 30000);
        assertFalse(confirmer.recordHit(0));
        assertFalse(confirmer.recordHit(0));
        assertTrue(confirmer.recordHit(0)); // confirmed at 0, cooldown 30000
        // now - lastConfirmedAt == 30000 is NOT < cooldown -> allowed.
        assertFalse(confirmer.recordHit(30000));
        assertFalse(confirmer.recordHit(30001));
        assertTrue(confirmer.recordHit(30002));
    }

    @Test
    void usesInjectedClockForNoArgRecordHit() {
        AtomicLong now = new AtomicLong(10_000L);
        HitConfirmer confirmer = new HitConfirmer(5000, 3, 30000, now::get);
        assertFalse(confirmer.recordHit());
        now.set(11_000L);
        assertFalse(confirmer.recordHit());
        now.set(12_000L);
        assertTrue(confirmer.recordHit());
        assertEquals(12_000L, confirmer.lastConfirmedAt());
    }

    @Test
    void hitsRequiredOneConfirmsImmediatelyAndRespectsCooldown() {
        HitConfirmer confirmer = new HitConfirmer(5000, 1, 1000);
        assertTrue(confirmer.recordHit(0));
        assertFalse(confirmer.recordHit(500));
        assertTrue(confirmer.recordHit(1000));
    }

    @Test
    void resetClearsWindowAndCooldown() {
        HitConfirmer confirmer = new HitConfirmer(5000, 3, 30000);
        assertFalse(confirmer.recordHit(0));
        assertFalse(confirmer.recordHit(100));
        assertTrue(confirmer.recordHit(200));
        confirmer.reset();
        assertNull(confirmer.lastConfirmedAt());
        assertFalse(confirmer.recordHit(300));
        assertFalse(confirmer.recordHit(400));
        assertTrue(confirmer.recordHit(500));
    }

    @Test
    void rejectsInvalidConstructorArguments() {
        assertThrows(IllegalArgumentException.class, () -> new HitConfirmer(0, 3, 30000));
        assertThrows(IllegalArgumentException.class, () -> new HitConfirmer(5000, 0, 30000));
        assertThrows(IllegalArgumentException.class, () -> new HitConfirmer(5000, 3, -1));
    }
}
