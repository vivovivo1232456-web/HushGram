/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 *
 * The buttons' sizes, colours and movement come from COUI-Kit by ItosEO
 * (https://github.com/ItosEO/COUI-Kit, commit a57f766): topappbar/TopAppBarButton.kt,
 * button/CouiButtonDefaults.kt, motion/CouiTouchMotion.kt, motion/CouiPressMotion.kt and
 * effect/CouiSpotlight.kt, checked against ColorOS 17's own Clock and welcome screens.
 */
package app.hushgram.extension.instagram.misc;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Layout;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.inspector.WindowInspector;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import app.hushgram.extension.instagram.feed.GlassTopBar;
import app.hushgram.extension.instagram.settings.FamilyNames;
import app.hushgram.extension.instagram.settings.Settings;
import app.hushgram.extension.instagram.settings.SettingsStatus;
import app.hushgram.extension.shared.Utils;
import app.hushgram.extension.shared.diagnostics.HookStatus;

/**
 * ColorOS 17's buttons in Instagram: round discs behind the buttons at the top of Home and of profiles, and pill
 * buttons for a profile's action row and for the main buttons of sheets and pop-ups. Each shrinks as it's pressed,
 * lights up under the finger, follows it and springs back. On a see-through header the discs blur what is behind
 * them. {@link CouiEverywhere} takes the look to every other button and {@link CouiMenus} to menus and sheets.
 *
 * <p>Nothing in Instagram's code changes. A button is found by the name Instagram gives its view, or where it has
 * none, by its shape, and is given a background of its own; the one it had comes back when the switch goes off.
 */
public final class CouiButtons {
    static final String HOOK = "ColorOS buttons";
    static final String COUNT_DISCS = "ColorOS round buttons";
    static final String COUNT_PILLS = "ColorOS pill buttons";

    /** Instagram's names for the bar at the top of Home and for the buttons of a profile's. */
    private static final String HOME_BAR = "main_feed_action_bar";
    private static final String CREATE = "profile_header_create_button";
    private static final String RIGHT = "right_action_bar_buttons";
    /** Instagram's names for the sheet that comes up from the bottom, and for a pop-up's buttons. */
    private static final String[] SHEETS = {"bottom_sheet_container", "layout_container_bottom_sheet"};
    private static final String[] DIALOG_BUTTONS = {"primary_button", "negative_button", "auxiliary_button"};
    /** The tags Instagram gives the icon buttons of a profile's action row. */
    private static final Set<String> ROW_TAGS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "chaining_icon", "saved", "overflow_menu")));

    /** ColorOS's round toolbar button. */
    static final int DISC_DP = 40;
    /** ColorOS's full-width pill. */
    private static final int PILL_DP = 44;
    /** A screen is looked through this often at most, after its layouts. */
    private static final long LOOK_EVERY_MS = 80;

    private static volatile boolean registered;
    /** Each button dressed, and its background while it's on. Neither keeps a view alive. Main thread. */
    private static final WeakHashMap<View, WeakReference<Skin>> WORN = new WeakHashMap<>();
    /** Parents whose clipping was turned off so a button can move past them, and what it was. */
    private static final WeakHashMap<ViewGroup, Boolean> UNCLIPPED = new WeakHashMap<>();
    /** Pop-up dividers hidden between the pills, and their alpha. */
    private static final WeakHashMap<View, Float> HIDDEN = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Boolean> FOLLOWED = new WeakHashMap<>();
    private static final WeakHashMap<Window, Boolean> WRAPPED = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> POPUPS = new WeakHashMap<>();
    private static final Map<String, Integer> IDS = new HashMap<>();
    private static WeakReference<ViewGroup> actionRow = new WeakReference<>(null);

    private CouiButtons() {
    }

    /** Called as the application starts. Does nothing in a build without the glass tab bar patch. */
    public static void install(Context context) {
        try {
            if (registered || !(context instanceof Application) || !SettingsStatus.glassTabBar()) return;
            registered = true;
            ((Application) context).registerActivityLifecycleCallbacks(new Lifecycle());
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK, failure);
        }
    }

    static boolean on() {
        return Utils.settingsReady() && Settings.COUI_BUTTONS.get();
    }

    private static void follow(Activity activity) {
        Window window = activity.getWindow();
        View decor = window == null ? null : window.getDecorView();
        if (decor == null) return;
        if (!FOLLOWED.containsKey(activity)) {
            FOLLOWED.put(activity, Boolean.TRUE);
            decor.getViewTreeObserver().addOnGlobalLayoutListener(new Looks(activity, decor));
            decor.getViewTreeObserver().addOnWindowFocusChangeListener(new Focus(activity));
        }
        watchTouches(activity, window);
        look(activity);
    }

    /** Dresses the buttons on [activity]'s screen, or undresses them all with the switch off. Never throws. */
    static void look(Activity activity) {
        try {
            View decor = activity.getWindow().peekDecorView();
            if (!on()) {
                restoreAll();
            } else if (decor != null) {
                homeHeader(decor);
                boolean profile = profileHeader(decor);
                if (profile) actionRow(decor);
                sheet(decor);
            }
            if (decor == null) return;
            CouiEverywhere.look(decor);
            CouiMenus.look(activity, decor);
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK, failure);
        }
    }

    // ---- the bars at the top ----

    private static void homeHeader(View decor) {
        View bar = shown(decor, HOME_BAR);
        if (!(bar instanceof ViewGroup) || bar.getWidth() <= 0) return;
        List<View> buttons = new ArrayList<>();
        headerButtons(bar, bar, buttons, 0);
        for (View button : buttons) disc(button);
    }

    /** Adds the icon buttons in [at] to [out], leaving the middle of [bar], where its title is, alone. */
    static boolean headerButtons(View at, View bar, List<View> out, int depth) {
        if (at.getVisibility() != View.VISIBLE || depth > 8) return false;
        boolean found = false;
        if (at instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) at;
            for (int i = 0; i < group.getChildCount(); i++) {
                found |= headerButtons(group.getChildAt(i), bar, out, depth + 1);
            }
        }
        if (found) return true;
        if (at == bar || !iconButton(at) || middle(at, bar)) return false;
        out.add(at);
        return true;
    }

    /** Whether a profile's top bar is up, after giving its buttons their discs. */
    private static boolean profileHeader(View decor) {
        View create = shown(decor, CREATE);
        if (create != null) disc(create);
        View right = shown(decor, RIGHT);
        if (right instanceof ViewGroup) {
            ViewGroup row = (ViewGroup) right;
            for (int i = 0; i < row.getChildCount(); i++) {
                View button = iconIn(row.getChildAt(i), 0);
                if (button != null) disc(button);
            }
        }
        return create != null || right != null;
    }

    @Nullable
    private static View iconIn(View at, int depth) {
        if (at.getVisibility() != View.VISIBLE) return null;
        if (iconButton(at)) return at;
        if (!(at instanceof ViewGroup) || depth >= 3) return null;
        ViewGroup group = (ViewGroup) at;
        for (int i = 0; i < group.getChildCount(); i++) {
            View found = iconIn(group.getChildAt(i), depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    static boolean iconButton(View view) {
        float density = view.getResources().getDisplayMetrics().density;
        int width = view.getWidth(), height = view.getHeight();
        if (width < 24 * density || height < 24 * density || width > 64 * density || height > 64 * density) {
            return false;
        }
        if (longText(view, 0)) return false;
        return view.isClickable() || view.hasOnClickListeners()
                || (view instanceof ImageView && view.getContentDescription() != null);
    }

    /** Whether [view] shows words, a title and not a count on a badge. */
    static boolean longText(View view, int depth) {
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            return view.getVisibility() == View.VISIBLE && text != null && text.length() > 3;
        }
        if (!(view instanceof ViewGroup) || depth >= 3) return false;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            if (longText(group.getChildAt(i), depth + 1)) return true;
        }
        return false;
    }

    private static boolean middle(View view, View bar) {
        int[] at = new int[2];
        int[] barAt = new int[2];
        view.getLocationInWindow(at);
        bar.getLocationInWindow(barAt);
        float centre = at[0] - barAt[0] + view.getWidth() / 2f;
        return centre > bar.getWidth() * 0.3f && centre < bar.getWidth() * 0.7f;
    }

    /** A 40dp disc behind [button]'s icon. */
    private static void disc(View button) {
        disc(button, DISC_DP);
    }

    static void disc(View button, float across) {
        float density = button.getResources().getDisplayMetrics().density;
        float size = across * density;
        float[] centre = iconCentre(button);
        float x = centre[0], y = centre[1];
        RectF insets = new RectF(x - size / 2f, y - size / 2f,
                button.getWidth() - x - size / 2f, button.getHeight() - y - size / 2f);
        Skin skin = worn(button);
        if (skin == null) {
            skin = wear(button, Skin.DISC, 0, true, false);
            HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_DISCS);
        }
        skin.shapeInsets(insets);
        // The header's glass can come on after the disc was drawn, so a disc with no blur in it is drawn again.
        if (!skin.blurred) skin.invalidateSelf();
    }

    /** Where [button]'s icon sits in it. */
    static float[] iconCentre(View button) {
        float x = button.getWidth() / 2f, y = button.getHeight() / 2f;
        View icon = button;
        if (!(button instanceof ImageView) && button instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) button;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child instanceof ImageView && child.getVisibility() == View.VISIBLE) {
                    x = child.getLeft() + child.getWidth() / 2f;
                    y = child.getTop() + child.getHeight() / 2f;
                    icon = null;
                    break;
                }
            }
        }
        if (icon instanceof ImageView) {
            x = (icon.getPaddingLeft() + icon.getWidth() - icon.getPaddingRight()) / 2f;
            y = (icon.getPaddingTop() + icon.getHeight() - icon.getPaddingBottom()) / 2f;
        }
        return new float[] {x, y};
    }

    // ---- a profile's action row ----

    private static void actionRow(View decor) {
        ViewGroup row = actionRow.get();
        if (row == null || !row.isAttachedToWindow() || !row.isShown() || row.getRootView() != decor) {
            row = findRow(decor, decor.getWidth(), 0);
            actionRow = new WeakReference<>(row);
        }
        if (row == null) return;
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getWidth() <= 0) continue;
            View face = face(child);
            if (face != null) pill(face, true, true);
        }
    }

    /** The row of Follow, Message, Edit profile and Share profile buttons in [at], or null. */
    @Nullable
    private static ViewGroup findRow(View at, int screen, int depth) {
        if (at.getVisibility() != View.VISIBLE || !(at instanceof ViewGroup) || depth > 40) return null;
        ViewGroup group = (ViewGroup) at;
        if (group instanceof LinearLayout && ((LinearLayout) group).getOrientation() == LinearLayout.HORIZONTAL
                && isRow(group, screen)) {
            return group;
        }
        for (int i = 0; i < group.getChildCount(); i++) {
            ViewGroup found = findRow(group.getChildAt(i), screen, depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    private static boolean isRow(ViewGroup group, int screen) {
        float density = group.getResources().getDisplayMetrics().density;
        int height = group.getHeight();
        if (group.getChildCount() < 2 || height < 28 * density || height > 64 * density) return false;
        for (int i = 0; i < group.getChildCount(); i++) {
            Object tag = group.getChildAt(i).getTag();
            if (tag != null && ROW_TAGS.contains(tag.toString())) return true;
        }
        int words = 0, width = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            if (child.getHeight() < 28 * density || child.getHeight() > 44 * density) return false;
            if (centredText(child) == null || face(child) == null) continue;
            words++;
            width += child.getWidth();
        }
        return words >= 2 && width >= screen * 0.55f;
    }

    // ---- sheets and pop-ups ----

    private static void sheet(View decor) {
        for (String name : SHEETS) {
            View sheet = shown(decor, name);
            if (!(sheet instanceof ViewGroup) || sheet.getHeight() <= 0) continue;
            buttons((ViewGroup) sheet, true);
            return;
        }
    }

    /** Looks through every other window on the screen for a pop-up's buttons. */
    static void popups(Activity activity) {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !on() && !CouiMenus.on()) return;
            View decor = activity.getWindow().peekDecorView();
            for (View root : WindowInspector.getGlobalWindowViews()) {
                if (root == decor || root.getVisibility() != View.VISIBLE || !(root instanceof ViewGroup)
                        || screen(root)) {
                    continue;
                }
                CouiMenus.popup(activity, (ViewGroup) root);
                popup((ViewGroup) root);
                if (!POPUPS.containsKey(root)) {
                    POPUPS.put(root, Boolean.TRUE);
                    WeakReference<ViewGroup> window = new WeakReference<>((ViewGroup) root);
                    WeakReference<Activity> screen = new WeakReference<>(activity);
                    root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
                        ViewGroup again = window.get();
                        Activity still = screen.get();
                        if (again == null || still == null) return;
                        CouiMenus.popup(still, again);
                        popup(again);
                    });
                    // A pop-up opened over this one takes the focus from it, not from the screen.
                    root.getViewTreeObserver().addOnWindowFocusChangeListener(new Focus(activity));
                }
            }
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK, failure);
        }
    }

    /** Whether [root] is a screen's own window, not a pop-up's. */
    private static boolean screen(View root) {
        ViewGroup.LayoutParams params = root.getLayoutParams();
        return params instanceof WindowManager.LayoutParams
                && ((WindowManager.LayoutParams) params).type == WindowManager.LayoutParams.TYPE_BASE_APPLICATION;
    }

    private static void popup(ViewGroup root) {
        try {
            if (on()) buttons(root, false);
            CouiEverywhere.look(root);
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK, failure);
        }
    }

    /**
     * Makes pills of the buttons in a sheet or a pop-up: those Instagram names as a pop-up's, and any wide filled
     * button with the plain ones right under it.
     */
    private static void buttons(ViewGroup root, boolean followsWindow) {
        boolean named = false;
        for (String name : DIALOG_BUTTONS) {
            View button = shown(root, name);
            if (button == null || button.getWidth() <= 0 || centredText(button) == null) continue;
            View face = face(button);
            if (face == null || face == button && band(face)) {
                row(button, followsWindow);
            } else {
                pill(face, followsWindow, followsWindow);
            }
            named = true;
        }
        if (named) hideDividers(root, root.getWidth(), 0);

        List<View> centred = new ArrayList<>();
        centredButtons(root, centred, 0);
        for (View button : centred) {
            if (button.getWidth() < root.getWidth() * 0.6f) continue;
            View face = face(button);
            if (face == null) continue;
            pill(face, followsWindow, followsWindow);
            View last = button;
            for (int i = 0; i < 2; i++) {
                View next = below(last, centred);
                if (next == null || face(next) != null && worn(next) == null) break;
                under(next, last, face, followsWindow);
                last = next;
            }
        }
    }

    /** Every button in [at] that is a line of words in its middle. */
    private static void centredButtons(View at, List<View> out, int depth) {
        if (at.getVisibility() != View.VISIBLE || depth > 40) return;
        float density = at.getResources().getDisplayMetrics().density;
        if ((at.isClickable() || at.hasOnClickListeners()) && at.getHeight() >= 24 * density
                && at.getHeight() <= 64 * density && centredText(at) != null) {
            out.add(at);
            return;
        }
        if (!(at instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) at;
        for (int i = 0; i < group.getChildCount(); i++) centredButtons(group.getChildAt(i), out, depth + 1);
    }

    /** The button of [all] right under [button], or null. */
    @Nullable
    private static View below(View button, List<View> all) {
        float density = button.getResources().getDisplayMetrics().density;
        int[] at = new int[2];
        button.getLocationInWindow(at);
        float centre = at[0] + button.getWidth() / 2f;
        float bottom = at[1] + button.getHeight();
        for (View other : all) {
            if (other == button) continue;
            other.getLocationInWindow(at);
            if (at[1] >= bottom - 8 * density && at[1] <= bottom + 32 * density
                    && Math.abs(at[0] + other.getWidth() / 2f - centre) <= other.getWidth() * 0.1f) {
                return other;
            }
        }
        return null;
    }

    /** A plain button under a filled one, a text link often: a grey pill the size of the one above. */
    private static void under(View button, View above, View face, boolean followsWindow) {
        Skin main = worn(face);
        if (main == null) return;
        float density = button.getResources().getDisplayMetrics().density;
        int[] at = new int[2];
        face.getLocationInWindow(at);
        RectF shape = main.shapeIn(face);
        float left = at[0] + shape.left, width = shape.width(), height = shape.height();
        float aboveBottom = at[1] + shape.bottom;
        Skin skin = worn(button);
        if (above != face) {
            // The third button down sits under the second's pill, not the first's.
            Skin middle = worn(above);
            if (middle != null) {
                above.getLocationInWindow(at);
                aboveBottom = at[1] + middle.shapeIn(above).bottom;
            }
        }
        button.getLocationInWindow(at);
        float top = Math.max(at[1] + (button.getHeight() - height) / 2f, aboveBottom + 8 * density);
        RectF insets = new RectF(left - at[0], top - at[1], at[0] + button.getWidth() - left - width,
                at[1] + button.getHeight() - top - height);
        if (skin == null) {
            skin = wear(button, Skin.SECONDARY, 0, followsWindow, followsWindow);
            skin.recolour(button, false);
            HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_PILLS);
        }
        // A short link drawn as a wide pill takes a tap anywhere on the pill.
        skin.widened = true;
        skin.shapeInsets(insets);
    }

    /** A pop-up's button that is only a line of text: a pill inside its row, blue for the main one. */
    private static void row(View button, boolean followsWindow) {
        float density = button.getResources().getDisplayMetrics().density;
        TextView text = centredText(button);
        if (text == null) return;
        Skin skin = worn(button);
        if (skin == null) {
            boolean main = blue(text.getCurrentTextColor());
            skin = wear(button, main ? Skin.PRIMARY : Skin.SECONDARY, Skin.BLUE, followsWindow, followsWindow);
            skin.recolour(button, main);
            HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_PILLS);
        }
        float side = 16 * density;
        float over = Math.max(4 * density, (button.getHeight() - PILL_DP * density) / 2f);
        skin.shapeInsets(new RectF(side, over, side, over));
    }

    private static void hideDividers(View at, int width, int depth) {
        float density = at.getResources().getDisplayMetrics().density;
        if (at instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) at;
            if (depth > 20) return;
            for (int i = 0; i < group.getChildCount(); i++) hideDividers(group.getChildAt(i), width, depth + 1);
        } else if (at.getVisibility() == View.VISIBLE && at.getHeight() > 0 && at.getHeight() <= 1.5f * density
                && at.getWidth() >= width * 0.5f && !HIDDEN.containsKey(at)) {
            HIDDEN.put(at, at.getAlpha());
            at.setAlpha(0f);
        }
    }

    // ---- pills ----

    /**
     * [view] itself when it paints a button's shape, or else the one child filling it that does; null when
     * neither does.
     */
    @Nullable
    private static View face(View view) {
        if (worn(view) != null) return view;
        if (view.getBackground() != null && Painted.of(view) != null) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child.getVisibility() != View.VISIBLE || child.getWidth() < view.getWidth() * 0.85f
                        || child.getHeight() < view.getHeight() * 0.6f) {
                    continue;
                }
                if (worn(child) != null || (child.getBackground() != null && Painted.of(child) != null)) return child;
            }
        }
        return null;
    }

    /** Whether [view]'s background is a plain band, square at its corners, and not yet a button's shape. */
    private static boolean band(View view) {
        if (worn(view) != null) return false;
        Painted painted = Painted.of(view);
        return painted != null && painted.square && !vivid(painted.colour);
    }

    /** A pill over the shape [view]'s own background painted: blue where that was blue, grey where it was grey. */
    private static void pill(View view, boolean followsWindow, boolean cancelOnDrag) {
        if (worn(view) != null) return;
        Painted painted = Painted.of(view);
        if (painted == null) return;
        boolean night = night(view);
        int colour = seenOn(painted.colour, night ? Color.BLACK : Color.WHITE);
        float[] hsv = new float[3];
        Color.colorToHSV(colour, hsv);
        boolean vivid = vivid(colour);
        // A white button on a dark screen, or a black one on a light screen, keeps its colour and words.
        boolean contrast = !vivid && (night ? hsv[2] > 0.6f : hsv[2] < 0.4f);
        int kind = vivid || contrast ? Skin.PRIMARY : Skin.SECONDARY;
        // ColorOS's blue for Instagram's blues; a red button stays red.
        int fill = vivid && blue(colour) ? Skin.BLUE : colour;
        Skin skin = wear(view, kind, fill, followsWindow, cancelOnDrag);
        if (!contrast) skin.recolour(view, vivid);
        skin.shapeInsets(new RectF(painted.bounds.left, painted.bounds.top,
                view.getWidth() - painted.bounds.right, view.getHeight() - painted.bounds.bottom));
        HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_PILLS);
    }

    /** [colour] as it looks over [ground]. */
    static int seenOn(int colour, int ground) {
        int alpha = Color.alpha(colour);
        return Color.rgb((Color.red(colour) * alpha + Color.red(ground) * (255 - alpha)) / 255,
                (Color.green(colour) * alpha + Color.green(ground) * (255 - alpha)) / 255,
                (Color.blue(colour) * alpha + Color.blue(ground) * (255 - alpha)) / 255);
    }

    static boolean night(View view) {
        return (view.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Whether [colour] is a strong one, as a main button's fill is, not a grey. */
    static boolean vivid(int colour) {
        float[] hsv = new float[3];
        Color.colorToHSV(colour, hsv);
        return hsv[1] > 0.45f && hsv[2] > 0.45f;
    }

    static boolean blue(int colour) {
        float[] hsv = new float[3];
        Color.colorToHSV(colour, hsv);
        return hsv[0] >= 195f && hsv[0] <= 260f && hsv[1] > 0.35f && hsv[2] > 0.45f;
    }

    /** What a view's background paints: the box of its solid pixels and the colour in them. */
    private static final class Painted {
        final Rect bounds;
        final int colour;
        final boolean square;

        private Painted(Rect bounds, int colour, boolean square) {
            this.bounds = bounds;
            this.colour = colour;
            this.square = square;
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
                // An outline or nothing at all isn't a button's fill.
                if (solid == 0 || solid < (right - left) * (bottom - top) * 0.6f
                        || right - left < width * 0.5f || bottom - top < height * 0.4f) {
                    return null;
                }
                int centre = pixels[((top + bottom) / 2) * width + (left + right) / 2];
                boolean square = (pixels[top * width + left] >>> 24) >= 20
                        || (pixels[(bottom - 1) * width + left] >>> 24) >= 20;
                return new Painted(new Rect(left, top, right, bottom), centre, square);
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " paint", failure);
                return null;
            } finally {
                background.setBounds(old);
                if (bitmap != null) bitmap.recycle();
            }
        }
    }

    /** The one line of text in the middle of [button], or null when it has none or more than a line's worth. */
    @Nullable
    static TextView centredText(View button) {
        List<TextView> texts = new ArrayList<>();
        if (!texts(button, texts, 0) || texts.size() != 1) return null;
        TextView text = texts.get(0);
        Layout layout = text.getLayout();
        if (layout == null || layout.getLineCount() != 1) return null;
        int[] at = new int[2];
        int[] buttonAt = new int[2];
        text.getLocationInWindow(at);
        button.getLocationInWindow(buttonAt);
        float centre = at[0] - buttonAt[0] + text.getTotalPaddingLeft() - text.getScrollX()
                + (layout.getLineLeft(0) + layout.getLineRight(0)) / 2f;
        return Math.abs(centre - button.getWidth() / 2f) <= button.getWidth() * 0.1f ? text : null;
    }

    private static void allTexts(View view, List<TextView> out, int depth) {
        if (view instanceof TextView) out.add((TextView) view);
        if (!(view instanceof ViewGroup) || depth >= 4) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) allTexts(group.getChildAt(i), out, depth + 1);
    }

    /** Adds the words shown in [view] to [out]; false when it holds a picture or a field to type in. */
    private static boolean texts(View view, List<TextView> out, int depth) {
        if (view.getVisibility() != View.VISIBLE) return true;
        if (view instanceof EditText || view instanceof ImageView) return false;
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0) out.add((TextView) view);
            return true;
        }
        if (view instanceof ViewGroup) {
            if (depth >= 4) return false;
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (!texts(group.getChildAt(i), out, depth + 1)) return false;
            }
        }
        return true;
    }

    // ---- dressing and undressing ----

    @Nullable
    static Skin worn(View view) {
        Drawable background = view.getBackground();
        return background instanceof Skin ? (Skin) background : null;
    }

    private static Skin wear(View view, int kind, int fill, boolean followsWindow, boolean cancelOnDrag) {
        CouiEverywhere.undress(view);
        Skin skin = new Skin(view, view.getBackground(), kind, fill, night(view));
        skin.followsWindow = followsWindow;
        skin.cancelOnDrag = cancelOnDrag;
        int left = view.getPaddingLeft(), top = view.getPaddingTop();
        int right = view.getPaddingRight(), bottom = view.getPaddingBottom();
        view.setBackground(skin);
        view.setPadding(left, top, right, bottom);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && view.getForeground() instanceof RippleDrawable) {
            skin.foreground = view.getForeground();
            view.setForeground(null);
        }
        unclip(view);
        WORN.put(view, new WeakReference<>(skin));
        return skin;
    }

    /** Gives [view] its own background back. */
    static void takeOff(View view) {
        Skin skin = worn(view);
        if (skin != null) skin.takeOff(view);
        WORN.remove(view);
    }

    /** Lets [view] be drawn past its parents' edges as it moves. */
    private static void unclip(View view) {
        ViewParent parent = view.getParent();
        for (int i = 0; i < 2 && parent instanceof ViewGroup; i++) {
            ViewGroup group = (ViewGroup) parent;
            if (group.getClipChildren()) {
                UNCLIPPED.put(group, Boolean.TRUE);
                group.setClipChildren(false);
            }
            parent = group.getParent();
        }
    }

    private static void restoreAll() {
        CouiEverywhere.restoreAll();
        if (WORN.isEmpty() && UNCLIPPED.isEmpty() && HIDDEN.isEmpty()) return;
        for (View view : new ArrayList<>(WORN.keySet())) {
            WeakReference<Skin> held = WORN.get(view);
            Skin skin = held == null ? null : held.get();
            if (view != null && skin != null) skin.takeOff(view);
        }
        WORN.clear();
        for (ViewGroup group : new ArrayList<>(UNCLIPPED.keySet())) {
            if (group != null) group.setClipChildren(true);
        }
        UNCLIPPED.clear();
        for (Map.Entry<View, Float> entry : HIDDEN.entrySet()) {
            View divider = entry.getKey();
            if (divider != null) divider.setAlpha(entry.getValue());
        }
        HIDDEN.clear();
        actionRow = new WeakReference<>(null);
    }

    @Nullable
    static View shown(View root, String name) {
        Integer id = IDS.get(name);
        if (id == null) {
            Context context = root.getContext();
            id = context.getResources().getIdentifier(name, "id", Utils.resourcePackage(context));
            IDS.put(name, id);
        }
        return id == 0 ? null : GlassTabBar.shownById(root, id);
    }

    // ---- the finger ----

    /** What a finger can move: a button in ColorOS's background, or one only pressed the ColorOS way. */
    interface Finger {
        /** The finger came down at ({@code x}, {@code y}) in [view]'s pixels. */
        void press(View view, float x, float y);

        void move(float x, float y);

        void release();

        /** Whether a drag this far makes it let go, as scrolling the screen does. */
        boolean letsGo(float dx, float dy, float slop);
    }

    /** Wraps [window]'s callback once, so a button can go on following a finger that has left it. */
    private static void watchTouches(Activity activity, Window window) {
        if (WRAPPED.containsKey(window)) return;
        Window.Callback inner = window.getCallback();
        if (inner == null) return;
        window.setCallback((Window.Callback) Proxy.newProxyInstance(CouiButtons.class.getClassLoader(),
                new Class<?>[]{Window.Callback.class}, new Touches(inner, activity, window)));
        WRAPPED.put(window, Boolean.TRUE);
    }

    /** Passes every call on to the callback it wraps, and moves the button under a finger. */
    private static final class Touches implements InvocationHandler {
        private final Window.Callback inner;
        private final WeakReference<Activity> activity;
        private final WeakReference<Window> window;
        private WeakReference<View> held = new WeakReference<>(null);
        @Nullable private Finger finger;
        private float originX, originY, downX, downY;
        /** The finger came down on a pill beside the view it's drawn for, and whether it has moved off since. */
        private boolean beside;
        private boolean dragged;
        /** Takes the picture for a sheet while a still finger is being held, before a long press opens one. */
        private final Runnable stillCopy = this::picture;

        Touches(Window.Callback inner, Activity activity, Window window) {
            this.inner = inner;
            this.activity = new WeakReference<>(activity);
            this.window = new WeakReference<>(window);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            boolean tap = false;
            if (args != null && args.length == 1 && args[0] instanceof MotionEvent
                    && "dispatchTouchEvent".equals(method.getName())) {
                try {
                    tap = seen((MotionEvent) args[0]);
                } catch (Throwable failure) {
                    finger = null;
                    held = new WeakReference<>(null);
                    HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " touch", failure);
                }
            }
            try {
                return method.invoke(inner, args);
            } catch (InvocationTargetException failure) {
                throw failure.getCause() == null ? failure : failure.getCause();
            } finally {
                // Queued behind the click the tap has just queued, so a menu it opens is met before it's first drawn.
                if (tap) lookAtOnce();
            }
        }

        /** True as a finger lifts from a tap or a hold, which is what opens things. */
        private boolean seen(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    letGo();
                    downX = event.getRawX();
                    downY = event.getRawY();
                    dragged = false;
                    CouiMenus.finger(downX, downY);
                    Window shown = window.get();
                    View decor = shown == null ? null : shown.peekDecorView();
                    if (decor == null) return false;
                    // Not as the finger lands: most touches start a scroll, which opens nothing.
                    decor.removeCallbacks(stillCopy);
                    decor.postDelayed(stillCopy, 300);
                    View under = on() && !WORN.isEmpty() ? under(decor, downX, downY) : null;
                    Finger touched = under == null ? null : worn(under);
                    if (touched == null) {
                        CouiEverywhere.Press press = CouiEverywhere.pressable(decor, downX, downY);
                        if (press == null) return false;
                        under = press.view;
                        touched = press.finger;
                    }
                    int[] at = new int[2];
                    under.getLocationOnScreen(at);
                    originX = at[0];
                    originY = at[1];
                    held = new WeakReference<>(under);
                    finger = touched;
                    beside = touched instanceof Skin && !within(under, downX, downY);
                    touched.press(under, downX - originX, downY - originY);
                    return false;
                }
                case MotionEvent.ACTION_MOVE: {
                    float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                    Window shown = window.get();
                    if (shown == null) return false;
                    float slop = ViewConfiguration.get(shown.getContext()).getScaledTouchSlop();
                    if (Math.hypot(dx, dy) > slop && !dragged) {
                        dragged = true;
                        View decor = shown.peekDecorView();
                        if (decor != null) decor.removeCallbacks(stillCopy);
                    }
                    if (finger == null) return false;
                    if (finger.letsGo(dx, dy, slop)) {
                        letGo();
                        return false;
                    }
                    finger.move(event.getRawX() - originX, event.getRawY() - originY);
                    return false;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    View view = held.get();
                    boolean tap = event.getActionMasked() == MotionEvent.ACTION_UP && !dragged;
                    Window shown = window.get();
                    View decor = shown == null ? null : shown.peekDecorView();
                    if (decor != null) decor.removeCallbacks(stillCopy);
                    // Before the tap is acted on, so what it opens isn't in the picture.
                    if (tap) picture();
                    if (finger != null && beside && tap && view != null && view.isEnabled()) {
                        view.post(view::performClick);
                    }
                    letGo();
                    if (tap) lookForPopups();
                    return tap;
                }
                default:
            }
            return false;
        }

        private void lookAtOnce() {
            Window shown = window.get();
            View decor = shown == null ? null : shown.peekDecorView();
            if (decor == null) return;
            decor.post(() -> {
                Activity still = activity.get();
                if (still != null) popups(still);
            });
        }

        private void picture() {
            Window shown = window.get();
            if (shown != null) CouiMenus.touched(shown);
        }

        private void letGo() {
            if (finger != null) finger.release();
            finger = null;
            held = new WeakReference<>(null);
        }

        /** A tap is what opens menus, and one that doesn't take the focus is only found by looking. */
        private void lookForPopups() {
            Window shown = window.get();
            View decor = shown == null ? null : shown.peekDecorView();
            if (decor == null) return;
            Runnable look = () -> {
                Activity still = activity.get();
                if (still == null) return;
                popups(still);
                // Some menus are drawn in the screen's own window.
                CouiMenus.inScreen(still);
            };
            decor.postDelayed(look, 60);
            decor.postDelayed(look, 250);
        }

        /**
         * The smallest dressed button of [decor]'s window under the screen point; a pill's own shape counts too where
         * it's wider than its view and no other view is there.
         */
        @Nullable
        private static View under(View decor, float x, float y) {
            View best = null;
            boolean bestWithin = false;
            int[] at = new int[2];
            for (View view : new ArrayList<>(WORN.keySet())) {
                if (view == null || view.getRootView() != decor || !view.isShown()) continue;
                Skin skin = worn(view);
                if (skin == null || !skin.followsWindow) continue;
                boolean within = within(view, x, y);
                if (!within) {
                    view.getLocationOnScreen(at);
                    if (!skin.widened || !skin.shapeIn(view).contains(x - at[0], y - at[1])) continue;
                }
                if (best == null || (within && !bestWithin) || (within == bestWithin
                        && view.getWidth() * view.getHeight() < best.getWidth() * best.getHeight())) {
                    best = view;
                    bestWithin = within;
                }
            }
            return best;
        }

        private static boolean within(View view, float x, float y) {
            int[] at = new int[2];
            view.getLocationOnScreen(at);
            return x >= at[0] && x < at[0] + view.getWidth() && y >= at[1] && y < at[1] + view.getHeight();
        }
    }

    // ---- the drawing ----

    /** A button's ColorOS background: a disc or a pill, the light under a finger, and the movement. */
    static final class Skin extends Drawable implements Finger {
        static final int DISC = 0;
        static final int PRIMARY = 1;
        static final int SECONDARY = 2;
        /** ColorOS's accent as its filled buttons draw it. */
        static final int BLUE = 0xff1d8eec;
        private static final int GREY_DARK = 0xff343434;
        private static final int GREY_LIGHT = 0xffebebeb;

        private final WeakReference<View> owner;
        private final Drawable original;
        private final int kind;
        private final int fill;
        private final boolean night;
        private final float density;
        @Nullable Drawable foreground;
        boolean followsWindow;
        boolean cancelOnDrag;
        /** Drawn wider than its view. */
        boolean widened;
        /** Whether a header's blur was drawn in it last. */
        private boolean blurred;
        /** The words whose colour was changed, and the colours they had. */
        private final List<TextView> words = new ArrayList<>();
        private final List<ColorStateList> colours = new ArrayList<>();
        /** How far inside the bounds the shape is drawn, or outside them where negative. */
        private final RectF insets = new RectF();
        private final RectF shape = new RectF();

        @Nullable private CouiMotion motion;
        private float baseX, baseY;
        private boolean moved;
        private boolean pressed;
        private float hotX, hotY;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path round = new Path();
        @Nullable private RuntimeShader spot;
        private boolean lightBroken;
        private float shadedTop = Float.NaN, shadedBottom = Float.NaN;
        @Nullable private Shader body, edge;

        Skin(View view, @Nullable Drawable original, int kind, int fill, boolean night) {
            this.owner = new WeakReference<>(view);
            this.original = original;
            this.kind = kind;
            this.fill = fill;
            this.night = night;
            this.density = view.getResources().getDisplayMetrics().density;
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(Math.max(1f, Math.round(density * 0.75f)));
        }

        /** The shape in [view]'s own pixels. */
        RectF shapeIn(View view) {
            return new RectF(insets.left, insets.top, view.getWidth() - insets.right,
                    view.getHeight() - insets.bottom);
        }

        void shapeInsets(RectF now) {
            if (insets.equals(now)) return;
            insets.set(now);
            invalidateSelf();
        }

        /** White words on a filled button; a blue link on a grey one turns the colour of other words. */
        void recolour(View view, boolean filled) {
            List<TextView> found = new ArrayList<>();
            allTexts(view, found, 0);
            for (TextView text : found) {
                int now = text.getCurrentTextColor();
                if (!filled && !blue(now)) continue;
                words.add(text);
                colours.add(text.getTextColors());
                text.setTextColor(filled || night ? Color.WHITE : Color.BLACK);
            }
        }

        void takeOff(View view) {
            if (motion != null) motion.stop();
            if (moved) {
                view.setTranslationX(baseX);
                view.setTranslationY(baseY);
                view.setScaleX(1f);
                view.setScaleY(1f);
                view.resetPivot();
                moved = false;
            }
            if (view.getBackground() == this) {
                int left = view.getPaddingLeft(), top = view.getPaddingTop();
                int right = view.getPaddingRight(), bottom = view.getPaddingBottom();
                view.setBackground(original);
                view.setPadding(left, top, right, bottom);
            }
            if (foreground != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) view.setForeground(foreground);
            for (int i = 0; i < words.size(); i++) words.get(i).setTextColor(colours.get(i));
            words.clear();
            colours.clear();
        }

        private void shapeNow() {
            Rect bounds = getBounds();
            shape.set(bounds.left + insets.left, bounds.top + insets.top,
                    bounds.right - insets.right, bounds.bottom - insets.bottom);
        }

        @Override
        public void press(View view, float x, float y) {
            shapeNow();
            if (shape.width() <= 0 || shape.height() <= 0) return;
            if (motion == null) motion = new CouiMotion(view, density, this::frame);
            if (!motion.isMoving()) {
                baseX = view.getTranslationX();
                baseY = view.getTranslationY();
            }
            view.setPivotX(shape.centerX());
            view.setPivotY(shape.centerY());
            moved = true;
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
            return cancelOnDrag && Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx);
        }

        private void frame() {
            View view = owner.get();
            if (view == null || motion == null) return;
            if (view.getBackground() != this) {
                motion.stop();
                view.setTranslationX(baseX);
                view.setTranslationY(baseY);
                view.setScaleX(1f);
                view.setScaleY(1f);
                return;
            }
            view.setTranslationX(baseX + motion.tx);
            view.setTranslationY(baseY + motion.ty);
            view.setScaleX(motion.sx);
            view.setScaleY(motion.sy);
            invalidateSelf();
        }

        @Override
        public boolean isStateful() {
            return !followsWindow;
        }

        /** A pop-up's window isn't watched, so there the button goes by its own pressed state. */
        @Override
        protected boolean onStateChange(int[] state) {
            if (followsWindow) return false;
            boolean now = false;
            for (int flag : state) now |= flag == android.R.attr.state_pressed;
            if (now == pressed) return false;
            pressed = now;
            View view = owner.get();
            if (view == null) return false;
            if (now) {
                press(view, hotX, hotY);
            } else {
                release();
            }
            return false;
        }

        @Override
        public void setHotspot(float x, float y) {
            hotX = x;
            hotY = y;
            if (pressed && !followsWindow) move(x, y);
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            shapeNow();
            if (shape.width() <= 0 || shape.height() <= 0) return;
            float radius = Math.min(shape.width(), shape.height()) / 2f;
            shade();
            if (kind == DISC) {
                if (!night) shadow(canvas, radius);
                behind(canvas, radius);
            }
            paint.setShader(body);
            // A disc is glass: see-through, so the header behind it and its blur show.
            paint.setColor(kind == SECONDARY ? (night ? GREY_DARK : GREY_LIGHT)
                    : kind == PRIMARY ? fill : night ? 0xff000000 : 0xb8f8f8f8);
            canvas.drawRoundRect(shape, radius, radius, paint);
            if (motion != null && motion.light > 0.002f) light(canvas, radius, motion);
            if (kind != SECONDARY) {
                float half = rim.getStrokeWidth() / 2f;
                rim.setShader(edge);
                // With a gradient the paint's alpha would dim it, so it stays opaque.
                rim.setColor(edge == null ? 0x0f000000 : 0xff000000);
                canvas.drawRoundRect(shape.left + half, shape.top + half, shape.right - half,
                        shape.bottom - half, radius - half, radius - half, rim);
            }
        }

        /** The faint gradients of the body and the lit edge, made again when the shape moves. */
        private void shade() {
            if (shape.top == shadedTop && shape.bottom == shadedBottom) return;
            shadedTop = shape.top;
            shadedBottom = shape.bottom;
            body = null;
            edge = null;
            float[] stops = {0f, 0.4f, 0.65f, 1f};
            if (kind == DISC && night) {
                body = new LinearGradient(0f, shape.top, 0f, shape.bottom,
                        new int[] {0x73454047, 0x73454047, 0x734c474e, 0x73625b64}, stops, Shader.TileMode.CLAMP);
                edge = new LinearGradient(0f, shape.top, 0f, shape.bottom,
                        new int[] {0x34ffffff, 0x0cffffff, 0x0cffffff, 0x14ffffff}, stops, Shader.TileMode.CLAMP);
            } else if (kind == PRIMARY) {
                body = new LinearGradient(0f, shape.top, 0f, shape.bottom,
                        new int[] {fill, fill, fill, lighter(fill)}, stops, Shader.TileMode.CLAMP);
                edge = new LinearGradient(0f, shape.top, 0f, shape.bottom,
                        new int[] {0x40ffffff, 0x00ffffff, 0x00ffffff, 0x38ffffff}, stops, Shader.TileMode.CLAMP);
            }
        }

        private static int lighter(int colour) {
            return Color.rgb(Math.min(255, Color.red(colour) + 10), Math.min(255, Color.green(colour) + 10),
                    Math.min(255, Color.blue(colour) + 10));
        }

        /** On a see-through header, the blur of what's under it, so the disc blurs along with the header. */
        private void behind(Canvas canvas, float radius) {
            View view = owner.get();
            if (view == null) return;
            round.rewind();
            round.addRoundRect(shape, radius, radius, Path.Direction.CW);
            int saved = canvas.save();
            canvas.clipPath(round);
            // The button shrinks and stretches under a finger; what's behind it stays where it is.
            float sx = view.getScaleX(), sy = view.getScaleY();
            if (sx > 0f && sy > 0f) canvas.scale(1f / sx, 1f / sy, view.getPivotX(), view.getPivotY());
            blurred = GlassTopBar.drawBehind(view, canvas);
            canvas.restoreToCount(saved);
        }

        /** A light disc on a white bar needs a soft shadow to stand out. */
        private void shadow(Canvas canvas, float radius) {
            int saved = canvas.save();
            round.rewind();
            round.addRoundRect(shape, radius, radius, Path.Direction.CW);
            canvas.clipOutPath(round);
            paint.setShader(null);
            paint.setColor(0x05000000);
            for (int i = 5; i >= 1; i--) {
                float spread = i * density * 0.8f;
                canvas.drawRoundRect(shape.left - spread, shape.top - spread + density, shape.right + spread,
                        shape.bottom + spread + density, radius + spread, radius + spread, paint);
            }
            canvas.restoreToCount(saved);
        }

        /** ColorOS's light under the finger, spreading out as it fades once the finger lifts. */
        private void light(Canvas canvas, float radius, CouiMotion motion) {
            float amount = motion.light;
            if (lightBroken || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                    || !canvas.isHardwareAccelerated()) {
                paint.setShader(null);
                paint.setColor(Color.argb(Math.round(0x22 * amount), 255, 255, 255));
                canvas.drawRoundRect(shape, radius, radius, paint);
                return;
            }
            try {
                spot(canvas, radius, motion);
            } catch (Throwable failure) {
                lightBroken = true;
                HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK + " light", failure);
            }
        }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private void spot(Canvas canvas, float radius, CouiMotion motion) {
            if (spot == null) spot = new RuntimeShader(CouiBar.LIGHT_AGSL);
            CouiButtons.spot(spot, glow, canvas, shape, radius, motion, density, night || kind == PRIMARY);
        }

        /** The size Instagram's own background asked for, so dressing a button lays nothing out again. */
        @Override
        public int getIntrinsicWidth() {
            return original == null ? -1 : original.getIntrinsicWidth();
        }

        @Override
        public int getIntrinsicHeight() {
            return original == null ? -1 : original.getIntrinsicHeight();
        }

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

    /** ColorOS's spotlight on [shape], where the finger is: faint on a dark or filled button, bright on a light one. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    static void spot(RuntimeShader shader, Paint paint, Canvas canvas, RectF shape, float radius, CouiMotion motion,
            float density, boolean dim) {
        float unit = density / 3f;
        float amount = motion.light;
        float reach = 100f + 400f * amount;
        if (motion.releasing) reach += (1f - amount) * 1000f;
        shader.setFloatUniform("light", shape.left + motion.lightX * shape.width(),
                shape.top + motion.lightY * shape.height());
        shader.setFloatUniform("radius", reach * unit);
        shader.setFloatUniform("height", 200f * unit);
        shader.setFloatUniform("intensity", (dim ? 0.15f : 1f) * amount);
        paint.setShader(shader);
        paint.setBlendMode(dim ? BlendMode.PLUS : BlendMode.OVERLAY);
        canvas.drawRoundRect(shape, radius, radius, paint);
    }

    // ---- when to look ----

    /** After a screen's layouts, at most every {@link #LOOK_EVERY_MS}, and once more after a burst of them. */
    private static final class Looks implements ViewTreeObserver.OnGlobalLayoutListener {
        private final WeakReference<Activity> activity;
        private final WeakReference<View> decor;
        private long last;
        private boolean pending;

        Looks(Activity activity, View decor) {
            this.activity = new WeakReference<>(activity);
            this.decor = new WeakReference<>(decor);
        }

        @Override
        public void onGlobalLayout() {
            long now = SystemClock.uptimeMillis();
            if (now - last >= LOOK_EVERY_MS) {
                run();
                return;
            }
            View view = decor.get();
            if (pending || view == null) return;
            pending = true;
            view.postDelayed(this::run, LOOK_EVERY_MS);
        }

        private void run() {
            pending = false;
            last = SystemClock.uptimeMillis();
            Activity screen = activity.get();
            if (screen != null) look(screen);
        }
    }

    /** A pop-up takes the focus from its screen as it opens. */
    private static final class Focus implements ViewTreeObserver.OnWindowFocusChangeListener {
        private final WeakReference<Activity> activity;

        Focus(Activity activity) {
            this.activity = new WeakReference<>(activity);
        }

        @Override
        public void onWindowFocusChanged(boolean hasFocus) {
            Activity screen = activity.get();
            if (hasFocus || screen == null) return;
            View decor = screen.getWindow().peekDecorView();
            if (decor == null) return;
            Runnable popups = () -> {
                Activity still = activity.get();
                if (still != null) popups(still);
            };
            decor.post(popups);
            decor.postDelayed(popups, 120);
            decor.postDelayed(popups, 400);
        }
    }

    private static final class Lifecycle implements Application.ActivityLifecycleCallbacks {
        @Override
        public void onActivityResumed(@NonNull Activity activity) {
            try {
                follow(activity);
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.GLASS_TAB_BAR, HOOK, failure);
            }
        }

        @Override public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) { }
        @Override public void onActivityStarted(@NonNull Activity activity) { }
        @Override public void onActivityPaused(@NonNull Activity activity) { }
        @Override public void onActivityStopped(@NonNull Activity activity) { }
        @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle state) { }
        @Override public void onActivityDestroyed(@NonNull Activity activity) { }
    }
}
