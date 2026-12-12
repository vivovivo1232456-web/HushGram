/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.misc;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import app.hushgram.extension.instagram.settings.FamilyNames;
import app.hushgram.extension.instagram.settings.Settings;
import app.hushgram.extension.instagram.settings.SettingsStatus;
import app.hushgram.extension.shared.Utils;
import app.hushgram.extension.shared.diagnostics.HookStatus;

/**
 * Glass sheets and menus: Instagram's bottom sheets (comments, share, a post's menu, the long press menus
 * that come up from the foot of the screen) are drawn as frosted glass, the liquid tab bar's look on a
 * large surface, with the blurred screen behind them showing through.
 *
 * <p>Every one of those sheets is the same host in Instagram. It keeps a holder over the screens, and in
 * it a box that wears the sheet's rounded grey or white background, with the sheet's own screen in the box.
 * The box is found by the names Instagram's own code looks it up by, once an activity resumes, and while
 * one shows its background is replaced by {@link SheetGlass}: the views drawn before the holder, which are
 * the screens and the dimmed backdrop over them, recorded into a render node at a quarter of their size and
 * blurred, a tint over it, a sheen at the top and a lit rim round the rounded top. A sheet that moves, as one
 * does while it comes up or is dragged, is recorded again where it is, and a screen with a video under it
 * comes through, since videos stay on a TextureView while the switch is on.
 *
 * <p>Instagram fills the sheet's own screen with the sheet's colour too, which would hide the glass, so the
 * fills of the views in the box that run its whole width are taken off, a few levels down, and given back
 * when the glass goes. A fill that a view draws itself, or sits deeper, is made see-through by an effect on the
 * sheet's screens that takes the sheet's colour out of what they draw ({@link #INK_SHADER}, Android 13 and newer),
 * and what the glass blurs is everything drawn under the sheet, whichever branch of the window it is in. The host
 * puts its own background back as a sheet is dragged, so it is looked at before each frame and the glass put on
 * again. What the sheet looked like is kept for the diagnostic report ({@link SheetReport}).
 *
 * <p>Android 12 and newer only: older phones leave the sheets as Instagram draws them. Off, paused or
 * anything thrown: the background and the fills are as Instagram had them.
 */
public final class GlassSheets {
    static final String HOOK = "sheet glass";
    static final String COUNT_SHEETS = "sheets glazed";
    static final String COUNT_FILLS = "sheet fills taken off";
    static final String COUNT_INK = "sheet screens given the ink effect";
    static final String COUNT_INK_FAILED = "sheet ink effect failed";
    /**
     * The least the sheets blur what is under them, in dp. A sheet carries text over the picture, so its glass wants a
     * blur that turns the picture into shapes, which the tab bar's pill, a few dp over a strip, does not.
     */
    static final int SHEET_BLUR_DP = 26;
    /** How much brighter the blurred picture is than the screen it was, so the glass reads as light and not as a dark pane. */
    static final float LIFT = 1.12f;
    /** The shortest a view of the sheet's width can be to get the ink effect, in dp: the handle and a line are not the sheet's screen. */
    static final int INK_MIN_DP = 48;
    /** How long after a sheet comes up its layout is written to the diagnostic report, and then again, in ms. */
    static final long REPORT_FIRST_MS = 800L;
    static final long REPORT_SECOND_MS = 3000L;
    /** Where Instagram puts a bottom sheet over the screens, and the box in it that wears the sheet's background. */
    static final String HOLDER = "layout_container_bottom_sheet";
    static final String SHEET = "bottom_sheet_container";
    /** How long the search for the holder waits between tries while there is none. */
    static final long SEARCH_EVERY_MS = 400L;
    /** The backdrop is worked out at this fraction of its size. */
    static final int DOWNSAMPLE = 4;
    /** The sheet's rounded top, in dp. Rounder than Instagram's, so what it draws never shows past the glass. */
    static final int CORNER_DP = 28;
    /** How many levels down in the sheet fills are taken off. Instagram's own screens sit a few levels in. */
    static final int CLEAR_DEPTH = 7;
    /** How much of the sheet's width a view has to run to have its fill taken off, as a share. Instagram insets some screens a little. */
    static final float FILL_SHARE = 0.6f;
    /** How opaque a drawable has to paint at its middle, 0 to 255, to count as a fill: the 95% grays Instagram uses cover the glass too. */
    static final int FILL_ALPHA = 0xA0;
    /** The side of the small picture a shape is drawn into to see whether it fills, in px. */
    static final int PROBE = 16;
    /** The shortest a fill can be and still be taken off, in dp: a divider is a thin full-width fill, not a surface. */
    static final int MIN_FILL_DP = 32;
    /**
     * How much of the sheet's colour goes over the blur, 0 to 255: text over a busy screen wants more than a pill does,
     * and light glass, whose text is dark, more than dark.
     */
    static final int TINT_DARK = 0x8C;
    static final int TINT_LIGHT = 0xC0;
    /** How far down the sheet the sheen and the rim reach, in dp. */
    static final int SHEEN_DP = 140;
    static final int RIM_DP = 56;
    static final int RIM_DARK = 0x80ffffff;
    static final int RIM_LIGHT = 0x26000000;

    private static boolean registered;
    private static WeakReference<Activity> watched = new WeakReference<>(null);
    private static ViewTreeObserver.OnPreDrawListener drawListener;
    private static WeakReference<View> holder = new WeakReference<>(null);
    private static WeakReference<View> failed = new WeakReference<>(null);
    private static long searchedAt = -SEARCH_EVERY_MS;
    @Nullable private static Dress dress;
    /** The number of the latest sheet dressed, for the report. */
    private static int serial;

    private GlassSheets() {
    }

    /** Called as the application starts. Does nothing in a build without the patch. */
    public static void install(Context context) {
        try {
            if (registered || !(context instanceof Application) || !SettingsStatus.glassScreens()) return;
            registered = true;
            ((Application) context).registerActivityLifecycleCallbacks(new Watcher());
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_SCREENS, "start", failure);
        }
    }

    /** The blur of the sheets' glass in dp: twice the tab bar's slider, and never under {@link #SHEET_BLUR_DP}. */
    static int sheetBlurDp() {
        return Math.max(SHEET_BLUR_DP, Settings.GLASS_TAB_BAR_BLUR_RADIUS.get() * 2);
    }

    /** Whether the glass on sheets is wanted now. */
    static boolean on() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && Utils.settingsReady() && Settings.GLASS_SHEETS.get();
    }

    /** Whether a sheet wears the glass now. For tests. */
    static boolean dressed() {
        return dress != null;
    }

    /** The glass the sheet wears now, or null. For tests. */
    @Nullable
    static SheetGlass glassForTests() {
        Dress now = dress;
        return now == null ? null : now.glass;
    }

    /** How many views before the holder the backdrop holds. For tests. */
    static int drawnViewsForTests() {
        Dress now = dress;
        return now == null ? 0 : now.drawnViews;
    }

    /** The bands of the list in the sheet, or null. For tests. */
    @Nullable
    static SheetBands bandsForTests() {
        Dress now = dress;
        return now == null ? null : now.bands;
    }

    /** How many views of the sheet have the ink effect now. For tests. */
    static int inkedForTests() {
        Dress now = dress;
        return now == null ? 0 : now.inked.size();
    }

    /** Has the sheet's layout written to the report as if [ageMs] had passed since it came up. For tests. */
    static void reportForTests(long ageMs) {
        Dress now = dress;
        if (now != null) now.report(now.startedAt + ageMs);
    }

    /** How many SurfaceViews were under the sheet at the last recording, and whether a frame was copied. For tests. */
    static int surfaceViewsForTests() {
        Dress now = dress;
        return now == null ? 0 : now.surfaceViews;
    }

    static boolean videoCopiedForTests() {
        Dress now = dress;
        return now != null && now.videoCopied;
    }

    /** Whether the glass has recorded a backdrop to show. For tests. */
    static boolean recordedForTests() {
        Dress now = dress;
        return now != null && now.recorded;
    }

    /**
     * Looks at the activity's bottom sheet before a frame: puts the glass on it when one shows, or takes the
     * glass off a sheet that is gone or no longer wanted. Never throws.
     */
    static void check(Activity activity) {
        View sheet = null;
        try {
            long now = SystemClock.uptimeMillis();
            if (!on()) {
                SheetReport.look(now, "glass on sheets is off or this phone is before Android 12");
                release();
                return;
            }
            View decor = activity.getWindow().getDecorView();
            View shelf = holder(decor);
            if (shelf == null) {
                if (SheetReport.lookDue(now)) {
                    SheetReport.look(now, "no sheet holder in " + SheetReport.name(activity.getClass()) + ", "
                            + SheetReport.sheetLike(decor));
                }
                release();
                return;
            }
            sheet = sheetIn(shelf);
            if (sheet == null) {
                if (SheetReport.lookDue(now)) {
                    SheetReport.look(now, "the holder has no sheet in " + SheetReport.name(activity.getClass()) + ", "
                            + whyNoSheet(shelf) + ", " + SheetReport.sheetLike(decor));
                }
                release();
                return;
            }
            if (failed.get() == sheet) {
                SheetReport.look(now, "gave up on a sheet after an error, which is in the hook list");
                release();
                return;
            }
            Dress dressed = dress;
            if (dressed == null || dressed.sheet != sheet) {
                release();
                dressed = new Dress(sheet, shelf);
                dress = dressed;
                HookStatus.invoked(FamilyNames.GLASS_SCREENS);
                HookStatus.counted(FamilyNames.GLASS_SCREENS, COUNT_SHEETS);
                SheetReport.look(now, "dressed sheet " + dressed.number + " in " + SheetReport.name(activity.getClass()) + ", box "
                        + sheet.getWidth() + "x" + sheet.getHeight() + ", " + ((ViewGroup) shelf).getChildCount()
                        + " views in the holder and " + (sheet instanceof ViewGroup ? ((ViewGroup) sheet).getChildCount() : 0)
                        + " in the box");
            }
            dressed.follow(now);
        } catch (Throwable failure) {
            // Instagram's sheet as it was, for as long as this sheet lives.
            failed = new WeakReference<>(sheet);
            try {
                SheetReport.look(SystemClock.uptimeMillis(), "gave up on a sheet after " + SheetReport.name(failure.getClass())
                        + " " + failure.getMessage() + " at " + SheetReport.where(failure));
            } catch (Throwable ignored) {
                // The report is only a note.
            }
            try {
                release();
            } catch (Throwable ignored) {
                // Already reporting the first failure.
            }
            HookStatus.threw(FamilyNames.GLASS_SCREENS, HOOK, failure);
        }
    }

    /** Why [shelf], the holder, has no sheet to dress, for the report. */
    private static String whyNoSheet(View shelf) {
        if (!(shelf instanceof ViewGroup) || ((ViewGroup) shelf).getChildCount() == 0) return "the holder has no views in it";
        if (!shelf.isShown()) return "the holder is not shown";
        int id = GlassTabBar.id(shelf.getContext(), SHEET);
        if (id == 0) return "the sheet's id is not in this app";
        View box = shelf.findViewById(id);
        if (box == null) return "the holder's " + ((ViewGroup) shelf).getChildCount() + " views have no box with the sheet's id";
        if (!box.isShown()) return "the box is not shown";
        return "the box is " + box.getWidth() + "x" + box.getHeight();
    }

    /** Instagram's sheet holder in [decor]'s window, or null. Looked for at most every {@link #SEARCH_EVERY_MS} while there is none. */
    @Nullable
    private static View holder(View decor) {
        View known = holder.get();
        if (known != null && known.isAttachedToWindow() && known.getRootView() == decor) return known;
        long now = SystemClock.uptimeMillis();
        if (now - searchedAt < SEARCH_EVERY_MS) return null;
        searchedAt = now;
        View found = GlassTabBar.find(decor, HOLDER);
        holder = new WeakReference<>(found);
        return found;
    }

    /** The box wearing the sheet's background in [shelf], when a sheet shows in it, or null. */
    @Nullable
    private static View sheetIn(View shelf) {
        if (!(shelf instanceof ViewGroup) || ((ViewGroup) shelf).getChildCount() == 0 || !shelf.isShown()) return null;
        int id = GlassTabBar.id(shelf.getContext(), SHEET);
        if (id == 0) return null;
        View sheet = shelf.findViewById(id);
        if (sheet == null || !sheet.isShown() || sheet.getWidth() <= 0 || sheet.getHeight() <= 0) return null;
        return sheet;
    }

    /** Takes the glass off the sheet that wears it, and gives the views their fills back. Never throws. */
    static void release() {
        Dress old = dress;
        dress = null;
        if (old == null) return;
        try {
            old.takeOff();
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_SCREENS, HOOK, failure);
        }
    }

    /** What each background has been found to do, by the drawable, so a shape is drawn into a small picture once. */
    private static final Map<Drawable, Boolean> PAINTS_OVER = new WeakHashMap<>();

    /** Whether [background] fills its view with colour, so the glass under it would not show. */
    static boolean fills(@Nullable Drawable background) {
        if (background == null || background instanceof SheetGlass) return false;
        if (background instanceof ColorDrawable) return Color.alpha(((ColorDrawable) background).getColor()) != 0;
        int opacity = background.getOpacity();
        if (opacity == PixelFormat.OPAQUE) return true;
        if (opacity == PixelFormat.TRANSPARENT) return false;
        return paintsOverMiddle(background);
    }

    /**
     * Whether a shape, a layer list or a selector, which says it is translucent because its corners are, paints a
     * colour over its middle: Instagram's sheets are rounded shapes filled with the theme's gray. Drawn once into a
     * small picture, where its bounds are put back after. False when it can't be drawn.
     */
    private static boolean paintsOverMiddle(Drawable background) {
        Boolean known = PAINTS_OVER.get(background);
        if (known != null) return known;
        boolean filled = false;
        Rect was = background.copyBounds();
        Bitmap probe = null;
        try {
            probe = Bitmap.createBitmap(PROBE, PROBE, Bitmap.Config.ARGB_8888);
            background.setBounds(0, 0, PROBE, PROBE);
            background.draw(new Canvas(probe));
            filled = Color.alpha(probe.getPixel(PROBE / 2, PROBE / 2)) >= FILL_ALPHA;
        } catch (Throwable ignored) {
            filled = false;
        } finally {
            background.setBounds(was);
            if (probe != null) probe.recycle();
        }
        PAINTS_OVER.put(background, filled);
        return filled;
    }

    /** One ancestor of the sheet's holder: the views it draws before the one the holder is in, and where the sheet is in it. */
    private static final class Level {
        final ViewGroup parent;
        /** How many of its children come before the one the holder is in. */
        final int index;
        /** The sheet's place in [parent], in the pixels its children are placed in. */
        final float x;
        final float y;

        Level(ViewGroup parent, int index, float x, float y) {
            this.parent = parent;
            this.index = index;
            this.x = x;
            this.y = y;
        }
    }

    /** One sheet's glass: puts it on before each frame, records what is under it, takes it off again. */
    private static final class Dress {
        final View sheet;
        final View shelf;
        final SheetGlass glass;
        /** The list in the sheet, run on up under the top and down under the foot, drawn as glass there. */
        final SheetBands bands;
        /** How many of the views before the holder the last backdrop recorded. For tests. */
        int drawnViews;
        /** Instagram's latest background on the sheet, put back when the glass comes off. */
        @Nullable private Drawable original;
        /** The views in the sheet whose fill was taken off, with that fill. */
        private final Map<View, Drawable> cleared = new HashMap<>();
        /** The views of the sheet that have the ink effect now. */
        final Set<View> inked = new HashSet<>();
        @Nullable private RenderEffect inkEffect;
        private boolean inkLight;
        private boolean inkFailed;
        private String inkNote = "not tried";
        private final Set<View> leftOut = new HashSet<>();
        private final Set<View> scratch = new HashSet<>();
        /**
         * Copies of the frames playing in SurfaceViews under the sheet, drawn into the backdrop in their places. A
         * SurfaceView's video is a layer under the window, never in the views, so without a copy it showed sharp
         * through the glass instead of blurred: Instagram makes a video's view before the settings are read, so the
         * first videos after the app starts are SurfaceViews.
         */
        private final SurfaceFrames frames = new SurfaceFrames(DOWNSAMPLE);
        private final Set<View> noViews = new HashSet<>();
        /** How many SurfaceViews were under the sheet at the last recording, and whether a copy of a frame landed. */
        int surfaceViews;
        boolean videoCopied;
        private final Runnable frameLanded;
        private final GlassTabBar.BlurTries tries = new GlassTabBar.BlurTries();
        @Nullable private RenderNode node;
        private int nodeBlurDp = -1;
        float nodePad;
        boolean recorded;
        private long recordedAt;
        private float lastX = Float.NaN;
        private float lastY = Float.NaN;
        private int lastWidth;
        private int lastHeight;
        private boolean on;
        final int number = ++serial;
        private long startedAt = -1L;
        private int reported;

        Dress(View sheet, View shelf) {
            this.sheet = sheet;
            this.shelf = shelf;
            this.frameLanded = () -> {
                videoCopied = true;
                // A SurfaceView's new frames don't redraw a view, so the landed copy asks for the frame that records it.
                if (sheet.isAttachedToWindow()) sheet.invalidate();
            };
            this.glass = new SheetGlass(this, sheet.getResources().getDisplayMetrics().density);
            this.bands = new SheetBands(sheet);
        }

        void follow(long now) {
            if (startedAt < 0L) startedAt = now;
            putOn();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                record(now);
                bands.follow(now);
            }
            report(now);
        }

        private void putOn() {
            Drawable now = sheet.getBackground();
            if (now != glass) {
                original = now;
                sheet.setBackground(glass);
            }
            on = true;
            glass.base = (sheet.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES ? Color.BLACK : Color.WHITE;
            if (sheet instanceof ViewGroup) {
                float density = sheet.getResources().getDisplayMetrics().density;
                clearIn((ViewGroup) sheet, Math.round(sheet.getWidth() * FILL_SHARE), Math.round(MIN_FILL_DP * density), 1);
            }
            ink();
        }

        private void clearIn(ViewGroup group, int wide, int tall, int depth) {
            for (int i = 0, n = group.getChildCount(); i < n; i++) {
                View child = group.getChildAt(i);
                Drawable background = child.getBackground();
                if (fills(background) && child.getWidth() >= wide && child.getHeight() >= tall) {
                    cleared.put(child, background);
                    child.setBackground(null);
                    HookStatus.counted(FamilyNames.GLASS_SCREENS, COUNT_FILLS);
                }
                if (depth < CLEAR_DEPTH && child instanceof ViewGroup) clearIn((ViewGroup) child, wide, tall, depth + 1);
            }
        }

        /**
         * Gives the sheet's own screens the ink effect, which makes what Instagram paints the sheet's colour, whatever
         * paints it, see-through and leaves the text and pictures as they are, so the glass shows behind them
         * ({@link #INK_SHADER}). Taking the fills off the views that wear them can't reach a fill that a view draws
         * itself, or one a few levels too deep. Android 13 and newer: before it a phone has the fills taken off only.
         */
        private void ink() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                inkNote = "needs Android 13, this is " + Build.VERSION.SDK_INT;
                return;
            }
            if (inkFailed || !(sheet instanceof ViewGroup)) return;
            try {
                List<View> targets = inkTargets((ViewGroup) sheet);
                if (targets.isEmpty()) {
                    inkNote = "no screen in the sheet is wide enough";
                    return;
                }
                boolean light = glass.base == Color.WHITE;
                if (inkEffect == null || light != inkLight) {
                    inkEffect = Ink.effect(light);
                    inkLight = light;
                    for (View view : inked) view.setRenderEffect(inkEffect);
                }
                for (View view : targets) {
                    if (inked.add(view)) {
                        view.setRenderEffect(inkEffect);
                        HookStatus.counted(FamilyNames.GLASS_SCREENS, COUNT_INK);
                    }
                }
                inkNote = "on " + inked.size() + " view(s), " + (light ? "light" : "dark");
                bands.look(light, true);
            } catch (Throwable failure) {
                // The fills taken off are all the sheet has, for as long as it lives.
                inkFailed = true;
                bands.look(inkLight, false);
                inkNote = "failed: " + SheetReport.name(failure.getClass()) + " " + failure.getMessage();
                dropInk();
                HookStatus.counted(FamilyNames.GLASS_SCREENS, COUNT_INK_FAILED);
            }
        }

        private void dropInk() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                for (View view : inked) {
                    try {
                        view.setRenderEffect(null);
                    } catch (Throwable ignored) {
                        // The view is as it is.
                    }
                }
            }
            inked.clear();
            inkEffect = null;
        }

        void takeOff() {
            bands.release();
            dropInk();
            frames.clear();
            if (!on) return;
            on = false;
            if (sheet.getBackground() == glass) sheet.setBackground(original);
            for (Map.Entry<View, Drawable> entry : cleared.entrySet()) {
                if (entry.getKey().getBackground() == null) entry.getKey().setBackground(entry.getValue());
            }
            cleared.clear();
            original = null;
            recorded = false;
            lastX = Float.NaN;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && node != null) node.discardDisplayList();
        }

        /**
         * The ancestors of the holder, from its parent out to the window, each with how many of its views come before
         * the one the holder is in and where the sheet is in it, or null when the sheet isn't in a window. What the
         * glass blurs is everything drawn under the sheet, which is not only the holder's neighbours: Instagram's
         * screens may sit in another branch of the window.
         */
        @Nullable
        private List<Level> levels() {
            List<Level> out = new ArrayList<>();
            float x = 0f;
            float y = 0f;
            boolean fromHolder = false;
            View at = sheet;
            for (int depth = 0; depth < 100; depth++) {
                x += at.getX();
                y += at.getY();
                ViewParent next = at.getParent();
                if (!(next instanceof ViewGroup)) break;
                ViewGroup parent = (ViewGroup) next;
                if (at == shelf) fromHolder = true;
                if (fromHolder) out.add(new Level(parent, parent.indexOfChild(at), x, y));
                x -= parent.getScrollX();
                y -= parent.getScrollY();
                at = parent;
            }
            return fromHolder && !out.isEmpty() ? out : null;
        }

        /**
         * Records everything drawn under the sheet, round the sheet and the blur's reach past it, into the node at a
         * quarter of its size: from the window's outermost views in, each ancestor of the holder's views that come before
         * the branch the holder is in. It holds their render nodes, so a video playing under the sheet moves in the glass
         * too. Recorded again when the sheet moves or every {@link GlassTabBar#RECORD_EVERY_MS}.
         */
        @RequiresApi(Build.VERSION_CODES.S)
        private void record(long now) {
            List<Level> levels = levels();
            int width = sheet.getWidth();
            int height = sheet.getHeight();
            if (levels == null || width <= 0 || height <= 0) {
                recorded = false;
                return;
            }
            Level outermost = levels.get(levels.size() - 1);
            float x = outermost.x;
            float y = outermost.y;
            int blurDp = sheetBlurDp();
            boolean same = recorded && x == lastX && y == lastY && width == lastWidth && height == lastHeight
                    && blurDp == nodeBlurDp;
            if (same && now - recordedAt < GlassTabBar.RECORD_EVERY_MS) return;
            if (tries.resting(now)) return;
            try {
                float density = sheet.getResources().getDisplayMetrics().density;
                float scale = 1f / DOWNSAMPLE;
                float pad = GlassBlur.radiusPx(blurDp, density);
                float wide = width + 2 * pad;
                float tall = height + 2 * pad;
                int nodeWidth = Math.max(1, (int) Math.ceil(wide * scale));
                int nodeHeight = Math.max(1, (int) Math.ceil(tall * scale));
                RenderNode backdrop = node;
                if (backdrop == null) {
                    backdrop = new RenderNode("hushgram-sheet-glass");
                    node = backdrop;
                    nodeBlurDp = -1;
                }
                if (blurDp != nodeBlurDp) {
                    float blur = GlassBlur.effectRadius(blurDp, density, scale);
                    ColorMatrix saturate = new ColorMatrix();
                    saturate.setSaturation(1.5f);
                    ColorMatrix lift = new ColorMatrix();
                    lift.setScale(LIFT, LIFT, LIFT, 1f);
                    saturate.postConcat(lift);
                    ColorFilter colour = new ColorMatrixColorFilter(saturate);
                    backdrop.setRenderEffect(RenderEffect.createChainEffect(
                            RenderEffect.createColorFilterEffect(colour),
                            RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)));
                    nodeBlurDp = blurDp;
                }
                backdrop.setPosition(0, 0, nodeWidth, nodeHeight);
                int dimmer = GlassTabBar.id(sheet.getContext(), GlassTabBar.SHEET_DIMMER);
                // Each SurfaceView on the way is drawn round, so a video on one stays where it plays.
                leftOut.clear();
                for (Level level : levels) {
                    GlassTabBar.surfacePaths(level.parent, level.index, scratch);
                    leftOut.addAll(scratch);
                }
                frames.keepOnly(leftOut);
                int surfaces = 0;
                for (View view : leftOut) {
                    if (view instanceof SurfaceView) surfaces++;
                }
                surfaceViews = surfaces;
                int drawn = 0;
                Canvas recording = backdrop.beginRecording(nodeWidth, nodeHeight);
                try {
                    // Where nothing draws, the glass shows the theme's own colour and not a hole.
                    recording.drawColor(glass.base);
                    for (int k = levels.size() - 1; k >= 0; k--) {
                        Level level = levels.get(k);
                        float left = level.x - pad;
                        float top = level.y - pad;
                        int saved = recording.save();
                        recording.scale(scale, scale);
                        recording.translate(-left, -top);
                        recording.clipRect(left, top, left + wide, top + tall);
                        for (int i = 0; i < level.index; i++) {
                            View sibling = level.parent.getChildAt(i);
                            // The screen is what the glass blurs, not the black Instagram dims it with: that would make the glass a black one.
                            if (dimmer != 0 && sibling.getId() == dimmer) continue;
                            if (sibling.getWidth() <= 0 || sibling.getBottom() <= top || sibling.getTop() >= top + tall) continue;
                            Throwable leftOutDraw = GlassTabBar.drawLeavingOutSurfaces(recording, sibling, leftOut, noViews,
                                    frames::frameOf, 0);
                            if (leftOutDraw != null) HookStatus.threw(FamilyNames.GLASS_SCREENS, HOOK + " view", leftOutDraw);
                            drawn++;
                        }
                        recording.restoreToCount(saved);
                    }
                    drawnViews = drawn;
                } finally {
                    backdrop.endRecording();
                }
                if (drawn == 0) {
                    // Nothing is under the sheet to show: the plain tint, which is the glass without a picture.
                    recorded = false;
                    return;
                }
                for (View view : leftOut) {
                    if (view instanceof SurfaceView) frames.ask((SurfaceView) view, now, frameLanded);
                }
                nodePad = pad;
                recorded = true;
                recordedAt = now;
                lastX = x;
                lastY = y;
                lastWidth = width;
                lastHeight = height;
                tries.worked();
            } catch (Throwable failure) {
                // A recording cut short isn't shown: the sheet draws its plain tint until one works.
                recorded = false;
                if (tries.failed(now)) HookStatus.threw(FamilyNames.GLASS_SCREENS, HOOK, failure);
            }
        }

        /** Writes the sheet's layout to the diagnostic report a little after it came up, and again later. Never throws. */
        private void report(long now) {
            long age = now - startedAt;
            int due = age >= REPORT_SECOND_MS ? 2 : age >= REPORT_FIRST_MS ? 1 : 0;
            if (due <= reported) return;
            reported = due;
            try {
                SheetReport.keep(number, snapshot(age));
            } catch (Throwable ignored) {
                // A report that can't be written leaves the sheet as it is.
            }
        }

        private List<String> snapshot(long age) {
            List<String> lines = new ArrayList<>();
            int[] at = new int[2];
            sheet.getLocationInWindow(at);
            View window = sheet.getRootView();
            lines.add("sheet " + number + " after " + age + " ms: box " + sheet.getWidth() + "x" + sheet.getHeight() + " at "
                    + at[0] + "," + at[1] + ", window " + window.getWidth() + "x" + window.getHeight() + ", android "
                    + Build.VERSION.SDK_INT);
            lines.add("glass: backdrop " + (recorded ? "recorded" : "not recorded") + ", " + drawnViews
                    + " views drawn into it, last draw " + (glass.blurred ? "blurred" : "plain tint") + ", fills taken off "
                    + cleared.size());
            lines.add("video: " + surfaceViews + " SurfaceView(s) under the sheet, " + (videoCopied ? "a frame was copied" : "no frame copied")
                    + ", " + frames.size() + " held");
            lines.add("ink: " + inkNote);
            lines.add("bands: " + bands.note());
            List<Level> levels = levels();
            if (levels == null) {
                lines.add("under the sheet: the sheet isn't in a window");
            } else {
                for (int k = 0; k < levels.size(); k++) {
                    Level level = levels.get(k);
                    StringBuilder before = new StringBuilder();
                    for (int i = 0; i < level.index && i < 8; i++) {
                        View sibling = level.parent.getChildAt(i);
                        if (i > 0) before.append("; ");
                        before.append(SheetReport.name(sibling.getClass()));
                        String id = SheetReport.idName(sibling);
                        if (id != null) before.append(" id ").append(id);
                        before.append(' ').append(sibling.getWidth()).append('x').append(sibling.getHeight());
                        if (sibling.getVisibility() != View.VISIBLE) before.append(" hidden");
                    }
                    String id = SheetReport.idName(level.parent);
                    lines.add("under " + k + ": " + SheetReport.name(level.parent.getClass()) + (id == null ? "" : " id " + id)
                            + " has " + level.parent.getChildCount() + " views, the sheet's branch is number " + level.index
                            + (before.length() == 0 ? "" : ", before it: " + before));
                }
            }
            lines.addAll(SheetReport.tree(sheet, cleared.keySet(), inked));
            return lines;
        }

        /** Draws the blurred backdrop over [bounds], the sheet's, and says whether it did. */
        boolean drawBackdrop(Canvas canvas, Rect bounds) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !recorded || node == null
                    || !canvas.isHardwareAccelerated()) return false;
            int saved = canvas.save();
            try {
                canvas.clipRect(bounds);
                canvas.translate(bounds.left - nodePad, bounds.top - nodePad);
                canvas.scale(DOWNSAMPLE, DOWNSAMPLE);
                canvas.drawRenderNode(node);
            } finally {
                canvas.restoreToCount(saved);
            }
            return true;
        }
    }

    /**
     * The views of [box], the sheet, that are its screens: shown, as wide as {@link #FILL_SHARE} of it and not a thin
     * line or a handle. They get the ink effect.
     */
    static List<View> inkTargets(ViewGroup box) {
        List<View> out = new ArrayList<>();
        float density = box.getResources().getDisplayMetrics().density;
        int wide = Math.round(box.getWidth() * FILL_SHARE);
        int tall = Math.round(INK_MIN_DP * density);
        for (int i = 0, n = box.getChildCount(); i < n; i++) {
            View child = box.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE && child.getWidth() >= wide && child.getHeight() >= tall) out.add(child);
        }
        return out;
    }

    /**
     * What the ink effect does to each pixel of a sheet's screen, in AGSL. The screen is drawn as it was, with the
     * sheet's colour behind it, which for a dark sheet is black or a near black, and this takes that colour out of the
     * picture the way a colour is taken out into see-through: how far a pixel is from the sheet's colour, at its
     * brightest channel, is how much of it is left, and its colour is the part that is left. White text over black is
     * white and as strong as the text covers the pixel, so its edges stay clean, and a fill of the sheet's gray, which is
     * as far from black as a tenth of white, goes clear. A light sheet is the same from white. What is drawn on the
     * sheet is then drawn over the glass.
     */
    static final String INK_SHADER = ""
            + "uniform shader content;\n"
            + "uniform float light;\n"
            + "half4 main(float2 xy) {\n"
            + "    half4 c = content.eval(xy);\n"
            + "    if (c.a <= 0.0) return c;\n"
            + "    half3 rgb = c.rgb / c.a;\n"
            + "    half3 d = light > 0.5 ? half3(1.0) - rgb : rgb;\n"
            + "    half m = max(d.r, max(d.g, d.b));\n"
            + "    half a = clamp((m - 0.14) / 0.86, 0.0, 1.0);\n"
            + "    if (a <= 0.0) return half4(0.0);\n"
            + "    half3 ink = d / m;\n"
            + "    if (light > 0.5) ink = half3(1.0) - ink;\n"
            + "    a = a * c.a;\n"
            + "    return half4(ink * a, a);\n"
            + "}\n";

    /** Kept apart so a phone before Android 13 never loads what it needs. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private static final class Ink {
        static RenderEffect effect(boolean light) {
            RuntimeShader shader = new RuntimeShader(INK_SHADER);
            shader.setFloatUniform("light", light ? 1f : 0f);
            return RenderEffect.createRuntimeShaderEffect(shader, "content");
        }
    }

    /** The ink effect for a dark or a light sheet, for the rows the bands blur. Android 13 and newer. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    static RenderEffect inkEffect(boolean light) {
        return Ink.effect(light);
    }

    /**
     * The sheet's background while the glass is on: the blur, the tint over it, a sheen from the top and a lit
     * rim that runs round the rounded top and fades down the sides.
     */
    static final class SheetGlass extends Drawable {
        private final Dress owner;
        private final float radius;
        private final float density;
        private final Paint paint = new Paint();
        private final Paint sheen = new Paint();
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final Path edge = new Path();
        private final RectF box = new RectF();
        private final float[] corners;
        private int sheenBottom = Integer.MIN_VALUE;
        private int sheenTop = Integer.MIN_VALUE;
        private boolean sheenDark;
        private int rimTop = Integer.MIN_VALUE;
        private int rimColour;
        /** The colour the glass is tinted from: black on a dark screen, white on a light one. */
        int base = Color.BLACK;
        /** Whether the last draw had a backdrop to show. Read by tests. */
        boolean blurred;

        SheetGlass(Dress owner, float density) {
            this.owner = owner;
            this.density = density;
            this.radius = CORNER_DP * density;
            this.corners = new float[] {radius, radius, radius, radius, 0f, 0f, 0f, 0f};
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1f, density));
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.isEmpty()) return;
            box.set(bounds);
            shape.rewind();
            shape.addRoundRect(box, corners, Path.Direction.CW);
            boolean dark = GlassTabBar.isDark(base);
            int saved = canvas.save();
            try {
                canvas.clipPath(shape);
                blurred = owner.drawBackdrop(canvas, bounds);
                paint.setColor(blurred ? (base & 0x00ffffff) | ((dark ? TINT_DARK : TINT_LIGHT) << 24)
                        : GlassTabBar.tint(base, false, 1f));
                canvas.drawRect(bounds, paint);
                keepSheen(bounds, dark);
                canvas.drawRect(bounds, sheen);
                // The list under the sheet's top and foot, blurred, over the glass and under what Instagram draws there.
                owner.bands.draw(canvas, base);
            } finally {
                canvas.restoreToCount(saved);
            }
            float inset = rim.getStrokeWidth() / 2f;
            box.inset(inset, inset);
            edge.rewind();
            edge.addRoundRect(box, corners, Path.Direction.CW);
            keepRim(bounds, dark);
            canvas.drawPath(edge, rim);
        }

        /** Makes the sheen's gradient again when the glass's top, depth or shade changed. */
        private void keepSheen(Rect bounds, boolean dark) {
            int bottom = bounds.top + Math.min(bounds.height(), Math.round(SHEEN_DP * density));
            if (sheenTop == bounds.top && sheenBottom == bottom && sheenDark == dark) return;
            sheenTop = bounds.top;
            sheenBottom = bottom;
            sheenDark = dark;
            sheen.setShader(new LinearGradient(0, bounds.top, 0, bottom,
                    GlassTabBar.sheenTop(dark), 0x00ffffff, Shader.TileMode.CLAMP));
        }

        /** Makes the rim's gradient again when the glass's top or shade changed: lit at the top, gone [RIM_DP] down. */
        private void keepRim(Rect bounds, boolean dark) {
            int colour = dark ? RIM_DARK : RIM_LIGHT;
            if (rimTop == bounds.top && rimColour == colour) return;
            rimTop = bounds.top;
            rimColour = colour;
            rim.setShader(new LinearGradient(0, bounds.top, 0, bounds.top + RIM_DP * density,
                    colour, colour & 0x00ffffff, Shader.TileMode.CLAMP));
        }

        @Override
        public void getOutline(Outline outline) {
            Rect bounds = getBounds();
            // Round past the foot, so only the top corners are round.
            outline.setRoundRect(bounds.left, bounds.top, bounds.right, bounds.bottom + Math.round(radius), radius);
        }

        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(@Nullable ColorFilter colorFilter) { }
        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class Watcher implements Application.ActivityLifecycleCallbacks {
        @Override public void onActivityResumed(Activity activity) {
            follow(activity);
        }

        @Override public void onActivityPaused(Activity activity) {
            if (watched.get() == activity) unfollow();
        }

        @Override public void onActivityCreated(Activity activity, Bundle state) { }
        @Override public void onActivityStarted(Activity activity) { }
        @Override public void onActivityStopped(Activity activity) { }
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
        @Override public void onActivityDestroyed(Activity activity) { }
    }

    static void follow(Activity activity) {
        unfollow();
        try {
            watched = new WeakReference<>(activity);
            ViewTreeObserver.OnPreDrawListener listener = () -> {
                check(activity);
                return true;
            };
            activity.getWindow().getDecorView().getViewTreeObserver().addOnPreDrawListener(listener);
            drawListener = listener;
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_SCREENS, HOOK, failure);
        }
    }

    static void unfollow() {
        Activity activity = watched.get();
        ViewTreeObserver.OnPreDrawListener listener = drawListener;
        drawListener = null;
        watched = new WeakReference<>(null);
        holder = new WeakReference<>(null);
        searchedAt = -SEARCH_EVERY_MS;
        try {
            release();
            if (activity == null || listener == null) return;
            ViewTreeObserver observer = activity.getWindow().getDecorView().getViewTreeObserver();
            if (observer.isAlive()) observer.removeOnPreDrawListener(listener);
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_SCREENS, HOOK, failure);
        }
    }
}
