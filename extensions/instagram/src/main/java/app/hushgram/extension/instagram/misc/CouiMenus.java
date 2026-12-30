/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 *
 * The panels' corners, dark glass and lit rim follow ColorOS 17's own menus, as its Clock app draws them.
 */
package app.hushgram.extension.instagram.misc;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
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
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.AbsListView;
import android.widget.ScrollView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import app.hushgram.extension.instagram.settings.FamilyNames;
import app.hushgram.extension.instagram.settings.Settings;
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
    /** The box blur's reach in the small copy, run three times. */
    private static final int BLUR = 4;
    private static final int MENU_CORNER_DP = 26;
    private static final int SHEET_CORNER_DP = 32;
    /** A sheet takes a picture copied at most this long before it showed. */
    private static final long FRESH_MS = 2000;

    /** Each box dressed and its panel, to undress it with the switch off. Neither keeps a view alive. Main thread. */
    private static final WeakHashMap<View, WeakReference<Panel>> DRESSED = new WeakHashMap<>();
    /** The latest copy of a screen made for a tap or a held finger, when, and of which window. Main thread. */
    @Nullable private static Shot shot;
    /** A sheet's background found not to be a rounded fill, so it isn't drawn to look again. */
    private static WeakReference<Drawable> passedOver = new WeakReference<>(null);

    private CouiMenus() {
    }

    static boolean on() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Utils.settingsReady() && Settings.COUI_MENUS.get();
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
            View box = box(root);
            if (box == null) return;
            Drawable background = box.getBackground();
            if (background instanceof Panel) {
                ((Panel) background).clearFills(box);
                return;
            }
            Probe probe = Probe.of(box);
            if (probe == null) return;
            Panel panel = dress(box, probe, false);
            WeakReference<Panel> waiting = new WeakReference<>(panel);
            copy(activity.getWindow(), taken -> {
                Panel still = waiting.get();
                if (still != null) still.picture(taken);
            });
            HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_MENUS);
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " popup", failure);
        }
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
    private static void set(View view, @Nullable Drawable drawable) {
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

    /** A panel's background: the blurred picture behind, a tint, a soft sheen at the top and a lit rim. */
    private static final class Panel extends Drawable {
        private final WeakReference<View> owner;
        @Nullable Drawable original;
        @Nullable ViewOutlineProvider provider;
        boolean clipped;
        @Nullable Keeper keeper;
        /** The fills taken off views in the box, and the backgrounds looked at and left on. */
        final Map<View, Drawable> cleared = new WeakHashMap<>();
        private final Map<View, Integer> left = new WeakHashMap<>();
        final boolean sheet;
        private final boolean night;
        /** The colour Instagram's fill had. */
        private final int shade;
        private final Rect insets;
        private final float radius;
        private final float density;
        @Nullable private BitmapShader shader;
        private float pictureX, pictureY;
        private int drawnX, drawnY;

        private final Paint blurred = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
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
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1f, density));
            ColorMatrix vivid = new ColorMatrix();
            vivid.setSaturation(1.5f);
            blurred.setColorFilter(new ColorMatrixColorFilter(vivid));
        }

        /** Puts [shot] behind the glass, or with none makes the panel solid again. */
        void picture(@Nullable Shot shot) {
            shader = shot == null ? null
                    : new BitmapShader(shot.blurred(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            blurred.setShader(shader);
            if (shot != null) {
                pictureX = shot.x;
                pictureY = shot.y;
            }
            invalidateSelf();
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
            for (Class<?> type = view.getClass(); type != null && type != ViewGroup.class; type = type.getSuperclass()) {
                if (type.getName().equals(LIST)) return true;
            }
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
            float bottom = sheet ? 0f : radius;
            shape.rewind();
            shape.addRoundRect(edge, new float[] {radius, radius, radius, radius, bottom, bottom, bottom, bottom},
                    Path.Direction.CW);
            View view = owner.get();
            if (view != null) {
                view.getLocationOnScreen(at);
                drawnX = at[0];
                drawnY = at[1];
            }
            if (shader != null && view != null) {
                placed.setScale(SHRINK, SHRINK);
                placed.postTranslate(pictureX - drawnX, pictureY - drawnY);
                shader.setLocalMatrix(placed);
                canvas.drawPath(shape, blurred);
                tint.setColor(night ? (sheet ? 0xc81c1c1f : 0xb81c1c1f) : (sheet ? 0xd8fafafa : 0xc8fafafa));
            } else {
                tint.setColor(night ? 0xff1c1c1f : 0xfffafafa);
            }
            canvas.drawPath(shape, tint);
            sheen.setShader(new LinearGradient(0f, edge.top, 0f, edge.top + 72 * density,
                    night ? 0x0effffff : 0x30ffffff, 0x00ffffff, Shader.TileMode.CLAMP));
            canvas.drawPath(shape, sheen);
            float half = rim.getStrokeWidth() / 2f;
            edge.inset(half, half);
            if (sheet) edge.bottom += radius;
            rim.setShader(new LinearGradient(edge.left, edge.top, edge.right, edge.bottom,
                    night ? new int[] {0x66ffffff, 0x18ffffff, 0x0cffffff, 0x3cffffff}
                            : new int[] {0x22000000, 0x0c000000, 0x0c000000, 0x18000000},
                    new float[] {0f, 0.3f, 0.72f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(edge, radius - half, radius - half, rim);
        }

        @Override
        public void getOutline(@NonNull Outline outline) {
            Rect bounds = getBounds();
            // A sheet's foot runs off the screen, so only its top corners round.
            outline.setRoundRect(bounds.left + insets.left, bounds.top + insets.top, bounds.right - insets.right,
                    sheet ? bounds.bottom + Math.round(radius) : bounds.bottom - insets.bottom, radius);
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
