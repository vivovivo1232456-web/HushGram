/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 *
 * The bar's numbers and the shadow's come from COUI-Kit by ItosEO
 * (https://github.com/ItosEO/COUI-Kit, commit a57f766): navigation/CouiNavigationBarDefaults.kt,
 * effect/CouiShadowGeometry.kt and effect/CouiShadowShader.kt, whose shadow math follows Skia
 * (Copyright 2016 Google Inc. and 2017 Google LLC, BSD-3-Clause, reproduced in NOTICE).
 */
package app.hushgram.extension.instagram.misc;

import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import app.hushgram.extension.instagram.settings.FamilyNames;
import app.hushgram.extension.shared.diagnostics.HookStatus;

/**
 * The ColorOS 17 floating bar as drawn behind Instagram's tabs: a fully round pill of frosted glass (Android 14 and
 * later, with the blur on), or a solid one with a thin rim, a soft shadow and halo under it, and the light that
 * follows a finger. The glass is a render node of its own over what the glass tab bar records under the bar.
 */
final class CouiBar {
    /**
     * The bar's size, as COUI's floating bottom bar: 56 dp tall, items at most 70 dp with 8 dp between them,
     * 12 dp in from its ends.
     */
    static final int HEIGHT_DP = 56;
    static final int ITEM_DP = 70;
    static final int MIN_ITEM_DP = 48;
    static final int SPACE_DP = 8;
    static final int PADDING_DP = 12;
    /** At least this much of the screen is left at each side of the pill, and this much under it. */
    static final int SIDE_DP = 16;
    static final int GAP_DP = 8;
    /** An icon's strength, of 255, on the tab you're on and on the others. */
    static final int ON_ALPHA = 230;
    static final int OFF_ALPHA = 184;
    /** How far round the pill what's under the bar is recorded for the glass, so it can move and stretch over it. */
    static final int REACH_DP = 40;
    /** ColorOS's light tick (OplusHapticFeedback's constant); a phone that doesn't know it answers false. */
    static final int COLOR_OS_TICK = 302;

    private static final int LIGHT = 0xfffafafa;
    private static final int DARK = 0xff1e1e1e;

    /** A soft shadow with the falloff Android uses for rounded boxes, nothing under the pill. */
    private static final String SHADE_AGSL =
            "uniform float2 lo;\n"
            + "uniform float2 hi;\n"
            + "uniform float corner;\n"
            + "uniform float blur;\n"
            + "uniform float2 plo;\n"
            + "uniform float2 phi;\n"
            + "uniform float pcorner;\n"
            + "uniform float strength;\n"
            + "float box(float2 p, float2 a, float2 b, float r) {\n"
            + "  float2 h = (b - a) * 0.5;\n"
            + "  float2 q = abs(p - a - h) - h + r;\n"
            + "  return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - r;\n"
            + "}\n"
            + "half4 main(float2 p) {\n"
            + "  float f = 1.0 - clamp((blur - box(p, lo, hi, corner)) / (2.0 * blur), 0.0, 1.0);\n"
            + "  float a = strength * max(exp(-4.0 * f * f) - 0.018, 0.0);\n"
            + "  if (a > 0.0) {\n"
            + "    a += (fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453) - 0.5) / 255.0;\n"
            + "  }\n"
            + "  a = clamp(a, 0.0, 1.0) * clamp(box(p, plo, phi, pcorner) + 0.5, 0.0, 1.0);\n"
            + "  return half4(0.0, 0.0, 0.0, a);\n"
            + "}\n";

    /**
     * A white point light held 200px above the pill, with the numbers ColorOS uses for it (ambient 0.4, diffuse 0.4,
     * a touch of grain).
     */
    private static final String LIGHT_AGSL =
            "uniform float2 light;\n"
            + "uniform float radius;\n"
            + "uniform float height;\n"
            + "uniform float intensity;\n"
            + "half4 main(float2 p) {\n"
            + "  float3 to = float3(p - light, height);\n"
            + "  float d = length(to);\n"
            + "  if (d >= radius) {\n"
            + "    return half4(0.0);\n"
            + "  }\n"
            + "  float lit = (0.4 + 0.4 * max(height / d, 0.0)) * (1.0 - smoothstep(0.0, 1.0, d / radius))\n"
            + "      * 1.5 * intensity;\n"
            + "  float a = clamp(lit, 0.0, 1.0);\n"
            + "  float n = fract(sin(dot(p * 0.0009259, float2(12.9898, 78.233))) * 43758.5453);\n"
            + "  n = clamp((n - 0.5) * 0.08 + 0.5, 0.0, 1.0);\n"
            + "  float soft;\n"
            + "  if (n <= 0.5) {\n"
            + "    soft = a - (1.0 - 2.0 * n) * a * (1.0 - a);\n"
            + "  } else {\n"
            + "    float g = a <= 0.25 ? ((16.0 * a - 12.0) * a + 4.0) * a : sqrt(a);\n"
            + "    soft = a + (2.0 * n - 1.0) * (g - a);\n"
            + "  }\n"
            + "  float c = min(a + abs(soft - a), 1.0);\n"
            + "  return half4(half3(c), half(a));\n"
            + "}\n";

    /**
     * How far in from each side of a bar {@code width} px wide the pill sits for {@code tabs} tabs: COUI's width for
     * them, centred, with at least {@link #SIDE_DP} left at each side.
     */
    static int outerPx(int width, int tabs, float density) {
        int side = px(density, SIDE_DP);
        if (tabs <= 0) return side;
        int wide = tabs * px(density, ITEM_DP) + (tabs - 1) * px(density, SPACE_DP) + 2 * px(density, PADDING_DP);
        wide = Math.min(wide, width - 2 * side);
        return Math.max(side, (width - wide) / 2);
    }

    private static int px(float density, int dp) {
        return Math.round(dp * density);
    }

    private final View bar;
    private final float density;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF edge = new RectF();
    /** The pill at rest, in the bar's pixels. */
    private final RectF pill = new RectF();
    @Nullable private LinearGradient rimShade;
    private float rimTop = Float.NaN, rimMiddle = Float.NaN;
    private boolean rimDark;

    /** The pill as it is this frame, with its movement in it: its middle, half its size at rest, and its scale. */
    private float cx, cy, halfW, halfH, sx = 1f, sy = 1f;
    private boolean dark;
    private int ground;

    @Nullable private RuntimeShader shade;
    @Nullable private RuntimeShader spot;
    private boolean shadeBroken, lightBroken, glassBroken;

    @Nullable private CouiGlass glass;
    @Nullable private RenderNode node;
    /** The capsule in the glass's node ({@link CouiGlass#effect}), and what the node's effect was made for. */
    private final float[] ball = new float[8];
    private final float[] built = new float[11];
    private final int[] at = new int[2];
    /** What the glass shows: what the bar recorded under itself, and where that goes in the bar's pixels. */
    @Nullable private RenderNode content;
    private float contentLeft, contentTop, contentScale = 1f;

    CouiBar(View bar, float density) {
        this.bar = bar;
        this.density = density;
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1f, Math.round(density * 0.75f)));
    }

    /**
     * Draws the bar for the pill at {@code rest} in the bar's pixels, moved as {@code motion} has it. The glass shows
     * {@code under}, drawn at ({@code underLeft}, {@code underTop}) and {@code underScale} times its size, over
     * {@code ground}; with no {@code under} the pill is solid.
     */
    void draw(Canvas canvas, RectF rest, boolean dark, int ground, @Nullable RenderNode under, float underLeft,
            float underTop, float underScale, @Nullable CouiMotion motion) {
        pill.set(rest);
        if (pill.isEmpty()) return;
        this.dark = dark;
        this.ground = ground;
        content = under;
        contentLeft = underLeft;
        contentTop = underTop;
        contentScale = underScale;
        float tx = motion == null ? 0f : motion.tx;
        float ty = motion == null ? 0f : motion.ty;
        sx = motion == null ? 1f : motion.sx;
        sy = motion == null ? 1f : motion.sy;
        halfW = pill.width() / 2f;
        halfH = pill.height() / 2f;
        cx = pill.centerX() + tx;
        cy = pill.centerY() + ty;

        boolean frosted = under != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                && canvas.isHardwareAccelerated() && !glassBroken && record();
        under(canvas);
        if (frosted) canvas.drawRenderNode(node);

        int saved = canvas.save();
        canvas.translate(tx, ty);
        canvas.scale(sx, sy, pill.centerX(), pill.centerY());
        float radius = Math.min(halfW, halfH);
        if (!frosted) {
            fill.setColor(dark ? DARK : LIGHT);
            canvas.drawRoundRect(pill, radius, radius, fill);
        }
        if (motion != null && motion.light > 0.002f && !lightBroken && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && canvas.isHardwareAccelerated()) {
            try {
                light(canvas, radius, motion);
            } catch (Throwable failure) {
                lightBroken = true;
                failed("ColorOS light", failure);
            }
        }
        // The glass draws its own edge; the solid pill gets a rim, brightest at its top and bottom.
        if (!frosted) rim(canvas, radius);
        canvas.restoreToCount(saved);
    }

    /** What is under the bar was recorded again, maybe somewhere else: the glass records it again too. */
    void refresh(@Nullable RenderNode under, float underLeft, float underTop) {
        if (content == null || under == null) return;
        content = under;
        contentLeft = underLeft;
        contentTop = underTop;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && node != null && !glassBroken
                && !pill.isEmpty()) {
            record();
        }
    }

    /** Lets go of the glass's recording. */
    void discard() {
        content = null;
        if (node != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) node.discardDisplayList();
    }

    /** Records what the glass shows into its node, at the pill's place now. Says whether it has something to show. */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private boolean record() {
        RenderNode under = content;
        if (under == null || !under.hasDisplayList()) return false;
        try {
            if (glass == null) {
                glass = new CouiGlass(density);
                node = new RenderNode("hushgram-coui-glass");
            }
            RenderNode into = node;
            // the patch: the capsule plus a margin, kept inside the window
            float marginX = (int) (4f * density + 0.5f) + 51f;
            float marginY = 11f;
            bar.getLocationInWindow(at);
            View root = bar.getRootView();
            int left = Math.max(floor(cx - (halfW + marginX) * sx), -at[0]);
            int top = Math.max(floor(cy - (halfH + marginY) * sy), -at[1]);
            int right = Math.min(ceil(cx + (halfW + marginX) * sx), root.getWidth() - at[0]);
            int bottom = Math.min(ceil(cy + (halfH + marginY) * sy), root.getHeight() - at[1]);
            if (right <= left || bottom <= top) return false;
            int width = right - left;
            int height = bottom - top;

            ball[0] = cx - left;
            ball[1] = height - (cy - top);
            ball[2] = halfW;
            ball[3] = halfH;
            ball[4] = Math.min(halfW, halfH);
            ball[5] = 1f;
            ball[6] = 1f / sx;
            ball[7] = 1f / sy;
            if (changed(left, top, width, height)) {
                into.setPosition(left, top, right, bottom);
                into.setRenderEffect(glass.effect(ball, width, height, dark));
            }

            Canvas canvas = into.beginRecording(width, height);
            try {
                canvas.drawColor(ground);
                int saved = canvas.save();
                canvas.translate(contentLeft - left, contentTop - top);
                canvas.scale(contentScale, contentScale);
                canvas.drawRenderNode(under);
                canvas.restoreToCount(saved);
                canvas.translate(-left, -top);
                under(canvas);     // the glass also shows the halo and shadow it sits on
            } finally {
                into.endRecording();
            }
            return true;
        } catch (Throwable failure) {
            glassBroken = true;
            failed("ColorOS glass", failure);
            return false;
        }
    }

    private boolean changed(float left, float top, float width, float height) {
        float[] now = {left, top, width, height, ball[0], ball[1], ball[2], ball[3], ball[6], ball[7], dark ? 2f : 1f};
        boolean changed = false;
        for (int i = 0; i < now.length; i++) {
            if (built[i] != now[i]) {
                built[i] = now[i];
                changed = true;
            }
        }
        return changed;
    }

    /** The shadow and the halo, in the bar's own pixels, under the pill. */
    private void under(Canvas canvas) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canvas.isHardwareAccelerated() && !shadeBroken) {
            try {
                shadow(canvas);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && glass != null) {
                    glass.halo(canvas, cx, cy, halfW, halfH, sx, sy, dark);
                }
                return;
            } catch (Throwable failure) {
                shadeBroken = true;
                failed("ColorOS shadow", failure);
            }
        }
        if (!dark) plainShadow(canvas);
    }

    /** ColorOS's bar shadow: 24dp up, lit by a wide light 320dp above the screen's top. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private void shadow(Canvas canvas) {
        if (shade == null) shade = new RuntimeShader(SHADE_AGSL);
        float elevation = (int) (24f * density + 0.5f);
        float lightY = -(int) (320f * density + 0.5f);
        float lightRadius = (int) (1600f * density + 0.5f);
        DisplayMetrics screen = bar.getResources().getDisplayMetrics();
        float lightZ = 500f * density
                * (2f + Math.min(screen.widthPixels, screen.heightPixels) / (450f * density)) / 3f;
        float ratio = Math.min(0.95f, Math.max(0f, elevation / (lightZ - elevation)));
        float scale = Math.min(1.95f, Math.max(1f, lightZ / (lightZ - elevation)));
        float blur = lightRadius * ratio;

        float pillLeft = cx - halfW * sx;
        float pillTop = cy - halfH * sy;
        float left = pillLeft - ratio * sx * halfW;
        float top = pillTop - ratio * sy * lightY;
        float right = left + 2f * halfW * sx * scale;
        float bottom = top + 2f * halfH * sy * scale;
        float corner = Math.min(halfW * sx, halfH * sy);

        shade.setFloatUniform("lo", left, top);
        shade.setFloatUniform("hi", right, bottom);
        shade.setFloatUniform("corner", corner * scale);
        shade.setFloatUniform("blur", blur);
        shade.setFloatUniform("plo", pillLeft, pillTop);
        shade.setFloatUniform("phi", cx + halfW * sx, cy + halfH * sy);
        shade.setFloatUniform("pcorner", corner);
        shade.setFloatUniform("strength", 45f / 255f);
        shadePaint.setShader(shade);
        canvas.drawRect(left - blur, top - blur, right + blur, bottom + blur, shadePaint);
    }

    /** A soft shadow for phones without the shader, under light glass, which has nothing else to stand out against. */
    private void plainShadow(Canvas canvas) {
        float radius = Math.min(halfW * sx, halfH * sy);
        fill.setColor(0x06000000);
        for (int i = 6; i >= 1; i--) {
            float spread = i * density * 0.8f;
            edge.set(cx - halfW * sx - spread, cy - halfH * sy - spread / 3f + density,
                    cx + halfW * sx + spread, cy + halfH * sy + spread);
            canvas.drawRoundRect(edge, radius + spread, radius + spread, fill);
        }
    }

    /** The light under the finger, brightest where it is, spreading out as it fades once the finger lifts. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private void light(Canvas canvas, float radius, CouiMotion motion) {
        if (spot == null) spot = new RuntimeShader(LIGHT_AGSL);
        float unit = density / 3f;
        float amount = motion.light;
        float reach = 100f + 400f * amount;
        if (motion.releasing) reach += (1f - amount) * 1000f;
        spot.setFloatUniform("light", pill.left + motion.lightX * pill.width(), pill.top + motion.lightY * pill.height());
        spot.setFloatUniform("radius", reach * unit);
        spot.setFloatUniform("height", 200f * unit);
        spot.setFloatUniform("intensity", (dark ? 0.15f : 1f) * amount);
        lightPaint.setShader(spot);
        lightPaint.setBlendMode(dark ? BlendMode.PLUS : BlendMode.OVERLAY);
        canvas.drawRoundRect(pill, radius, radius, lightPaint);
    }

    private void rim(Canvas canvas, float radius) {
        float middle = pill.centerY();
        if (rimShade == null || pill.top != rimTop || middle != rimMiddle || dark != rimDark) {
            rimTop = pill.top;
            rimMiddle = middle;
            rimDark = dark;
            rimShade = new LinearGradient(0f, rimTop, 0f, rimMiddle, dark ? 0x40ffffff : 0x14000000,
                    dark ? 0x0cffffff : 0x0a000000, Shader.TileMode.MIRROR);
            rim.setShader(rimShade);
        }
        float half = rim.getStrokeWidth() / 2f;
        edge.set(pill.left + half, pill.top + half, pill.right - half, pill.bottom - half);
        canvas.drawRoundRect(edge, radius - half, radius - half, rim);
    }

    private static void failed(String what, Throwable failure) {
        HookStatus.threw(FamilyNames.GLASS_TAB_BAR, what, failure);
        GlassTabBar.diagnose(what + " failed", failure);
    }

    private static int floor(float value) {
        return (int) Math.floor(value);
    }

    private static int ceil(float value) {
        return (int) Math.ceil(value);
    }
}
