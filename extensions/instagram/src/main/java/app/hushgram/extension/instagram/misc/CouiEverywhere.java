/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 *
 * The press and its light are COUI-Kit's by ItosEO (https://github.com/ItosEO/COUI-Kit, commit a57f766), as in
 * CouiButtons and CouiMotion.
 */
package app.hushgram.extension.instagram.misc;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.text.Layout;
import android.util.SparseArray;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.WeakHashMap;

import app.hushgram.extension.instagram.settings.FamilyNames;
import app.hushgram.extension.instagram.settings.Settings;
import app.hushgram.extension.shared.diagnostics.HookStatus;

/**
 * With ColorOS 17 buttons everywhere: discs on every bar at the top, a pill shape for every other button that paints
 * one, and ColorOS's press on whatever button a finger lands on.
 *
 * <p>Instagram's own backgrounds and colours stay. A pill is an outline that clips the button, with a lit rim drawn
 * over it, so a button Instagram restyles (Follow to Following) keeps working. An icon such as like or share gets no
 * disc of its own, only the press. The tab bar and a chat's messages are left alone.
 */
final class CouiEverywhere {
    static final String HOOK = "ColorOS everywhere";
    static final String COUNT_SHAPED = "ColorOS shaped buttons";

    /** Instagram's names for the tab bar, which has its own look, and for a chat's screen. */
    private static final String TAB_BAR = "tab_bar";
    private static final String CHAT = "thread_view_root";
    private static final String LIST = "androidx.recyclerview.widget.RecyclerView";
    private static final int VIEWS_AT_MOST = 3000;

    /** The views this class shaped, and the icon buttons it gave discs. Main thread. */
    private static final WeakHashMap<View, Boolean> SHAPED = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> DISCS = new WeakHashMap<>();
    /** Buttons found to have no shape to round, with what they looked like, so they aren't drawn to look again. */
    private static final WeakHashMap<View, Integer> PASSED = new WeakHashMap<>();
    /** The same for buttons in a top bar found to have something behind them already. */
    private static final WeakHashMap<View, Integer> BACKED = new WeakHashMap<>();
    /** What last moved each button pressed, to put it back before another does. */
    private static final WeakHashMap<View, WeakReference<Dress>> MOVED = new WeakHashMap<>();
    private static final SparseArray<String> NAMES = new SparseArray<>();

    private CouiEverywhere() {
    }

    static boolean on() {
        return CouiButtons.on() && Settings.COUI_BUTTONS_EVERYWHERE.get();
    }

    /** Dresses the buttons under [root], a window's, or gives all of them their own look back with the switch off. */
    static void look(View root) {
        try {
            if (!on()) {
                restoreAll();
                return;
            }
            if (root.getWidth() <= 0) return;
            visit(root, root.getWidth(), 0, false, false, new int[] {VIEWS_AT_MOST});
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK, failure);
        }
    }

    private static void visit(View view, int screen, int depth, boolean chat, boolean barred, int[] budget) {
        if (view.getVisibility() != View.VISIBLE || depth > 60 || budget[0]-- <= 0) return;
        String name = name(view);
        if (name.equals(TAB_BAR) || ours(view)) return;
        chat |= name.equals(CHAT);
        if (chat && list(view)) return;
        if (!barred && name.contains("action_bar") && topBar(view, screen)) {
            bar((ViewGroup) view);
            barred = true;
        }
        shape(view, screen);
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            visit(group.getChildAt(i), screen, depth + 1, chat, barred, budget);
        }
    }

    static void restoreAll() {
        for (View view : new ArrayList<>(SHAPED.keySet())) {
            if (view != null) undress(view);
        }
        SHAPED.clear();
        PASSED.clear();
        BACKED.clear();
        for (View view : new ArrayList<>(DISCS.keySet())) {
            if (view != null) CouiButtons.takeOff(view);
        }
        DISCS.clear();
    }

    // ---- the bars at the top ----

    private static boolean topBar(View view, int screen) {
        if (!(view instanceof ViewGroup)) return false;
        float density = view.getResources().getDisplayMetrics().density;
        if (view.getWidth() < screen * 0.9f || view.getHeight() < 40 * density || view.getHeight() > 120 * density) {
            return false;
        }
        int[] at = new int[2];
        view.getLocationInWindow(at);
        return at[1] < 160 * density;
    }

    /** A disc behind each bare icon button of [bar], smaller where they stand close. */
    private static void bar(ViewGroup bar) {
        List<View> found = new ArrayList<>();
        CouiButtons.headerButtons(bar, bar, found, 0);
        List<View> buttons = new ArrayList<>();
        for (View button : found) {
            if (CouiButtons.worn(button) == null) {
                int signature = signature(button);
                Integer backed = BACKED.get(button);
                if (backed != null && backed == signature) continue;
                if (!bareIcon(button, bar)) {
                    BACKED.put(button, signature);
                    continue;
                }
            }
            buttons.add(button);
        }
        float across = discSize(buttons);
        for (View button : buttons) {
            if (CouiButtons.worn(button) != null && !DISCS.containsKey(button)) continue;
            DISCS.put(button, Boolean.TRUE);
            CouiButtons.disc(button, across);
        }
    }

    /** Whether [button] is an icon with nothing behind it: not an avatar, a filled button or part of a search field. */
    private static boolean bareIcon(View button, ViewGroup bar) {
        Drawable background = button.getBackground();
        if (background != null && (ours(background) || filled(button))) return false;
        if (avatar(button)) return false;
        for (ViewParent up = button.getParent(); up instanceof ViewGroup && up != bar; up = up.getParent()) {
            View box = (View) up;
            if (box.getWidth() < bar.getWidth() * 0.95f && filled(box)) return false;
        }
        ViewParent parent = button.getParent();
        if (parent instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) parent;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (group.getChildAt(i) instanceof EditText) return false;
            }
        }
        return true;
    }

    private static boolean avatar(View view) {
        String name = name(view);
        if (name.contains("avatar") || name.contains("profile_pic") || name.contains("user_imageview")) return true;
        if (!(view instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (avatar(group.getChildAt(i))) return true;
        }
        return false;
    }

    /** ColorOS's 40dp, or less where two buttons stand closer than that. */
    private static float discSize(List<View> buttons) {
        if (buttons.size() < 2) return CouiButtons.DISC_DP;
        float density = buttons.get(0).getResources().getDisplayMetrics().density;
        List<Float> centres = new ArrayList<>();
        int[] at = new int[2];
        for (View button : buttons) {
            button.getLocationInWindow(at);
            centres.add(at[0] + button.getWidth() / 2f);
        }
        Collections.sort(centres);
        float apart = Float.MAX_VALUE;
        for (int i = 1; i < centres.size(); i++) apart = Math.min(apart, centres.get(i) - centres.get(i - 1));
        return Math.max(32f, Math.min(CouiButtons.DISC_DP, apart / density - 4f));
    }

    // ---- pills ----

    /** Rounds [view] into a pill when it's a button that paints a shape of its own. */
    private static void shape(View view, int screen) {
        if (CouiButtons.worn(view) != null) return;
        Clip clip = clipOf(view);
        if (clip != null) {
            if (clip.looked == signature(view)) return;
            undress(view);
        }
        if (!view.isClickable() && !view.hasOnClickListeners() || view.isLongClickable()) return;
        float density = view.getResources().getDisplayMetrics().density;
        int width = view.getWidth(), height = view.getHeight();
        if (height < 22 * density || height > 56 * density || width < 40 * density || width < height * 0.9f) return;
        int signature = signature(view);
        Integer passed = PASSED.get(view);
        if (passed != null && passed == signature) return;
        View face = face(view);
        if (face != null) {
            if (CouiButtons.worn(face) != null) return;
            Clip made = clipOf(face);
            if (made != null) {
                if (made.looked == signature(face)) return;
                undress(face);
            }
        }
        Painted painted = face == null || !holdsButton(view, new int[1], 0) ? null : Painted.of(face);
        // A square band right across the screen is a strip, not a button.
        if (painted == null || painted.square && painted.bounds.width() >= screen * 0.9f
                || spills(face, painted.bounds)) {
            PASSED.put(view, signature);
            return;
        }
        dress(face, painted);
    }

    /** [view] itself when it paints a button's shape, or else the one child filling it that does; null when neither. */
    @Nullable
    private static View face(View view) {
        ViewGroup group = view instanceof ViewGroup ? (ViewGroup) view : null;
        // A child shaped already is the face: nothing is drawn to find it again.
        for (int i = 0; group != null && i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (fills(child, view) && (clipOf(child) != null || CouiButtons.worn(child) != null)) return child;
        }
        if (paints(view)) return view;
        for (int i = 0; group != null && i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (fills(child, view) && paints(child)) return child;
        }
        return null;
    }

    private static boolean fills(View child, View view) {
        return child.getVisibility() == View.VISIBLE && child.getWidth() >= view.getWidth() * 0.85f
                && child.getHeight() >= view.getHeight() * 0.6f;
    }

    /** Whether a badge or a dot of [face]'s sits past its painted box, where a pill would cut it off. */
    private static boolean spills(View face, Rect box) {
        if (!(face instanceof ViewGroup)) return false;
        float density = face.getResources().getDisplayMetrics().density;
        ViewGroup group = (ViewGroup) face;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getWidth() > 24 * density
                    || child.getHeight() > 24 * density) {
                continue;
            }
            if (child.getLeft() < box.left || child.getTop() < box.top || child.getRight() > box.right
                    || child.getBottom() > box.bottom) {
                return true;
            }
        }
        return false;
    }

    private static boolean paints(View view) {
        Drawable background = view.getBackground();
        return background != null && !ours(background) && Painted.of(view) != null;
    }

    private static boolean filled(View view) {
        Drawable background = view.getBackground();
        if (background == null || ours(background)) return false;
        Painted painted = Painted.of(view);
        return painted != null && !painted.outline;
    }

    /** Whether [view] holds what a button does: a line of words at most and small pictures. */
    private static boolean holdsButton(View view, int[] lines, int depth) {
        if (view.getVisibility() != View.VISIBLE) return true;
        if (view instanceof EditText || view instanceof ProgressBar) return false;
        float density = view.getResources().getDisplayMetrics().density;
        if (view instanceof ImageView) return view.getWidth() <= 28 * density && view.getHeight() <= 28 * density;
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text == null || text.length() == 0) return true;
            Layout layout = ((TextView) view).getLayout();
            return (layout == null || layout.getLineCount() <= 1) && ++lines[0] <= 2;
        }
        if (!(view instanceof ViewGroup)) return true;
        if (depth >= 4) return false;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (!holdsButton(group.getChildAt(i), lines, depth + 1)) return false;
        }
        return true;
    }

    /** What a button looked like when it was looked at, to tell when Instagram has restyled it. */
    private static int signature(View view) {
        int signature = System.identityHashCode(view.getBackground());
        signature = 31 * signature + view.getWidth();
        signature = 31 * signature + view.getHeight();
        signature = 31 * signature + (view.isSelected() ? 1 : 0) + (view.isActivated() ? 2 : 0);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < Math.min(2, group.getChildCount()); i++) {
                signature = 31 * signature + System.identityHashCode(group.getChildAt(i).getBackground());
            }
        }
        return signature;
    }

    /** What we put on a shaped button: its outline, and what it had before. Held by the view alone. */
    private static final class Clip extends ViewOutlineProvider {
        final RectF insets;
        int looked;
        @Nullable ViewOutlineProvider provider;
        boolean clipped;
        @Nullable Drawable foreground;
        @Nullable Dress dress;

        Clip(RectF insets) {
            this.insets = insets;
        }

        @Override
        public void getOutline(View view, Outline outline) {
            int left = Math.round(insets.left), top = Math.round(insets.top);
            int right = view.getWidth() - Math.round(insets.right);
            int bottom = view.getHeight() - Math.round(insets.bottom);
            if (right > left && bottom > top) outline.setRoundRect(left, top, right, bottom, (bottom - top) / 2f);
        }
    }

    @Nullable
    private static Clip clipOf(View view) {
        ViewOutlineProvider provider = view.getOutlineProvider();
        return provider instanceof Clip ? (Clip) provider : null;
    }

    private static void dress(View face, Painted painted) {
        RectF insets = new RectF(painted.bounds.left, painted.bounds.top,
                face.getWidth() - painted.bounds.right, face.getHeight() - painted.bounds.bottom);
        boolean night = CouiButtons.night(face);
        int seen = CouiButtons.seenOn(painted.colour, night ? Color.BLACK : Color.WHITE);
        float[] hsv = new float[3];
        Color.colorToHSV(seen, hsv);
        boolean contrast = night ? hsv[2] > 0.6f : hsv[2] < 0.4f;
        // ColorOS lights the rim of a filled button, not of a grey one.
        int rim = painted.outline ? Dress.STROKE : CouiButtons.vivid(seen) || contrast ? Dress.LIT
                : Color.alpha(painted.colour) < 0xc0 ? Dress.FAINT : Dress.NONE;
        Clip clip = new Clip(insets);
        clip.looked = signature(face);
        clip.provider = face.getOutlineProvider();
        clip.clipped = face.getClipToOutline();
        face.setOutlineProvider(clip);
        face.setClipToOutline(true);
        Drawable foreground = face.getForeground();
        if (foreground instanceof Dress) {
            // Instagram gave the button an outline of its own since: what was drawn over it before comes off first.
            foreground = ((Dress) foreground).replaced;
            face.setForeground(foreground);
        }
        if (foreground == null || foreground instanceof RippleDrawable) {
            Dress dress = new Dress(face, insets, rim, painted.colour, night, false);
            dress.replaced = foreground;
            clip.foreground = foreground;
            clip.dress = dress;
            face.setForeground(dress);
        }
        SHAPED.put(face, Boolean.TRUE);
        HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_SHAPED);
    }

    static void undress(View view) {
        Clip clip = clipOf(view);
        if (clip == null) return;
        view.setOutlineProvider(clip.provider);
        view.setClipToOutline(clip.clipped);
        if (clip.dress != null) {
            clip.dress.stop(view);
            if (view.getForeground() == clip.dress) view.setForeground(clip.foreground);
        }
        SHAPED.remove(view);
    }

    // ---- the press ----

    /** A button to move under a finger, and what moves it. */
    static final class Press {
        final View view;
        final CouiButtons.Finger finger;

        Press(View view, CouiButtons.Finger finger) {
            this.view = view;
            this.finger = finger;
        }
    }

    /** The button under the screen point that ColorOS would press, or null. */
    @Nullable
    static Press pressable(View decor, float x, float y) {
        if (!on()) return null;
        View hit = hit(decor, x, y, 0, new int[2]);
        if (hit == null || hit instanceof EditText || ours(hit) || CouiButtons.worn(hit) != null || leftAlone(hit)) {
            return null;
        }
        View face = clipOf(hit) != null ? hit : null;
        if (face == null && hit instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) hit;
            for (int i = 0; i < group.getChildCount() && face == null; i++) {
                if (clipOf(group.getChildAt(i)) != null) face = group.getChildAt(i);
            }
        }
        boolean night = CouiButtons.night(hit);
        if (face != null) {
            Clip clip = clipOf(face);
            Dress dress = clip.dress != null ? clip.dress : new Dress(face, clip.insets, Dress.NONE, 0, night, false);
            return new Press(face, dress);
        }
        float density = hit.getResources().getDisplayMetrics().density;
        int width = hit.getWidth(), height = hit.getHeight();
        if (height < 20 * density || height > 64 * density || width < 20 * density) return null;
        if (width <= 64 * density && !CouiButtons.longText(hit, 0)) {
            // An icon: a disc of light comes up under the finger, with no disc there the rest of the time.
            float size = CouiButtons.DISC_DP * density;
            float[] centre = CouiButtons.iconCentre(hit);
            RectF insets = new RectF(centre[0] - size / 2f, centre[1] - size / 2f,
                    width - centre[0] - size / 2f, height - centre[1] - size / 2f);
            return new Press(hit, new Dress(hit, insets, Dress.ICON, 0, night, true));
        }
        if (height > 56 * density || width > decor.getWidth() * 0.95f || !filled(hit)) return null;
        return new Press(hit, new Dress(hit, new RectF(), Dress.NONE, 0, night, true));
    }

    /** The deepest view at the point that takes a tap, looked for in the order a touch would be handed out. */
    @Nullable
    private static View hit(View view, float x, float y, int depth, int[] at) {
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() < 0.05f || depth > 60) return null;
        view.getLocationOnScreen(at);
        boolean inside = x >= at[0] && y >= at[1] && x < at[0] + view.getWidth() && y < at[1] + view.getHeight();
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            if (inside || !group.getClipChildren()) {
                for (int i = group.getChildCount() - 1; i >= 0; i--) {
                    View found = hit(group.getChildAt(i), x, y, depth + 1, at);
                    if (found != null) return found;
                }
            }
        }
        boolean takes = view.isClickable() || view.hasOnClickListeners()
                || view instanceof ImageView && view.getContentDescription() != null && !inTarget(view);
        return inside && takes ? view : null;
    }

    /** Whether a view just around [view] takes the tap, so a picture in it isn't a button of its own. */
    private static boolean inTarget(View view) {
        ViewParent up = view.getParent();
        for (int i = 0; i < 2 && up instanceof View; i++) {
            View box = (View) up;
            if (box.isClickable() || box.hasOnClickListeners()) return true;
            up = box.getParent();
        }
        return false;
    }

    /** Whether [view] is on the tab bar, or among a chat's messages. */
    private static boolean leftAlone(View view) {
        boolean listed = false;
        for (Object at = view; at instanceof View; at = ((View) at).getParent()) {
            View here = (View) at;
            String name = name(here);
            if (name.equals(TAB_BAR) || listed && name.equals(CHAT)) return true;
            listed |= list(here);
        }
        return false;
    }

    private static boolean list(View view) {
        if (!(view instanceof ViewGroup)) return false;
        for (Class<?> type = view.getClass(); type != null && type != ViewGroup.class; type = type.getSuperclass()) {
            if (type.getName().equals(LIST)) return true;
        }
        return false;
    }

    private static boolean ours(Object thing) {
        return thing.getClass().getName().startsWith("app.hushgram.");
    }

    private static String name(View view) {
        int id = view.getId();
        if (id == View.NO_ID || (id >>> 24) == 0) return "";
        String known = NAMES.get(id);
        if (known == null) {
            try {
                known = view.getResources().getResourceEntryName(id);
            } catch (Resources.NotFoundException notOne) {
                known = "";
            }
            NAMES.put(id, known);
        }
        return known;
    }

    /** What a view's background paints: the box of what it draws, its colour, and whether that's only an outline. */
    private static final class Painted {
        final Rect bounds;
        final int colour;
        final boolean square;
        final boolean outline;

        private Painted(Rect bounds, int colour, boolean square, boolean outline) {
            this.bounds = bounds;
            this.colour = colour;
            this.square = square;
            this.outline = outline;
        }

        @Nullable
        static Painted of(View view) {
            Drawable background = view.getBackground();
            int width = view.getWidth(), height = view.getHeight();
            if (background == null || width <= 0 || height <= 0 || width > 4000 || height > 400) return null;
            Bitmap bitmap = null;
            Rect old = background.copyBounds();
            try {
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                background.setBounds(0, 0, width, height);
                background.draw(new Canvas(bitmap));
                int[] pixels = new int[width * height];
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
                int left = width, top = height, right = 0, bottom = 0, solid = 0;
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        if ((pixels[y * width + x] >>> 24) < 20) continue;
                        solid++;
                        if (x < left) left = x;
                        if (x >= right) right = x + 1;
                        if (y < top) top = y;
                        if (y >= bottom) bottom = y + 1;
                    }
                }
                if (solid == 0 || right - left < width * 0.6f || bottom - top < height * 0.5f) return null;
                Rect box = new Rect(left, top, right, bottom);
                float share = solid / (float) (box.width() * box.height());
                int centre = pixels[box.centerY() * width + box.centerX()];
                if (share >= 0.75f && (centre >>> 24) >= 20) {
                    boolean square = (pixels[top * width + left] >>> 24) >= 20
                            || (pixels[(bottom - 1) * width + left] >>> 24) >= 20;
                    return new Painted(box, centre, square, false);
                }
                if (share > 0.45f || (centre >>> 24) >= 20) return null;
                // An outline: lines along the top and the foot, nothing in the middle.
                int reach = Math.round(3 * view.getResources().getDisplayMetrics().density);
                int above = 0, under = 0;
                for (int i = 0; i <= reach && i < box.height() / 2; i++) {
                    int high = pixels[(top + i) * width + box.centerX()];
                    int low = pixels[(bottom - 1 - i) * width + box.centerX()];
                    if (above == 0 && (high >>> 24) >= 20) above = high;
                    if (under == 0 && (low >>> 24) >= 20) under = low;
                }
                return above == 0 || under == 0 ? null : new Painted(box, above, false, true);
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " paint", failure);
                return null;
            } finally {
                background.setBounds(old);
                if (bitmap != null) bitmap.recycle();
            }
        }
    }

    /**
     * What is drawn over a button: a shaped one's rim, and the light under a finger. One for an icon, or for a button
     * left unshaped, is on the button only while it's pressed.
     */
    private static final class Dress extends Drawable implements CouiButtons.Finger {
        static final int NONE = 0;
        static final int LIT = 1;
        static final int FAINT = 2;
        static final int STROKE = 3;
        static final int ICON = 4;

        private final WeakReference<View> owner;
        private final RectF insets;
        private final RectF shape = new RectF();
        private final int rim;
        private final int stroke;
        private final boolean night;
        private final float density;
        /** On the button only while pressed, in place of the foreground it had. */
        private final boolean passing;
        private boolean attached;
        @Nullable private Drawable replaced;
        @Nullable private ViewGroup unclipped;

        @Nullable private CouiMotion motion;
        private boolean moved;
        private float baseX, baseY, baseScaleX = 1f, baseScaleY = 1f, setScaleX = 1f, setScaleY = 1f;
        private boolean across, down;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Nullable private RuntimeShader spot;
        private boolean lightBroken;

        Dress(View view, RectF insets, int rim, int stroke, boolean night, boolean passing) {
            this.owner = new WeakReference<>(view);
            this.insets = insets;
            this.rim = rim;
            this.stroke = stroke;
            this.night = night;
            this.passing = passing;
            this.density = view.getResources().getDisplayMetrics().density;
        }

        @Override
        public void press(View view, float x, float y) {
            shape.set(insets.left, insets.top, view.getWidth() - insets.right, view.getHeight() - insets.bottom);
            if (shape.width() <= 0 || shape.height() <= 0) return;
            WeakReference<Dress> last = MOVED.get(view);
            Dress before = last == null ? null : last.get();
            // Still springing back from the last press: put back first, so this one starts from rest.
            if (before != null && before != this) before.stop(view);
            MOVED.put(view, new WeakReference<>(this));
            if (passing && !attached) {
                Drawable had = view.getForeground();
                if (had == null || had instanceof RippleDrawable) {
                    replaced = had;
                    attached = true;
                    view.setForeground(this);
                    ViewParent parent = view.getParent();
                    if (rim == ICON && parent instanceof ViewGroup && ((ViewGroup) parent).getClipChildren()) {
                        unclipped = (ViewGroup) parent;
                        unclipped.setClipChildren(false);
                    }
                }
            }
            if (motion == null) motion = new CouiMotion(view, density, this::frame);
            if (!moved) {
                baseX = view.getTranslationX();
                baseY = view.getTranslationY();
                baseScaleX = view.getScaleX();
                baseScaleY = view.getScaleY();
                view.setPivotX(shape.centerX());
                view.setPivotY(shape.centerY());
                moved = true;
            }
            setScaleX = view.getScaleX();
            setScaleY = view.getScaleY();
            across = false;
            down = false;
            for (ViewParent up = view.getParent(); up instanceof View; up = up.getParent()) {
                View scroller = (View) up;
                across |= scroller.canScrollHorizontally(1) || scroller.canScrollHorizontally(-1);
                down |= scroller.canScrollVertically(1) || scroller.canScrollVertically(-1);
            }
            motion.down(x, y, shape, SystemClock.uptimeMillis());
        }

        @Override
        public void move(float x, float y) {
            if (motion != null) motion.move(x, y, SystemClock.uptimeMillis());
        }

        @Override
        public void release() {
            if (motion != null) motion.up(SystemClock.uptimeMillis());
        }

        @Override
        public boolean letsGo(float dx, float dy, float slop) {
            return down && Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)
                    || across && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy);
        }

        private void frame() {
            View view = owner.get();
            if (view == null || motion == null || !moved) return;
            if (Math.abs(view.getScaleX() - setScaleX) > 0.001f || Math.abs(view.getScaleY() - setScaleY) > 0.001f) {
                // Instagram is animating the button itself now, as a heart does when liked: it has it.
                motion.stop();
                view.setTranslationX(baseX);
                view.setTranslationY(baseY);
                moved = false;
                finish(view);
                return;
            }
            setScaleX = baseScaleX * motion.sx;
            setScaleY = baseScaleY * motion.sy;
            view.setTranslationX(baseX + motion.tx);
            view.setTranslationY(baseY + motion.ty);
            view.setScaleX(setScaleX);
            view.setScaleY(setScaleY);
            invalidateSelf();
            if (!motion.isMoving()) rest(view);
        }

        private void rest(View view) {
            view.setTranslationX(baseX);
            view.setTranslationY(baseY);
            view.setScaleX(baseScaleX);
            view.setScaleY(baseScaleY);
            view.resetPivot();
            moved = false;
            finish(view);
        }

        /** Takes a passing one off the button again. */
        private void finish(View view) {
            if (!attached) return;
            attached = false;
            if (view.getForeground() == this) view.setForeground(replaced);
            replaced = null;
            if (unclipped != null) unclipped.setClipChildren(true);
            unclipped = null;
        }

        void stop(View view) {
            if (motion != null) motion.stop();
            if (moved) rest(view);
            else finish(view);
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect bounds = getBounds();
            shape.set(bounds.left + insets.left, bounds.top + insets.top,
                    bounds.right - insets.right, bounds.bottom - insets.bottom);
            if (shape.width() <= 0 || shape.height() <= 0) return;
            float radius = Math.min(shape.width(), shape.height()) / 2f;
            if (rim == LIT || rim == FAINT || rim == STROKE) drawRim(canvas, radius);
            CouiMotion moving = motion;
            if (moving == null || moving.light <= 0.002f) return;
            float amount = moving.light;
            if (rim == ICON) {
                paint.setShader(null);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb(Math.round((night ? 0x26 : 0x16) * amount), night ? 255 : 0,
                        night ? 255 : 0, night ? 255 : 0));
                canvas.drawRoundRect(shape, radius, radius, paint);
            }
            if (lightBroken || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !canvas.isHardwareAccelerated()) {
                paint.setShader(null);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb(Math.round(0x1e * amount), 255, 255, 255));
                canvas.drawRoundRect(shape, radius, radius, paint);
                return;
            }
            try {
                if (spot == null) spot = new RuntimeShader(CouiBar.LIGHT_AGSL);
                CouiButtons.spot(spot, glow, canvas, shape, radius, moving, density, night || rim == LIT);
            } catch (Throwable failure) {
                lightBroken = true;
                HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " light", failure);
            }
        }

        private void drawRim(Canvas canvas, float radius) {
            float line = Math.max(1f, Math.round(density * (rim == STROKE ? 1f : 0.75f)));
            float half = line / 2f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(line);
            if (rim == LIT) {
                paint.setColor(0xff000000);
                paint.setShader(new LinearGradient(0f, shape.top, 0f, shape.bottom,
                        new int[] {0x40ffffff, 0x00ffffff, 0x00ffffff, 0x38ffffff}, new float[] {0f, 0.4f, 0.65f, 1f},
                        Shader.TileMode.CLAMP));
            } else {
                paint.setShader(null);
                paint.setColor(rim == STROKE ? stroke : 0x24ffffff);
            }
            canvas.drawRoundRect(shape.left + half, shape.top + half, shape.right - half, shape.bottom - half,
                    radius - half, radius - half, paint);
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
