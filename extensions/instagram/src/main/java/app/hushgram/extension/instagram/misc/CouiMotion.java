/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.misc;

import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.PathInterpolator;

/**
 * ColorOS 17's touch movement, after ColorOS Clock 17.9.14, for the floating bar and for buttons: the piece shrinks a
 * little when pressed, follows the finger with rubber-band resistance, stretches along the drag and springs back, while
 * a soft light stays under the finger. It works out the numbers only, a frame at a time on the view's animation clock,
 * and tells {@code onFrame}; the glass tab bar and {@link CouiButtons} put them on what they draw.
 */
final class CouiMotion implements Runnable {
    private final View bar;
    private final Runnable onFrame;
    private final float density;

    private final Spring moveX = new Spring(0f, 0.3f);
    private final Spring moveY = new Spring(0f, 0.3f);
    private final Spring stretchX = new Spring(1f, 0.0005f);
    private final Spring stretchY = new Spring(1f, 0.0005f);
    private final Spring press = new Spring(1f, 0.0005f);
    private final Spring spotX = new Spring(0.5f, 0.002f);
    private final Spring spotY = new Spring(0.5f, 0.002f);
    private final Spring lit = new Spring(0f, 0.002f);

    /** How far the pill is moved, in px, and how it is scaled about its middle. */
    float tx;
    float ty;
    float sx = 1f;
    float sy = 1f;
    /** Where the finger's light sits on the pill, 0 to 1 across and down, and how strong it is, 0 to 1. */
    float lightX = 0.5f;
    float lightY = 0.5f;
    float light;
    /** Whether the finger has left, so the light spreads out as it fades. */
    boolean releasing;

    private boolean running;
    private long last;
    /** The pill as the finger came down on it, in the bar's pixels. */
    private final RectF pill = new RectF(0f, 0f, 1f, 1f);
    private boolean down;
    private float downX, downY;
    private float atX, atY;
    /** Two recent places of the finger and when, for its speed as it lifts. */
    private float oldX, oldY;
    private long oldTime;
    private float midX, midY;
    private long midTime;

    CouiMotion(View bar, float density, Runnable onFrame) {
        this.bar = bar;
        this.density = density;
        this.onFrame = onFrame;
    }

    /** Whether a finger is down on the pill. */
    boolean isDown() {
        return down;
    }

    /** Whether a finger is down or the pill is still springing back. */
    boolean isMoving() {
        return down || running;
    }

    /** A finger came down at ({@code x}, {@code y}) on the pill {@code on}, in the bar's pixels. */
    void down(float x, float y, RectF on, long time) {
        down = true;
        pill.set(on);
        downX = x;
        downY = y;
        atX = x;
        atY = y;
        oldX = x;
        oldY = y;
        oldTime = time;
        midX = x;
        midY = y;
        midTime = time;
        float gx = (x - pill.left) / Math.max(1f, pill.width());
        float gy = (y - pill.top) / Math.max(1f, pill.height());
        press.to(pressScale(), wide() ? 0.3f : 0.25f, 0f);
        if (lit.x < 0.01f) {
            spotX.jump(gx);
            spotY.jump(gy);
        } else {
            spotX.to(gx, 0.35f, 0.15f);
            spotY.to(gy, 0.35f, 0.15f);
        }
        lit.to(1f, 0.15f, 0f);
        releasing = false;
        start();
    }

    /** The finger that came down is now at ({@code x}, {@code y}). */
    void move(float x, float y, long time) {
        if (!down) return;
        atX = x;
        atY = y;
        if (time - midTime > 40) {
            oldX = midX;
            oldY = midY;
            oldTime = midTime;
            midX = x;
            midY = y;
            midTime = time;
        }
        float dx = x - downX;
        float dy = y - downY;
        spotX.to((x - pill.left) / Math.max(1f, pill.width()), 0.35f, 0.15f);
        spotY.to((y - pill.top) / Math.max(1f, pill.height()), 0.35f, 0.15f);

        float limit = 28f * density;
        moveX.to(rubber(dx, 0.05f, limit), 0.15f, 0.15f);
        moveY.to(rubber(dy, 0.05f, limit), 0.15f, 0.15f);

        // stretches along the drag and thins across it, keeping the same area
        float reach = 150f * density;
        float ax = Math.abs(dx);
        float ay = Math.abs(dy);
        float scale = 1f;
        if (ax + ay > 0f) {
            float most = maxScale() - 1f;
            float along = 1f + most * (rubber(ax, 0.55f, reach) / reach);
            float across = 1f + most * (rubber(ay, 0.55f, reach) / reach);
            float wx = ax / (ax + ay);
            float wy = ay / (ax + ay);
            float power = wx * (float) Math.log(along) - wy * (float) Math.log(across);
            scale = (float) Math.exp(power);
        }
        stretchX.to(scale, 0.15f, 0.15f);
        stretchY.to(1f / scale, 0.15f, 0.15f);
        start();
    }

    /** The finger lifted, or the system took the gesture away. */
    void up(long time) {
        if (!down) return;
        down = false;
        float seconds = (time - oldTime) / 1000f;
        float speed = seconds > 0f ? Math.max(Math.abs(atX - oldX), Math.abs(atY - oldY)) / seconds : 0f;
        // bouncier after a flick, as in COUI
        float bounce = Math.min(0.85f, Math.max(0.65f, speed / density / 1000f));
        float response = releaseResponse();
        moveX.to(0f, response, bounce);
        moveY.to(0f, response, bounce);
        stretchX.to(1f, response, bounce);
        stretchY.to(1f, response, bounce);
        press.to(1f, 0.5f, wide() ? 0.5f : 0.6f);
        lit.to(0f, 0.4f, 0f);
        releasing = true;
        start();
    }

    /** Puts everything at rest at once, as the bar leaves the window. */
    void stop() {
        down = false;
        running = false;
        bar.removeCallbacks(this);
        moveX.jump(0f);
        moveY.jump(0f);
        stretchX.jump(1f);
        stretchY.jump(1f);
        press.jump(1f);
        lit.jump(0f);
        publish();
    }

    private void start() {
        if (!running) {
            running = true;
            last = SystemClock.uptimeMillis();
            bar.postOnAnimation(this);
        }
    }

    @Override
    public void run() {
        if (!running) return;
        long now = SystemClock.uptimeMillis();
        float dt = Math.max(0f, Math.min((now - last) / 1000f, 0.034f));
        last = now;
        boolean more = step(dt);
        running = more;
        onFrame.run();
        if (more) bar.postOnAnimation(this);
    }

    /** Moves every spring on by {@code dt} seconds and says whether any is still moving. */
    boolean step(float dt) {
        boolean more = moveX.step(dt);
        more |= moveY.step(dt);
        more |= stretchX.step(dt);
        more |= stretchY.step(dt);
        more |= press.step(dt);
        more |= spotX.step(dt);
        more |= spotY.step(dt);
        more |= lit.step(dt);
        publish();
        return more;
    }

    private void publish() {
        tx = moveX.x;
        ty = moveY.x;
        sx = press.x * stretchX.x;
        sy = press.x * stretchY.x;
        lightX = spotX.x;
        lightY = spotY.x;
        light = Math.max(0f, Math.min(1f, lit.x));
    }

    /** COUI's limit on stretching: the bigger the view, the less it stretches. */
    private float maxScale() {
        float width = Math.max(1f, pill.width());
        float height = Math.max(1f, pill.height());
        float area = width * height;
        if (area <= 38416f) return 1.2f;
        float aspect = Math.max(width, height) / Math.min(width, height);
        float t = 0.35f * (float) Math.log(area / 38416f) + 0.015f * (aspect - 1f);
        return Math.max(1.03f, (1.2f - 1.03f) * (1f - Math.min(1f, t)) + 1.03f);
    }

    /** More than twice as long as it is high, which COUI presses a little more gently. */
    private boolean wide() {
        float width = Math.max(1f, pill.width());
        float height = Math.max(1f, pill.height());
        return Math.max(width, height) / Math.min(width, height) > 2f;
    }

    /** COUI springs back a little quicker from a small piece: 0.42s under 56dp square, 0.45s from 100dp. */
    private float releaseResponse() {
        float small = 56f * density;
        float big = 100f * density;
        float area = (pill.width() * pill.height() - small * small) / (big * big - small * small);
        float t = Math.max(0f, Math.min(1f, area));
        if (t <= 0f) return 0.42f;
        if (t >= 1f) return 0.45f;
        return 0.42f + 0.03f * new PathInterpolator(0.55026454f, 0f, 0.8915344f, 0.18783069f).getInterpolation(t);
    }

    /** COUI's shrink on press: about 0.965 for a bar of this shape, 0.89 for a 40dp button. */
    private float pressScale() {
        float width = Math.max(1f, pill.width());
        float height = Math.max(1f, pill.height());
        float small = 20f * density;
        float big = 150f * density;
        float area = (width * height - small * small) / (big * big - small * small);
        float size = 0.85f + 0.12f * ease(area);
        float aspect = Math.max(width, height) / Math.min(width, height);
        if (aspect <= 2f) return size;
        float shape = 0.85f + 0.15f * ease((aspect - 2f) / 13f);
        return Math.max(0.4f, Math.min(1f, (size + shape) / 2f));
    }

    /** PathInterpolator(0, 0, 0, 1) */
    private static float ease(float x) {
        float t = (float) Math.cbrt(Math.max(0f, Math.min(1f, x)));
        return t * t * (3f - 2f * t);
    }

    /** Follows x at first, then resists, never passing limit. */
    static float rubber(float x, float k, float limit) {
        float a = Math.abs(x) * k / limit;
        float r = (1f - 1f / (a + 1f)) * limit;
        return x < 0f ? -r : r;
    }

    /** A spring described as ColorOS does: response (seconds per swing) and bounce (0 none). */
    static final class Spring {
        float x;
        float target;
        float v;
        private float stiffness;
        private float damping;
        private final float rest;

        Spring(float value, float rest) {
            this.x = value;
            this.target = value;
            this.rest = rest;
            tune(0.3f, 0f);
        }

        private void tune(float response, float bounce) {
            float omega = 6.2831855f / response;
            stiffness = omega * omega;
            damping = 2f * (1f - bounce) * omega;
        }

        void to(float value, float response, float bounce) {
            target = value;
            tune(response, bounce);
        }

        void jump(float value) {
            x = value;
            target = value;
            v = 0f;
        }

        /** Advances by dt seconds; false once it has come to rest. */
        boolean step(float dt) {
            if (x == target && v == 0f) return false;
            while (dt > 0f) {
                float h = dt < 0.004f ? dt : 0.004f;
                v += (stiffness * (target - x) - damping * v) * h;
                x += v * h;
                dt -= h;
            }
            if (Math.abs(target - x) < rest && Math.abs(v) < rest * 10f) {
                x = target;
                v = 0f;
                return false;
            }
            return true;
        }
    }
}
