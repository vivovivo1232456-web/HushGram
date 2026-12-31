/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 *
 * The rows' sizes and the light on a pressed one are ColorOS 17's, as its Clock app lays out a menu
 * (coui_popup_list_window_item); the springs a menu opens on are those of COUI-Kit's menu (CouiMenuMotion), by ItosEO.
 */
package app.hushgram.extension.instagram.misc;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.AbsListView;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import app.hushgram.extension.instagram.settings.Settings;

/**
 * Lays a pop-up menu's rows out as ColorOS 17 lays out its own. A row is 40dp, or a line of words and 16dp where that's
 * more; the words are 16sp, in the phone's font, 20dp in from the menu's edge with no icon before them; there's 8dp
 * above the first row and below the last; and a rounded light shows on the row under a finger. A menu wider than its
 * words is brought in to them. All of it goes back with the switch off.
 *
 * <p>A menu is a narrow box that is mostly rows, stacked, each with one line of words from its start and something to
 * tap. Anything else is left as it was, a dialog with its centred buttons for one. In a screen's own window, where much
 * else is narrow and stacked, a menu also has to have three rows with icons in a rounded box.
 */
final class CouiMenuRows {
    private static final int ROW_DP = 40;
    private static final int ROW_PADDING_DP = 8;
    private static final int TEXT_SP = 16;
    private static final int TEXT_INSET_DP = 20;
    private static final int MENU_PADDING_DP = 8;
    private static final int LIGHT_INSET_DP = 8;
    private static final int LEAST_WIDTH_DP = 162;
    private static final int MOST_WIDTH_DP = 248;
    /** A picture this small before a row's words is its icon; a bigger one shows something, an account say. */
    private static final int ICON_DP = 30;
    /** A window that keeps being laid out again is left as it is after this many passes. */
    private static final int MOST_PASSES = 40;

    private final boolean night;
    private final float density;
    /** The box is in the screen's window, so it has to go on looking like a menu to be laid out as one. */
    private final boolean strict;
    /** What each view touched was like, to put it back. Neither side keeps a view alive. */
    private final Map<View, Was> was = new WeakHashMap<>();
    private boolean found;
    private int passes;
    private int narrowed;
    /** The pop-up window's x, width and height before the first change to them, or null. */
    @Nullable private int[] window;

    CouiMenuRows(boolean night, float density, boolean strict) {
        this.night = night;
        this.density = density;
        this.strict = strict;
    }

    /** Whether rows were ever found in the box, so it is a menu. */
    boolean found() {
        return found;
    }

    /**
     * Lays out the menu in [box], in the window whose root is [root], whose solid part stands [insets] in from the box's
     * edges. True when something moved that needs the window laid out again before it's drawn.
     */
    boolean keep(View root, View box, Rect insets) {
        if (passes >= MOST_PASSES) return false;
        List<View> rows = rows(box);
        if (rows.size() < 2 || (!found || strict) && !mostly(box, rows)) return false;
        found = true;
        boolean moved = false;
        for (View row : rows) moved |= row(row, box, insets);
        moved |= around(box, rows, insets);
        // The width is judged once the rows have settled into their new shapes.
        if (!moved) moved = narrow(root, box, rows, insets);
        if (moved) passes++;
        return moved;
    }

    // ---- what a menu is ----

    /**
     * The box of a menu drawn in a screen's own window: three rows or more, each with an icon before its words, in a
     * rounded box no wider than four fifths of the screen that they mostly fill. Null when there's none.
     */
    @Nullable
    static View inScreen(ViewGroup decor) {
        DisplayMetrics screen = decor.getResources().getDisplayMetrics();
        CouiMenuRows menu = new CouiMenuRows(false, screen.density, true);
        List<View> level = Collections.singletonList(decor);
        for (int depth = 0; depth <= 40 && !level.isEmpty(); depth++) {
            List<View> below = new ArrayList<>();
            for (View view : level) {
                if (!(view instanceof ViewGroup)) continue;
                ViewGroup group = (ViewGroup) view;
                List<View> here = new ArrayList<>();
                for (int i = 0; i < group.getChildCount(); i++) {
                    View child = group.getChildAt(i);
                    if (child.getVisibility() != View.VISIBLE) continue;
                    below.add(child);
                    if (menu.line(child, group) && menu.iconed(child)) here.add(child);
                }
                if (here.size() >= 3 && stacked(here)) {
                    View box = holding(here, group);
                    if (box != null && box.getGlobalVisibleRect(new Rect())) return box;
                    if (box == null && group.getWidth() <= screen.widthPixels * 0.8f) {
                        View out = group;
                        for (int step = 0; step < 2 && parent(out) != null; step++) out = parent(out);
                        CouiMenus.note("rows with no rounded box", out);
                    }
                }
            }
            level = below;
        }
        return null;
    }

    /** The rounded box that [rows] in [list] are a menu's: the list, or something a few steps out from it. */
    @Nullable
    private static View holding(List<View> rows, View list) {
        DisplayMetrics screen = list.getResources().getDisplayMetrics();
        View at = list;
        for (int step = 0; step < 5 && at != null; step++, at = parent(at)) {
            if (at.getWidth() > screen.widthPixels * 0.8f || at.getHeight() > screen.heightPixels * 0.85f) break;
            if (at.getBackground() != null && mostly(at, rows) && CouiMenus.rounded(at)) return at;
        }
        return null;
    }

    /** Whether a picture no bigger than an icon stands before the row's words. */
    private boolean iconed(View row) {
        TextView words = words(row);
        if (words == null) return false;
        if (words.getCompoundDrawables()[0] != null) return true;
        List<View> pictures = new ArrayList<>();
        pictures(row, pictures, 0);
        int start = left(words, row);
        for (View picture : pictures) {
            if (icon(picture, row, start)) return true;
        }
        return false;
    }

    private boolean icon(View picture, View row, int start) {
        float most = ICON_DP * density;
        return picture.getVisibility() == View.VISIBLE && picture.getWidth() > 0 && picture.getWidth() <= most
                && picture.getHeight() <= most && left(picture, row) + picture.getWidth() / 2 < start;
    }

    /** The most views stacked one under another in one parent in [box], each a line of words to tap. */
    private List<View> rows(View box) {
        List<View> best = Collections.emptyList();
        List<View> level = Collections.singletonList(box);
        for (int depth = 0; depth <= 6 && !level.isEmpty(); depth++) {
            List<View> below = new ArrayList<>();
            for (View view : level) {
                if (!(view instanceof ViewGroup)) continue;
                ViewGroup group = (ViewGroup) view;
                List<View> here = new ArrayList<>();
                for (int i = 0; i < group.getChildCount(); i++) {
                    View child = group.getChildAt(i);
                    if (child.getVisibility() != View.VISIBLE) continue;
                    below.add(child);
                    if (line(child, group)) here.add(child);
                }
                if (here.size() > best.size() && stacked(here)) best = here;
            }
            level = below;
        }
        return best;
    }

    private boolean line(View child, ViewGroup parent) {
        if (child.getHeight() < 32 * density || child.getHeight() > 72 * density
                || child.getWidth() < parent.getWidth() * 0.8f) {
            return false;
        }
        // Instagram answers some taps with a touch listener alone, which a view doesn't tell of: a row with an icon that
        // takes the focus passes for one. A row already laid out as a menu's stays one, its icon gone.
        if (!child.isClickable() && !child.hasOnClickListeners() && !lists(parent) && !was.containsKey(child)
                && !(child.isFocusable() && iconed(child))) {
            return false;
        }
        TextView words = words(child);
        if (words == null || words instanceof EditText) return false;
        int across = Gravity.getAbsoluteGravity(words.getGravity(), words.getLayoutDirection())
                & Gravity.HORIZONTAL_GRAVITY_MASK;
        boolean centred = across == Gravity.CENTER_HORIZONTAL
                || words.getTextAlignment() == View.TEXT_ALIGNMENT_CENTER;
        if (centred && words.getWidth() > child.getWidth() * 0.6f) return false;
        return left(words, child) + words.getPaddingLeft() < child.getWidth() * 0.4f;
    }

    private static boolean lists(ViewGroup group) {
        return group instanceof AbsListView || CouiMenus.recycler(group);
    }

    /** Whether [rows] stand one under another, which also puts them in that order. */
    private static boolean stacked(List<View> rows) {
        Collections.sort(rows, (first, second) -> Integer.compare(first.getTop(), second.getTop()));
        for (int i = 1; i < rows.size(); i++) {
            if (rows.get(i).getTop() < rows.get(i - 1).getBottom() - 1) return false;
        }
        return true;
    }

    /** A narrow box that is mostly rows, where a dialog has a title and a message above its buttons. */
    private static boolean mostly(View box, List<View> rows) {
        int tall = 0;
        for (View row : rows) tall += row.getHeight();
        DisplayMetrics screen = box.getResources().getDisplayMetrics();
        return box.getWidth() <= screen.widthPixels * 0.8f && tall >= box.getHeight() * 0.6f;
    }

    /** The one view in [view] that shows words, or null with none or more than one. */
    @Nullable
    private static TextView words(View view) {
        List<TextView> all = new ArrayList<>(2);
        words(view, all, 0);
        return all.size() == 1 ? all.get(0) : null;
    }

    private static void words(View view, List<TextView> out, int depth) {
        if (view.getVisibility() != View.VISIBLE || depth > 5) return;
        if (view instanceof TextView) {
            if (((TextView) view).length() > 0) out.add((TextView) view);
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) words(group.getChildAt(i), out, depth + 1);
        }
    }

    // ---- a row ----

    private boolean row(View row, View box, Rect insets) {
        TextView words = words(row);
        if (words == null) return false;
        boolean moved = text(words);
        moved |= icons(row, words);
        moved |= size(row, words);
        moved |= place(row, box, words, insets);
        light(row, box, insets);
        return moved;
    }

    private boolean text(TextView words) {
        boolean moved = false;
        float size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SP,
                words.getResources().getDisplayMetrics());
        if (Math.abs(words.getTextSize() - size) > 0.5f) {
            Was before = was(words);
            if (before.textSize == null) before.textSize = words.getTextSize();
            words.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
            moved = true;
        }
        // Instagram's font gives way to the phone's, as the Clock draws its menu. A font picked in HushGram stays.
        if (Settings.FONT.get() == FontChoice.INSTAGRAM) {
            Typeface now = words.getTypeface();
            Typeface phone = Typeface.create("sans-serif", now == null ? Typeface.NORMAL : now.getStyle());
            // A view that takes its own font back each time is left with it, not fought over.
            if (now != phone && was(words).faces < 3) {
                Was before = was(words);
                if (before.faces++ == 0) before.face = now;
                words.setTypeface(phone);
                moved = true;
            }
        }
        return moved;
    }

    /** Takes the icon off a row: a small picture before the words, or a drawable at their start. */
    private boolean icons(View row, TextView words) {
        boolean moved = false;
        List<View> pictures = new ArrayList<>();
        pictures(row, pictures, 0);
        int start = left(words, row);
        float most = ICON_DP * density;
        for (View picture : pictures) {
            if (!icon(picture, row, start)) continue;
            // A holder round the icon, hardly bigger than it, goes with it, its room and all.
            View gone = picture;
            while (gone.getParent() instanceof ViewGroup && gone.getParent() != row) {
                ViewGroup holder = (ViewGroup) gone.getParent();
                if (holder.getWidth() > most * 1.6f || speaks(holder)) break;
                gone = holder;
            }
            Was before = was(gone);
            if (before.visibility == null) before.visibility = gone.getVisibility();
            gone.setVisibility(View.GONE);
            moved = true;
        }
        Drawable[] around = words.getCompoundDrawables();
        if (around[0] != null) {
            Was before = was(words);
            if (before.drawables == null) before.drawables = around.clone();
            words.setCompoundDrawables(null, around[1], around[2], around[3]);
            moved = true;
        }
        return moved;
    }

    private static boolean speaks(View view) {
        List<TextView> all = new ArrayList<>(2);
        words(view, all, 0);
        return !all.isEmpty();
    }

    private static void pictures(View view, List<View> out, int depth) {
        if (view instanceof ImageView || view instanceof CompoundButton) {
            out.add(view);
        } else if (view instanceof ViewGroup && depth < 5) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) pictures(group.getChildAt(i), out, depth + 1);
        }
    }

    /** The row's height: 40dp, or its words and 16dp; and nothing in it, or round it, holding it taller. */
    private boolean size(View row, TextView words) {
        Paint.FontMetricsInt line = words.getPaint().getFontMetricsInt();
        int tall = Math.max(dp(ROW_DP), Math.max(1, words.getLineCount()) * (line.bottom - line.top)
                + dp(2 * ROW_PADDING_DP));
        boolean moved = height(row, tall);
        ViewGroup.LayoutParams params = row.getLayoutParams();
        if (params instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
            if (margins.topMargin != 0 || margins.bottomMargin != 0) {
                Was before = was(row);
                if (before.margins == null) before.margins = new int[] {margins.topMargin, margins.bottomMargin};
                margins.topMargin = 0;
                margins.bottomMargin = 0;
                row.setLayoutParams(margins);
                moved = true;
            }
        }
        moved |= padding(row, row.getPaddingLeft(), 0, row.getPaddingRight(), 0);
        return moved | fit(row, tall, 0);
    }

    private boolean fit(View view, int tall, int depth) {
        boolean moved = false;
        if (view.getMinimumHeight() > tall) {
            Was before = was(view);
            if (before.least == null) before.least = view.getMinimumHeight();
            view.setMinimumHeight(0);
            moved = true;
        }
        if (view instanceof TextView && ((TextView) view).getMinHeight() > tall) {
            Was before = was(view);
            if (before.leastText == null) before.leastText = ((TextView) view).getMinHeight();
            ((TextView) view).setMinHeight(0);
            moved = true;
        }
        if (view instanceof ViewGroup && depth < 4) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                ViewGroup.LayoutParams params = child.getLayoutParams();
                if (params != null && params.height > tall) {
                    moved |= height(child, ViewGroup.LayoutParams.MATCH_PARENT);
                }
                moved |= fit(child, tall, depth + 1);
            }
        }
        return moved;
    }

    /** Puts the words 20dp in from the menu's edge and halfway down the row. */
    private boolean place(View row, View box, TextView words, Rect insets) {
        if (box.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) return false;
        int inset = insets.left + dp(TEXT_INSET_DP);
        if (words == row) {
            int gravity = Gravity.CENTER_VERTICAL | Gravity.START;
            boolean moved = false;
            if (words.getGravity() != gravity) {
                Was before = was(words);
                if (before.gravity == null) before.gravity = words.getGravity();
                words.setGravity(gravity);
                moved = true;
            }
            int start = Math.max(0, inset - left(row, box));
            return padding(row, start, 0, row.getPaddingRight(), 0) | moved;
        }
        // Moving, not laying out: whatever holds the words, they land in the same place.
        float across = inset - left(words, box) - words.getPaddingLeft();
        float down = row.getHeight() / 2f - top(words, row) - words.getHeight() / 2f;
        if (Math.abs(down) <= 2 * density) down = 0f;
        Was before = was(words);
        if (before.across == null) {
            before.across = words.getTranslationX();
            before.down = words.getTranslationY();
        }
        words.setTranslationX(across);
        words.setTranslationY(down);
        unclip(words, row);
        return false;
    }

    /** Lets the words show where they've been moved to, outside what holds them. */
    private void unclip(View words, View row) {
        for (View at = parent(words); at instanceof ViewGroup; at = at == row ? null : parent(at)) {
            ViewGroup group = (ViewGroup) at;
            if (!group.getClipChildren() && !group.getClipToPadding()) continue;
            Was before = was(group);
            if (before.clips == null) before.clips = new boolean[] {group.getClipChildren(), group.getClipToPadding()};
            group.setClipChildren(false);
            group.setClipToPadding(false);
        }
    }

    /** ColorOS's shade under a pressed row, 8dp in from the menu's sides, in place of Instagram's ripple. */
    private void light(View row, View box, Rect insets) {
        int start = left(row, box);
        Drawable now = row.getBackground();
        if (!(now instanceof Light)) {
            Was before = was(row);
            if (!before.backed) {
                before.backed = true;
                before.background = now;
            }
            now = new Light(night, density);
            CouiMenus.set(row, now);
        }
        ((Light) now).inset(Math.max(0, insets.left + dp(LIGHT_INSET_DP) - start),
                Math.max(0, start + row.getWidth() - (box.getWidth() - insets.right - dp(LIGHT_INSET_DP))));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && row.getForeground() != null) {
            Was before = was(row);
            if (!before.fronted) {
                before.fronted = true;
                before.foreground = row.getForeground();
            }
            row.setForeground(null);
        }
    }

    // ---- round the rows ----

    /** 8dp above the first row and below the last, and nothing over the rows holding on to its old height. */
    private boolean around(View box, List<View> rows, Rect insets) {
        View first = rows.get(0), last = rows.get(rows.size() - 1);
        if (!(first.getParent() instanceof ViewGroup)) return false;
        ViewGroup list = (ViewGroup) first.getParent();
        boolean moved = false;
        for (View at = list; at != null; at = at == box ? null : parent(at)) {
            ViewGroup.LayoutParams params = at.getLayoutParams();
            // A window's own size is seen to with its width, below.
            if (params != null && params.height > 0 && !(params instanceof WindowManager.LayoutParams)) {
                moved |= height(at, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
        }
        if (moved) return true;
        int want = dp(MENU_PADDING_DP);
        int above = top(first, box) - insets.top;
        int below = box.getHeight() - insets.bottom - top(last, box) - last.getHeight();
        int top = list.getPaddingTop(), bottom = list.getPaddingBottom();
        // More than a row's worth of room means something else is there, a title say, and it keeps its place.
        if (above <= dp(32) && Math.abs(above - want) > 1) top = Math.max(0, top + want - above);
        if (below <= dp(32) && Math.abs(below - want) > 1) bottom = Math.max(0, bottom + want - below);
        return padding(list, list.getPaddingLeft(), top, list.getPaddingRight(), bottom);
    }

    /** A pop-up wider than its words need is brought in to them, keeping the side it hangs from. */
    private boolean narrow(View root, View box, List<View> rows, Rect insets) {
        if (!popupWindow(root)) return false;
        WindowManager.LayoutParams params = (WindowManager.LayoutParams) root.getLayoutParams();
        boolean changed = false;
        if (params.height > 0) {
            keepWindow(params);
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            changed = true;
        }
        if (narrowed < 3 && params.width != ViewGroup.LayoutParams.MATCH_PARENT) {
            float widest = 0f;
            for (View row : rows) widest = Math.max(widest, need(row, box, insets));
            int want = Math.max(dp(LEAST_WIDTH_DP), Math.min(dp(MOST_WIDTH_DP), (int) Math.ceil(widest)))
                    + insets.left + insets.right;
            int over = box.getWidth() - want;
            if (over > dp(12)) {
                narrowed++;
                changed = true;
                keepWindow(params);
                int[] at = new int[2];
                root.getLocationOnScreen(at);
                int right = root.getResources().getDisplayMetrics().widthPixels - at[0] - root.getWidth();
                if (box != root) {
                    width(box, want);
                    for (View up = parent(box); up != null && up != root; up = parent(up)) {
                        ViewGroup.LayoutParams held = up.getLayoutParams();
                        if (held != null && held.width > 0) width(up, ViewGroup.LayoutParams.WRAP_CONTENT);
                    }
                }
                fill(box, want, 0);
                if (params.width > 0) params.width -= over;
                else if (box == root) params.width = want;
                int across = Gravity.getAbsoluteGravity(params.gravity, root.getLayoutDirection())
                        & Gravity.HORIZONTAL_GRAVITY_MASK;
                // Hanging from the right of the screen, it keeps its right side there, 16dp in at least.
                if (right < at[0] && across == Gravity.LEFT) params.x += over - Math.max(0, dp(16) - right);
            }
        }
        if (changed) update(root, params);
        return changed;
    }

    /** How wide a menu has to be for a row: its words and what stands after them, with the room at both sides. */
    private float need(View row, View box, Rect insets) {
        TextView words = words(row);
        if (words == null) return 0f;
        CharSequence text = words.getText();
        float inset = TEXT_INSET_DP * density;
        // The words are moved to where they show, but still laid out from further in when something holds them there.
        float wide = Math.max(inset, left(words, box) - insets.left + words.getPaddingLeft());
        float after = words.getPaddingRight();
        for (View at = words; at != row; ) {
            ViewGroup.LayoutParams params = at.getLayoutParams();
            if (params instanceof ViewGroup.MarginLayoutParams) {
                after += ((ViewGroup.MarginLayoutParams) params).rightMargin;
            }
            View up = parent(at);
            if (up == null) break;
            after += up.getPaddingRight();
            at = up;
        }
        wide += words.getPaint().measureText(text, 0, text.length()) + 2 * density + Math.max(inset, after);
        Drawable end = words.getCompoundDrawables()[2];
        if (end != null) wide += end.getBounds().width() + words.getCompoundDrawablePadding();
        List<View> pictures = new ArrayList<>();
        pictures(row, pictures, 0);
        for (View picture : pictures) {
            if (picture.getVisibility() == View.VISIBLE && left(picture, row) > left(words, row)) {
                wide += picture.getWidth() + 12 * density;
            }
        }
        return wide;
    }

    /** What in [view] is set wider than the menu now is fills it instead. */
    private void fill(View view, int most, int depth) {
        if (!(view instanceof ViewGroup) || depth > 5) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            ViewGroup.LayoutParams params = child.getLayoutParams();
            if (params != null && params.width > most) width(child, ViewGroup.LayoutParams.MATCH_PARENT);
            fill(child, most, depth + 1);
        }
    }

    static boolean popupWindow(View root) {
        ViewGroup.LayoutParams params = root.getLayoutParams();
        if (!(params instanceof WindowManager.LayoutParams)) return false;
        int type = ((WindowManager.LayoutParams) params).type;
        return type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                || type == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL;
    }

    static void update(View root, WindowManager.LayoutParams params) {
        WindowManager manager = (WindowManager) root.getContext().getSystemService(Context.WINDOW_SERVICE);
        if (manager != null && root.isAttachedToWindow()) manager.updateViewLayout(root, params);
    }

    private void keepWindow(WindowManager.LayoutParams params) {
        if (window == null) window = new int[] {params.x, params.width, params.height};
    }

    // ---- changing views, and back ----

    private Was was(View view) {
        Was before = was.get(view);
        if (before == null) {
            before = new Was();
            was.put(view, before);
        }
        return before;
    }

    private boolean height(View view, int to) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params == null || params.height == to) return false;
        Was before = was(view);
        if (before.height == null) before.height = params.height;
        params.height = to;
        view.setLayoutParams(params);
        return true;
    }

    private void width(View view, int to) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params == null || params.width == to) return;
        Was before = was(view);
        if (before.width == null) before.width = params.width;
        params.width = to;
        view.setLayoutParams(params);
    }

    private boolean padding(View view, int left, int top, int right, int bottom) {
        if (view.getPaddingLeft() == left && view.getPaddingTop() == top && view.getPaddingRight() == right
                && view.getPaddingBottom() == bottom) {
            return false;
        }
        Was before = was(view);
        if (before.padding == null) {
            before.padding = new int[] {view.getPaddingLeft(), view.getPaddingTop(), view.getPaddingRight(),
                    view.getPaddingBottom()};
        }
        view.setPadding(left, top, right, bottom);
        return true;
    }

    /** Puts every view, and the window at [root], back as they were. */
    void restore(View root) {
        for (Map.Entry<View, Was> entry : new ArrayList<>(was.entrySet())) {
            View view = entry.getKey();
            if (view != null) entry.getValue().undo(view);
        }
        was.clear();
        int[] before = window;
        if (before != null && root.getLayoutParams() instanceof WindowManager.LayoutParams) {
            WindowManager.LayoutParams params = (WindowManager.LayoutParams) root.getLayoutParams();
            params.x = before[0];
            params.width = before[1];
            params.height = before[2];
            update(root, params);
        }
        window = null;
    }

    /** A view's own settings, as they were before the first change to them. */
    private static final class Was {
        @Nullable Integer width, height, least, leastText, visibility, gravity;
        @Nullable Float textSize, across, down;
        @Nullable int[] padding, margins;
        @Nullable boolean[] clips;
        int faces;
        boolean backed, fronted;
        @Nullable Typeface face;
        @Nullable Drawable background, foreground;
        @Nullable Drawable[] drawables;

        void undo(View view) {
            ViewGroup.LayoutParams params = view.getLayoutParams();
            if (params != null && (width != null || height != null || margins != null)) {
                if (width != null) params.width = width;
                if (height != null) params.height = height;
                if (margins != null && params instanceof ViewGroup.MarginLayoutParams) {
                    ((ViewGroup.MarginLayoutParams) params).topMargin = margins[0];
                    ((ViewGroup.MarginLayoutParams) params).bottomMargin = margins[1];
                }
                view.setLayoutParams(params);
            }
            if (least != null) view.setMinimumHeight(least);
            if (backed) CouiMenus.set(view, background);
            if (padding != null) view.setPadding(padding[0], padding[1], padding[2], padding[3]);
            if (fronted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) view.setForeground(foreground);
            if (visibility != null) view.setVisibility(visibility);
            if (clips != null && view instanceof ViewGroup) {
                ((ViewGroup) view).setClipChildren(clips[0]);
                ((ViewGroup) view).setClipToPadding(clips[1]);
            }
            if (across != null) view.setTranslationX(across);
            if (down != null) view.setTranslationY(down);
            if (gravity != null && view instanceof LinearLayout) ((LinearLayout) view).setGravity(gravity);
            if (view instanceof TextView) {
                TextView words = (TextView) view;
                if (gravity != null) words.setGravity(gravity);
                if (textSize != null) words.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize);
                if (faces > 0) words.setTypeface(face);
                if (leastText != null) words.setMinHeight(leastText);
                if (drawables != null) {
                    words.setCompoundDrawables(drawables[0], drawables[1], drawables[2], drawables[3]);
                }
            }
        }
    }

    // ---- where things are ----

    @Nullable
    private static View parent(View view) {
        ViewParent parent = view.getParent();
        return parent instanceof View ? (View) parent : null;
    }

    /** How far [view]'s left edge is from [in]'s as laid out, without any moving or scaling. */
    private static int left(View view, View in) {
        int x = 0;
        for (View at = view; at != in; ) {
            View up = parent(at);
            if (up == null) break;
            x += at.getLeft() - up.getScrollX();
            at = up;
        }
        return x;
    }

    private static int top(View view, View in) {
        int y = 0;
        for (View at = view; at != in; ) {
            View up = parent(at);
            if (up == null) break;
            y += at.getTop() - up.getScrollY();
            at = up;
        }
        return y;
    }

    private int dp(int value) {
        return Math.round(value * density);
    }

    // ---- opening ----

    /** Opens [box] out of the point on the screen it was called from, on ColorOS's springs, from nothing. */
    static void open(View box, float fromX, float fromY) {
        int[] at = new int[2];
        box.getLocationOnScreen(at);
        box.animate().cancel();
        box.clearAnimation();
        box.setPivotX(Math.max(0f, Math.min(box.getWidth(), fromX - at[0])));
        box.setPivotY(Math.max(0f, Math.min(box.getHeight(), fromY - at[1])));
        frame(box, 0f);
        ValueAnimator run = ValueAnimator.ofFloat(0f, 0.6f);
        run.setDuration(600);
        run.setInterpolator(new LinearInterpolator());
        run.addUpdateListener(animation -> frame(box, (float) animation.getAnimatedValue()));
        run.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                box.setScaleX(1f);
                box.setScaleY(1f);
                box.setAlpha(1f);
            }
        });
        run.start();
    }

    private static void frame(View box, float seconds) {
        float scale = spring(seconds, 0.40f, 0.20f);
        box.setScaleX(scale);
        box.setScaleY(scale);
        box.setAlpha(Math.max(0f, Math.min(1f, spring(seconds, 0.27f, 0f))));
    }

    /** A spring from 0 to 1 after [seconds], by its period [response] and its [bounce], as COUI-Kit writes them. */
    static float spring(float seconds, float response, float bounce) {
        double speed = 2 * Math.PI / response, damping = 1 - bounce;
        if (damping >= 1) return (float) (1 - Math.exp(-speed * seconds) * (1 + speed * seconds));
        double swing = speed * Math.sqrt(1 - damping * damping);
        return (float) (1 - Math.exp(-damping * speed * seconds)
                * (Math.cos(swing * seconds) + damping * speed / swing * Math.sin(swing * seconds)));
    }

    // ---- the light on a row ----

    /** A rounded shade that fades in under a pressed row, with a glow where the finger is in the dark. */
    static final class Light extends Drawable {
        private final boolean night;
        private final float density;
        private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF edge = new RectF();
        private int before, after;
        private boolean down;
        private float amount, x, y;
        @Nullable private ValueAnimator run;

        Light(boolean night, float density) {
            this.night = night;
            this.density = density;
        }

        void inset(int before, int after) {
            if (this.before == before && this.after == after) return;
            this.before = before;
            this.after = after;
            invalidateSelf();
        }

        @Override
        public boolean isStateful() {
            return true;
        }

        @Override
        protected boolean onStateChange(int[] state) {
            boolean pressed = false;
            for (int one : state) pressed |= one == android.R.attr.state_pressed;
            if (pressed == down) return false;
            down = pressed;
            if (run != null) run.cancel();
            // A quick tap still shows: it fades from most of the way, however far it got.
            run = pressed ? ValueAnimator.ofFloat(amount, 1f) : ValueAnimator.ofFloat(Math.max(amount, 0.6f), 0f);
            run.setDuration(pressed ? 90 : 280);
            run.addUpdateListener(animation -> {
                amount = (float) animation.getAnimatedValue();
                invalidateSelf();
            });
            run.start();
            return true;
        }

        @Override
        public void setHotspot(float x, float y) {
            this.x = x;
            this.y = y;
            if (amount > 0f) invalidateSelf();
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            if (amount <= 0f) return;
            Rect bounds = getBounds();
            edge.set(bounds.left + before, bounds.top + 1.5f * density, bounds.right - after,
                    bounds.bottom - 1.5f * density);
            if (edge.width() <= 0 || edge.height() <= 0) return;
            CouiMenus.smooth(path, edge, Math.min(28 * density, edge.height() / 2f), false);
            shade.setColor(night ? 0x00ffffff : 0x00000000);
            shade.setAlpha(Math.round((night ? 0x26 : 0x14) * amount));
            canvas.drawPath(path, shade);
            if (night) {
                glow.setShader(new RadialGradient(x, y, 56 * density, (Math.round(0x1a * amount) << 24) | 0xffffff,
                        0x00ffffff, Shader.TileMode.CLAMP));
                canvas.drawPath(path, glow);
            }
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
