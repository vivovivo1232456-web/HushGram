/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.feed;

import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Has a chat's messages run on up under its header, as Home's feed does under the See-through top bar
 * ({@link GlassReach}), so the glass header has messages to blur and the round glass buttons on it have a chat
 * to reflect, not a black band.
 *
 * <p>Instagram lays a chat out with the message list starting where the header ends. When the list is
 * the biggest RecyclerView in the chat, starts at the header's bottom edge, and is held by a view whose
 * parent is a FrameLayout or a vertical LinearLayout, that view is pulled up by the header's height, with a
 * negative top margin that makes it that much taller too, and the list is padded by the same, so the newest
 * messages stay where they were. Every parent from the list up to the one the header shares stops clipping,
 * so the list draws up there. The header has to be drawn after the view pulled up, or it would be under the
 * messages and not over them, and the layout has to come out as asked: the list at the header's top, and,
 * checked once, its foot where it was. Otherwise nothing is left moved, and the header isn't tried again
 * until it is found anew.
 *
 * <p>Off, or any other layout than that: everything is put back as Instagram had it. Main thread only.
 */
public final class GlassChatReach {
    /** How many parents up from the list the view to pull up is looked for. */
    static final int DEPTH = 12;
    /** How far off the header's edge the list may start, in dp, and still be taken as starting there. */
    static final float TOLERANCE_DP = 3f;
    /** How long a pull waits for the layout to come out before it is checked, in ms. */
    static final long SETTLE_MS = 300L;
    /** How many times a pull may be let go of and made again for one header, before it is given up. */
    static final int RETRIES = 3;
    /** How deep into the chat its list is looked for. */
    static final int LIST_DEPTH = 24;

    /** What the time is. Swapped in tests. */
    static LongSupplier clock = SystemClock::uptimeMillis;

    /** The parents told not to clip, with whether they clipped their children and their padding. */
    private final Map<ViewGroup, boolean[]> unclipped = new HashMap<>();
    /** The header the list reaches under, the view pulled up and its own top margin, the list and its padding. */
    @Nullable private WeakReference<View> header;
    @Nullable private View moved;
    private int movedMargin;
    @Nullable private View list;
    private int listPadding;
    private boolean listClips;
    /** How far the list reaches up, 0 while it doesn't. */
    private int gap;
    /** Where the view pulled up ended before it was pulled, and when the pull was made, and whether its layout was checked. */
    private int bottomWas;
    private long pulledAt;
    private boolean settled;
    /** The header that wasn't taken, the one last tried, and how many pulls were let go of for that one. */
    @Nullable private WeakReference<View> refused;
    @Nullable private WeakReference<View> tried;
    private int lets;

    /**
     * Pulls the messages in [root] up under [header], or keeps them there. Says how far they reach up, 0 while they
     * don't: nothing found it could pull, the layout isn't one this moves, or it came out other than asked.
     */
    public int reach(View header, @Nullable View root) {
        if (root == null || !header.isShown() || header.getHeight() <= 0) {
            retreat();
            return 0;
        }
        if (gap > 0) {
            if (holds(header)) return gap;
            retreat();
            if (++lets > RETRIES) refuse(header);
            return 0;
        }
        if (refused != null && refused.get() == header) return 0;
        if (tried == null || tried.get() != header) {
            tried = new WeakReference<>(header);
            lets = 0;
        }
        View host = GlassTopBar.host(header);
        if (host == null || !(host.getParent() instanceof ViewGroup)) return 0;
        ViewGroup source = (ViewGroup) host.getParent();
        int index = source.indexOfChild(host);
        int[] at = new int[2];
        header.getLocationInWindow(at);
        int top = Math.max(0, at[1]);
        int bottom = at[1] + header.getHeight();
        int reach = bottom - top;
        View recycler = listIn(root);
        if (recycler == null || reach <= 0) return 0;
        recycler.getLocationInWindow(at);
        int tolerance = Math.max(1, Math.round(TOLERANCE_DP * header.getResources().getDisplayMetrics().density));
        // Already under the header, or starting somewhere else: nothing to do.
        if (Math.abs(at[1] - bottom) > tolerance) return 0;
        View mover = null;
        View branch = null;
        View view = recycler;
        for (int depth = 0; view != null && depth < DEPTH; depth++) {
            ViewParent up = view.getParent();
            if (!(up instanceof ViewGroup)) return 0;
            ViewGroup parent = (ViewGroup) up;
            view.getLocationInWindow(at);
            if (Math.abs(at[1] - bottom) <= tolerance && movable(view, parent)) mover = view;
            if (parent == source) {
                branch = view;
                break;
            }
            view = parent;
        }
        // The header has to be drawn after the messages, or they would be drawn over it.
        if (branch == null || mover == null || source.indexOfChild(branch) >= index) return 0;
        mover.getLocationInWindow(at);
        int foot = at[1] + mover.getHeight();
        for (ViewParent up = mover.getParent(); up instanceof ViewGroup; up = up.getParent()) {
            unclip((ViewGroup) up);
            if (up == source) break;
        }
        ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) mover.getLayoutParams();
        movedMargin = params.topMargin;
        params.topMargin -= reach;
        mover.setLayoutParams(params);
        listPadding = recycler.getPaddingTop();
        listClips = !(recycler instanceof ViewGroup) || ((ViewGroup) recycler).getClipToPadding();
        recycler.setPadding(recycler.getPaddingLeft(), listPadding + reach, recycler.getPaddingRight(), recycler.getPaddingBottom());
        if (recycler instanceof ViewGroup) ((ViewGroup) recycler).setClipToPadding(false);
        this.header = new WeakReference<>(header);
        moved = mover;
        list = recycler;
        gap = reach;
        bottomWas = foot;
        pulledAt = clock.getAsLong();
        settled = false;
        return gap;
    }

    /**
     * Whether the messages still reach under [header]: the header is the one they were pulled for, and, once the layout
     * has had time to come out, the view pulled up starts at the header's top, with its foot where it was before the pull.
     */
    private boolean holds(View header) {
        View mover = moved;
        if (mover == null || this.header == null || this.header.get() != header || !mover.isAttachedToWindow()) return false;
        if (clock.getAsLong() - pulledAt < SETTLE_MS) return true;
        int[] at = new int[2];
        header.getLocationInWindow(at);
        int top = Math.max(0, at[1]);
        int tolerance = Math.max(1, Math.round(TOLERANCE_DP * header.getResources().getDisplayMetrics().density));
        mover.getLocationInWindow(at);
        if (Math.abs(at[1] - top) > tolerance) {
            if (!settled) refuse(header);
            return false;
        }
        if (!settled) {
            settled = true;
            // Asked to grow upward only: a layout that moved its foot up too has pushed what's below it under the messages.
            if (Math.abs(at[1] + mover.getHeight() - bottomWas) > tolerance) {
                refuse(header);
                return false;
            }
        }
        return true;
    }

    private void refuse(View header) {
        refused = new WeakReference<>(header);
    }

    /** Whether [view] can be pulled up by a negative top margin that makes it taller, in [parent]. */
    private static boolean movable(View view, ViewGroup parent) {
        boolean stacks = parent instanceof FrameLayout
                || (parent instanceof LinearLayout && ((LinearLayout) parent).getOrientation() == LinearLayout.VERTICAL);
        return stacks && view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams;
    }

    /** The widest and tallest RecyclerView under [root], the chat's list, or null when it has none showing. */
    @Nullable
    static View listIn(View root) {
        View best = null;
        long area = 0;
        ArrayDeque<View> pending = new ArrayDeque<>();
        pending.add(root);
        ArrayDeque<Integer> depths = new ArrayDeque<>();
        depths.add(0);
        while (!pending.isEmpty()) {
            View view = pending.poll();
            int depth = depths.poll();
            if (view != root && GlassReach.isRecycler(view) && view.isShown() && view.getWidth() >= root.getWidth() * 0.8f) {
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

    private void unclip(ViewGroup group) {
        if (unclipped.containsKey(group)) return;
        unclipped.put(group, new boolean[] {group.getClipChildren(), group.getClipToPadding()});
        group.setClipChildren(false);
        if (group.getPaddingTop() > 0) group.setClipToPadding(false);
    }

    /** Puts everything back as Instagram had it. */
    public void retreat() {
        View mover = moved;
        if (mover != null && mover.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) mover.getLayoutParams();
            params.topMargin = movedMargin;
            mover.setLayoutParams(params);
        }
        View recycler = list;
        if (recycler != null) {
            recycler.setPadding(recycler.getPaddingLeft(), listPadding, recycler.getPaddingRight(), recycler.getPaddingBottom());
            if (recycler instanceof ViewGroup) ((ViewGroup) recycler).setClipToPadding(listClips);
        }
        for (Map.Entry<ViewGroup, boolean[]> entry : unclipped.entrySet()) {
            entry.getKey().setClipChildren(entry.getValue()[0]);
            entry.getKey().setClipToPadding(entry.getValue()[1]);
        }
        unclipped.clear();
        moved = null;
        list = null;
        header = null;
        gap = 0;
        settled = false;
    }

    /** Whether the messages reach up now, for tests and the debug log. */
    public boolean reaching() {
        return gap > 0;
    }
}
