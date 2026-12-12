/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.misc;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import app.hushgram.extension.instagram.settings.FamilyNames;
import app.hushgram.extension.shared.diagnostics.HookStatus;

/**
 * Has the list in a sheet, the comments, run on up under the sheet's top and down under its foot, and draws what is
 * there as glass: the list's rows, blurred, with the sheet's colour over them, so a comment that scrolls up to the
 * top is not cut off at a line but goes behind the glass, and the box under the comments (the emoji row and the
 * field) has the comments behind it too.
 *
 * <p>Instagram lays a sheet out with the list between its top and its foot, the handle above it and the comment
 * box below. When the list is the biggest RecyclerView in the sheet and can scroll, and a view that holds it,
 * as high as the list, sits in a FrameLayout or a vertical LinearLayout, that view is pulled up by the room above the
 * list with a negative top margin, and down by the room below with a negative bottom margin, which makes it taller by
 * that much, and the list is padded by the same, so its first and last rows rest where they did. Every parent from
 * there up to the sheet stops clipping, so the list draws out there. The list itself is only drawn between the two,
 * through its clip bounds, so a row never shows sharp under the glass, and the glass the sheet's background draws
 * ({@link GlassSheets.SheetGlass}) shows there instead: a copy of the rows that reach into each band, recorded small
 * every frame and blurred on the GPU. What Instagram draws on the bands, the handle and the box, stays on top of the
 * glass, since the list draws nothing there; one that comes before the list in a FrameLayout is brought to the front,
 * so it is touched before the list is.
 *
 * <p>The layout has to come out as asked: the view pulled up at the sheet's top, or its foot at the sheet's, and its
 * other end where it was. Otherwise everything is put back and the list is tried again a few times before it is
 * given up. Thin full-width views in the bands, which are Instagram's lines, are made clear. Everything is put back
 * as it was when the glass goes. Android 12 and newer. Main thread only.
 *
 * <p>The rows blurred in a band have the sheet's colour taken out of them (the ink effect, Android 13) so the band is
 * the glass with the blurred rows in it and not a dark strip, and the sharp rows fade out into the band over a few dp
 * ({@link #FADE_SHADER}) instead of being cut at it.
 *
 * <p>A layout that can't be pulled, or didn't come out, gets the bands inside the list instead: the list is padded by
 * {@link #INNER_DP} at its top and foot, so its first and last rows rest where they did, it draws only between the
 * strips, and the rows that scroll into a strip show blurred there. That needs nothing of the layout round the list.
 */
final class SheetBands {
    static final String HOOK = "sheet bands";
    static final String COUNT_REACHED = "sheet bands reached";
    static final String COUNT_REFUSED = "sheet bands refused";
    static final String COUNT_INNER = "sheet list edges blurred inside the list";
    /** How tall the strips at the list's top and foot are when the layout can't be pulled, in dp. */
    static final int INNER_DP = 36;
    /** How often Instagram may put its own padding back on a list before the strips inside it are let go. */
    static final int REAPPLY_LIMIT = 20;
    /** How long the search for the list waits between tries while there is none. */
    static final long SEARCH_EVERY_MS = 400L;
    /** How long a pull waits for the layout to come out before it is checked, in ms. */
    static final long SETTLE_MS = 300L;
    /** How many times a pull may be let go of and made again for one list, before it is given up. */
    static final int RETRIES = 3;
    /** How many parents up from the list the view to pull is looked for. */
    static final int DEPTH = 12;
    /** How deep into the sheet its list is looked for. */
    static final int LIST_DEPTH = 24;
    /** How far off the list's edge a view's may be, in dp, and still be taken as the same edge. */
    static final float TOLERANCE_DP = 3f;
    /** The least room above or below the list that is a band, in dp. */
    static final int MIN_BAND_DP = 8;
    /** The thickest a line is, in dp. */
    static final int LINE_DP = 2;
    /** The rows in a band are recorded at 1 over this much of their size. */
    static final int DOWNSAMPLE = 4;
    /** How far the rows in a band are blurred, in dp of the screen. */
    static final float BLUR_DP = 12f;
    /** How far, in dp, the sharp rows fade out at a band, as they go into the blurred ones. */
    static final float FADE_DP = 36f;
    /**
     * What the fade does to the list, in AGSL: a row is as strong as it is far from the band, from nothing at the
     * band's outer edge to all of it {@code FADE_DP} in, so the sharp rows go into the blurred ones behind them and
     * there is no line where one stops. {@code edges} are, in the list's own pixels, where the top fade starts and ends
     * and where the foot's does.
     */
    static final String FADE_SHADER = ""
            + "uniform shader content;\n"
            + "uniform float4 edges;\n"
            + "half4 main(float2 xy) {\n"
            + "    float up = clamp((xy.y - edges.x) / max(edges.y - edges.x, 1.0), 0.0, 1.0);\n"
            + "    float down = clamp((edges.w - xy.y) / max(edges.w - edges.z, 1.0), 0.0, 1.0);\n"
            + "    float a = up * down;\n"
            + "    a = a * a * (3.0 - 2.0 * a);\n"
            + "    return content.eval(xy) * half(a);\n"
            + "}\n";
    /** How much of the sheet's colour goes over the blurred rows, 0 to 255. */
    static final int TINT = 0x4a;

    private final View sheet;
    /** The parents told not to clip, with whether they clipped their children and their padding. */
    private final Map<ViewGroup, boolean[]> unclipped = new HashMap<>();
    /** The lines made clear, with the opacity they had. */
    private final Map<View, Float> lines = new HashMap<>();
    private final Paint tint = new Paint();
    /** What fades a strip inside the list at both its edges, and the height it was made for. */
    private final Paint mask = new Paint();
    @Nullable private LinearGradient tent;
    private int tentHeight = -1;
    private final Rect clip = new Rect();
    private final Rect at = new Rect();

    @Nullable private View list;
    @Nullable private View refused;
    @Nullable private View tried;
    private int lets;
    private long searchedAt = -SEARCH_EVERY_MS;
    private long linesAt = -SEARCH_EVERY_MS;

    /** The room the list reaches into above it and below it, in px, 0 while it doesn't. */
    private int topGap;
    private int bottomGap;
    @Nullable private View topMover;
    @Nullable private View bottomMover;
    private int topMargin;
    private int bottomMargin;
    private int listPaddingTop;
    private int listPaddingBottom;
    private boolean listClips;
    @Nullable private Rect listClip;
    /** Where the view pulled up ended, and the view pulled down started, from the sheet's top, before the pulls. */
    private int topFoot;
    private int bottomHead;
    private long pulledAt;
    private boolean settled;
    /** Whether the bands are strips inside the list, as its layout could not be pulled out. */
    private boolean inner;
    private int reapplied;
    /** Whether the list has the fade on it, and what it was made for, so it is made again only when they change. */
    private boolean fading;
    private boolean fadeFailed;
    private int fadedHeight = -1;
    private int fadedTop = -1;
    private int fadedBottom = -1;
    private String fadeNote = "";
    /** Whether the glass is light, and whether the rows in the bands are given the ink effect like the sheet's screens. */
    private boolean light;
    private boolean ink;
    /** What the last look at the sheet found or decided, for the diagnostic report. */
    private String note = "not looked at yet";
    /** Why the last check of the layout failed. */
    private String why = "";

    @Nullable private RenderNode topNode;
    @Nullable private RenderNode bottomNode;
    private float nodeBlur = -1f;
    @Nullable private RenderEffect effect;

    SheetBands(View sheet) {
        this.sheet = sheet;
    }

    /** Whether the list reaches under the sheet's top or foot now. */
    boolean reaching() {
        return topGap > 0 || bottomGap > 0;
    }

    int topGap() {
        return topGap;
    }

    /** Whether the bands are strips inside the list rather than the list run on past its box. */
    boolean inner() {
        return inner;
    }

    /** What the last look at the sheet found or decided, for the diagnostic report. */
    String note() {
        return fadeNote.isEmpty() ? note : note + "; " + fadeNote;
    }

    /** Whether the sharp rows fade into the bands, and not just stop at them. */
    boolean fading() {
        return fading;
    }

    /** Tells the bands whether the glass is light and whether the sheet's screens have the ink effect, for the rows they blur. */
    void look(boolean light, boolean ink) {
        if (light == this.light && ink == this.ink) return;
        this.light = light;
        this.ink = ink;
        effect = null;
    }

    int bottomGap() {
        return bottomGap;
    }

    /**
     * Looks at the sheet before a frame: finds its list and pulls it, keeps it pulled while the layout holds, and
     * records the rows in the bands. Never throws.
     */
    void follow(long now) {
        try {
            View current = list;
            if (current != null && (!current.isAttachedToWindow() || !current.isShown() || current.getWidth() <= 0)) {
                release();
                current = null;
            }
            if (current == null) {
                if (now - searchedAt < SEARCH_EVERY_MS) return;
                searchedAt = now;
                View found = listIn(sheet);
                if (found == null) {
                    note = "no list in the sheet";
                    return;
                }
                if (found == refused) {
                    note = "the list was given up after " + lets + " tries; last: " + why;
                    return;
                }
                if (!scrolls(found)) {
                    note = "the list does not scroll (" + found.getWidth() + "x" + found.getHeight() + ")";
                    return;
                }
                if (tried != found) {
                    tried = found;
                    lets = 0;
                }
                // A layout that can't be pulled, or didn't come out when it was, gets strips inside the list instead.
                boolean pulled = lets <= RETRIES && pull(found, now);
                if (!pulled && !inner(found, now)) return;
                current = found;
            }
            if (!holds(current, now)) {
                // Strips inside the list that Instagram won't let stand are not tried again for this list.
                if (inner) refused = current;
                release();
                note = "the layout did not come out (" + why + "), try " + (lets + 1);
                lets++;
                HookStatus.counted(FamilyNames.GLASS_SCREENS, COUNT_REFUSED);
                return;
            }
            if (!fade(current)) keepClip(current);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) record(current);
            if (now - linesAt >= SEARCH_EVERY_MS) {
                linesAt = now;
                clearLines(current);
            }
        } catch (Throwable failure) {
            // The list as Instagram lays it out, for as long as this sheet lives.
            try {
                refused = list;
                release();
            } catch (Throwable ignored) {
                // Already reporting the first failure.
            }
            HookStatus.threw(FamilyNames.GLASS_SCREENS, HOOK, failure);
        }
    }

    /** Where the sheet's foot is, in the window, when its top is at [top]: the box's own, or the window's when the box runs past it. */
    private int bottomOf(int top) {
        int foot = top + sheet.getHeight();
        int window = sheet.getRootView().getHeight();
        return window > 0 ? Math.min(foot, window) : foot;
    }

    /** Whether [recycler] has more rows than fit: a list that doesn't scroll has nothing to go behind the glass. */
    private static boolean scrolls(View recycler) {
        return recycler.canScrollVertically(1) || recycler.canScrollVertically(-1);
    }

    /**
     * Pulls the list up and down as far as the sheet's top and foot, when the layout is one this moves. False, with
     * nothing left moved, when there is no room or no view to pull.
     */
    private boolean pull(View recycler, long now) {
        float density = sheet.getResources().getDisplayMetrics().density;
        int tolerance = Math.max(1, Math.round(TOLERANCE_DP * density));
        int[] where = new int[2];
        sheet.getLocationInWindow(where);
        int sheetTop = where[1];
        int sheetBottom = bottomOf(sheetTop);
        recycler.getLocationInWindow(where);
        int listTop = where[1];
        int listBottom = listTop + recycler.getHeight();
        int minimum = Math.round(MIN_BAND_DP * density);
        int most = (sheetBottom - sheetTop) / 2;
        int above = listTop - sheetTop;
        int below = sheetBottom - listBottom;
        int rawAbove = above;
        int rawBelow = below;
        if (above < minimum || above > most) above = 0;
        if (below < minimum || below > most) below = 0;
        View upper = above > 0 ? mover(recycler, true, listTop, tolerance) : null;
        View lower = below > 0 ? mover(recycler, false, listBottom, tolerance) : null;
        if (upper == null) above = 0;
        if (lower == null) below = 0;
        if (above == 0 && below == 0) {
            note = "nothing to pull: room above " + rawAbove + " below " + rawBelow + " (least " + minimum + ", most " + most
                    + "), a view to pull up: " + (upper == null ? "none" : SheetReport.name(upper.getClass()))
                    + ", down: " + (lower == null ? "none" : SheetReport.name(lower.getClass()))
                    + "; the list's parent is " + parentName(recycler);
            return false;
        }
        List<View> forward = new ArrayList<>();
        bringForward(recycler, sheetTop, sheetBottom, above, below, forward);
        for (View view : forward) view.bringToFront();
        View lowest = above > 0 ? upper : lower;
        for (ViewParent up = lowest == null ? null : lowest.getParent(); up instanceof ViewGroup; up = up.getParent()) {
            unclip((ViewGroup) up);
            if (up == sheet) break;
        }
        if (above > 0 && lower != null && below > 0) {
            for (ViewParent up = lower.getParent(); up instanceof ViewGroup; up = up.getParent()) {
                unclip((ViewGroup) up);
                if (up == sheet) break;
            }
        }
        listPaddingTop = recycler.getPaddingTop();
        listPaddingBottom = recycler.getPaddingBottom();
        ViewGroup group = recycler instanceof ViewGroup ? (ViewGroup) recycler : null;
        listClips = group == null || group.getClipToPadding();
        listClip = recycler.getClipBounds();
        if (above > 0) {
            upper.getLocationInWindow(where);
            topFoot = where[1] + upper.getHeight() - sheetTop;
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) upper.getLayoutParams();
            topMargin = params.topMargin;
            params.topMargin -= above;
            upper.setLayoutParams(params);
        }
        if (below > 0) {
            lower.getLocationInWindow(where);
            bottomHead = where[1] - sheetTop;
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) lower.getLayoutParams();
            bottomMargin = params.bottomMargin;
            params.bottomMargin -= below;
            lower.setLayoutParams(params);
        }
        recycler.setPadding(recycler.getPaddingLeft(), listPaddingTop + above, recycler.getPaddingRight(), listPaddingBottom + below);
        if (group != null) group.setClipToPadding(false);
        list = recycler;
        topMover = above > 0 ? upper : null;
        bottomMover = below > 0 ? lower : null;
        topGap = above;
        bottomGap = below;
        pulledAt = now;
        settled = false;
        sheet.invalidate();
        note = "pulled: above " + above + " below " + below + ", up " + (upper == null || above == 0 ? "none"
                : SheetReport.name(upper.getClass()) + " in " + parentName(upper)) + ", down " + (lower == null || below == 0 ? "none"
                : SheetReport.name(lower.getClass()) + " in " + parentName(lower));
        HookStatus.counted(FamilyNames.GLASS_SCREENS, COUNT_REACHED);
        return true;
    }

    /**
     * Makes the bands strips inside the list, at its top and foot, for a layout that can't be pulled: the list gets that
     * much padding more at each end, so its first and last rows rest where they would, and draws only between the
     * strips, and the rows that scroll into a strip show blurred there, as they do in a pulled band. False when the list
     * is too short for them.
     */
    private boolean inner(View recycler, long now) {
        if (!(recycler instanceof ViewGroup)) return false;
        float density = sheet.getResources().getDisplayMetrics().density;
        int edge = Math.min(Math.round(INNER_DP * density), recycler.getHeight() / 6);
        if (edge < Math.round(MIN_BAND_DP * density)) {
            note = "no room for strips inside the list (" + recycler.getHeight() + " px tall)";
            return false;
        }
        String earlier = note;
        ViewGroup group = (ViewGroup) recycler;
        listPaddingTop = group.getPaddingTop();
        listPaddingBottom = group.getPaddingBottom();
        listClips = group.getClipToPadding();
        listClip = recycler.getClipBounds();
        group.setPadding(group.getPaddingLeft(), listPaddingTop + edge, group.getPaddingRight(), listPaddingBottom + edge);
        group.setClipToPadding(false);
        list = recycler;
        topMover = null;
        bottomMover = null;
        topGap = edge;
        bottomGap = edge;
        inner = true;
        reapplied = 0;
        pulledAt = now;
        settled = true;
        sheet.invalidate();
        note = "strips of " + edge + " px inside the list, whose parent is " + parentName(recycler) + "; pulling it out: " + earlier;
        HookStatus.counted(FamilyNames.GLASS_SCREENS, COUNT_INNER);
        return true;
    }

    /**
     * Gives the list the padding of the strips again when Instagram has set its own over it, taking that as the list's
     * own padding from then on. False after it has done so {@link #REAPPLY_LIMIT} times: it is not letting go of it.
     */
    private boolean keepPadding(View recycler) {
        ViewGroup group = (ViewGroup) recycler;
        if (group.getPaddingTop() == listPaddingTop + topGap && group.getPaddingBottom() == listPaddingBottom + bottomGap) {
            return true;
        }
        if (++reapplied > REAPPLY_LIMIT) return no("Instagram keeps changing the list's padding");
        listPaddingTop = group.getPaddingTop();
        listPaddingBottom = group.getPaddingBottom();
        group.setPadding(group.getPaddingLeft(), listPaddingTop + topGap, group.getPaddingRight(), listPaddingBottom + bottomGap);
        group.setClipToPadding(false);
        return true;
    }

    private static String parentName(View view) {
        ViewParent up = view.getParent();
        return up == null ? "none" : SheetReport.name(up.getClass());
    }

    /**
     * The highest view from [recycler] up to the sheet, in a parent this can pull, whose top, or foot, is the list's.
     * Null when there is none, or the list isn't in the sheet.
     */
    @Nullable
    private View mover(View recycler, boolean top, int edge, int tolerance) {
        View found = null;
        View view = recycler;
        int[] where = new int[2];
        for (int depth = 0; view != null && depth < DEPTH; depth++) {
            ViewParent up = view.getParent();
            if (!(up instanceof ViewGroup)) return null;
            ViewGroup parent = (ViewGroup) up;
            view.getLocationInWindow(where);
            int at = top ? where[1] : where[1] + view.getHeight();
            if (Math.abs(at - edge) <= tolerance && movable(view, parent)) found = view;
            if (parent == sheet) return found;
            view = parent;
        }
        return null;
    }

    /** Whether [view] can be pulled by a negative margin that makes it taller, in [parent]. */
    private static boolean movable(View view, ViewGroup parent) {
        return stacks(parent) && view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams;
    }

    /**
     * Whether [parent] lays its views out by their margins: a frame, a vertical column, a relative layout or a
     * constraint layout. Whether a pull comes out in one is checked after it ({@link #holds}), and if it doesn't it is
     * put back.
     */
    private static boolean stacks(ViewGroup parent) {
        if (parent instanceof FrameLayout || parent instanceof RelativeLayout) return true;
        if (parent instanceof LinearLayout) return ((LinearLayout) parent).getOrientation() == LinearLayout.VERTICAL;
        for (Class<?> type = parent.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getSimpleName().equals("ConstraintLayout")) return true;
        }
        return false;
    }

    /**
     * The views that lie in the top band or the bottom one and come before the list's branch in a FrameLayout, so they
     * would be drawn under the list and touched after it: each no taller than its band, to be brought to the front.
     * A vertical LinearLayout's views before the list stay where they are, since the list only draws between the bands,
     * and so does not cover what Instagram draws in them.
     */
    private void bringForward(View recycler, int sheetTop, int sheetBottom, int above, int below, List<View> forward) {
        int[] where = new int[2];
        View view = recycler;
        for (int depth = 0; view != null && depth < DEPTH; depth++) {
            ViewParent up = view.getParent();
            if (!(up instanceof ViewGroup)) return;
            ViewGroup parent = (ViewGroup) up;
            int index = parent.indexOfChild(view);
            if (stacks(parent) && !(parent instanceof LinearLayout)) {
                for (int i = 0; i < index; i++) {
                    View other = parent.getChildAt(i);
                    if (other.getVisibility() == View.GONE || other.getWidth() <= 0 || other.getHeight() <= 0) continue;
                    other.getLocationInWindow(where);
                    int top = where[1];
                    int bottom = top + other.getHeight();
                    boolean inTop = above > 0 && bottom > sheetTop && top < sheetTop + above;
                    boolean inBottom = below > 0 && bottom > sheetBottom - below && top < sheetBottom;
                    int room = inTop ? above : below;
                    if ((inTop || inBottom) && other.getHeight() <= room + 1 && other.getZ() <= view.getZ()) forward.add(other);
                }
            }
            if (parent == sheet) return;
            view = parent;
        }
    }

    /**
     * Whether the layout came out as asked, once it has had time to: the view pulled up at the sheet's top with its foot
     * where it was, and the view pulled down at the sheet's foot with its top where it was.
     */
    private boolean holds(View recycler, long now) {
        if (inner) return keepPadding(recycler);
        if (now - pulledAt < SETTLE_MS) return true;
        float density = sheet.getResources().getDisplayMetrics().density;
        int tolerance = Math.max(1, Math.round(TOLERANCE_DP * density));
        int[] where = new int[2];
        sheet.getLocationInWindow(where);
        int sheetTop = where[1];
        int sheetBottom = bottomOf(sheetTop);
        View upper = topMover;
        View lower = bottomMover;
        // One view pulled both ways is taller at both ends, so each end is checked against what the other pull moved.
        boolean one = upper != null && upper == lower;
        if (upper != null) {
            if (!upper.isAttachedToWindow()) return no("the view pulled up is gone");
            upper.getLocationInWindow(where);
            if (Math.abs(where[1] - sheetTop) > tolerance) return no("the view pulled up starts " + (where[1] - sheetTop) + " px from the top");
            int foot = topFoot + (one ? bottomGap : 0);
            int off = where[1] + upper.getHeight() - sheetTop - foot;
            if (!settled && Math.abs(off) > tolerance) return no("the view pulled up ends " + off + " px off");
        }
        if (lower != null) {
            if (!lower.isAttachedToWindow()) return no("the view pulled down is gone");
            lower.getLocationInWindow(where);
            int end = where[1] + lower.getHeight() - sheetBottom;
            if (Math.abs(end) > tolerance) return no("the view pulled down ends " + end + " px from the foot");
            int head = bottomHead - (one ? topGap : 0);
            int off = where[1] - sheetTop - head;
            if (!settled && Math.abs(off) > tolerance) return no("the view pulled down starts " + off + " px off");
        }
        settled = true;
        return true;
    }

    /** Says why the layout didn't hold, and false. */
    private boolean no(String reason) {
        why = reason;
        return false;
    }

    /** Has the list draw only between the bands, so a row never shows sharp where the glass is. */
    private void keepClip(View recycler) {
        clip.set(0, topGap, recycler.getWidth(), Math.max(topGap, recycler.getHeight() - bottomGap));
        recycler.setClipBounds(clip);
    }

    /**
     * Has the list's rows fade out into each band instead of being cut at it ({@link #FADE_SHADER}), where the phone
     * has shaders (Android 13) and the list is not itself a screen with the ink effect, which is a view's one effect.
     * False when it can't: the rows are then cut at the bands.
     */
    private boolean fade(View recycler) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || fadeFailed) return false;
        int height = recycler.getHeight();
        if (fading && height == fadedHeight && topGap == fadedTop && bottomGap == fadedBottom) return true;
        try {
            if (!fading && sheet instanceof ViewGroup && GlassSheets.inkTargets((ViewGroup) sheet).contains(recycler)) {
                fadeNote = "rows are cut at the bands, the list has the ink effect itself";
                return false;
            }
            float density = sheet.getResources().getDisplayMetrics().density;
            int reach = Math.round(FADE_DP * density);
            int top = Math.min(topGap, reach);
            int bottom = Math.min(bottomGap, reach);
            // Nothing at the list's top fades when there is no band there: its rows are kept whole.
            float topFrom = topGap > 0 ? topGap - top : -2f;
            float topTo = topGap > 0 ? topGap : -1f;
            float bottomFrom = bottomGap > 0 ? height - bottomGap : height + 1f;
            float bottomTo = bottomGap > 0 ? height - bottomGap + bottom : height + 2f;
            recycler.setRenderEffect(Soft.fade(topFrom, topTo, bottomFrom, bottomTo));
            recycler.setClipBounds(listClip);
            fading = true;
            fadedHeight = height;
            fadedTop = topGap;
            fadedBottom = bottomGap;
            fadeNote = "rows fade into the bands over " + Math.max(top, bottom) + " px";
            return true;
        } catch (Throwable failure) {
            fadeFailed = true;
            fading = false;
            try {
                recycler.setRenderEffect(null);
            } catch (Throwable ignored) {
                // The list is as it is.
            }
            fadeNote = "rows are cut at the bands, the fade failed with " + SheetReport.name(failure.getClass()) + " " + failure.getMessage();
            return false;
        }
    }

    /** Kept apart so a phone before Android 13 never loads what it needs. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private static final class Soft {
        static RenderEffect fade(float topFrom, float topTo, float bottomFrom, float bottomTo) {
            RuntimeShader shader = new RuntimeShader(FADE_SHADER);
            shader.setFloatUniform("edges", topFrom, topTo, bottomFrom, bottomTo);
            return RenderEffect.createRuntimeShaderEffect(shader, "content");
        }

        /** The blur, after the ink effect has taken the sheet's colour out of the rows. */
        static RenderEffect blurred(RenderEffect blur, boolean light) {
            return RenderEffect.createChainEffect(blur, GlassSheets.inkEffect(light));
        }
    }

    private void unclip(ViewGroup group) {
        if (unclipped.containsKey(group)) return;
        unclipped.put(group, new boolean[] {group.getClipChildren(), group.getClipToPadding()});
        group.setClipChildren(false);
        if (group.getPaddingTop() > 0 || group.getPaddingBottom() > 0) group.setClipToPadding(false);
    }

    /** Makes thin full-width views in the bands, Instagram's lines, clear. */
    private void clearLines(View recycler) {
        float density = sheet.getResources().getDisplayMetrics().density;
        int thin = Math.max(1, Math.round(LINE_DP * density));
        int tolerance = Math.max(1, Math.round(TOLERANCE_DP * density));
        int[] where = new int[2];
        sheet.getLocationInWindow(where);
        int sheetTop = where[1];
        int sheetBottom = bottomOf(sheetTop);
        // A pulled list's bands run to the sheet's edges; strips inside the list are at the list's own.
        int topFrom = sheetTop;
        int bottomTo = sheetBottom;
        if (inner) {
            recycler.getLocationInWindow(where);
            topFrom = where[1];
            bottomTo = where[1] + recycler.getHeight();
        }
        ArrayDeque<View> pending = new ArrayDeque<>();
        ArrayDeque<Integer> depths = new ArrayDeque<>();
        pending.add(sheet);
        depths.add(0);
        while (!pending.isEmpty()) {
            View view = pending.poll();
            int depth = depths.poll();
            if (view != sheet && view.getVisibility() == View.VISIBLE && view.getHeight() > 0 && view.getHeight() <= thin
                    && view.getWidth() >= sheet.getWidth() * 0.7f && view.getAlpha() > 0f) {
                view.getLocationInWindow(where);
                boolean inTop = topGap > 0 && where[1] >= topFrom - tolerance && where[1] <= topFrom + topGap + tolerance;
                boolean inBottom = bottomGap > 0 && where[1] >= bottomTo - bottomGap - tolerance
                        && where[1] <= bottomTo + tolerance;
                if (inTop || inBottom) {
                    lines.put(view, view.getAlpha());
                    view.setAlpha(0f);
                }
                continue;
            }
            if (view == recycler || !(view instanceof ViewGroup) || depth >= LIST_DEPTH) continue;
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                pending.add(group.getChildAt(i));
                depths.add(depth + 1);
            }
        }
    }

    /**
     * Records the rows that reach into each band, small, into the band's node. The sheet's background draws the nodes;
     * a node holds what was last recorded into it, so recording here, before the frame, shows the frame's rows without
     * the sheet being drawn again.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private void record(View recycler) {
        float density = sheet.getResources().getDisplayMetrics().density;
        float blur = BLUR_DP * density / DOWNSAMPLE;
        if (effect == null || nodeBlur != blur) {
            RenderEffect blurred = RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP);
            if (ink && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                try {
                    blurred = Soft.blurred(blurred, light);
                } catch (Throwable failure) {
                    ink = false;
                }
            }
            effect = blurred;
            nodeBlur = blur;
            topNode = null;
            bottomNode = null;
        }
        int height = recycler.getHeight();
        topNode = topGap > 0 ? band(topNode, recycler, 0, topGap) : null;
        bottomNode = bottomGap > 0 ? band(bottomNode, recycler, height - bottomGap, height) : null;
    }

    @RequiresApi(Build.VERSION_CODES.S)
    @Nullable
    private RenderNode band(@Nullable RenderNode node, View recycler, int from, int to) {
        int width = recycler.getWidth();
        int height = to - from;
        if (width <= 0 || height <= 0 || !(recycler instanceof ViewGroup)) return node;
        float scale = 1f / DOWNSAMPLE;
        int nodeWidth = Math.max(1, (int) Math.ceil(width * scale));
        int nodeHeight = Math.max(1, (int) Math.ceil(height * scale));
        RenderNode out = node;
        if (out == null) {
            out = new RenderNode("hushgram-sheet-band");
            out.setRenderEffect(effect);
        }
        out.setPosition(0, 0, nodeWidth, nodeHeight);
        Canvas recording = out.beginRecording(nodeWidth, nodeHeight);
        try {
            recording.scale(scale, scale);
            recording.translate(0, -from);
            recording.clipRect(0, from, width, to);
            ViewGroup rows = (ViewGroup) recycler;
            for (int i = 0; i < rows.getChildCount(); i++) {
                View row = rows.getChildAt(i);
                if (row.getVisibility() != View.VISIBLE) continue;
                float dy = row.getTranslationY();
                if (row.getBottom() + dy <= from || row.getTop() + dy >= to) continue;
                int saved = recording.save();
                recording.translate(row.getLeft() + row.getTranslationX(), row.getTop() + dy);
                row.draw(recording);
                recording.restoreToCount(saved);
            }
        } finally {
            out.endRecording();
        }
        return out;
    }

    /**
     * Draws the blurred rows of each band over the sheet's own glass, in the sheet's coordinates, with a little of
     * [base], the sheet's colour, over them. Nothing before Android 12, on a canvas that isn't the GPU's, or while the
     * list doesn't reach.
     */
    void draw(Canvas canvas, int base) {
        View recycler = list;
        if (recycler == null || !reaching() || Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !canvas.isHardwareAccelerated()) {
            return;
        }
        if (!(sheet instanceof ViewGroup)) return;
        at.set(0, 0, recycler.getWidth(), recycler.getHeight());
        try {
            ((ViewGroup) sheet).offsetDescendantRectToMyCoords(recycler, at);
        } catch (IllegalArgumentException gone) {
            return;
        }
        tint.setColor((base & 0x00ffffff) | (TINT << 24));
        int width = recycler.getWidth();
        if (topGap > 0 && topNode != null) paint(canvas, topNode, at.left, at.top, width, topGap, inner);
        if (bottomGap > 0 && bottomNode != null) {
            paint(canvas, bottomNode, at.left, at.top + recycler.getHeight() - bottomGap, width, bottomGap, inner);
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private void paint(Canvas canvas, RenderNode node, int x, int y, int width, int height, boolean soft) {
        int saved = canvas.save();
        try {
            canvas.translate(x, y);
            canvas.clipRect(0, 0, width, height);
            // A strip inside the list ends where the list does, so it is strongest in the middle and gone at both of
            // its edges: the blurred rows dissolve into the glass and there is no line where they stop.
            if (soft) canvas.saveLayer(0, 0, width, height, null);
            canvas.save();
            canvas.scale(DOWNSAMPLE, DOWNSAMPLE);
            canvas.drawRenderNode(node);
            canvas.restore();
            // Rows that had the sheet's colour taken out of them leave the glass as it is; the others get a little of it.
            if (!ink) canvas.drawRect(0, 0, width, height, tint);
            if (soft) {
                if (tent == null || tentHeight != height) {
                    tent = new LinearGradient(0, 0, 0, height, new int[] {0x00000000, 0xff000000, 0x00000000},
                            new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
                    tentHeight = height;
                    mask.setShader(tent);
                    mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
                }
                canvas.drawRect(0, 0, width, height, mask);
            }
        } finally {
            canvas.restoreToCount(saved);
        }
    }

    /** Puts everything back as Instagram had it. Safe to call again. */
    void release() {
        View upper = topMover;
        if (upper != null && upper.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) upper.getLayoutParams();
            params.topMargin = topMargin;
            upper.setLayoutParams(params);
        }
        View lower = bottomMover;
        if (lower != null && lower.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) lower.getLayoutParams();
            params.bottomMargin = bottomMargin;
            lower.setLayoutParams(params);
        }
        View recycler = list;
        if (recycler != null && fading && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                recycler.setRenderEffect(null);
            } catch (Throwable ignored) {
                // The list is as it is.
            }
        }
        fading = false;
        fadedHeight = -1;
        fadedTop = -1;
        fadedBottom = -1;
        if (recycler != null) {
            if (reaching()) {
                recycler.setPadding(recycler.getPaddingLeft(), listPaddingTop, recycler.getPaddingRight(), listPaddingBottom);
                if (recycler instanceof ViewGroup) ((ViewGroup) recycler).setClipToPadding(listClips);
            }
            recycler.setClipBounds(listClip);
        }
        for (Map.Entry<ViewGroup, boolean[]> entry : unclipped.entrySet()) {
            entry.getKey().setClipChildren(entry.getValue()[0]);
            entry.getKey().setClipToPadding(entry.getValue()[1]);
        }
        unclipped.clear();
        for (Map.Entry<View, Float> entry : lines.entrySet()) entry.getKey().setAlpha(entry.getValue());
        lines.clear();
        boolean was = reaching();
        inner = false;
        topMover = null;
        bottomMover = null;
        list = null;
        topGap = 0;
        bottomGap = 0;
        settled = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (topNode != null) topNode.discardDisplayList();
            if (bottomNode != null) bottomNode.discardDisplayList();
        }
        topNode = null;
        bottomNode = null;
        if (was) sheet.invalidate();
    }

    /** The widest and tallest RecyclerView under [root], the sheet's list, or null when it has none showing. */
    @Nullable
    static View listIn(View root) {
        View best = null;
        long area = 0;
        ArrayDeque<View> pending = new ArrayDeque<>();
        ArrayDeque<Integer> depths = new ArrayDeque<>();
        pending.add(root);
        depths.add(0);
        while (!pending.isEmpty()) {
            View view = pending.poll();
            int depth = depths.poll();
            if (view != root && isRecycler(view) && view.isShown() && view.getWidth() >= root.getWidth() * 0.8f) {
                long size = (long) view.getWidth() * view.getHeight();
                if (size > area) {
                    best = view;
                    area = size;
                }
                continue;
            }
            if (view instanceof ViewGroup && depth < LIST_DEPTH) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    pending.add(group.getChildAt(i));
                    depths.add(depth + 1);
                }
            }
        }
        return best;
    }

    /** Whether [view] is one of Instagram's RecyclerViews, by the class name it keeps. */
    static boolean isRecycler(View view) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getSimpleName().equals("RecyclerView")) return true;
        }
        return false;
    }
}
