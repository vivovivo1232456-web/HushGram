/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The springs the glass tab bar's capsule and bar move on: where they go, how they overshoot, and that they come to rest. */
public class GlassSpringsTest {
    /** Runs [spring] on for [seconds] in 120 Hz frames and returns the furthest it got past 0 toward [direction]. */
    private static float run(GlassSprings.Spring spring, float seconds) {
        float furthest = spring.value;
        for (float t = 0f; t < seconds; t += 1f / 120f) {
            spring.step(1f / 120f);
            furthest = Math.max(furthest, spring.value);
        }
        return furthest;
    }

    @Test
    public void aSpringGoesToItsTargetAndComesToRest() {
        GlassSprings.Spring spring = new GlassSprings.Spring(420f, 0.68f, 0.3f);
        spring.target = 100f;
        run(spring, 2f);
        assertEquals(100f, spring.value, 0f);
        assertEquals(0f, spring.velocity, 0f);
        assertTrue(spring.atRest());
    }

    @Test
    public void aCriticallyDampedSpringNeverPassesItsTarget() {
        GlassSprings.Spring spring = new GlassSprings.Spring(1000f, 1f, 0.3f);
        spring.target = 100f;
        assertTrue("never past 100", run(spring, 2f) <= 100.0001f);
    }

    @Test
    public void theCapsulesSpringGoesPastItsTabByAboutAnEighteenthAndComesBack() {
        GlassSprings.Spring spring = new GlassSprings.Spring(420f, 0.68f, 0.3f);
        spring.target = 100f;
        float furthest = run(spring, 2f);
        assertTrue("it passes: " + furthest, furthest > 103f);
        assertTrue("but only a little: " + furthest, furthest < 108f);
    }

    @Test
    public void aSpringTakesTheSameWhateverTheFrameRate() {
        GlassSprings.Spring slow = new GlassSprings.Spring(420f, 0.68f, 0.3f);
        GlassSprings.Spring fast = new GlassSprings.Spring(420f, 0.68f, 0.3f);
        slow.target = 100f;
        fast.target = 100f;
        for (int i = 0; i < 15; i++) slow.step(1f / 60f);
        for (int i = 0; i < 60; i++) fast.step(1f / 240f);
        assertEquals("a quarter of a second at either", fast.value, slow.value, 0.5f);
    }

    @Test
    public void aKickMovesASpringAtRestAndItSettlesBack() {
        GlassSprings.Spring spring = new GlassSprings.Spring(300f, 0.6f, 0.002f);
        spring.snap(1f);
        spring.kick(2.5f);
        assertFalse(spring.atRest());
        float furthest = run(spring, 3f);
        assertTrue(furthest > 1.05f);
        assertEquals(1f, spring.value, 0f);
    }

    @Test
    public void theFirstAimPutsTheCapsuleThereAndTheNextSendsItThere() {
        GlassSprings.Motion motion = new GlassSprings.Motion();
        assertFalse(motion.placed());
        motion.aim(120f);
        assertEquals("put there, not slid", 120f, motion.x.value, 0f);
        assertTrue(motion.placed());
        motion.aim(400f);
        assertEquals("still where it was", 120f, motion.x.value, 0f);
        assertEquals(400f, motion.x.target, 0f);
        assertTrue(motion.busy());
    }

    @Test
    public void theCapsuleStretchesWithItsSpeedAndGoesBackAtRest() {
        GlassSprings.Motion motion = new GlassSprings.Motion();
        motion.aim(100f);
        motion.aim(700f);
        float widest = 1f;
        for (int i = 0; i < 12; i++) {
            motion.step(1f / 120f, 1000f);
            widest = Math.max(widest, motion.width.value);
        }
        assertTrue("wider while it runs: " + widest, widest > 1.1f);
        assertTrue("never past the cap: " + widest, widest <= 1f + GlassSprings.STRETCH_MAX + 0.05f);
        for (int i = 0; i < 480; i++) motion.step(1f / 120f, 1000f);
        assertEquals("at rest it is as wide as it was", 1f, motion.width.value, 0f);
        assertEquals(700f, motion.x.value, 0f);
        assertFalse(motion.busy());
    }

    @Test
    public void aFingerHoldsTheBarOutAndLetGoItSettlesBack() {
        GlassSprings.Motion motion = new GlassSprings.Motion();
        motion.aim(100f);
        motion.grip(true, 0f);
        float most = 0f;
        for (int i = 0; i < 240; i++) {
            motion.step(1f / 120f, 1000f);
            most = Math.max(most, motion.hold.value);
        }
        assertEquals("held out all the way", 1f, motion.hold.value, 0.001f);
        assertTrue("it goes a little past on the way, as a bouncy spring does", most > 1f && most < 1.2f);
        motion.grip(false, 0f);
        for (int i = 0; i < 480; i++) motion.step(1f / 120f, 1000f);
        assertEquals(0f, motion.hold.value, 0f);
    }

    @Test
    public void aFingerPastTheCapsulesReachPushesTheBarAndTheBarComesBack() {
        GlassSprings.Motion motion = new GlassSprings.Motion();
        motion.aim(100f);
        motion.grip(true, 7f);
        for (int i = 0; i < 240; i++) motion.step(1f / 120f, 1000f);
        assertEquals(7f, motion.rubber.value, 0.01f);
        motion.grip(true, -7f);
        for (int i = 0; i < 240; i++) motion.step(1f / 120f, 1000f);
        assertEquals("and the other way", -7f, motion.rubber.value, 0.01f);
        motion.grip(false, 0f);
        for (int i = 0; i < 480; i++) motion.step(1f / 120f, 1000f);
        assertEquals(0f, motion.rubber.value, 0f);
    }

    @Test
    public void aLongFrameCountsAsNoMoreThanAThirtiethOfASecond() {
        GlassSprings.Motion held = new GlassSprings.Motion();
        GlassSprings.Motion cut = new GlassSprings.Motion();
        held.aim(0f);
        cut.aim(0f);
        held.aim(300f);
        cut.aim(300f);
        held.step(5f, 1000f);
        cut.step(GlassSprings.MAX_FRAME, 1000f);
        assertEquals(cut.x.value, held.x.value, 0.0001f);
    }

    @Test
    public void withAnimationsOffEverythingLandsAtOnce() {
        GlassSprings.Motion motion = new GlassSprings.Motion();
        motion.aim(100f);
        motion.aim(500f);
        motion.grip(true, 5f);
        motion.settle();
        assertEquals(500f, motion.x.value, 0f);
        assertEquals(1f, motion.hold.value, 0f);
        assertEquals(5f, motion.rubber.value, 0f);
        assertEquals(1f, motion.width.value, 0f);
    }

    @Test
    public void theRubberBandGivesLessAndLessAndNeverPassesItsLimit() {
        float near = GlassSprings.rubberBand(10f, 20f, 0.55f);
        float far = GlassSprings.rubberBand(100f, 20f, 0.55f);
        assertTrue("some, at first", near > 3f);
        assertTrue("more, farther", far > near);
        assertTrue("but less than the finger went, and never past the limit", far < 20f && near < 10f);
        assertEquals("the same the other way", -near, GlassSprings.rubberBand(-10f, 20f, 0.55f), 0.0001f);
        assertEquals("nothing for a hair", 0f, GlassSprings.rubberBand(0.2f, 20f, 0.55f), 0f);
        assertEquals("no limit, no pull", 0f, GlassSprings.rubberBand(50f, 0f, 0.55f), 0f);
    }

    @Test
    public void theCapsulesMiddleIsKeptBetweenTheEndsOfItsReach() {
        assertEquals(50f, GlassSprings.clamp(50f, 10f, 100f), 0f);
        assertEquals(10f, GlassSprings.clamp(-30f, 10f, 100f), 0f);
        assertEquals(100f, GlassSprings.clamp(900f, 10f, 100f), 0f);
        assertEquals("no room, halfway", 55f, GlassSprings.clamp(900f, 60f, 50f), 0f);
    }
}
