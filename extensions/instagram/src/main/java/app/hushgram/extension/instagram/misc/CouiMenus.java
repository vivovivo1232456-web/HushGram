/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 *
 * The panels' corners, glass colours and lit rim follow ColorOS 17's own menus, as its Clock app draws them. The smooth
 * corner and the two colour steps over the picture are COUI-Kit's (CouiShape and CouiMaterial), by ItosEO.
 */
package app.hushgram.extension.instagram.misc;

import android.app.Activity;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.ScrollView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import app.hushgram.extension.instagram.settings.FamilyNames;
import app.hushgram.extension.instagram.settings.Settings;
import app.hushgram.extension.shared.Logger;
import app.hushgram.extension.shared.Utils;
import app.hushgram.extension.shared.diagnostics.HookStatus;

/**
 * ColorOS 17's panels for Instagram's menus, pop-ups and bottom sheets: rounded glass with a lit rim and the screen
 * behind blurred in it.
 *
 * <p>A pop-up is a window of its own, so the picture behind it is a copy of the screen's pixels, made small and
 * blurred. A bottom sheet is in the screen's window, so its picture is the one copied as the finger tapped or held
 * what opened it, before the sheet was there; without one, the panel is solid. The picture holds still under the
 * panel.
 *
 * <p>A pop-up that is a menu also gets ColorOS's rows ({@link CouiMenuRows}), and opens from the finger when it's
 * found before it was first drawn. A menu drawn in the screen's own window is looked for after a tap, and gets the glass
 * and the rows. What each menu was built of goes in the diagnostic report: classes, ids and sizes, none of its words.
 *
 * <p>Nothing in Instagram's code changes. The box a menu or a sheet draws itself in gets a background of its own and
 * the fills of its colour inside it come off; both go back when the switch goes off. Never throws.
 */
final class CouiMenus {
    static final String HOOK = "ColorOS menus";
    static final String COUNT_MENUS = "ColorOS menus";
    static final String COUNT_SHEETS = "ColorOS sheets";

    private static final String LIST = "androidx.recyclerview.widget.RecyclerView";
    /** Instagram's name for the box a bottom sheet draws itself in. */
    private static final String SHEET = "bottom_sheet_container";
    /** The copy of the screen is this much smaller than the screen each way. */
    private static final int SHRINK = 8;
    /** The box blur's reach in the small copy, run three times: about ColorOS's blur, level 160. */
    private static final int BLUR = 3;
    private static final int MENU_CORNER_DP = 28;
    private static final int SHEET_CORNER_DP = 28;
    /** How much smoother than a circle ColorOS rounds its corners: its weight_16_1_normal. */
    private static final float CORNER_WEIGHT = 2.5f;
    /** How long after a finger came down a menu is taken to open from where it did. */
    private static final long FINGER_MS = 3000;
    /** A sheet takes a picture copied at most this long before it showed. */
    private static final long FRESH_MS = 2000;

    /** Each box dressed and its panel, to undress it with the switch off. Neither keeps a view alive. Main thread. */
    private static final WeakHashMap<View, WeakReference<Panel>> DRESSED = new WeakHashMap<>();
    /** The latest copy of a screen made for a tap or a held finger, when, and of which window. Main thread. */
    @Nullable private static Shot shot;
    /** A sheet's background found not to be a rounded fill, so it isn't drawn to look again. */
    private static WeakReference<Drawable> passedOver = new WeakReference<>(null);
    /** Pop-ups seen before they were first laid out: true until they've been laid out as menus. Main thread. */
    private static final WeakHashMap<View, Boolean> FIRST = new WeakHashMap<>();
    /** Where the finger last came down, on the screen, and when. Main thread. */
    private static float fingerX, fingerY;
    private static long fingerAt;
    /** The menus already described for the diagnostic report, the first few only. Main thread. */
    private static final Set<String> NOTED = new HashSet<>();
    private static final int MOST_NOTES = 8;

    private CouiMenus() {
    }

    static boolean on() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Utils.settingsReady() && Settings.COUI_MENUS.get();
    }

    /** A finger came down at this point of the screen: what a menu opening now opens from. */
    static void finger(float x, float y) {
        fingerX = x;
        fingerY = y;
        fingerAt = SystemClock.uptimeMillis();
    }

    /** A finger tapped [window], or is held still on it: keeps a picture of the screen for a sheet that may open. */
    static void touched(Window window) {
        try {
            if (!on()) return;
            View decor = window.peekDecorView();
            if (decor == null) return;
            // With a sheet up the picture would have the sheet in it.
            View up = sheet(decor);
            if (up != null && onScreen(up)) return;
            Shot now = shot;
            if (now != null && now.of.get() == window && SystemClock.uptimeMillis() - now.at < 300) return;
            copy(window, taken -> shot = taken);
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK, failure);
        }
    }

    /** The box of the bottom sheet [decor]'s window holds, on screen or still on its way there, or null. */
    @Nullable
    private static View sheet(View decor) {
        View box = CouiButtons.shown(decor, SHEET);
        if (box == null || box.getWidth() <= 0 || box.getHeight() <= 0) return null;
        return box instanceof ViewGroup && ((ViewGroup) box).getChildCount() == 0 ? null : box;
    }

    private static boolean onScreen(View view) {
        return view.getHeight() > 0 && view.getGlobalVisibleRect(new Rect());
    }

    /** The picture for a sheet opening now on [view]'s window, or null when none was copied for it. */
    @Nullable
    private static Shot fresh(View view) {
        Shot now = shot;
        if (now == null || SystemClock.uptimeMillis() - now.at > FRESH_MS) return null;
        Window window = now.of.get();
        return window != null && window.peekDecorView() == view.getRootView() ? now : null;
    }

    /** Puts glass on the bottom sheet of [activity]'s screen, or takes all of it off with the switch off. */
    static void look(Activity activity, View decor) {
        try {
            if (!on()) {
                restoreAll();
                return;
            }
            View sheet = sheet(decor);
            if (sheet == null) return;
            Drawable background = sheet.getBackground();
            if (background instanceof Panel) {
                ((Panel) background).clearFills(sheet);
                return;
            }
            if (background == null || background == passedOver.get()) return;
            Probe probe = Probe.of(sheet);
            if (probe == null || !probe.rounded) {
                passedOver = new WeakReference<>(background);
                return;
            }
            Panel panel = dress(sheet, probe, true);
            Shot now = fresh(sheet);
            if (now != null) panel.picture(now);
            HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_SHEETS);
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " sheet", failure);
        }
    }

    /** Puts glass on the box of the pop-up or dialog whose window's root is [root]. */
    static void popup(Activity activity, ViewGroup root) {
        try {
            if (!on()) return;
            Boolean first = FIRST.get(root);
            if (first != null && first) return;
            if (root.getWidth() <= 0 || root.getHeight() <= 0) {
                if (first == null) await(activity, root);
                return;
            }
            dressPopup(activity, root);
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " popup", failure);
        }
    }

    /** Dresses the box of the pop-up on [root], or takes off what was put back into it; its panel, or null. */
    @Nullable
    private static Panel dressPopup(Activity activity, ViewGroup root) {
        View box = box(root);
        if (box == null) {
            if (root.getWidth() > 0) note("window with nothing to dress", root);
            return null;
        }
        Drawable background = box.getBackground();
        if (background instanceof Panel) {
            ((Panel) background).clearFills(box);
            return (Panel) background;
        }
        Probe probe = Probe.of(box);
        if (probe == null) return null;
        note("in its own window", root);
        Panel panel = dress(box, probe, false);
        panel.rows = new CouiMenuRows(panel.night, panel.density, false);
        WeakReference<Panel> waiting = new WeakReference<>(panel);
        copy(activity.getWindow(), taken -> {
            Panel still = waiting.get();
            if (still != null) still.picture(taken);
        });
        HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_MENUS);
        return panel;
    }

    /**
     * A pop-up just added: dressed and laid out as a menu before it's first drawn, kept unseen while that moves things,
     * and then opened from the finger.
     */
    private static void await(Activity activity, ViewGroup root) {
        FIRST.put(root, Boolean.TRUE);
        WeakReference<Activity> screen = new WeakReference<>(activity);
        WeakReference<ViewGroup> window = new WeakReference<>(root);
        root.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            private int passes;
            private boolean stilled;
            private WeakReference<View> unseen = new WeakReference<>(null);

            @Override
            public boolean onPreDraw() {
                ViewGroup again = window.get();
                if (again == null) return true;
                boolean opened = false;
                try {
                    Activity still = screen.get();
                    Panel panel = still == null || !on() ? null : dressPopup(still, again);
                    View box = panel == null ? null : panel.owner.get();
                    if (box != null && panel.rows != null) {
                        boolean moved = ++passes < 5 && panel.rows.keep(again, box, panel.insets);
                        // The system's own animation for the window comes off, which takes a pass as well.
                        if (!stilled && panel.rows.found()) {
                            stilled = true;
                            moved |= stillWindow(again);
                        }
                        if (moved) {
                            box.setAlpha(0f);
                            unseen = new WeakReference<>(box);
                            return false;
                        }
                        if (panel.rows.found()) {
                            open(box);
                            opened = true;
                        }
                    }
                } catch (Throwable failure) {
                    HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " first", failure);
                }
                View hidden = unseen.get();
                if (hidden != null && !opened) hidden.setAlpha(1f);
                again.getViewTreeObserver().removeOnPreDrawListener(this);
                FIRST.put(again, Boolean.FALSE);
                return true;
            }
        });
    }

    /** Opens the menu [box] from where the finger came down, or else from its top corner nearer the screen's side. */
    private static void open(View box) {
        float x = fingerX, y = fingerY;
        if (SystemClock.uptimeMillis() - fingerAt > FINGER_MS) {
            int[] at = new int[2];
            box.getLocationOnScreen(at);
            boolean right = at[0] + box.getWidth() / 2 > box.getResources().getDisplayMetrics().widthPixels / 2;
            x = right ? at[0] + box.getWidth() : at[0];
            y = at[1];
        }
        CouiMenuRows.open(box, x, y);
    }

    /** The system's own animation for a pop-up window is held off while the menu opens on ColorOS's. */
    private static boolean stillWindow(ViewGroup root) {
        if (!CouiMenuRows.popupWindow(root)) return false;
        WindowManager.LayoutParams params = (WindowManager.LayoutParams) root.getLayoutParams();
        int animation = params.windowAnimations;
        if (animation == 0) return false;
        params.windowAnimations = 0;
        CouiMenuRows.update(root, params);
        // Put back once it's open, so it still leaves as it did.
        WeakReference<ViewGroup> window = new WeakReference<>(root);
        root.postDelayed(() -> {
            ViewGroup still = window.get();
            if (still == null || !(still.getLayoutParams() instanceof WindowManager.LayoutParams)) return;
            WindowManager.LayoutParams now = (WindowManager.LayoutParams) still.getLayoutParams();
            now.windowAnimations = animation;
            CouiMenuRows.update(still, now);
        }, 700);
        return true;
    }

    /** Puts glass on a menu drawn in [activity]'s own window, if a tap has just brought one up. */
    static void inScreen(Activity activity) {
        try {
            if (!on()) return;
            View decor = activity.getWindow().peekDecorView();
            if (!(decor instanceof ViewGroup)) return;
            View box = CouiMenuRows.inScreen((ViewGroup) decor);
            if (box == null || box.getBackground() instanceof Panel) return;
            Probe probe = Probe.of(box);
            if (probe == null || !probe.rounded) return;
            note("in the screen's window", box);
            Panel panel = dress(box, probe, false);
            panel.inScreenWindow = true;
            panel.rows = new CouiMenuRows(panel.night, panel.density, true);
            Shot now = fresh(box);
            if (now != null) panel.picture(now);
            HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_MENUS);
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " screen", failure);
        }
    }

    /** Whether [view] paints a rounded fill, or has the glass on already. */
    static boolean rounded(View view) {
        if (view.getBackground() instanceof Panel) return true;
        Probe probe = Probe.of(view);
        return probe != null && probe.rounded;
    }

    /**
     * Writes what a menu was built of into the diagnostic report, the first few only: each view's class, id, size in dp,
     * background's class and whether it takes a tap, three deep. Nothing a view shows goes in.
     */
    static void note(String where, View view) {
        if (NOTED.size() >= MOST_NOTES) return;
        StringBuilder made = new StringBuilder("menu ").append(where).append(": ");
        describe(view, made, 0);
        String text = made.toString();
        if (NOTED.add(text)) Logger.printInfo(() -> text);
    }

    private static void describe(View view, StringBuilder out, int depth) {
        float density = view.getResources().getDisplayMetrics().density;
        out.append(view.getClass().getName());
        int id = view.getId();
        if (id != View.NO_ID && (id >>> 24) != 0) {
            try {
                out.append('#').append(view.getResources().getResourceEntryName(id));
            } catch (Resources.NotFoundException unnamed) {
                // A generated id has no name.
            }
        }
        out.append(' ').append(Math.round(view.getWidth() / density)).append('x')
                .append(Math.round(view.getHeight() / density));
        if (view.getBackground() != null) out.append(" on ").append(view.getBackground().getClass().getName());
        if (view.isClickable()) out.append(" tap");
        if (!(view instanceof ViewGroup) || depth >= 3) return;
        ViewGroup group = (ViewGroup) view;
        if (group.getChildCount() == 0) return;
        out.append(" [");
        for (int i = 0; i < Math.min(4, group.getChildCount()); i++) {
            if (i > 0) out.append(", ");
            describe(group.getChildAt(i), out, depth + 1);
        }
        if (group.getChildCount() > 4) out.append(", +").append(group.getChildCount() - 4);
        out.append(']');
    }

    /**
     * The box a pop-up draws itself in: its shallowest view with a rounded fill over most of the window, or else one
     * with a square fill of the screen's shade over nearly all of it. Null for a window too small or too big to be a
     * menu or a dialog.
     */
    @Nullable
    private static View box(ViewGroup root) {
        DisplayMetrics screen = root.getResources().getDisplayMetrics();
        int width = root.getWidth(), height = root.getHeight();
        if (width < 120 * screen.density || height < 80 * screen.density) return null;
        View square = null;
        List<View> level = new ArrayList<>();
        level.add(root);
        for (int depth = 0; depth <= 6 && !level.isEmpty(); depth++) {
            List<View> below = new ArrayList<>();
            for (View view : level) {
                if (view.getVisibility() != View.VISIBLE) continue;
                if (view.getWidth() >= width * 0.6f && view.getHeight() >= height * 0.5f
                        && view.getWidth() >= 120 * screen.density && view.getWidth() <= screen.widthPixels * 0.96f
                        && view.getHeight() >= 80 * screen.density && view.getHeight() <= screen.heightPixels * 0.85f) {
                    if (view.getBackground() instanceof Panel) return view;
                    Probe probe = Probe.of(view);
                    if (probe != null && probe.rounded) return view;
                    if (square == null && probe != null && view.getWidth() >= width * 0.85f
                            && view.getHeight() >= height * 0.85f && screenShade(probe.colour)) {
                        square = view;
                    }
                }
                if (view instanceof ViewGroup) {
                    ViewGroup group = (ViewGroup) view;
                    for (int i = 0; i < group.getChildCount(); i++) below.add(group.getChildAt(i));
                }
            }
            level = below;
        }
        return square;
    }

    /** A grey as dark as a dark screen's, or as light as a light one's. */
    private static boolean screenShade(int colour) {
        float[] hsv = new float[3];
        Color.colorToHSV(colour, hsv);
        return hsv[2] <= 0.22f && hsv[1] <= 0.35f || hsv[2] >= 0.9f && hsv[1] <= 0.08f;
    }

    /**
     * What a background paints: how far in from each edge its solid part starts, whether that part's corners are
     * round, and the colour in its middle.
     */
    private static final class Probe {
        final boolean rounded;
        final int colour;
        final Rect insets;

        private Probe(boolean rounded, int colour, Rect insets) {
            this.rounded = rounded;
            this.colour = colour;
            this.insets = insets;
        }

        /** Null when [view] has no background or it doesn't paint its middle solid. */
        @Nullable
        static Probe of(View view) {
            Drawable background = view.getBackground();
            int width = view.getWidth(), height = view.getHeight();
            if (background == null || width < 4 || height < 4) return null;
            Rect old = background.copyBounds();
            Bitmap bitmap = null;
            try {
                int small = Math.max(1, width / 4), tall = Math.max(1, height / 4);
                bitmap = Bitmap.createBitmap(small, tall, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bitmap);
                canvas.scale(small / (float) width, tall / (float) height);
                background.setBounds(0, 0, width, height);
                background.draw(canvas);
                int middle = bitmap.getPixel(small / 2, tall / 2);
                if (Color.alpha(middle) < 0xc0) return null;
                // A dialog's fill often stands in from its window's edges, and a drawn shadow isn't solid.
                int left = 0, top = 0, right = 0, bottom = 0;
                while (left < small / 2 && Color.alpha(bitmap.getPixel(left, tall / 2)) < 0xc0) left++;
                while (top < tall / 2 && Color.alpha(bitmap.getPixel(small / 2, top)) < 0xc0) top++;
                while (right < small / 2 && Color.alpha(bitmap.getPixel(small - 1 - right, tall / 2)) < 0xc0) right++;
                while (bottom < tall / 2 && Color.alpha(bitmap.getPixel(small / 2, tall - 1 - bottom)) < 0xc0) {
                    bottom++;
                }
                boolean rounded = Color.alpha(bitmap.getPixel(left, top)) < 0x80 || roundOutline(view);
                float across = width / (float) small, down = height / (float) tall;
                return new Probe(rounded, middle, new Rect(Math.round(left * across), Math.round(top * down),
                        Math.round(right * across), Math.round(bottom * down)));
            } catch (Throwable failure) {
                return null;
            } finally {
                background.setBounds(old);
                if (bitmap != null) bitmap.recycle();
            }
        }

        /** Whether [view] is rounded by the outline it's clipped to, its fill being square. */
        private static boolean roundOutline(View view) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !view.getClipToOutline()) return false;
            ViewOutlineProvider provider = view.getOutlineProvider();
            if (provider == null) return false;
            Outline outline = new Outline();
            provider.getOutline(view, outline);
            return outline.getRadius() > 0f;
        }
    }

    private static Panel dress(View box, Probe probe, boolean sheet) {
        boolean night = Color.luminance(probe.colour) < 0.5f;
        float density = box.getResources().getDisplayMetrics().density;
        Panel panel = new Panel(box, box.getBackground(), sheet, night,
                (sheet ? SHEET_CORNER_DP : MENU_CORNER_DP) * density, density, probe.colour, probe.insets);
        panel.provider = box.getOutlineProvider();
        panel.clipped = box.getClipToOutline();
        set(box, panel);
        box.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        box.setClipToOutline(true);
        panel.clearFills(box);
        Keeper keeper = new Keeper(box, panel);
        box.getViewTreeObserver().addOnPreDrawListener(keeper);
        box.addOnAttachStateChangeListener(keeper);
        panel.keeper = keeper;
        DRESSED.put(box, new WeakReference<>(panel));
        return panel;
    }

    /** Gives [view] the background [drawable] and leaves its padding as it was. */
    static void set(View view, @Nullable Drawable drawable) {
        int left = view.getPaddingLeft(), top = view.getPaddingTop();
        int right = view.getPaddingRight(), bottom = view.getPaddingBottom();
        view.setBackground(drawable);
        view.setPadding(left, top, right, bottom);
    }

    static void restoreAll() {
        if (DRESSED.isEmpty()) return;
        for (View box : new ArrayList<>(DRESSED.keySet())) {
            WeakReference<Panel> held = box == null ? null : DRESSED.get(box);
            Panel panel = held == null ? null : held.get();
            if (panel == null) continue;
            if (panel.keeper != null) panel.keeper.stop(box);
            // The rows first: a row's own fill, taken off before the light went on it, goes back after.
            if (panel.rows != null) panel.rows.restore(box.getRootView());
            if (box.getBackground() == panel) set(box, panel.original);
            box.setOutlineProvider(panel.provider);
            box.setClipToOutline(panel.clipped);
            for (Map.Entry<View, Drawable> entry : panel.cleared.entrySet()) {
                if (entry.getKey().getBackground() == null) set(entry.getKey(), entry.getValue());
            }
            panel.cleared.clear();
        }
        DRESSED.clear();
    }

    /**
     * Instagram puts a sheet's own background back as it's dragged, so before each frame the glass goes back on; and a
     * panel that has moved is drawn again, for the picture in it to stay where it was on the screen.
     */
    private static final class Keeper implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private final WeakReference<View> box;
        private final Panel panel;
        private final int[] at = new int[2];
        private int x = Integer.MIN_VALUE, y;
        /** Whether a sheet was on screen at the last frame: one coming up again takes a new picture. */
        private boolean up;
        /** How many times Instagram's background was taken back lately, and since when: it isn't fought for ever. */
        private int taken;
        private long since;

        Keeper(View box, Panel panel) {
            this.box = new WeakReference<>(box);
            this.panel = panel;
        }

        @Override
        public boolean onPreDraw() {
            try {
                View view = box.get();
                if (view == null) return true;
                if (view.getBackground() != panel) {
                    long now = SystemClock.uptimeMillis();
                    if (now - since > 1000) {
                        since = now;
                        taken = 0;
                    }
                    if (++taken > 30) {
                        stop(view);
                        return true;
                    }
                    panel.original = view.getBackground();
                    set(view, panel);
                }
                view.getLocationOnScreen(at);
                if (at[0] != x || at[1] != y) {
                    x = at[0];
                    y = at[1];
                    view.invalidate();
                }
                if (panel.sheet) {
                    boolean shows = view.isShown() && onScreen(view);
                    if (shows && !up) panel.picture(fresh(view));
                    up = shows;
                }
                // A menu's list binds its rows afresh, and they're laid out again before they're seen.
                if (panel.rows != null && panel.rows.keep(view.getRootView(), view, panel.insets)) return false;
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " keep", failure);
                View view = box.get();
                if (view != null) stop(view);
            }
            return true;
        }

        void stop(View view) {
            view.getViewTreeObserver().removeOnPreDrawListener(this);
            view.removeOnAttachStateChangeListener(this);
        }

        @Override
        public void onViewAttachedToWindow(@NonNull View view) {
            view.getViewTreeObserver().removeOnPreDrawListener(this);
            view.getViewTreeObserver().addOnPreDrawListener(this);
        }

        @Override
        public void onViewDetachedFromWindow(@NonNull View view) {
            view.getViewTreeObserver().removeOnPreDrawListener(this);
            up = false;
        }
    }

    // ---- the picture behind ----

    /** A blurred copy of a screen, or one still to be blurred. */
    private static final class Shot {
        final Bitmap picture;
        final float x, y;
        final long at = SystemClock.uptimeMillis();
        final WeakReference<Window> of;
        private boolean blurred;

        Shot(Bitmap picture, float x, float y, Window of) {
            this.picture = picture;
            this.x = x;
            this.y = y;
            this.of = new WeakReference<>(of);
        }

        Bitmap blurred() {
            if (!blurred) {
                blurred = true;
                blur(picture, BLUR);
            }
            return picture;
        }
    }

    private interface Taken {
        void take(Shot shot);
    }

    /** Copies [window]'s pixels small and hands them on, on the main thread. */
    private static void copy(Window window, Taken then) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) pixels(window, then);
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private static void pixels(Window window, Taken then) {
        View decor = window.peekDecorView();
        if (decor == null || decor.getWidth() < SHRINK || decor.getHeight() < SHRINK) return;
        int[] at = new int[2];
        decor.getLocationOnScreen(at);
        Bitmap picture = Bitmap.createBitmap(decor.getWidth() / SHRINK, decor.getHeight() / SHRINK,
                Bitmap.Config.ARGB_8888);
        Shot taken = new Shot(picture, at[0], at[1], window);
        try {
            PixelCopy.request(window, picture, result -> {
                try {
                    if (result == PixelCopy.SUCCESS) then.take(taken);
                } catch (Throwable failure) {
                    HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " picture", failure);
                }
            }, new Handler(Looper.getMainLooper()));
        } catch (IllegalArgumentException noSurface) {
            // A window that hasn't drawn yet has nothing to copy: the panel stays solid.
        }
    }

    /**
     * ColorOS's two colours over one pixel of the picture, as coui_popup_list_mix_blur and coui_popup_list_blend_blur
     * give them: the pixel's brightness goes six tenths of the way to the mix's, then the blend is overlaid.
     */
    static int glass(int colour, boolean night) {
        float red = Color.red(colour) / 255f, green = Color.green(colour) / 255f, blue = Color.blue(colour) / 255f;
        float mix = (night ? 0x26 : 0xcd) / 255f;
        float shift = mix - (0.3f * red + 0.59f * green + 0.11f * blue);
        float r = red + shift, g = green + shift, b = blue + shift;
        float low = Math.min(r, Math.min(g, b)), high = Math.max(r, Math.max(g, b));
        // Brought back into range about its brightness, as the luminosity blend does.
        float keep = low < 0f ? mix / (mix - low) : high > 1f ? (1f - mix) / (high - mix) : 1f;
        r = mix + (r - mix) * keep;
        g = mix + (g - mix) * keep;
        b = mix + (b - mix) * keep;
        red += (r - red) * 0.6f;
        green += (g - green) * 0.6f;
        blue += (b - blue) * 0.6f;
        float blend = (night ? 0x26 : 0xee) / 255f, much = night ? 0.6f : 0.75f;
        red += (overlay(blend, red) - red) * much;
        green += (overlay(blend, green) - green) * much;
        blue += (overlay(blend, blue) - blue) * much;
        return Color.rgb(Math.round(red * 255f), Math.round(green * 255f), Math.round(blue * 255f));
    }

    private static float overlay(float top, float under) {
        return under < 0.5f ? 2f * top * under : 1f - 2f * (1f - top) * (1f - under);
    }

    /** What the glass's lit edge is where it lies over [colour]: twice as bright, and a little more over the dark. */
    static int lit(int colour) {
        float red = Color.red(colour) / 255f, green = Color.green(colour) / 255f, blue = Color.blue(colour) / 255f;
        float dark = 1f - Math.min(1f, (0.2126f * red + 0.7152f * green + 0.0722f * blue) * 1.2f);
        float more = dark * dark * dark * dark * 0.1f;
        return Color.rgb(Math.round(Math.min(1f, 2f * (red + more)) * 255f),
                Math.round(Math.min(1f, 2f * (green + more)) * 255f),
                Math.round(Math.min(1f, 2f * (blue + more)) * 255f));
    }

    /**
     * A rounded rectangle with ColorOS's smooth corners in [out], square at the foot with [squareFoot]: each corner is
     * the curve |x|^2.5 + |y|^2.5 = r^2.5, which leaves the straight side sooner than a circle's arc would look to.
     */
    static void smooth(Path out, RectF in, float radius, boolean squareFoot) {
        out.rewind();
        float r = Math.max(0f, Math.min(radius, Math.min(in.width(), in.height()) / 2f));
        if (r == 0f) {
            out.addRect(in, Path.Direction.CW);
            return;
        }
        float w = in.width(), h = in.height();
        double diagonal = Math.pow(0.5, 1.0 / CORNER_WEIGHT);
        int steps = Math.max(1, (int) Math.ceil(Math.sqrt(r * (CORNER_WEIGHT - 1) * diagonal / (4 * 0.05))));
        double[] curve = new double[steps + 1];
        for (int i = 0; i <= steps; i++) {
            curve[i] = Math.pow(1 - Math.pow(diagonal * i / steps, CORNER_WEIGHT), 1.0 / CORNER_WEIGHT);
        }
        out.moveTo(in.left + r, in.top);
        for (int corner = 0; corner < 4; corner++) {
            if (squareFoot && (corner == 1 || corner == 2)) {
                out.lineTo(corner == 1 ? in.right : in.left, in.bottom);
                continue;
            }
            for (int i = 0; i <= 2 * steps; i++) {
                boolean early = i <= steps;
                int at = early ? i : 2 * steps - i;
                double a = diagonal * at / steps, b = curve[at];
                float x = (float) (r * (early ? a : b)), y = (float) (r * (early ? b : a));
                if (corner == 0) out.lineTo(in.left + w - r + x, in.top + r - y);
                else if (corner == 1) out.lineTo(in.left + w - r + y, in.top + h - r + x);
                else if (corner == 2) out.lineTo(in.left + r - x, in.top + h - r + y);
                else out.lineTo(in.left + r - y, in.top + r - x);
            }
        }
        out.close();
    }

    static boolean recycler(View view) {
        for (Class<?> type = view.getClass(); type != null && type != ViewGroup.class; type = type.getSuperclass()) {
            if (type.getName().equals(LIST)) return true;
        }
        return false;
    }

    /** Where [view] is on the screen as laid out, without the scaling or moving it may be in the middle of. */
    private static void resting(View view, int[] out) {
        View root = view.getRootView();
        root.getLocationOnScreen(out);
        for (View child = view; child != root; ) {
            ViewParent parent = child.getParent();
            if (!(parent instanceof View)) break;
            out[0] += child.getLeft() - ((View) parent).getScrollX();
            out[1] += child.getTop() - ((View) parent).getScrollY();
            child = (View) parent;
        }
    }

    /** Three box blurs of [radius] each way, near enough to a Gaussian one. */
    static void blur(Bitmap picture, int radius) {
        int width = picture.getWidth(), height = picture.getHeight();
        int[] pixels = new int[width * height];
        int[] spare = new int[width * height];
        picture.getPixels(pixels, 0, width, 0, 0, width, height);
        for (int pass = 0; pass < 3; pass++) {
            box(pixels, spare, width, height, radius, 1, width);
            box(spare, pixels, height, width, radius, width, 1);
        }
        picture.setPixels(pixels, 0, width, 0, 0, width, height);
    }

    /**
     * Averages each run of 2r+1 pixels along {@code lines} lines of {@code length}, {@code step} apart within a line and
     * {@code next} from one line to the next, repeating the end pixels past the ends.
     */
    private static void box(int[] from, int[] to, int length, int lines, int r, int step, int next) {
        int count = 2 * r + 1;
        for (int line = 0; line < lines; line++) {
            int start = line * next;
            int red = 0, green = 0, blue = 0;
            for (int i = -r; i <= r; i++) {
                int p = from[start + Math.max(0, Math.min(length - 1, i)) * step];
                red += (p >> 16) & 0xff;
                green += (p >> 8) & 0xff;
                blue += p & 0xff;
            }
            for (int i = 0; i < length; i++) {
                to[start + i * step] = 0xff000000 | (red / count) << 16 | (green / count) << 8 | (blue / count);
                int in = from[start + Math.min(length - 1, i + r + 1) * step];
                int out = from[start + Math.max(0, i - r) * step];
                red += ((in >> 16) & 0xff) - ((out >> 16) & 0xff);
                green += ((in >> 8) & 0xff) - ((out >> 8) & 0xff);
                blue += (in & 0xff) - (out & 0xff);
            }
        }
    }

    // ---- the glass ----

    /**
     * A panel's background: the blurred picture behind in ColorOS's glass colours, a soft light just inside its edge,
     * and a rim lit along the top and foot.
     */
    private static final class Panel extends Drawable {
        private final WeakReference<View> owner;
        @Nullable Drawable original;
        @Nullable ViewOutlineProvider provider;
        boolean clipped;
        @Nullable Keeper keeper;
        /** A pop-up's rows, laid out as a menu's when it is one. Null for a sheet. */
        @Nullable CouiMenuRows rows;
        /** The fills taken off views in the box, and the backgrounds looked at and left on. */
        final Map<View, Drawable> cleared = new WeakHashMap<>();
        private final Map<View, Integer> left = new WeakHashMap<>();
        final boolean sheet;
        /** A menu drawn in the screen's own window, where whatever put it there may move it about. */
        boolean inScreenWindow;
        private final boolean night;
        /** The colour Instagram's fill had. */
        private final int shade;
        private final Rect insets;
        private final float radius;
        private final float density;
        @Nullable private BitmapShader shader;
        /** The picture as the lit rim shows it, in the dark. */
        @Nullable private BitmapShader bright;
        private float pictureX, pictureY;
        private int drawnX, drawnY;

        private final Paint blurred = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Paint solid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final Path line = new Path();
        private final RectF edge = new RectF();
        private final Matrix placed = new Matrix();
        private final int[] at = new int[2];

        Panel(View view, @Nullable Drawable original, boolean sheet, boolean night, float radius, float density,
                int shade, Rect insets) {
            this.owner = new WeakReference<>(view);
            this.original = original;
            this.sheet = sheet;
            this.night = night;
            this.shade = shade;
            this.insets = insets;
            this.radius = radius;
            this.density = density;
            glow.setStyle(Paint.Style.STROKE);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1f, density));
        }

        /** Puts [shot] behind the glass, or with none makes the panel solid again. */
        void picture(@Nullable Shot shot) {
            if (shot == null) {
                shader = null;
                bright = null;
            } else {
                Bitmap picture = shot.blurred();
                int width = picture.getWidth(), height = picture.getHeight();
                int[] pixels = new int[width * height];
                picture.getPixels(pixels, 0, width, 0, 0, width, height);
                for (int i = 0; i < pixels.length; i++) pixels[i] = glass(pixels[i], night);
                shader = shaded(pixels, width, height);
                if (night) {
                    for (int i = 0; i < pixels.length; i++) pixels[i] = lit(pixels[i]);
                    bright = shaded(pixels, width, height);
                }
                pictureX = shot.x;
                pictureY = shot.y;
            }
            blurred.setShader(shader);
            invalidateSelf();
        }

        private static BitmapShader shaded(int[] pixels, int width, int height) {
            Bitmap bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
            return new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }

        /** Takes off the fills in the panel's own shade on views as wide as it, so the glass shows. */
        void clearFills(View box) {
            clear(box, box.getWidth() - insets.left - insets.right, 0);
        }

        private void clear(View at, int width, int depth) {
            if (depth > 7 || !(at instanceof ViewGroup)) return;
            ViewGroup group = (ViewGroup) at;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                // What lies over a list, a field to type in for one, keeps its fill, or the list would read through.
                if (overList(group, i)) continue;
                Drawable background = child.getBackground();
                if (background != null && !(background instanceof Panel) && child.getWidth() >= width * 0.9f
                        && child.getHeight() >= 24 * density) {
                    Integer seen = left.get(child);
                    if (seen == null || seen != System.identityHashCode(background)) {
                        Probe probe = Probe.of(child);
                        if (probe != null && surface(probe.colour)) {
                            cleared.put(child, background);
                            set(child, null);
                        } else {
                            left.put(child, System.identityHashCode(background));
                        }
                    }
                }
                clear(child, width, depth + 1);
            }
        }

        /** The panel's own shade, or the screen's: black in the dark, white in the light. */
        private boolean surface(int colour) {
            int red = Color.red(colour), green = Color.green(colour), blue = Color.blue(colour);
            if (Math.abs(red - Color.red(shade)) <= 8 && Math.abs(green - Color.green(shade)) <= 8
                    && Math.abs(blue - Color.blue(shade)) <= 8) {
                return true;
            }
            return night ? Math.max(red, Math.max(green, blue)) <= 10 : Math.min(red, Math.min(green, blue)) >= 250;
        }

        /** Whether the child [index] of [group] lies over a scrolling list drawn before it. */
        private static boolean overList(ViewGroup group, int index) {
            View child = group.getChildAt(index);
            for (int i = 0; i < index; i++) {
                View under = group.getChildAt(i);
                if (under.getVisibility() == View.VISIBLE && under.getTop() < child.getBottom()
                        && under.getBottom() > child.getTop() && under.getLeft() < child.getRight()
                        && under.getRight() > child.getLeft() && scrolls(under, 0)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean scrolls(View view, int depth) {
            if (view instanceof ScrollView || view instanceof AbsListView || view.canScrollVertically(1)
                    || view.canScrollVertically(-1)) {
                return true;
            }
            if (!(view instanceof ViewGroup)) return false;
            if (recycler(view)) return true;
            if (depth >= 3) return false;
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (scrolls(group.getChildAt(i), depth + 1)) return true;
            }
            return false;
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect bounds = getBounds();
            edge.set(bounds.left + insets.left, bounds.top + insets.top,
                    bounds.right - insets.right, bounds.bottom - insets.bottom);
            if (edge.width() <= 0 || edge.height() <= 0) return;
            smooth(shape, edge, radius, sheet);
            View view = owner.get();
            if (view != null) {
                // What is in the screen's window may slide, and the picture stays where it was taken; a pop-up's own
                // window only grows into its place.
                if (sheet || inScreenWindow) view.getLocationOnScreen(at);
                else resting(view, at);
                drawnX = at[0];
                drawnY = at[1];
            }
            if (shader != null && view != null) {
                placed.setScale(SHRINK, SHRINK);
                placed.postTranslate(pictureX - drawnX, pictureY - drawnY);
                shader.setLocalMatrix(placed);
                if (bright != null) bright.setLocalMatrix(placed);
                canvas.drawPath(shape, blurred);
            } else {
                // ColorOS's own colour for a menu it can't blur behind.
                solid.setColor(night ? 0xff242424 : 0xffffffff);
                canvas.drawPath(shape, solid);
            }

            // The soft light just inside the edge: strokes one over another, fading in over 16dp.
            canvas.save();
            canvas.clipPath(shape);
            glow.setColor(night ? 0x03ffffff : 0x17ffffff);
            for (int i = 1; i <= 6; i++) {
                glow.setStrokeWidth(32 * density * i / 6f);
                canvas.drawPath(shape, glow);
            }
            canvas.restore();

            // The rim: bright along the top, a little brighter at the foot, and gone down the sides.
            float half = rim.getStrokeWidth() / 2f;
            edge.inset(half, half);
            // A sheet's foot runs off the screen.
            if (sheet) edge.bottom += radius + rim.getStrokeWidth();
            smooth(line, edge, radius - half, sheet);
            float round = Math.min(0.45f, radius / Math.max(1f, edge.height()));
            boolean own = shader != null && night && bright != null;
            int top = own ? 0xffffffff : night ? 0x40ffffff : 0xa8ffffff;
            int part = (Math.round(Color.alpha(top) * 0.7f) << 24) | 0xffffff;
            int foot = sheet ? 0x00ffffff : top;
            LinearGradient along = new LinearGradient(0f, edge.top, 0f, edge.bottom,
                    new int[] {top, part, 0x00ffffff, 0x00ffffff, sheet ? 0x00ffffff : part, foot},
                    new float[] {0f, round * 0.35f, round, 1f - round, 1f - round * 0.35f, 1f},
                    Shader.TileMode.CLAMP);
            rim.setShader(own ? new ComposeShader(bright, along, PorterDuff.Mode.DST_IN) : along);
            canvas.drawPath(line, rim);
        }

        @Override
        public void getOutline(@NonNull Outline outline) {
            Rect bounds = getBounds();
            // A sheet's foot runs off the screen, so only its top corners round. The outline's arc is a little tighter
            // than the smooth corner drawn, so it doesn't cut into it.
            outline.setRoundRect(bounds.left + insets.left, bounds.top + insets.top, bounds.right - insets.right,
                    sheet ? bounds.bottom + Math.round(radius) : bounds.bottom - insets.bottom, radius * 0.82f);
        }

        /** The sizes Instagram's background asked for, so changing over lays nothing out again. */
        @Override
        public int getMinimumWidth() {
            return original == null ? 0 : original.getMinimumWidth();
        }

        @Override
        public int getMinimumHeight() {
            return original == null ? 0 : original.getMinimumHeight();
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
