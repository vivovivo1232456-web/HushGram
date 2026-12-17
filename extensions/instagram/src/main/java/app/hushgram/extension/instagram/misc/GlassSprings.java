/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.misc;

/**
 * The springs the glass tab bar's capsule and bar move on, kept apart from any view so they can be run and tested on
 * their own. The set, and the numbers on it, are the ones the tab bar of southstar21's patch bundle uses in its
 * ordinary look: the capsule's middle is one spring that runs after a finger, or after the tab it belongs to, all the
 * time; its width is another that stretches with the capsule's speed; the whole bar swells on a third while a finger is
 * on it, and is pushed sideways on a fourth by a finger that goes past the end of what the capsule can reach.
 */
final class GlassSprings {
    private GlassSprings() {
    }

    /** The longest step, in seconds, the springs are worked in: a longer frame is cut into steps of this. */
    static final float STEP = 1f / 240f;
    /** The longest frame, in seconds, taken as one: a frame after a pause counts as this much and no more. */
    static final float MAX_FRAME = 1f / 30f;

    /**
     * A mass of one on a spring toward [target]: stiffness [stiffness], damped by [ratio] of what would stop it
     * from swinging at all (1 stops it just short of passing, below 1 it passes and comes back). At rest once it is
     * within [epsilon] of the target and slower than ten times that a second.
     */
    static final class Spring {
        float value;
        float target;
        float velocity;
        float stiffness;
        float damping;
        final float epsilon;

        Spring(float stiffness, float ratio, float epsilon) {
            this.epsilon = epsilon;
            tune(stiffness, ratio);
        }

        /** Changes the spring's stiffness and damping ratio, keeping where it is and how fast it goes. */
        void tune(float stiffness, float ratio) {
            this.stiffness = stiffness;
            this.damping = 2f * ratio * (float) Math.sqrt(stiffness);
        }

        /** Puts it at [at], still, and aimed there. */
        void snap(float at) {
            value = at;
            target = at;
            velocity = 0f;
        }

        /** Gives it a push of [by] a second more. */
        void kick(float by) {
            velocity += by;
        }

        boolean atRest() {
            return Math.abs(velocity) < epsilon * 10f && Math.abs(value - target) < epsilon;
        }

        /** Moves it on by [seconds], in steps of at most {@link #STEP}, and lands it on its target once it is at rest. */
        void step(float seconds) {
            float left = seconds;
            while (left > 0f) {
                float h = Math.min(left, STEP);
                velocity += (-stiffness * (value - target) - damping * velocity) * h;
                value += velocity * h;
                left -= h;
            }
            if (atRest()) {
                value = target;
                velocity = 0f;
            }
        }
    }

    /** How much wider than it is at rest the capsule can stretch, as a share of its width. */
    static final float STRETCH_MAX = 0.45f;
    /** The capsule's speed, in widths of the pill a second times this, at which it has stretched by one share. */
    static final float STRETCH_SPEED = 2.2f;

    /** What moves under a finger on the bar and back to its tab once it lets go. */
    static final class Motion {
        /** The capsule's middle, in px along the bar. */
        final Spring x = new Spring(420f, 0.68f, 0.3f);
        /** How wide the capsule is, as a share of its width at rest. */
        final Spring width = new Spring(520f, 0.75f, 0.002f);
        /** How much the bar is held out under a finger: 0 to 1, and a little past either way as it settles. */
        final Spring hold = new Spring(300f, 0.6f, 0.002f);
        /** How far the bar is pushed sideways by a finger past the capsule's reach, in px, signed. */
        final Spring rubber = new Spring(380f, 0.55f, 0.3f);
        private boolean placed;

        /** Whether the capsule has been put anywhere yet. */
        boolean placed() {
            return placed;
        }

        /** Puts the capsule's middle at [middle] and nowhere else on the way: the first frame, or a bar that was rebuilt. */
        void place(float middle) {
            x.snap(middle);
            width.snap(1f);
            placed = true;
        }

        /** Sends the capsule's middle toward [middle]; the first it is sent to, it is put at. */
        void aim(float middle) {
            if (!placed) place(middle);
            else x.target = middle;
        }

        /** Whether a finger holds the bar out, and how far past the capsule's reach it has pushed it, in px (signed). */
        void grip(boolean held, float pushed) {
            hold.target = held ? 1f : 0f;
            rubber.target = pushed;
        }

        /** Moves everything on by [seconds], with the pill [pillWidth] px wide for the stretch of the capsule. */
        void step(float seconds, float pillWidth) {
            float dt = Math.min(Math.max(0f, seconds), MAX_FRAME);
            x.step(dt);
            hold.step(dt);
            rubber.step(dt);
            width.target = 1f + Math.min(Math.abs(x.velocity) / (Math.max(1f, pillWidth) * STRETCH_SPEED), STRETCH_MAX);
            width.step(dt);
        }

        /** Puts everything on where it was sent at once, for a phone that has its animations off. */
        void settle() {
            x.snap(x.target);
            width.snap(1f);
            hold.snap(hold.target);
            rubber.snap(rubber.target);
        }

        /** Whether anything is still moving or has somewhere to go. */
        boolean busy() {
            return !x.atRest() || !width.atRest() || !hold.atRest() || !rubber.atRest();
        }

        /** Everything back as it was before the first frame. */
        void reset() {
            placed = false;
            x.snap(0f);
            width.snap(1f);
            hold.snap(0f);
            rubber.snap(0f);
        }
    }

    /**
     * How far a finger [overdrag] px past where the capsule can go pushes the bar, in px, never past [limit]: the
     * rubber band that gives nearly as far as the finger goes at first and then ever less. [give] is how hard it is to
     * pull, as in {@link GlassTabBar#EDGE_PULL_RUBBER}.
     */
    static float rubberBand(float overdrag, float limit, float give) {
        if (limit <= 0f) return 0f;
        float distance = Math.abs(overdrag);
        if (distance < 0.5f) return 0f;
        float pulled = limit * (1f - 1f / (1f + give * distance / limit));
        return overdrag < 0f ? -pulled : pulled;
    }

    /** The way the capsule's middle is kept between [min] and [max]; with no room it sits halfway. */
    static float clamp(float middle, float min, float max) {
        if (max <= min) return (min + max) / 2f;
        return Math.max(min, Math.min(max, middle));
    }
}
