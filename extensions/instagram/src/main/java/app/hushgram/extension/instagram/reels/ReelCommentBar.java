/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.reels;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import app.hushgram.extension.instagram.settings.FamilyNames;
import app.hushgram.extension.instagram.settings.Settings;
import app.hushgram.extension.shared.Utils;
import app.hushgram.extension.shared.diagnostics.HookStatus;

/**
 * The Add comment bar under a reel, as liquid glass over the reel running on behind it.
 *
 * <p>Instagram 454 lays the bar out in a footer under the Reels viewer, which stops above it, and paints
 * the footer black ({@code comment_composer_inner_layout}, {@link BurnInGuard}, #648). So the bar was a dark
 * pill on a black band, with nothing behind it to look like glass. The reel under the viewer's edge already
 * runs on blurred where the tab bar is, drawn from the video itself every frame ({@link ReelBlurBars#drawStrip}),
 * and this gives the footer the same: its background is that strip, with the black it covered as what shows
 * until the strip has a frame. The pill's own dark fill is taken off and a glass one ({@link GlassPill}) is
 * put on it, nearly clear in the middle with a lit rim, so what shows through it is the live blur.
 *
 * <p>The viewer a video on the feed opens is laid out the other way: its pager is as tall as the window, the video
 * sits in its page with bars above and below, and the footer lies over the page's foot. The bar there has the
 * footer run on from the picture's bottom edge, drawn from the video itself every frame
 * ({@link ReelBlurBars#drawBeside}), and is found by its words, Add comment, where it has no id to be found by.
 *
 * <p>It runs from {@link ReelBlurBars}'s look at its pager, about once a second while the viewer is in
 * front, and puts everything back when the pager leaves the front, the glass tab bar is turned off, or the
 * bar goes. A footer is only taken when it sits under the pager or over its last third, full width and no
 * taller than a third of the screen, so a layout that isn't what this expects is left as Instagram has it.
 * Main thread. Every failure leaves Instagram's own bar.
 */
final class ReelCommentBar {
    /** Instagram 454's Add comment bar, in the footer under a reel. */
    static final String COMPOSER = "comment_composer_inner_layout";
    /** The black bar with the comment box under a reel opened from the feed, which holds the Add comment bar. */
    static final String FOOTER = "clips_footer_mask_container";
    /** The step a failure putting glass on the bar is reported under. */
    static final String DRESS = "put glass on the Add comment bar";
    /** Counted each time the bar was given glass over the strip. */
    static final String DRESSED = "put glass on the Add comment bar under a reel";

    /** The composer's id, looked up once, or -1 before that. Tests set their own, since a test app has none of Instagram's. */
    static volatile int composerId = -1;
    /** The footer's id, resolved once, or -1 before that. Set by tests. */
    static volatile int footerId = -1;

    /** How much of the window's width a footer spans, at least. */
    static final float FOOTER_WIDTH = 0.9f;
    /** How much of the window's height a footer is, at most. */
    static final float FOOTER_HEIGHT = 0.3f;
    /** How far above the pager's bottom a footer may start, in dp. */
    static final float FOOTER_SLACK_DP = 4f;
    /** How far down the pager a footer laid over its foot may start, as a share of the pager's height, at least. */
    static final float FOOTER_OVER = 0.7f;
    /** What the Add comment bar says when it has no id to be found by. */
    static final String COMPOSER_TEXT = "Add comment";
    /** How much of the bar a view has to cover to be its pill, at least. */
    static final float PILL_SHARE = 0.6f;
    /** How deep under the bar the pill is looked for. */
    static final int PILL_DEPTH = 3;
    /** The most views looked at in one pass, so a strange tree can't make a long one. */
    static final int MAX_VIEWS = 4000;

    /** What was put on each bar, by the bar. Weak: a bar Instagram lets go of takes its record with it. */
    private static final Map<View, Dressing> DRESSINGS = new WeakHashMap<>();

    private ReelCommentBar() {
    }

    /** Whether the bar gets glass: with the liquid glass tab bar on, the look it asks for. */
    static boolean wanted() {
        return Utils.settingsReady() && Settings.GLASS_TAB_BAR.get();
    }

    /**
     * Gives the Add comment bar under [pager] glass over the strip, or puts it back with the glass off, and says
     * whether a footer under the pager now shows the strip, so the strip is wanted whatever else is. Never throws.
     */
    static boolean dress(ViewGroup pager) {
        try {
            if (!wanted()) {
                undress(pager);
                return false;
            }
            List<View> found = composersUnder(pager, composerId(pager.getContext()));
            for (Map.Entry<View, Dressing> entry : new ArrayList<>(DRESSINGS.entrySet())) {
                View composer = entry.getKey();
                if (composer == null || entry.getValue().pager.get() != pager || found.contains(composer)) continue;
                release(composer);
            }
            boolean any = false;
            for (View composer : found) {
                if (dressOne(pager, composer)) any = true;
            }
            return any;
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.REEL_BLUR_BARS, DRESS, failure);
            return false;
        }
    }

    /** Has every footer wearing the strip drawn again, so it shows the video's newest frame. */
    static void invalidate() {
        for (Dressing dressing : new ArrayList<>(DRESSINGS.values())) {
            View footer = dressing.footer.get();
            if (footer != null && footer.isShown()) footer.invalidate();
        }
    }

    /** Puts back what [pager]'s bars had before the glass, or what a pager that is gone had, with null. */
    static void undress(@Nullable ViewGroup pager) {
        for (Map.Entry<View, Dressing> entry : new ArrayList<>(DRESSINGS.entrySet())) {
            if (entry.getKey() != null && entry.getValue().pager.get() == pager) release(entry.getKey());
        }
    }

    /** Puts back every bar's own look, and forgets the id, for tests. */
    static void reset() {
        for (View composer : new ArrayList<>(DRESSINGS.keySet())) {
            if (composer != null) release(composer);
        }
        composerId = -1;
        footerId = -1;
    }

    /** How many bars wear glass, for tests. */
    static int dressedCount() {
        return DRESSINGS.size();
    }

    private static int footerId(Context context) {
        int id = footerId;
        if (id == -1) {
            id = context.getResources().getIdentifier(FOOTER, "id", Utils.resourcePackage(context));
            footerId = id;
        }
        return id;
    }

    private static int composerId(Context context) {
        int id = composerId;
        if (id == -1) {
            id = context.getResources().getIdentifier(COMPOSER, "id", Utils.resourcePackage(context));
            composerId = id;
        }
        return id;
    }

    /**
     * The shown Add comment bars in the lower half of the window under [pager]: the views with [id], or with no
     * such view, the texts that say Add comment, which a layout without that id (the viewer opened from the feed may
     * be one) still has.
     */
    private static List<View> composersUnder(ViewGroup pager, int id) {
        List<View> found = new ArrayList<>();
        List<View> worded = new ArrayList<>();
        List<View> footers = new ArrayList<>();
        int footer = footerId(pager.getContext());
        int[] at = new int[2];
        int[] pagerAt = new int[2];
        pager.getLocationInWindow(pagerAt);
        float middle = pagerAt[1] + pager.getHeight() / 2f;
        int windowHeight = pager.getRootView().getHeight();
        ArrayDeque<View> pending = new ArrayDeque<>();
        pending.add(pager.getRootView());
        int seen = 0;
        while (!pending.isEmpty() && seen++ < MAX_VIEWS) {
            View view = pending.poll();
            if (footer > 0 && view.getId() == footer && view.isShown() && view.getWidth() > 0 && view.getHeight() > 0) {
                view.getLocationInWindow(at);
                if (at[1] >= middle && at[1] < windowHeight) footers.add(view);
            }
            if (id > 0 && view.getId() == id && view.isShown() && view.getWidth() > 0 && view.getHeight() > 0) {
                view.getLocationInWindow(at);
                if (at[1] >= middle && at[1] < windowHeight) found.add(view);
                continue;
            }
            if (view instanceof TextView && says(((TextView) view)) && view.isShown() && view.getWidth() > 0
                    && view.getHeight() > 0) {
                view.getLocationInWindow(at);
                if (at[1] >= middle && at[1] < windowHeight) worded.add(view);
                continue;
            }
            if (view instanceof ViewGroup && view.getVisibility() == View.VISIBLE) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) pending.add(group.getChildAt(i));
            }
        }
        if (!found.isEmpty()) return found;
        if (!worded.isEmpty()) return worded;
        // Neither the id nor the words: the footer is named, and the pill is the wide view with a fill in it.
        for (View bar : footers) {
            View pill = pillIn(bar);
            if (pill != null) worded.add(pill);
        }
        return worded;
    }

    /** The first view in [footer] with a fill that covers most of its width, which is the pill the comment box is drawn in. */
    @Nullable
    private static View pillIn(View footer) {
        if (!(footer instanceof ViewGroup)) return null;
        ArrayDeque<View> pending = new ArrayDeque<>();
        pending.add(footer);
        int seen = 0;
        while (!pending.isEmpty() && seen++ < MAX_VIEWS) {
            View view = pending.poll();
            // A pill already wearing the glass counts, or it would be let go of on the next look and dressed on the one after.
            if (view != footer && view.isShown() && (hasFill(view) || view.getBackground() instanceof GlassPill)
                    && view.getWidth() >= footer.getWidth() * PILL_SHARE
                    && view.getHeight() < footer.getHeight()) {
                return view;
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) pending.add(group.getChildAt(i));
            }
        }
        return null;
    }

    /** Whether [text]'s own words, or its hint when it has none, are Add comment and nothing more but the ellipsis. */
    static boolean says(TextView text) {
        CharSequence words = text.getText();
        if (words == null || words.length() == 0) words = text.getHint();
        if (words == null) return false;
        String shown = words.toString().trim();
        if (shown.length() < COMPOSER_TEXT.length() || shown.length() > COMPOSER_TEXT.length() + 3) return false;
        if (!shown.regionMatches(true, 0, COMPOSER_TEXT, 0, COMPOSER_TEXT.length())) return false;
        String rest = shown.substring(COMPOSER_TEXT.length());
        return rest.isEmpty() || rest.equals("…") || rest.equals("...");
    }

    private static boolean dressOne(ViewGroup pager, View composer) {
        View footer = footerOf(pager, composer);
        if (footer == null) {
            release(composer);
            return false;
        }
        Dressing dressing = DRESSINGS.get(composer);
        if (dressing != null && dressing.footer.get() != footer) {
            release(composer);
            dressing = null;
        }
        if (dressing == null) {
            dressing = new Dressing(pager, footer);
            DRESSINGS.put(composer, dressing);
        }
        if (footer.getBackground() != dressing.strip) {
            dressing.strip.original = footer.getBackground();
            footer.setBackground(dressing.strip);
        }
        dressing.strip.over(footer);
        View pill = pillOf(composer, footer);
        clearBetween(composer, footer, pill, dressing);
        if (pill != null) {
            View worn = dressing.pill == null ? null : dressing.pill.get();
            if (worn != null && worn != pill && worn.getBackground() == dressing.glass) {
                worn.setBackground(dressing.glass.original);
            }
            if (pill.getBackground() != dressing.glass) {
                dressing.glass.original = pill.getBackground();
                pill.setBackground(dressing.glass);
            }
            dressing.pill = new WeakReference<>(pill);
        }
        footer.invalidate();
        HookStatus.counted(FamilyNames.REEL_BLUR_BARS, DRESSED);
        return true;
    }

    /**
     * The view the strip is the background of: the highest of the bar and its parents that spans the window and
     * starts under the pager, and is no taller than a third of the window, which is the footer the bar sits in.
     * Null when none is.
     */
    @Nullable
    static View footerOf(View pager, View composer) {
        View root = pager.getRootView();
        int width = root.getWidth();
        int height = root.getHeight();
        if (width <= 0 || height <= 0) return null;
        int[] at = new int[2];
        pager.getLocationInWindow(at);
        float pagerBottom = at[1] + pager.getHeight();
        // A footer under the pager starts at its bottom; one laid over the pager's foot, as it is under a reel opened from
        // the feed, starts in the pager's last third.
        float starts = Math.min(pagerBottom - FOOTER_SLACK_DP * pager.getResources().getDisplayMetrics().density,
                at[1] + pager.getHeight() * FOOTER_OVER);
        int named = footerId(pager.getContext());
        View best = null;
        View view = composer;
        for (int depth = 0; view != null && view != root && depth < 12; depth++) {
            view.getLocationInWindow(at);
            boolean wide = view.getWidth() >= width * FOOTER_WIDTH && view.getHeight() <= height * FOOTER_HEIGHT;
            // The footer Instagram names is the one, wherever it starts; any other has to start under the pager or at its foot.
            if (wide && named > 0 && view.getId() == named) return view;
            boolean fits = wide && at[1] >= starts;
            if (fits) best = view;
            else if (best != null) break;
            ViewParent up = view.getParent();
            view = up instanceof View ? (View) up : null;
        }
        return best;
    }

    /** Takes the opaque fills off the views between the bar and the footer, which would cover the strip, but the pill's own. */
    private static void clearBetween(View composer, View footer, @Nullable View pill, Dressing dressing) {
        ViewParent up = composer.getParent();
        for (int depth = 0; up instanceof View && up != footer && depth < 12; depth++) {
            View view = (View) up;
            Drawable background = view.getBackground();
            if (view != pill && background != null && opaque(background)) {
                dressing.cleared.put(view, background);
                view.setBackground(null);
            }
            up = view.getParent();
        }
    }

    private static boolean opaque(Drawable background) {
        if (background instanceof ColorDrawable) return ((ColorDrawable) background).getAlpha() >= 0xE0;
        return background.getOpacity() == PixelFormat.OPAQUE;
    }

    /**
     * The view whose fill is the dark pill: the bar itself when it has one, else the first view under it, a few
     * deep, with a fill that isn't a plain colour and covers most of the bar. Never the footer. Null when none.
     */
    @Nullable
    static View pillOf(View composer, @Nullable View footer) {
        if (composer != footer && hasFill(composer)) return composer;
        View below = composer instanceof ViewGroup ? pillUnder((ViewGroup) composer, footer) : null;
        return below != null || footer == null ? below : pillAbove(composer, footer);
    }

    /**
     * The view above [composer], short of [footer], whose fill covers most of the footer's width: a bar found by its
     * words is only the text in its pill.
     */
    @Nullable
    private static View pillAbove(View composer, View footer) {
        ViewParent up = composer.getParent();
        for (int depth = 0; up instanceof View && up != footer && depth < 12; depth++) {
            View view = (View) up;
            if (hasFill(view) && view.getWidth() >= footer.getWidth() * PILL_SHARE) return view;
            up = view.getParent();
        }
        return null;
    }

    @Nullable
    private static View pillUnder(ViewGroup composer, @Nullable View footer) {
        ArrayDeque<View> pending = new ArrayDeque<>();
        ArrayDeque<Integer> depths = new ArrayDeque<>();
        pending.add(composer);
        depths.add(0);
        int seen = 0;
        while (!pending.isEmpty() && seen++ < MAX_VIEWS) {
            View view = pending.poll();
            int depth = depths.poll();
            if (view != composer && view != footer && hasFill(view)
                    && view.getWidth() >= composer.getWidth() * PILL_SHARE
                    && view.getHeight() >= composer.getHeight() * PILL_SHARE) {
                return view;
            }
            if (view instanceof ViewGroup && depth < PILL_DEPTH) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    pending.add(group.getChildAt(i));
                    depths.add(depth + 1);
                }
            }
        }
        return null;
    }

    private static boolean hasFill(View view) {
        Drawable background = view.getBackground();
        return background != null && !(background instanceof ColorDrawable) && !(background instanceof GlassPill)
                && !(background instanceof ReelBlurBars.StripDrawable);
    }

    private static void release(View composer) {
        Dressing dressing = DRESSINGS.remove(composer);
        if (dressing == null) return;
        View footer = dressing.footer.get();
        if (footer != null && footer.getBackground() == dressing.strip) footer.setBackground(dressing.strip.original);
        dressing.strip.original = null;
        View pill = dressing.pill == null ? null : dressing.pill.get();
        if (pill != null && pill.getBackground() == dressing.glass) pill.setBackground(dressing.glass.original);
        dressing.glass.original = null;
        for (Map.Entry<View, Drawable> entry : dressing.cleared.entrySet()) {
            View view = entry.getKey();
            if (view != null && view.getBackground() == null) view.setBackground(entry.getValue());
        }
        dressing.cleared.clear();
    }

    /** What was put on one bar: the strip on its footer, the glass on its pill, and the fills taken off between. */
    private static final class Dressing {
        final WeakReference<ViewGroup> pager;
        final WeakReference<View> footer;
        final ReelBlurBars.StripDrawable strip = new ReelBlurBars.StripDrawable();
        final GlassPill glass;
        @Nullable WeakReference<View> pill;
        final Map<View, Drawable> cleared = new WeakHashMap<>();

        Dressing(ViewGroup pager, View footer) {
            this.pager = new WeakReference<>(pager);
            this.footer = new WeakReference<>(footer);
            this.glass = new GlassPill(footer.getResources().getDisplayMetrics().density);
        }
    }

    /**
     * The glass pill: nearly clear in the middle, so the live blur behind shows, a little lighter at the lit top
     * and the bottom edge, with a rim that is bright along the top, faint round the sides and soft along the bottom.
     * It sits over the strip, which is already blurred, so it adds light and an edge and no blur of its own. It is the
     * dark fill Instagram's bar had, and keeps that, for the bar's padding and size and to give back.
     */
    static final class GlassPill extends Drawable {
        /** The body from the top edge to the bottom one: a lit top, clear middle, a lighter bottom lip. */
        static final int[] BODY = {0x2effffff, 0x14ffffff, 0x0fffffff, 0x1fffffff};
        static final float[] BODY_AT = {0f, 0.35f, 0.7f, 1f};
        /** The rim from the top edge to the bottom one. */
        static final int[] RIM = {0xccffffff, 0x4dffffff, 0x2effffff, 0x80ffffff};
        static final float[] RIM_AT = {0f, 0.3f, 0.7f, 1f};
        /** The light that lies along the top inside the glass, fading out by [GLARE_DEPTH] of the height. */
        static final int GLARE = 0x33ffffff;
        static final float GLARE_DEPTH = 0.5f;

        @Nullable Drawable original;
        private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glare = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final Path line = new Path();
        private final RectF box = new RectF();
        private int shapedWidth = -1;
        private int shapedHeight = -1;
        private int shapedTop = Integer.MIN_VALUE;

        GlassPill(float density) {
            edge.setStyle(Paint.Style.STROKE);
            rim.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(Math.max(2f, density * 4f));
            edge.setAlpha(0x40);
            rim.setStrokeWidth(Math.max(1f, density * 1.1f));
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.width() <= 0 || bounds.height() <= 0) return;
            shape(bounds);
            canvas.drawPath(shape, body);
            int saved = canvas.save();
            canvas.clipPath(shape);
            canvas.drawPath(shape, edge);
            canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + bounds.height() * GLARE_DEPTH, glare);
            canvas.restoreToCount(saved);
            canvas.drawPath(line, rim);
        }

        /** Makes the outline and the gradients again when the pill moved or changed size. */
        private void shape(Rect bounds) {
            if (shapedWidth == bounds.width() && shapedHeight == bounds.height() && shapedTop == bounds.top) return;
            shapedWidth = bounds.width();
            shapedHeight = bounds.height();
            shapedTop = bounds.top;
            float radius = Math.min(bounds.width(), bounds.height()) / 2f;
            box.set(bounds);
            shape.rewind();
            shape.addRoundRect(box, radius, radius, Path.Direction.CW);
            float half = rim.getStrokeWidth() / 2f;
            box.inset(half, half);
            line.rewind();
            line.addRoundRect(box, Math.max(0f, radius - half), Math.max(0f, radius - half), Path.Direction.CW);
            body.setShader(new LinearGradient(0f, bounds.top, 0f, bounds.bottom, BODY, BODY_AT, Shader.TileMode.CLAMP));
            Shader lit = new LinearGradient(0f, bounds.top, 0f, bounds.bottom, RIM, RIM_AT, Shader.TileMode.CLAMP);
            edge.setShader(lit);
            rim.setShader(lit);
            glare.setShader(new LinearGradient(0f, bounds.top, 0f, bounds.top + bounds.height() * GLARE_DEPTH,
                    GLARE, 0x00ffffff, Shader.TileMode.CLAMP));
        }

        // The bar keeps the padding and least size the fill it covered gave it.
        @Override
        public boolean getPadding(@NonNull Rect padding) {
            Drawable covered = original;
            if (covered != null) return covered.getPadding(padding);
            return super.getPadding(padding);
        }

        @Override
        public int getMinimumWidth() {
            Drawable covered = original;
            return covered == null ? 0 : covered.getMinimumWidth();
        }

        @Override
        public int getMinimumHeight() {
            Drawable covered = original;
            return covered == null ? 0 : covered.getMinimumHeight();
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
