/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.misc;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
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
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.Trace;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.AnimationUtils;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

import app.hushgram.extension.instagram.feed.AmbientLight;
import app.hushgram.extension.instagram.reels.FullScreenBars;
import app.hushgram.extension.instagram.reels.ReelBlurBars;
import app.hushgram.extension.instagram.settings.FamilyNames;
import app.hushgram.extension.instagram.settings.Settings;
import app.hushgram.extension.instagram.settings.SettingsStatus;
import app.hushgram.extension.shared.Logger;
import app.hushgram.extension.shared.Utils;
import app.hushgram.extension.shared.diagnostics.HookStatus;
import app.hushgram.extension.shared.settings.HushgramPause;

/**
 * Helper for the "Glass tab bar" patch.
 *
 * <p>Instagram 449's main screen is one frame layout. Its content container (id 0x7f0b2289) is
 * inset from the bottom by the height of the tab bar, a horizontal linear layout (id 0x7f0b4024)
 * that sits at the bottom of the same frame with a one-line gradient (id 0x7f0b4025) above it. Both
 * are looked up by id, the way Instagram's own code finds them, so nothing in the app's bytecode is
 * changed: the patch only has the extension watch the activities once the application is up.
 *
 * <p>The bar keeps its place, its children and its listeners. It gets padding so its tabs sit
 * inside a pill, a little extra height for the gap under the pill, and a background that draws the
 * pill: the content behind it blurred ({@link RenderEffect}, Android 12 and newer), a tint taken
 * from the colour Instagram gave the bar, a soft highlight and a hairline edge. The tab Instagram
 * marks selected gets a lighter capsule that slides to the next one. With Slide across the tabs on, a
 * finger slid along the pill carries the capsule and opens the tab it lifts over ({@link GlassTabSlide}).
 * Without blur, or with
 * Android's blur unavailable, the pill is the same tint, more opaque.
 *
 * <p>The liquid look (#65) rounds the pill and the capsule fully, moves Search into a glass circle of its own
 * beside the pill, and spreads the other tabs over what's left, all by translation, so nothing is laid out
 * again. Both shapes share the one blurred backdrop, clipped to them. With Hide the tab bar as you scroll off,
 * a list scrolled down shrinks the pill to a circle round the tab you're on, next to Search's circle
 * ({@link GlassScrollHide}), and the other tabs fade out and take no touches until it grows back.
 *
 * <p>Sizes follow the pill on Instagram's iPhone tab bar, as proportions of the screen's width
 * (see the constants), so they carry to any width, and are held to sensible limits on narrow and
 * wide ones.
 *
 * <p>What the pill blurs is Instagram's own screens, the views drawn under the bar, recorded into a render node of its own and blurred
 * on the GPU, never read back from the screen. It's the views as they draw, so photos, text and video
 * in a TextureView come through. A video in a SurfaceView can't be recorded, so the glass draws a small
 * copy of its frame in its place ({@link SurfaceFrames}, #144), and leaves the place clear until one lands,
 * so the glass stays glass over videos. A docked bar's glass shows the strip just above it, upside down.
 * With the float switch on, the content container also runs to the bottom of the screen and the glass shows
 * what's behind it (#262), so nothing of Instagram's own colour is left round the pill. Reels are the one
 * screen left out: the Reels viewer stops at the top of the pill's slot, at one size whether the pill
 * shows, slides away or Instagram hides its bar (#221, #280), and the glass never draws it (#222).
 *
 * <p>Instagram sets the bar's colour, padding and visibility from time to time, so a draw listener
 * puts the pieces back whenever one is changed. A failure there is reported and the bar carries on. A
 * blur that keeps failing rests on the plain tint for a while, then tries again ({@link BlurTries}, #262).
 */
public final class GlassTabBar {
    /**
     * The names Instagram gives the bar, the line above it and the screens' container. Resource
     * numbers change with every build, the names don't, so each is looked up by name once.
     */
    static final String TAB_BAR = "tab_bar";
    static final String TAB_BAR_SHADOW = "tab_bar_shadow";
    static final String CONTENT = "layout_container_main";
    /** Home's pager on an account whose tabs swipe sideways. It sits beside the content, not in it. */
    static final String SWIPE_PAGER = "swipeable_tab_view_pager";
    /** The root of the Reels viewer, in the Reels tab and wherever a reel opens over another tab. */
    static final String REELS_ROOT = "root_clips_layout";
    /** The strip Instagram lays over a reel's seek bar to widen it for touches, and the seek bar. */
    public static final String TOUCH_STRIP = "clips_expanded_touch_view";
    static final String SCRUBBER = "scrubber";
    /** A reel's author, caption and the buttons beside them, which share a layer over the video with the seek bar. */
    static final String REEL_INFO = "clips_media_info_component";
    /** What holds a reel's video. Only views beside it are raised, so the video never moves. */
    static final String REEL_MEDIA = "clips_media_component";
    /** Where Instagram puts what shows under a reel: a paused reel's controls, a comment field and the like (#260). */
    static final String REEL_FOOTERS = "clips_footer_mask_container";
    /** The Search tab, a child of the bar, which the liquid look puts in a circle of its own (#65). */
    static final String SEARCH_TAB = "search_tab";
    /** The Reels tab, a child of the bar. With it selected a reel keeps the pill's slot while the bar hides (#347). */
    static final String REELS_TAB = "clips_tab";
    /**
     * Where Instagram puts a bottom sheet (comments, share, a post's menu) over the screens and the bar.
     * It has a child only while a sheet is up (#209).
     */
    static final String SHEET_HOLDER = "layout_container_bottom_sheet";
    /**
     * The dimmed backdrop beside the sheet holder, which covers the whole window. The holder's other
     * neighbours, such as a sheet's footer, keep clear of the navigation bar with it ({@link Glass#liftSheets}).
     */
    static final String SHEET_DIMMER = "background_dimmer";
    /** How often the sheet holder is looked for again while there isn't one. */
    static final long SHEET_LOOK_MS = 250L;
    /**
     * The story viewer's root, which Instagram puts in the screens' container. Instagram hides its bar
     * while a story is open, but on Android 17 the pill stayed over the story's reply box, with the
     * navigation bar answered 0 under it (#224). It's looked for as often as the sheet holder.
     */
    static final String STORY_ROOT = "reel_viewer_root";
    /**
     * An open chat's root, which Instagram puts in the Messages tab's screen. Instagram hides its bar
     * while a chat is open, but on Android 17 the floating pill stayed over the chat's reply box (#632),
     * as it had over a story's. It's looked for as often as the story viewer.
     */
    static final String CHAT_ROOT = "thread_fragment_container";

    private static final java.util.HashMap<String, Integer> IDS = new java.util.HashMap<>();

    /** Names an id for a test, whose app has none of Instagram's; null forgets it again. */
    static void idForTests(String name, @Nullable Integer id) {
        synchronized (IDS) {
            if (id == null) IDS.remove(name);
            else IDS.put(name, id);
        }
    }

    /** The number of the id called [name] in [context]'s app, or 0 when there isn't one. */
    static int id(Context context, String name) {
        synchronized (IDS) {
            Integer found = IDS.get(name);
            if (found == null) {
                found = context.getResources().getIdentifier(name, "id", Utils.resourcePackage(context));
                IDS.put(name, found);
            }
            return found;
        }
    }

    /**
     * Each child of [content], and the sibling of [content] whose id is [pager] (0 for none), whose
     * bottom margin is [barHeight] gets [wanted] in its place. Any other margin is left alone. Returns
     * how many changed.
     */
    static int screensAboveTheBar(ViewGroup content, int pager, int barHeight, int wanted) {
        return screensAboveTheBar(content, pager, barHeight, wanted, new WeakHashMap<>());
    }

    /**
     * {@link #screensAboveTheBar}, leaving alone each view whose margin is the one the Reels viewers were
     * given ([reels], {@link #reelsAboveTheBar}). On the classic bar the Reels viewer is one of the
     * content's screens, and a pill with no lift and no navigation bar under it gives the viewer a slot
     * exactly as tall as Instagram's bar. Taken for Instagram's margin, it went back to 0 every frame and
     * the slot came back with each Reels look, so the reel jumped up and down about ten times a second (#512).
     */
    static int screensAboveTheBar(ViewGroup content, int pager, int barHeight, int wanted,
            Map<View, Integer> reels) {
        int changed = 0;
        for (int i = 0; i < content.getChildCount(); i++) changed += aboveTheBar(content.getChildAt(i), barHeight, wanted, reels);
        if (pager == 0 || !(content.getParent() instanceof ViewGroup)) return changed;
        ViewGroup holder = (ViewGroup) content.getParent();
        for (int i = 0; i < holder.getChildCount(); i++) {
            View sibling = holder.getChildAt(i);
            if (sibling.getId() == pager) changed += aboveTheBar(sibling, barHeight, wanted, reels);
        }
        return changed;
    }

    private static int aboveTheBar(View screen, int barHeight, int wanted, Map<View, Integer> reels) {
        if (!(screen.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) return 0;
        ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) screen.getLayoutParams();
        if (margins.bottomMargin != barHeight) return 0;
        Integer given = reels.get(screen);
        if (given != null && given == barHeight) return 0;
        margins.bottomMargin = wanted;
        screen.setLayoutParams(margins);
        return 1;
    }

    /**
     * Writes a debug line naming a margin HushGram just changed under Instagram's screens. Each change lays
     * the Reels viewer out again in the next frame, and a reel laid out twice in a row can stop on its
     * cover while its sound plays on (#222, #509), so a diagnostic taken right after a frozen reel shows
     * which change came just before it.
     */
    static void movedForReels(String what, int changed, int margin) {
        if (changed <= 0) return;
        Logger.printDebug(() -> "Glass tab bar: " + what + " (" + changed + " moved, bottom margin " + margin + ")");
    }

    /**
     * Gives each view under [root] whose id is [id], outside [bar]'s branch, a bottom margin of [wanted].
     * These are the Reels viewers on a floating bar, which keep one size whether the pill shows or not
     * (#221). A margin that is neither 0 nor one this gave, which [given] remembers, is Instagram's and
     * stays. Returns how many changed.
     */
    static int reelsAboveTheBar(View root, View bar, int id, int wanted, java.util.Map<View, Integer> given) {
        return liftReels(root, bar, id, wanted, given, null, 0);
    }

    /** {@link #reelsAboveTheBar}, also putting every viewer it meets in [seen]. */
    static int reelsAboveTheBar(View root, View bar, int id, int wanted, java.util.Map<View, Integer> given,
            @Nullable java.util.Collection<View> seen) {
        return liftReels(root, bar, id, wanted, given, seen, 0);
    }

    /** How far above the pill a viewer ends in the window, [barTop] less its bottom: 0 or less where it reaches the pill. */
    static int bandAbove(int barTop, int viewerBottom) {
        return barTop - viewerBottom;
    }

    /**
     * Takes up to [band] off the bottom margins of the views between [viewer] and [stop], the nearest to
     * the viewer first, and returns how much came off. A [stop] that isn't above [viewer] leaves
     * everything as it is, so nothing past the bar's own container is ever touched. The viewer's own
     * margin is not one of them.
     */
    static int closeBandAbove(View viewer, View stop, int band) {
        if (band <= 0) return 0;
        java.util.ArrayList<View> between = new java.util.ArrayList<>();
        android.view.ViewParent parent = viewer.getParent();
        boolean reached = false;
        while (parent instanceof View) {
            View view = (View) parent;
            if (view == stop) {
                reached = true;
                break;
            }
            between.add(view);
            parent = view.getParent();
        }
        if (!reached) return 0;
        int taken = 0;
        for (View view : between) {
            if (taken >= band) break;
            if (!(view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) continue;
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
            int off = Math.min(Math.max(0, margins.bottomMargin), band - taken);
            if (off <= 0) continue;
            margins.bottomMargin -= off;
            view.setLayoutParams(margins);
            taken += off;
        }
        return taken;
    }

    /**
     * Whether the Reels viewers keep the pill's slot under them: while [bar] shows, sliding away or not
     * (#170), or with the Reels tab ([reelsTab]) selected, where Instagram hides the bar for a paused reel
     * and the viewer keeps one size (#221). A reel opened from a feed post has Instagram hide the bar
     * over Home, and the slot kept there was a blank band under the reel (#347).
     */
    static boolean reelsKeepTheSlot(View bar, int reelsTab) {
        if (bar.getVisibility() == View.VISIBLE) return true;
        if (reelsTab == 0 || !(bar instanceof ViewGroup)) return false;
        ViewGroup tabs = (ViewGroup) bar;
        for (int i = 0; i < tabs.getChildCount(); i++) {
            View tab = tabs.getChildAt(i);
            // A Reels tab tucked out of the bar (Tab order) is still the tab Instagram shows when selected.
            if (tab.getId() == reelsTab && tab.isSelected()) return true;
        }
        return false;
    }

    /**
     * Whether the Reels viewers run behind the pill: Run Reels behind the tab bar ([behind], #372), or a
     * Reels auto-hide ([hide], {@link GlassReelsHide}) that slides the pill away. A slot kept under the
     * reel while the pill was away was a black band (#335), and a reel given the slot back each time the
     * pill slid off grew and shrank with it, the video jumping on every slide (#466, #467). Behind the
     * pill the reel keeps one size and only its caption, buttons and seek bar keep clear of the slot.
     */
    static boolean reelsRunBehind(boolean behind, @Nullable GlassReelsHide hide) {
        return behind || (hide != null && hide != GlassReelsHide.NEVER);
    }

    /**
     * The bottom margin a Reels viewer gets: the pill's [slot] while the slot is kept ([keep]), unless the
     * reel is to run behind the pill ([behind], #372), when it gets none and the viewer fills the screen.
     */
    static int reelsViewerMargin(boolean keep, boolean behind, int slot) {
        return keep && !behind ? slot : 0;
    }

    /**
     * How far a reel's caption, buttons and seek bar are raised so nothing touchable sits under the pill
     * when the reel runs behind it: the slot, while the slot is kept (#372). With no slot kept, as over a
     * reel opened from a feed post where Instagram hides its bar (#347), the viewer can run down over the
     * navigation bar, where nothing pads it, so the band clears [nav], how far the viewer reaches into
     * that bar ({@link #intoTheNavigationBar}), and the seek bar stays off the gesture handle (#450). A
     * viewer that stops at the slot needs no lift.
     */
    static int reelsBandLift(boolean keep, boolean behind, int slot, int nav) {
        if (!keep) return Math.max(0, nav);
        return behind ? Math.max(0, slot) : 0;
    }

    /**
     * How far a view whose bottom is at [bottom] in a window [window] tall reaches into the navigation bar
     * [nav] tall at the window's foot: 0 for one that stops above it, never more than [nav].
     */
    static int intoTheNavigationBar(int bottom, int window, int nav) {
        if (nav <= 0 || window <= 0) return 0;
        return Math.max(0, Math.min(nav, bottom - (window - nav)));
    }

    private static int liftReels(View view, View bar, int id, int wanted, java.util.Map<View, Integer> given,
            @Nullable java.util.Collection<View> seen, int depth) {
        if (view == bar || depth > 60) return 0;
        if (view.getId() == id && id != 0) {
            if (seen != null) seen.add(view);
            if (!(view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) return 0;
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
            Integer ours = given.get(view);
            if (margins.bottomMargin == wanted) {
                if (wanted != 0) given.put(view, wanted);
                return 0;
            }
            if (margins.bottomMargin != 0 && (ours == null || ours != margins.bottomMargin)) return 0;
            margins.bottomMargin = wanted;
            view.setLayoutParams(margins);
            if (wanted == 0) given.remove(view);
            else given.put(view, wanted);
            return 1;
        }
        if (!(view instanceof ViewGroup)) return 0;
        ViewGroup group = (ViewGroup) view;
        int changed = 0;
        for (int i = 0; i < group.getChildCount(); i++) changed += liftReels(group.getChildAt(i), bar, id, wanted, given, seen, depth + 1);
        return changed;
    }

    /**
     * Gives each child of [sheets], Instagram's sheet holder and its neighbours, a bottom margin of
     * [wanted], all but the dimmed backdrop ([dimmer]), so a sheet stops above the navigation bar while
     * Instagram is answered 0 for it (#209, #222). As with the Reels viewers, a margin that is neither 0
     * nor one this gave, which [given] remembers, is Instagram's and stays. Returns how many changed.
     */
    static int sheetsAboveTheNavigationBar(ViewGroup sheets, int dimmer, int wanted, java.util.Map<View, Integer> given) {
        int changed = 0;
        for (int i = 0; i < sheets.getChildCount(); i++) {
            View view = sheets.getChildAt(i);
            if (dimmer != 0 && view.getId() == dimmer) continue;
            if (!(view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) continue;
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
            Integer ours = given.get(view);
            if (margins.bottomMargin == wanted) {
                if (wanted != 0) given.put(view, wanted);
                continue;
            }
            if (margins.bottomMargin != 0 && (ours == null || ours != margins.bottomMargin)) continue;
            margins.bottomMargin = wanted;
            view.setLayoutParams(margins);
            if (wanted == 0) given.remove(view);
            else given.put(view, wanted);
            changed++;
        }
        return changed;
    }

    /**
     * The view to raise so [anchor], something at the bottom of a reel, clears a floating pill: the child
     * holding it of the reel's layer of controls, the last view up from [anchor] before one that holds the
     * video ([media]). Raising that moves the caption, the buttons or the seek bar and leaves the video,
     * stickers and play button where they are. Null with no [media] id, or when nothing up from [anchor]
     * short of [stop] holds the video.
     */
    @Nullable
    static View reelBand(View anchor, int media, View stop) {
        if (media == 0) return null;
        View below = null, at = anchor;
        for (int depth = 0; depth < 16 && at != stop; depth++) {
            if (!(at.getParent() instanceof ViewGroup)) return null;
            ViewGroup up = (ViewGroup) at.getParent();
            if (up.findViewById(media) != null) return below != null ? below : at;
            below = at;
            at = up;
        }
        return null;
    }

    /**
     * How far [band]'s content can scroll up before a shown child of it is cut off at the band's top: the
     * top of the highest one, or 0 with none.
     */
    public static int roomAbove(ViewGroup band) {
        int room = Integer.MAX_VALUE;
        for (int i = 0; i < band.getChildCount(); i++) {
            View child = band.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE || child.getHeight() <= 0) continue;
            room = Math.min(room, child.getTop());
        }
        return room == Integer.MAX_VALUE ? 0 : Math.max(0, room);
    }

    /**
     * Puts each shown view under [view] whose id is [info] or [scrubber] in [anchors], and each whose id
     * is [footers] in [footerViews], without looking inside those.
     */
    static void reelAnchors(View view, int info, int scrubber, int footers, java.util.List<View> anchors,
            java.util.List<View> footerViews, int depth) {
        if (depth > 60 || view.getVisibility() != View.VISIBLE) return;
        int own = view.getId();
        if (own != View.NO_ID && own != 0) {
            if (own == footers) {
                footerViews.add(view);
                return;
            }
            if (own == info || own == scrubber) {
                anchors.add(view);
                return;
            }
        }
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            reelAnchors(group.getChildAt(i), info, scrubber, footers, anchors, footerViews, depth + 1);
        }
    }

    /**
     * How far Instagram's touch strip for a reel's seek bar runs on past the bottom of the seek bar, over
     * the top of the tab bar, so a drag that starts just under the line still seeks (#526). Read off 454
     * with HushGram paused: 28 px on a 2.8 density phone, as tall as the seek bar itself.
     */
    public static final int STRIP_BELOW_DP = 10;

    /**
     * Moves [strip], the strip Instagram lays over a reel's seek bar ({@link #TOUCH_STRIP}), so its bottom
     * edge is [below] pixels past the bottom edge of the seek bar ([scrubber]) showing in the one of
     * [viewers] it lies across, or of that viewer when no seek bar shows. That's where Instagram puts it
     * over its own bar. It never runs on past [floor], where the strip at the window's foot starts and a
     * drag is the system's (#633). Returns whether it moved.
     *
     * <p>Instagram places the strip by how far the reel stops above the bottom of the screens, measured
     * as it lays them out. Back from another screen (HushGram's settings, say) it measures while its own
     * margin under the screens is back on for a frame, with the viewer's margin from a floating pill
     * counted too: the strip sat a bar's height too high, over the reel's More button and name, and took
     * their taps. Measured before a viewer was kept above the pill, it sits over the pill's top instead.
     * A strip anchored from the top, or not laid out yet, is left alone.
     */
    public static boolean stripOnTheReel(View strip, Iterable<View> viewers, int scrubber, int below, int floor,
                                         Rect scratch) {
        if (strip == null || !strip.isShown() || !strip.isLaidOut() || strip.isLayoutRequested()) return false;
        if (!(strip.getLayoutParams() instanceof FrameLayout.LayoutParams)) return false;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) strip.getLayoutParams();
        if ((params.gravity & Gravity.VERTICAL_GRAVITY_MASK) != Gravity.BOTTOM) return false;
        int[] at = new int[2];
        strip.getLocationOnScreen(at);
        int left = at[0], right = at[0] + strip.getWidth(), bottom = at[1] + strip.getHeight();
        View viewer = null;
        int widest = 0;
        for (View candidate : viewers) {
            if (candidate == null || !candidate.isShown() || candidate.isLayoutRequested()
                    || !candidate.getGlobalVisibleRect(scratch)) continue;
            int across = Math.min(right, scratch.right) - Math.max(left, scratch.left);
            if (across > widest) {
                widest = across;
                viewer = candidate;
            }
        }
        if (viewer == null) return false;
        View seekBar = scrubber == 0 ? null : shownWithId(viewer, scrubber, scratch, 0);
        View anchor = seekBar != null ? seekBar : viewer;
        anchor.getLocationOnScreen(at);
        int anchorBottom = at[1] + anchor.getHeight();
        int off = bottom - Math.max(anchorBottom, Math.min(anchorBottom + Math.max(0, below), floor));
        if (off == 0 || params.bottomMargin + off < 0) return false;
        params.bottomMargin += off;
        strip.setLayoutParams(params);
        return true;
    }

    /**
     * Whether [x], [y], in [bar]'s own pixels, lie on [strip], Instagram's touch strip for a reel's seek
     * bar, while it shows, and on [bar] too. The strip runs over the pill's top edge, and a drag started
     * there is the seek bar's, never a slide across the tabs (#526). Above the bar the strip's own gate
     * decides, so a tap on a reel's button it covers still reaches the button (#452).
     */
    static boolean onTheStrip(@Nullable View strip, View bar, float x, float y) {
        if (x < 0 || y < 0 || x >= bar.getWidth() || y >= bar.getHeight()) return false;
        if (strip == null || !strip.isShown() || strip.getWidth() <= 0 || strip.getHeight() <= 0) return false;
        int[] at = new int[2];
        strip.getLocationOnScreen(at);
        float left = at[0], top = at[1];
        bar.getLocationOnScreen(at);
        float sx = x + at[0] - left, sy = y + at[1] - top;
        return sx >= 0 && sx < strip.getWidth() && sy >= 0 && sy < strip.getHeight();
    }

    /**
     * Makes the ring round [badge] clear (#315): a GradientDrawable background gets a clear stroke
     * [width] wide. One not in [cleared] is cleared as usual and added, and that's the true answer.
     * One cleared before is cleared again only while the badge waits to redraw, and without asking for
     * a frame: Instagram strokes a dot again in place when a tab is picked, and asks for the redraw
     * itself, while a frame asked for here would come back here and ask for another.
     */
    static boolean clearRing(View badge, int width, java.util.Set<Drawable> cleared) {
        Drawable background = badge.getBackground();
        if (!(background instanceof GradientDrawable)) return false;
        // Mutated first: a dot's drawable comes from Instagram's resources, shared with every other dot.
        GradientDrawable ring = (GradientDrawable) background.mutate();
        if (cleared.add(ring)) {
            ring.setStroke(width, Color.TRANSPARENT);
            return true;
        }
        if (!badge.isDirty()) return false;
        Drawable.Callback callback = ring.getCallback();
        ring.setCallback(null);
        try {
            ring.setStroke(width, Color.TRANSPARENT);
        } finally {
            ring.setCallback(callback);
        }
        return false;
    }

    /** Whether [drawable] is a ripple with nothing in it but its mask: a touch's feedback, which draws nothing at rest. */
    static boolean touchFeedbackOnly(Drawable drawable) {
        if (!(drawable instanceof RippleDrawable)) return false;
        RippleDrawable ripple = (RippleDrawable) drawable;
        for (int i = 0; i < ripple.getNumberOfLayers(); i++) {
            if (ripple.getId(i) != android.R.id.mask) return false;
        }
        return true;
    }

    /** The view with [id] under [view] that shows on screen, or null. Pages scrolled off the screen are skipped. */
    @Nullable
    private static View shownWithId(View view, int id, Rect scratch, int depth) {
        if (depth > 60 || view.getVisibility() != View.VISIBLE) return null;
        boolean onScreen = view.getGlobalVisibleRect(scratch);
        if (view.getId() == id) return onScreen ? view : null;
        if (!onScreen || !(view instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View found = shownWithId(group.getChildAt(i), id, scratch, depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    /**
     * Puts each SurfaceView under [parent]'s first [count] children in [into], with every view on the way
     * down to one, and says whether there was any. The glass draws those views itself so it can leave the
     * SurfaceViews out. A recording holds the views under the bar, not a picture of them, and a SurfaceView
     * drawn a second time, into the glass, has its picture moved there (#136): the video dropped to the
     * bottom of the screen, under the bar, and left black where it played.
     */
    public static boolean surfacePaths(ViewGroup parent, int count, java.util.Set<View> into) {
        into.clear();
        boolean found = false;
        for (int i = 0; i < count; i++) found |= findSurfaces(parent.getChildAt(i), into, 0);
        return found;
    }

    private static boolean findSurfaces(View view, java.util.Set<View> into, int depth) {
        if (view instanceof android.view.SurfaceView) {
            into.add(view);
            return true;
        }
        if (!(view instanceof ViewGroup) || depth > 100) return false;
        ViewGroup group = (ViewGroup) view;
        boolean found = false;
        for (int i = 0, n = group.getChildCount(); i < n; i++) found |= findSurfaces(group.getChildAt(i), into, depth + 1);
        if (found) into.add(view);
        return found;
    }

    /**
     * Sets [into] to map the strip of the bar's parent the glass shows onto the backdrop node, at [scale]
     * of its size, and returns the strip's top. The strip is [tall] high and starts at [x0]. A floating pill
     * has the screens running on behind it, so it shows what's right behind it, from [pillTop] less [pad]
     * (#262). A docked bar has only its own colour behind it, so it shows the strip just above [barTop],
     * upside down, as if the glass reflected it.
     */
    static float backdropSource(Matrix into, boolean floating, float scale, float x0, float barTop, float pillTop,
            float pad, float tall) {
        float top = floating ? pillTop - pad : barTop - tall;
        into.setTranslate(-x0, floating ? -top : -(top + tall));
        if (!floating) into.postScale(1f, -1f);
        into.postScale(scale, scale);
        return top;
    }

    /**
     * Puts [view] in [skipped], and it and every view up from it to [parent]'s child in [paths], when
     * [view] sits under [parent], and says whether it does. The glass then draws round [view] the way it
     * draws round a SurfaceView ({@link #drawLeavingOutSurfaces}) and never draws [view] itself. That keeps
     * a Reels viewer out of the blur, so the reel's video is drawn once, where it plays (#222).
     */
    static boolean leaveOut(View view, ViewGroup parent, java.util.Set<View> paths, java.util.Set<View> skipped) {
        if (!under(view, parent)) return false;
        for (View at = view; at != parent; at = (View) at.getParent()) paths.add(at);
        skipped.add(view);
        return true;
    }

    private static boolean under(View view, ViewGroup parent) {
        android.view.ViewParent up = view.getParent();
        for (int depth = 0; depth < 100 && up != null; depth++) {
            if (up == parent) return true;
            up = up.getParent();
        }
        return false;
    }

    /**
     * Draws [view] into [canvas] where its parent would, leaving out the SurfaceViews in [paths]. A view on
     * the way down to one is drawn piece by piece, its background and then each child, and any other view
     * draws itself whole. A video in a SurfaceView is a layer under the window, never in the views, so its
     * place is cleared, the way the SurfaceView clears its hole in the window, and the pill shows the video
     * through its tint. Before, the backgrounds round the video drew there, black on a feed post (#144).
     *
     * <p>A view whose drawing throws, such as a row Instagram is recycling as a list scrolls, is left out
     * where it stopped and the rest still draws. Returns the first such throw, or null. Before, it cut the
     * whole recording short, and the glass dropped to its plain tint for that frame and back, a flicker
     * while swiping (#429).
     */
    @Nullable
    public static Throwable drawLeavingOutSurfaces(Canvas canvas, View view, java.util.Set<View> paths, int depth) {
        return drawLeavingOutSurfaces(canvas, view, paths, java.util.Collections.emptySet(), null, depth);
    }

    /** {@link #drawLeavingOutSurfaces}, leaving out the views in [skipped] too ({@link #leaveOut}). */
    @Nullable
    static Throwable drawLeavingOutSurfaces(Canvas canvas, View view, java.util.Set<View> paths,
            java.util.Set<View> skipped, int depth) {
        return drawLeavingOutSurfaces(canvas, view, paths, skipped, null, depth);
    }

    /** {@link #drawLeavingOutSurfaces}, drawing the frame [frames] has for a SurfaceView in its place, when it has one ({@link SurfaceFrames}). */
    @Nullable
    static Throwable drawLeavingOutSurfaces(Canvas canvas, View view, java.util.Set<View> paths,
            java.util.Set<View> skipped, @Nullable java.util.function.Function<View, android.graphics.Bitmap> frames,
            int depth) {
        return drawLeavingOutSurfaces(canvas, view, paths, skipped, frames, null, depth);
    }

    /** {@link #drawLeavingOutSurfaces}, with [reels] painting the place of each view in [skipped] ({@link ReelFrames}, #583). */
    @Nullable
    static Throwable drawLeavingOutSurfaces(Canvas canvas, View view, java.util.Set<View> paths,
            java.util.Set<View> skipped, @Nullable java.util.function.Function<View, android.graphics.Bitmap> frames,
            @Nullable ReelFrames reels, int depth) {
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0f) return null;
        if (skipped.contains(view)) {
            if (reels != null) reels.draw(canvas, view);
            return null;
        }
        if (view instanceof android.view.SurfaceView) {
            drawSurfacePlace(canvas, view, frames == null ? null : frames.apply(view));
            return null;
        }
        Throwable failed = null;
        int saved = canvas.save();
        try {
            canvas.translate(view.getLeft(), view.getTop());
            if (!view.getMatrix().isIdentity()) canvas.concat(view.getMatrix());
            if (!(view instanceof ViewGroup) || !paths.contains(view) || depth > 100) {
                canvas.translate(-view.getScrollX(), -view.getScrollY());
                view.draw(canvas);
            } else {
                ViewGroup group = (ViewGroup) view;
                if (group.getClipChildren()) canvas.clipRect(0, 0, view.getWidth(), view.getHeight());
                Drawable background = view.getBackground();
                if (background != null) background.draw(canvas);
                canvas.translate(-view.getScrollX(), -view.getScrollY());
                for (int i = 0, n = group.getChildCount(); i < n; i++) {
                    Throwable child = drawLeavingOutSurfaces(canvas, group.getChildAt(i), paths, skipped, frames, reels,
                            depth + 1);
                    if (failed == null) failed = child;
                }
            }
        } catch (RuntimeException failure) {
            failed = failure;
        } finally {
            // Whatever saves a throw left open go with it.
            canvas.restoreToCount(saved);
        }
        return failed;
    }

    /**
     * Draws what the glass blurs into [recording]: the bar's colour [base], and over it the views before
     * [barIndex] in [parent] that cross the strip from [top], [tall] high. Instagram's screens leave most
     * of their background to the window, so those rows record nothing. Where the blur came out see-through
     * like that, the sharp screen underneath showed through a clear pill (#583). The colour fills what they
     * leave, and a SurfaceView's place is still cleared over it. Returns the first view's draw that threw
     * and was left out ({@link #drawLeavingOutSurfaces}), or null.
     */
    @Nullable
    static Throwable drawUnderBar(Canvas recording, int base, ViewGroup parent, int barIndex, float top, float tall,
            java.util.Set<View> paths, java.util.Set<View> skipped,
            @Nullable java.util.function.Function<View, android.graphics.Bitmap> frames, @Nullable ReelFrames reels) {
        return drawUnderBar(recording, base, parent, barIndex, top, tall, paths, skipped, frames, reels, null);
    }

    /**
     * {@link #drawUnderBar} with the reel's blurred picture ({@link #strip}) drawn over the colour in [strip], left, top,
     * right and bottom in [parent]'s pixels, for a floating pill under a Reels viewer that stops above it.
     */
    @Nullable
    static Throwable drawUnderBar(Canvas recording, int base, ViewGroup parent, int barIndex, float top, float tall,
            java.util.Set<View> paths, java.util.Set<View> skipped,
            @Nullable java.util.function.Function<View, android.graphics.Bitmap> frames, @Nullable ReelFrames reels,
            @Nullable float[] stripRect) {
        recording.drawColor(base);
        if (stripRect != null) strip.paint(recording, stripRect[0], stripRect[1], stripRect[2], stripRect[3]);
        Throwable failed = null;
        for (int i = 0; i < barIndex; i++) {
            View sibling = parent.getChildAt(i);
            if (sibling.getWidth() <= 0 || sibling.getBottom() <= top || sibling.getTop() >= top + tall) continue;
            Throwable threw = drawLeavingOutSurfaces(recording, sibling, paths, skipped, frames, reels, 0);
            if (failed == null) failed = threw;
        }
        return failed;
    }

    private static final Paint SURFACE_CLEAR = new Paint();
    private static final Paint SURFACE_FRAME = new Paint(Paint.FILTER_BITMAP_FLAG);

    static {
        SURFACE_CLEAR.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
    }

    /** Draws [frame] over [surface]'s place, stretched to it, or clears the place when there's no frame. */
    private static void drawSurfacePlace(Canvas canvas, View surface, @Nullable android.graphics.Bitmap frame) {
        int saved = canvas.save();
        canvas.translate(surface.getLeft(), surface.getTop());
        if (!surface.getMatrix().isIdentity()) canvas.concat(surface.getMatrix());
        RectF place = new RectF(0, 0, surface.getWidth(), surface.getHeight());
        if (frame != null && !frame.isRecycled()) canvas.drawBitmap(frame, null, place, SURFACE_FRAME);
        else canvas.drawRect(place, SURFACE_CLEAR);
        canvas.restoreToCount(saved);
    }

    @Nullable
    static View find(View root, String name) {
        int id = id(root.getContext(), name);
        return id == 0 ? null : root.findViewById(id);
    }

    /** The first shown view called [name] under [root], or null ({@link #shownById}). */
    @Nullable
    static View findShown(View root, String name) {
        int id = id(root.getContext(), name);
        return id == 0 ? null : shownById(root, id);
    }

    /**
     * The first view with [id] under [root] whose branch is all visible, or null. findViewById stops at
     * the first match, and Instagram keeps hidden copies of some views ahead of the one on screen, like
     * the gone account chevron in the top bar other screens share (#431). Hidden branches aren't walked.
     */
    @Nullable
    public static View shownById(View root, int id) {
        if (id == 0 || root.getVisibility() != View.VISIBLE) return null;
        if (root.getId() == id) return root;
        if (!(root instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) root;
        for (int i = 0; i < group.getChildCount(); i++) {
            View found = shownById(group.getChildAt(i), id);
            if (found != null) return found;
        }
        return null;
    }

    /**
     * Whether [screen], a story viewer or a chat, shows, laid out, with no screen showing after it in its
     * container. A screen opened from it, such as a profile, goes after it there and has the bar.
     */
    static boolean onTop(@Nullable View screen) {
        if (screen == null || !screen.isShown() || screen.getHeight() <= 0) return false;
        if (!(screen.getParent() instanceof ViewGroup)) return true;
        ViewGroup container = (ViewGroup) screen.getParent();
        for (int i = container.indexOfChild(screen) + 1, n = container.getChildCount(); i < n; i++) {
            View later = container.getChildAt(i);
            if (later.getVisibility() == View.VISIBLE && later.getHeight() > 0) return false;
        }
        return true;
    }

    /** The story viewer under [root] that {@link #onTop shows on top}, or null. */
    @Nullable
    static View storyShownOnTop(View root) {
        return shownOnTop(root, STORY_ROOT);
    }

    /**
     * The view named [name] under [root] that {@link #onTop shows on top}, or null. Every one in the tree
     * is looked at, not just the first one with the id, since Instagram can keep an old story viewer
     * there, hidden, ahead of the one that shows (#450).
     */
    @Nullable
    static View shownOnTop(View root, String name) {
        int id = id(root.getContext(), name);
        if (id == 0) return null;
        ArrayDeque<View> todo = new ArrayDeque<>();
        todo.add(root);
        while (!todo.isEmpty()) {
            View view = todo.poll();
            if (view.getVisibility() != View.VISIBLE) continue;
            if (view.getId() == id && onTop(view)) return view;
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0, n = group.getChildCount(); i < n; i++) todo.add(group.getChildAt(i));
            }
        }
        return null;
    }

    /** A screen the bar steps aside for, by its root's id name: the one last found, and when it was looked for. */
    static final class ShownOnTop {
        private final String name;
        private WeakReference<View> last = new WeakReference<>(null);
        private long lookedAt = -SHEET_LOOK_MS;

        ShownOnTop(String name) {
            this.name = name;
        }

        /** Whether the screen shows {@link #onTop on top} in [root]'s window. */
        boolean in(View root) {
            return shownIn(root) != null;
        }

        /** The screen while it shows {@link #onTop on top} in [root]'s window, else null. */
        @Nullable
        View shownIn(View root) {
            View screen = last.get();
            boolean here = screen != null && screen.getRootView() == root;
            if (here && onTop(screen)) return screen;
            // One that left the window is looked for again at once. One still here but not on top may
            // be an old one Instagram kept, hidden, while a new one shows (#450), so that's looked past
            // as often as a missing one is.
            long now = SystemClock.uptimeMillis();
            if ((screen == null || here) && now - lookedAt < SHEET_LOOK_MS) return null;
            lookedAt = now;
            View shown = shownOnTop(root, name);
            if (shown != null || !here) last = new WeakReference<>(shown);
            return shown;
        }
    }

    /**
     * Proportions of the floating tab bar on the iPhone: the pill is about 90% of the screen's width
     * (5% left clear each side, so it floats without touching the edges), with its tabs 7dp in from its
     * ends. It's as tall as the bar Instagram laid out, less a gap above and under. A wide screen keeps
     * the pill from growing past {@link #MAX_PILL_DP}.
     */
    static final float SIDE_SHARE = 0.05f;
    static final int MIN_SIDE_DP = 16;
    static final int MAX_PILL_DP = 420;
    static final int INNER_DP = 7;
    /**
     * The bar keeps the height Instagram laid every screen out for, floating or not, so nothing it keeps
     * clear above the bar, a reel's seek bar included, is covered. The pill sits this far in from the top
     * and the bottom of that height.
     */
    static final int FIT_GAP_DP = 1;
    /**
     * The most of Instagram's own padding on a side of the bar that a docked glass builds on. The bar Instagram
     * floats itself (an account it gives the newer look on its own, whatever the app's version) pads each
     * side by about 24 dp for its own pill, and the glass draws a pill of its own, so that padding added to
     * the glass's squeezed the tabs in from both sides. Beyond this a side's padding is taken for the bar's
     * own float and left out. A floating pill builds on none of it: its tabs fill the pill.
     */
    static final int PADDING_KEPT_DP = 12;
    /**
     * The tallest the bar is taken to be when the pill is sized from it. Instagram's own bar is about 54 dp;
     * the one it floats itself comes about 24 dp taller, its float included, which made the pill that much
     * taller. Only a floating pill is sized this way, the screens still match Instagram's own height.
     */
    static final int BAR_BASE_MAX_DP = 56;
    /** How far a Reels viewer may stop above a floating pill, in dp, before the space left over it is called a band. */
    static final int BAND_DP = 16;
    /** How many looks in a row see the same band before it is closed, so a viewer on its way is never taken for one. */
    static final int BAND_LOOKS = 2;
    /**
     * Where the glass's blur slider starts (#391). Light enough that a post's thin white icons under the
     * pill still read as soft shapes. The 18 dp it started on before smeared them into a flat tint (#289).
     */
    public static final int BLUR_DP = 8;
    /** The selected tab's capsule sits 4dp in from the pill's top and bottom and stands 4dp past its slot. */
    static final int HIGHLIGHT_INSET_DP = 4;
    static final int HIGHLIGHT_GROW_DP = 4;
    /**
     * The ids of Instagram's count and dot badges on a tab, which it rings in the bar's own colour so a
     * badge stands off the icon. On the glass that ring shows as a solid outline (#315), so it goes clear.
     */
    static final String[] BADGES = {"notification", "led_badge"};
    /** The ring's width, as Instagram draws it for both badges. A clear stroke keeps it, so the badge keeps its size. */
    static final int BADGE_RING_DP = 2;

    /** The blur is worked out at a quarter of the size, which also blurs it more for the same work. */
    static final int DOWNSAMPLE = 4;
    /**
     * A frame whose layout has already run this long is late: the glass records nothing in it and catches up in
     * a later frame. At 90 Hz a frame has 11 ms, and Instagram's own layout after a tab tap can take 50 ms or
     * more, which nothing here can shorten but nothing here should add to.
     */
    static final long LATE_FRAME_MS = 5;
    /** A blur this old is recorded even in a late frame, so the glass never trails what's under it for long. */
    static final long MAX_STALE_MS = 150;
    /**
     * The blur is recorded again at most this often. A blurred strip looks the same at 30 frames a second as
     * at 90, and each recording makes the GPU render the blur layer again for that frame: on a phone at 90 Hz
     * recording every frame doubled the GPU's busy time.
     */
    public static final long RECORD_EVERY_MS = 33;
    /** Blur recordings that may fail in a row before the blur rests ({@link BlurTries}, #262). */
    static final int BLUR_TRIES = 3;
    /** How long the blur rests on the plain tint after {@link #BLUR_TRIES} failed recordings in a row. */
    static final long BLUR_REST_MS = 2000;
    /** How long the capsule takes to slide to a new tab. */
    static final long SLIDE_MS = 280;
    /** How long the liquid look's bubble springs to a new tab before it rests there (#289). Never under {@link #SLIDE_MS}. */
    static final long SPRING_MS = 600;
    /**
     * How fast the bubble's size spring swings, in radians a second: the square root of a stiffness of 250, as the
     * bottom tabs of the Backdrop catalog app (the reference since 0.2.0) spring their capsule's scale, one swing in
     * about 0.4 s.
     */
    static final double SPRING_SPEED = Math.sqrt(250d);
    /** How much of each swing the spring loses: 0.6, as in the catalog app, which takes a press about 9 percent past its size and back. */
    static final double SPRING_DAMPING = 0.6;
    /**
     * How fast the capsule's slide to a new tab swings, in radians a second: the square root of a stiffness of 1000, with
     * damping 1 (critical), as the catalog app's bottom tabs slide their capsule. It lands on the tab quickly and never
     * goes past it; the liquid feel comes from the capsule stretching and flattening with its speed.
     */
    static final double SLIDE_SPRING_SPEED = Math.sqrt(1000d);
    /** How long the capsule's critically damped slide takes before it counts as having landed on the tab. */
    static final long SLIDE_SPRING_MS = 330;
    /** How long a missing shadow or content view stays unsearched before the parent is walked for it again. */
    static final long RESEARCH_MS = 500;
    /**
     * How many redraws a run of misses asks for, so a view that turns up after a screen switch is
     * found even when nothing else draws the bar, without a bar that never has one drawing forever.
     */
    static final int MISS_REDRAWS = 4;
    /**
     * How often the views are walked for a Reels viewer to keep above a floating pill's slot. A change of
     * the margin it wants is walked for at once.
     */
    static final long REELS_LOOK_MS = 100;
    /**
     * The least time between frames held back for a layout this asked for (a Reels viewer's or a sheet's
     * new margin), so views Instagram keeps putting back can never stop the window from drawing.
     */
    static final long HOLD_BACK_MS = 100;
    /** Counted in the glass family's Diagnostics line each time a Reels viewer's margin is set under the pill. */
    static final String COUNT_REELS_LIFTED = "Reels viewer kept above the pill's slot";
    /** Counted each time a reel's caption, buttons or seek bar is raised clear of a footer laid over the reel (#260). */
    static final String COUNT_REEL_RAISED = "Reel's caption or seek bar raised over its footer";
    /** Counted each time a footer under a reel is laid over the reel instead of shrinking it (#260). */
    static final String COUNT_FOOTER_OVERLAID = "Footer laid over the reel";
    /**
     * The least time between frames held back to lay out a footer laid over a reel again, so the
     * shrunk reel Instagram laid out never shows, without a footer that keeps changing holding every frame.
     */
    static final long FOOTER_REDRAW_MS = 500;
    /** Counted each time a video in a SurfaceView shows up under the bar, with none there before, and is kept out of the blur. */
    static final String COUNT_VIDEO_LEFT_OUT = "Video kept out of the blur";
    /** Counted the first time a frame of a video in a SurfaceView under the bar is copied into the blur, each time one comes under it (#144). */
    static final String COUNT_VIDEO_COPIED = "Video frame copied into the blur";
    /** Counted each time the blur fails {@link #BLUR_TRIES} recordings in a row and rests on the plain tint. */
    static final String COUNT_BLUR_RESTED = "Blur rested after failing";
    /** Counted each time a tab's own background, Instagram's selected tab capsule, is taken off under the pill. */
    static final String COUNT_TAB_BACKGROUND = "Tab's own capsule taken off";
    /** Counted each time Instagram's touch strip for a reel's seek bar is moved back onto the seek bar. */
    static final String COUNT_STRIP_KEPT = "Seek bar's touch strip kept on the reel";
    static final String COUNT_STRIP_WATCHED = "seek bar strip watching";
    /** Counted each time the navigation bar's height is answered 0 so the screens run behind the gesture handle (#144). */
    static final String COUNT_NAV_BEHIND = "Screens run behind the gesture handle";
    /** Counted each time the pill shows or hides and the window's insets are asked for again. */
    static final String COUNT_INSETS_AGAIN = "Insets asked again for the pill";
    /** Counted each time Instagram's bottom sheets are moved to stop the navigation bar's height above the edge, or back (#209, #222). */
    static final String COUNT_SHEETS_LIFTED = "Sheets kept above the navigation bar";
    /** Counted each time the bar, left showing by Instagram over a story, is hidden for it (#224). */
    static final String COUNT_STORY_ASIDE = "Bar hidden over a story";
    /** Counted each time the floating pill, left showing by Instagram over a chat, is hidden for it (#632). */
    static final String COUNT_CHAT_ASIDE = "Bar hidden over a chat";
    /** Counted once for each bar whose Search tab the liquid look puts in a circle of its own (#65). */
    static final String COUNT_SEARCH_APART = "Search put in its own circle";
    /** Counted each time a glass took over a bar a glass had shaped already, and went on from what Instagram had given it. */
    static final String COUNT_SHAPE_KEPT = "took over a bar already shaped";
    /** Counted each time a tab badge's ring, new to the glass, is made clear (#315). */
    static final String COUNT_BADGE_RING = "Tab badge's ring made clear";

    /** Liquid look (#65): the clear gap between the pill and Search's circle beside it. */
    static final int SEARCH_GAP_DP = 8;
    /**
     * Whether the liquid look puts Search in a circle of its own beside the pill. Off, every tab stays in the one pill
     * in the order Instagram lays them out, as the bar on an iPhone has it. Swapped in tests.
     */
    static volatile boolean searchInOwnCircle = false;
    /**
     * Whether a scroll down takes the liquid bar to its compact row (the tab you're on in a circle, and Search). Off, the
     * whole bar scales down a little with every tab kept, as Instagram's bar on an iPhone does. Swapped in tests.
     */
    static volatile boolean compactRowOnScroll = false;
    /**
     * Whether the liquid bar's capsule and bar move on springs ({@link GlassSprings}), the way the tab bar of southstar21's
     * patch bundle moves: the capsule's middle is one spring that runs after a finger, from the moment it lands, or after its
     * tab, stretching with its speed; the whole bar swells a little on another while a finger holds it and is pushed
     * sideways like a rubber band by a finger that goes past the capsule's reach; a tab that is tapped opens once the capsule
     * has glided to it. Off, the capsule slides between tabs on the timed slide it had before. Swapped in tests.
     */
    static volatile boolean springMotion = true;
    /** How many dp wider the whole bar is while a finger holds it out all the way, and taller by the same share. */
    static final float BAR_SWELL_DP = 10f;
    /** How long, in ms, a tapped tab waits for the capsule to glide to it before it opens anyway. */
    static final long GLIDE_MAX_MS = 500L;
    /** How long, in ms, the capsule stays on a tab that was just opened while Instagram has not marked it selected yet. */
    static final long GLIDE_STAY_MS = 700L;
    /** How near the capsule has to be to a tapped tab for it to open, as a share of the gap between two tabs. */
    static final float GLIDE_ARRIVED = 0.2f;
    /** How long the liquid bar takes to shrink to its compact row, and to grow back. */
    static final long COMPACT_MS = 260;
    /** How small the standard pill gets as a list scrolls down (#638), against its full size. */
    static final float SHRUNK_SCALE = 0.8f;
    /** How small the liquid bar gets as a list scrolls down, against its full size: a clip of Instagram's on an iPhone has it at about 0.86. */
    static final float LIQUID_SHRUNK_SCALE = 0.86f;

    /**
     * The activity in front, from its resume to its pause: the window whose screens Instagram pads by
     * the navigation bar's height when its insets listener runs. Main thread.
     */
    private static WeakReference<Activity> front = new WeakReference<>(null);
    /**
     * The navigation bar's height Instagram would have padded its screens by when it was last answered
     * 0 for a floating pill, or the height of the bar HushGram's full screen hides under one (#285), or 0
     * when it was given through. The pill makes this much room of its own
     * under itself, and keeps it while a bottom sheet over it has the height given through, so it stays
     * where it was as the sheet slides away. Main thread, as Instagram's insets listener is.
     */
    private static int navTaken;

    static final String TAG = "HushGlass";
    private static final boolean DIAGNOSE = false;

    private static volatile boolean registered;
    /**
     * Every restyled bar. The bar holds its Glass, as its background and its listeners, and the Glass
     * holds the bar, so a strong value here kept the bar's key from ever clearing: every bar, its
     * activity and its recorded backdrop stayed for good (audit 2026-10-12). Held weakly, a bar
     * Instagram drops leaves at the next collection, and one whose activity is destroyed leaves at
     * once ({@link #forget}). Main thread only.
     */
    private static final WeakHashMap<View, WeakReference<Glass>> applied = new WeakHashMap<>();

    /** How many of the bar shapes a glass has given are kept, newest last. */
    static final int SHAPES_KEPT = 8;
    private static final int LEFT = 0, TOP = 1, RIGHT = 2, BOTTOM = 3;
    private static final ArrayList<Shape> shapes = new ArrayList<>();

    /**
     * What a glass gave a bar, with the height and padding Instagram had given it before. A bar that comes to a glass
     * already carrying such a shape, as when Instagram hands its tab bar on to a new owner (switching account does),
     * is not the bar Instagram made: its height and padding are ours, and a glass that took them for Instagram's would
     * add its own on top, squeezing the tabs in from the sides and sinking them under the pill's top (and clipping them
     * at the bottom of the padding).
     */
    static final class Shape {
        final int originalHeight, height;
        final int[] originalPadding, padding;

        Shape(int originalHeight, int height, int[] originalPadding, int[] padding) {
            this.originalHeight = originalHeight;
            this.height = height;
            this.originalPadding = originalPadding;
            this.padding = padding;
        }

        boolean sameAs(Shape other) {
            return originalHeight == other.originalHeight && height == other.height
                    && java.util.Arrays.equals(originalPadding, other.originalPadding)
                    && java.util.Arrays.equals(padding, other.padding);
        }
    }

    static synchronized void remember(Shape shape) {
        if (!shapes.isEmpty() && shapes.get(shapes.size() - 1).sameAs(shape)) return;
        shapes.add(shape);
        while (shapes.size() > SHAPES_KEPT) shapes.remove(0);
    }

    /** The newest shape that put [value] on [side] of a bar, or null where none did. */
    @Nullable
    static synchronized Shape givenPadding(int side, int value) {
        for (int i = shapes.size() - 1; i >= 0; i--) {
            if (shapes.get(i).padding[side] == value) return shapes.get(i);
        }
        return null;
    }

    /** The shape a glass gave a bar's height that is [height], or null where none did. */
    @Nullable
    static synchronized Shape givenHeight(int height) {
        for (int i = shapes.size() - 1; i >= 0; i--) {
            if (shapes.get(i).height == height) return shapes.get(i);
        }
        return null;
    }

    /** Whether a glass has put [value] on [side] of a bar before. */
    static boolean gavePadding(int side, int value) {
        return givenPadding(side, value) != null;
    }

    private GlassTabBar() {
    }

    /**
     * Called as the application starts. Does nothing in a build that doesn't carry the patch, and
     * watches every activity otherwise, because whether the switch is on is only known later.
     */
    public static void install(Context context) {
        try {
            if (registered || !(context instanceof Application) || !SettingsStatus.glassTabBar()) return;
            registered = true;
            ((Application) context).registerActivityLifecycleCallbacks(new Watcher());
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, "start", failure);
        }
    }

    /** Whether the debug line about a tab bar outside a FrameLayout was written. */
    private static boolean parentSaid;

    static void apply(Activity activity) {
        try {
            if (!Utils.settingsReady()) return;
            if (!Settings.GLASS_TAB_BAR.get()) {
                // Instagram's own bar can still slide across its tabs (#201) and hide as you scroll (#343).
                PlainTabSlide.apply(activity);
                PlainScrollHide.apply(activity);
                return;
            }
            View found = find(activity.getWindow().getDecorView(), TAB_BAR);
            if (!(found instanceof ViewGroup)) return;
            if (!(found.getParent() instanceof FrameLayout)) {
                if (!parentSaid) {
                    parentSaid = true;
                    final String where = found.getParent() == null ? "nothing" : found.getParent().getClass().getName();
                    Logger.printDebug(() -> "Glass tab bar: the tab bar sits in " + where + ", not a FrameLayout, so it keeps Instagram's look");
                }
                return;
            }
            if (applied.containsKey(found)) {
                WeakReference<Glass> held = applied.get(found);
                Glass known = held == null ? null : held.get();
                if (known != null) known.cameToTheFront();
                return;
            }
            Glass glass = new Glass((ViewGroup) found);
            applied.put(found, new WeakReference<>(glass));
            glass.watchScrolling(activity.getWindow());
            glass.watchSlides(activity.getWindow());
            HookStatus.invoked(FamilyNames.GLASS_TAB_BAR);
            Logger.printDebug(() -> "Glass tab bar: restyled the tab bar");
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, "tab bar", failure);
            diagnose("apply failed", failure);
        }
    }

    /**
     * Called through FullScreenBars with the navigation bar's height Instagram's insets listener is
     * about to keep for its screens (#144). Instagram pads its screens by it, which left a strip of its
     * own color under a floating pill around the gesture handle. While a floating glass bar shows in
     * the front window the answer is 0, so the screens run to the bottom edge, and the pill keeps itself
     * above the handle by [height] ({@link #navRoom}). Screens without the bar showing (a chat's
     * composer, settings), another activity in front, the float switch off, Pause or settings not
     * ready all get [height] as it came, and the camera asks again ({@link #cameraNavBarHeight}).
     * A bottom sheet over the pill, such as a reel's
     * comments, keeps the 0 and stops above the navigation bar by its own room instead
     * ({@link Glass#liftSheets}, #209): Instagram moves its screens by the height it keeps, the Reels
     * viewer under the sheet among them, and a reel moved by every sheet that came and went stopped on
     * its cover (#222).
     */
    public static int navBarHeight(int height) {
        return navBarHeight(height, 0);
    }

    /**
     * {@link #navBarHeight(int)} with [hidden], the height of a navigation bar HushGram's full screen
     * hides, or 0. Instagram is answered 0 for a hidden bar and its screens already run to the edge, so a
     * floating pill gave up the bar's room there and dropped by the bar's height with every switch to
     * Reels with Full screen Reels on, then rose again on Home (#285). It keeps that room under itself
     * instead, so it sits at one height on every tab and stays clear of the bar when it's swiped in, and
     * the Reels viewer still stops at its top ({@link #reelsMargin}). A sheet over it keeps no room, as
     * there's no bar for it to stop above.
     */
    public static int navBarHeight(int height, int hidden) {
        Glass glass = height <= 0 && hidden <= 0 ? null : floatingGlassInFront();
        if (glass == null) {
            navTaken = 0;
            sheetRoom = 0;
            navGiven = Math.max(0, height);
            return height;
        }
        if (height <= 0) {
            navTaken = hidden;
            sheetRoom = 0;
            navGiven = 0;
            return height;
        }
        navTaken = height;
        sheetRoom = height;
        navGiven = 0;
        HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_NAV_BEHIND);
        return 0;
    }

    /**
     * Called through FullScreenBars while Instagram's copy of the navigation bar's height holds a 0
     * HushGram answered for a floating pill: as the pill's activity resumes and the 0 goes back in
     * ({@link FullScreenBars#takeNavBarHeight}), and when Instagram's next pass offers that 0 back. The
     * pill keeps [height] of room under itself, and sheets the same over the bar (none over a bar
     * HushGram's full screen hides, [hidden]), as when {@link #navBarHeight} answered 0 for [height]. Read
     * as no navigation bar, that 0 left the pill sitting in the three-button bar.
     */
    public static void navBarHeightTaken(int height, boolean hidden) {
        if (height <= 0) return;
        navTaken = height;
        sheetRoom = hidden ? 0 : height;
        navGiven = 0;
    }

    /**
     * Called through FullScreenBars in place of {@link #navBarHeight} while the keyboard shows. Instagram
     * lifts a text box above the keyboard by the keyboard's height less the navigation bar's, then pads
     * it by the height it keeps, so [height] goes through as it came (#209). A sheet over a floating pill
     * keeps the 0, since it already stops [height] above the edge ({@link Glass#liftSheets}) and its
     * comment box lands on the keys the same way, and nothing under it moves as the keyboard comes and
     * goes (#222).
     */
    public static int navBarHeightOverTheKeyboard(int height) {
        Glass glass = height <= 0 ? null : floatingGlassInFront();
        if (glass == null || !glass.underASheet()) {
            sheetRoom = 0;
            navGiven = Math.max(0, height);
            return height;
        }
        navTaken = height;
        sheetRoom = height;
        navGiven = 0;
        HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_NAV_BEHIND);
        return 0;
    }

    /**
     * Called by the camera's 9:16 layout with the navigation bar's height Instagram keeps, which it
     * reads once as it's made (#646). The camera opens in the main window over Home, so a layout made
     * while the floating pill was still in front read the 0 Instagram was answered, and the gallery
     * button and the mode picker sat under the navigation bar. The camera never shows the pill, so it
     * gets the height the pill took ({@link #sheetRoom}). Any other height goes through as it came.
     */
    public static int cameraNavBarHeight(int kept) {
        return kept <= 0 && sheetRoom > 0 ? sheetRoom : kept;
    }

    /**
     * The room Instagram's bottom sheets keep under themselves for the navigation bar: the height
     * Instagram was last answered 0 for, or 0 when it was given the height and keeps its screens,
     * sheets included, above the bar itself. Main thread.
     */
    private static int sheetRoom;
    /**
     * The navigation bar's height Instagram was last given through and pads its screens by itself, or
     * 0 when it was answered 0. With the keyboard up both this and {@link #navTaken} hold the height.
     * Main thread.
     */
    private static int navGiven;

    /**
     * Called by FullScreenBars once Instagram's screens have been told new bar heights, which moves the
     * bottom of each of them, the Reels viewer's included, in the next layout. Each floating pill in the
     * front activity gives its Reels viewers their margin for the new heights now ({@link #reelsMargin}),
     * so both land in that one layout and the viewer keeps its size. Given its margin in the frame after,
     * a viewer was sized twice, and the reel in it could stop on its cover while its sound played on
     * (#222). Main thread.
     */
    public static void heightsTold() {
        try {
            if (!Utils.settingsReady() || HushgramPause.isPaused()) return;
            Activity activity = front.get();
            if (activity == null) return;
            for (Map.Entry<View, WeakReference<Glass>> entry : applied.entrySet()) {
                WeakReference<Glass> held = entry.getValue();
                Glass glass = held == null ? null : held.get();
                if (glass != null) glass.keepReelsForNewHeights(activity);
            }
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, "heights told", failure);
        }
    }

    /** Whether the front activity shows a floating glass bar: restyled, floating, and shown. */
    static boolean floatingBarInFront() {
        return floatingGlassInFront() != null;
    }

    /** The floating glass bar the front activity shows, or null. */
    @Nullable
    private static Glass floatingGlassInFront() {
        if (!Utils.settingsReady() || HushgramPause.isPaused()) return null;
        Activity activity = front.get();
        if (activity == null) return null;
        for (Map.Entry<View, WeakReference<Glass>> entry : applied.entrySet()) {
            WeakReference<Glass> held = entry.getValue();
            Glass glass = held == null ? null : held.get();
            if (glass != null && glass.floatsShownIn(activity)) return glass;
        }
        return null;
    }

    /** Whether [activity], resuming, has a floating glass pill set to show in it. */
    static boolean floatingBarResuming(Activity activity) {
        if (!Utils.settingsReady() || HushgramPause.isPaused()) return false;
        for (Map.Entry<View, WeakReference<Glass>> entry : applied.entrySet()) {
            WeakReference<Glass> held = entry.getValue();
            Glass glass = held == null ? null : held.get();
            if (glass != null && glass.floatsIn(activity)) return true;
        }
        return false;
    }

    /**
     * Whether [bar] wears the glass, whose pill is its background. Blur the bars around a reel then
     * leaves the bar's background alone, and a docked pill paints the strip round itself ({@link #strip}).
     */
    public static boolean wearsGlass(@Nullable View bar) {
        WeakReference<Glass> held = bar == null ? null : applied.get(bar);
        return held != null && held.get() != null;
    }

    /**
     * Whether [bar] wears the glass and its pill floats, with no strip of its own round it, so Blur the
     * bars around a reel has none to fill.
     */
    public static boolean wearsFloatingGlass(@Nullable View bar) {
        WeakReference<Glass> held = bar == null ? null : applied.get(bar);
        Glass glass = held == null ? null : held.get();
        return glass != null && glass.floating;
    }

    /** Paints a strip of the bar, or says false so the bar's own colour goes there. */
    interface StripPainter {
        boolean paint(Canvas canvas, float left, float top, float right, float bottom);
    }

    /**
     * What a docked pill shows round itself on Reels: the reel running on, blurred, while Blur the bars
     * around a reel has one ({@link ReelBlurBars#drawStrip}, #258). Swapped in tests.
     */
    static volatile StripPainter strip = ReelBlurBars::drawStrip;

    /** Paints over the bar's own colour round a docked pill. */
    interface BarPainter {
        void paint(Canvas canvas, View bar);
    }

    /**
     * What a docked pill shows over its bar's colour on Reels with no strip: the reel's ambient light
     * running on from its bottom edge ({@link AmbientLight#drawUnderPill}, #487). Swapped in tests.
     */
    static volatile BarPainter glow = AmbientLight::drawUnderPill;

    /** The room a floating pill makes under itself for the navigation bar: the height Instagram was answered 0 for. */
    static int navRoom(boolean floating) {
        return floating ? navTaken : 0;
    }

    /**
     * The bottom margin a Reels viewer gets under a floating pill whose slot over the navigation bar,
     * its lift included, is [slot] tall: the viewer stops where the slot starts, so the reel sits where
     * it did before it ran on behind the pill, and its seek bar stays clear of the pill and the gesture
     * handle (#221, #280). Past the slot it adds the navigation bar's height Instagram was answered 0
     * for, less any it was given through since and pads its screens by itself ({@link #navGiven}), so the
     * viewer's bottom edge, and its size, stay put whichever answer Instagram last had: with the keyboard
     * up, under a sheet, or with its bar hidden for a paused reel (#222).
     */
    static int reelsMargin(int slot) {
        return Math.max(0, slot) + navUnpadded();
    }

    /** The navigation bar's height Instagram was answered 0 for and doesn't pad its screens by itself. */
    static int navUnpadded() {
        return Math.max(0, navTaken - navGiven);
    }

    /** {@link #sheetRoom} for a pill that floats, 0 for one that doesn't. */
    static int sheetRoom(boolean floating) {
        return floating ? sheetRoom : 0;
    }

    /** The activity in front, or null: where FullScreenBars looks for the keyboard (#209). */
    @Nullable
    public static Activity activityInFront() {
        return front.get();
    }

    static void nowInFront(Activity activity) {
        front = new WeakReference<>(activity);
    }

    static void nowBehind(Activity activity) {
        if (front.get() == activity) front = new WeakReference<>(null);
    }

    /** Tests start with no activity in front and nothing taken from the navigation bar. */
    static void resetForTests() {
        front = new WeakReference<>(null);
        navTaken = 0;
        sheetRoom = 0;
        navGiven = 0;
        synchronized (GlassTabBar.class) {
            shapes.clear();
        }
        for (WeakReference<Glass> held : new java.util.ArrayList<>(applied.values())) {
            Glass glass = held.get();
            if (glass != null) glass.pill.cancelCatchUp();
        }
    }

    static void diagnose(String what, @Nullable Throwable failure) {
        if (DIAGNOSE) Log.w(TAG, what, failure);
    }

    /** Whether a colour is dark enough that a lighter tint reads against it. */
    public static boolean isDark(int color) {
        double luminance = 0.2126 * Color.red(color) + 0.7152 * Color.green(color) + 0.0722 * Color.blue(color);
        return luminance < 128;
    }

    static int blend(int from, int to, float share) {
        return Color.argb(255,
                Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * share),
                Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * share),
                Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * share));
    }

    /**
     * The pill's fill over the blur, or over the bar's colour when there is none, from that colour.
     * Dark glass is the bar's own dark at a little under half over the blur, as on the iPhone; light
     * glass is a frosted white. Without the blur there is nothing to see through, so the fill is more
     * solid and a dark one is lifted a little so the pill still shows against the bar.
     */
    static int tint(int base, boolean blurred) {
        return tint(base, blurred, 1f);
    }

    /** {@link #tint(int, boolean)} with the strength of the fill scaled by [scale], the opacity slider's share. */
    public static int tint(int base, boolean blurred, float scale) {
        boolean dark = isDark(base);
        if (blurred) return (base & 0x00ffffff) | (scaledAlpha(dark ? 0x70 : 0xa6, scale) << 24);
        int solid = dark ? blend(base, Color.WHITE, 0.10f) : base;
        return (solid & 0x00ffffff) | (scaledAlpha(0xe6, scale) << 24);
    }

    static int scaledAlpha(int alpha, float scale) {
        return Math.max(0, Math.min(255, Math.round(alpha * scale)));
    }

    /** The opacity slider as a share of the standard tint, read as the pill draws so a move shows at once (#391). */
    public static float opacityScale() {
        return Settings.GLASS_TAB_BAR_OPACITY.get() / 100f;
    }

    /** The shortest a compact pill is drawn, so the icons, the capsule round the selected one and badges fit. */
    static final int MIN_PILL_DP = 40;
    /** How much slimmer a compact pill is than the standard one, on each side. */
    static final int COMPACT_INSET_DP = 4;
    /** How much taller a tall bar is than the one Instagram laid out. */
    static final int TALL_EXTRA_DP = 8;
    /** A tall bar is never made taller than this, so the screens above it keep their room. */
    static final int MAX_BAR_DP = 72;

    /**
     * How far the pill is drawn in from the top and the bottom of the bar, beyond the gap: 0 unless the
     * height is compact, and then {@link #COMPACT_INSET_DP}, less if that would leave the pill shorter than
     * {@link #MIN_PILL_DP}. The bar and its tabs keep their size, so every touch target still fills the bar.
     */
    static int pillInsetPx(GlassHeight height, int barHeightPx, int gapPx, float density) {
        if (height != GlassHeight.COMPACT) return 0;
        int room = (barHeightPx - 2 * gapPx - Math.round(MIN_PILL_DP * density)) / 2;
        return Math.max(0, Math.min(Math.round(COMPACT_INSET_DP * density), room));
    }

    /**
     * The height the bar is given: the one Instagram laid out, or for a tall bar {@link #TALL_EXTRA_DP}
     * more, up to {@link #MAX_BAR_DP} (a bar already past that is left as it is). The tabs fill the bar, so
     * a taller bar only gives them more to tap.
     */
    static int barHeightPx(GlassHeight height, int originalPx, float density) {
        if (height != GlassHeight.TALL) return originalPx;
        int limit = Math.max(originalPx, Math.round(MAX_BAR_DP * density));
        return Math.min(originalPx + Math.round(TALL_EXTRA_DP * density), limit);
    }

    /**
     * The height a floating pill is sized from: Instagram's bar, but never more than {@link #BAR_BASE_MAX_DP}
     * (the bar Instagram floats itself is taller by its own float, which the pill makes for itself). A pill
     * that doesn't float keeps Instagram's height as it is.
     */
    static int barBasePx(int originalPx, boolean floating, float density) {
        if (!floating || originalPx <= 0) return originalPx;
        return Math.min(originalPx, Math.round(BAR_BASE_MAX_DP * density));
    }

    /**
     * The part of Instagram's own padding on one side that the glass builds on: all of it up to
     * {@link #PADDING_KEPT_DP}, and none of what's past that, which is Instagram's float or a padding
     * the glass put on the bar itself that came back as Instagram's.
     */
    static int paddingKeptPx(int originalPx, float density) {
        return originalPx > Math.round(PADDING_KEPT_DP * density) ? 0 : originalPx;
    }

    /**
     * How much higher a floating pill sits, with the bar that much taller so the pill and its tabs keep
     * their size: [lift]'s dp, or 0 for a pill that doesn't float or no choice read.
     */
    static int liftPx(GlassLift lift, boolean floating, float density) {
        return floating && lift != null ? Math.round(lift.dp * density) : 0;
    }

    /**
     * The corner radius of a shape [heightPx] tall with [corners] picked (#144): its dp, the highlight's when
     * [highlight], never past half the height, so a fully round pill has half circle ends. Standard with no
     * choice read.
     */
    static float cornerPx(GlassCorners corners, boolean highlight, float heightPx, float density) {
        GlassCorners pick = corners == null ? GlassCorners.STANDARD : corners;
        int dp = highlight ? pick.highlightDp : pick.dp;
        return Math.min(Math.round(dp * density), Math.max(0f, heightPx / 2f));
    }

    /** The selected tab's capsule: 16% of white on dark glass, 13% of black on light, which is the glass's colour x 0.87. */
    static int highlight(int base) {
        return isDark(base) ? 0x28ffffff : 0x21000000;
    }

    static int edge(int base) {
        return isDark(base) ? 0x33ffffff : 0x1f000000;
    }

    /** The sheen's colour at the pill's top edge, fading to clear at its bottom one: brighter over light glass. */
    public static int sheenTop(boolean dark) {
        return dark ? 0x22ffffff : 0x40ffffff;
    }

    /** Whether the glass tab bar is switched on and HushGram isn't paused. Home's see-through top bar takes its sheen then (#513). */
    public static boolean onNow() {
        return Utils.settingsReady() && Settings.GLASS_TAB_BAR.get() && !HushgramPause.isPaused();
    }

    /** Whether the glass tab bar's rim bends what's behind it now (#369, #391). Home's see-through top bar bends with it (#513). */
    public static boolean bendsNow() {
        return onNow() && Settings.GLASS_TAB_BAR_REFRACT.isAvailable() && Settings.GLASS_TAB_BAR_REFRACT.get();
    }

    /**
     * Splits [pill] for the liquid look (#65): Search's circle, as wide as the pill is tall, at the pill's left
     * end when [onLeft] (a right-to-left bar) or at its right end, and the rest, less [gap], for the other tabs.
     * Fills [holder] and [circle] and returns true. With no room beside the circle for two circles' width,
     * [holder] is the whole pill, [circle] is empty and it returns false.
     */
    static boolean splitOffSearch(RectF pill, float gap, boolean onLeft, RectF holder, RectF circle) {
        float size = pill.height();
        if (size <= 0f || pill.width() - size - gap < 2f * size) {
            holder.set(pill);
            circle.setEmpty();
            return false;
        }
        if (onLeft) {
            circle.set(pill.left, pill.top, pill.left + size, pill.bottom);
            holder.set(circle.right + gap, pill.top, pill.right, pill.bottom);
        } else {
            circle.set(pill.right - size, pill.top, pill.right, pill.bottom);
            holder.set(pill.left, pill.top, circle.left - gap, pill.bottom);
        }
        return true;
    }

    /**
     * The pill holding the tabs on its way to the compact row (#65), put in [into]: [holder] itself at [share]
     * 0, and at 1 a circle as wide as it is tall at its right end when [fromRight] (a right-to-left bar) or at
     * its left end.
     */
    static void shrunkHolder(RectF holder, boolean fromRight, float share, RectF into) {
        float size = Math.min(holder.height(), holder.width());
        float left = fromRight ? holder.right - size : holder.left;
        into.set(holder.left + (left - holder.left) * share, holder.top,
                holder.right + (left + size - holder.right) * share, holder.bottom);
    }

    /** The middle of the [index]th of [count] tabs spread evenly from [from] to [to]. */
    static float slotMiddle(float from, float to, int count, int index) {
        return from + (to - from) * (index + 0.5f) / count;
    }

    /**
     * How far the pill is kept clear of each side: 5% of the width, at least 16dp, and enough on a
     * wide screen that the pill is no wider than {@link #MAX_PILL_DP}.
     */
    static int outerPx(int widthPx, float density) {
        int minimum = Math.round(MIN_SIDE_DP * density);
        int byShare = Math.round(widthPx * SIDE_SHARE);
        int byWidth = Math.round((widthPx - MAX_PILL_DP * density) / 2f);
        return Math.max(minimum, Math.max(byShare, byWidth));
    }

    /** Brings back every bar a scroll has hidden: the screen is going to the background. */
    static void restoreAll() {
        try {
            for (WeakReference<Glass> held : new java.util.ArrayList<>(applied.values())) {
                Glass glass = held.get();
                if (glass != null) glass.restoreScrolling();
            }
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, "restore", failure);
        }
        PlainScrollHide.restoreAll();
    }

    /**
     * Lets go of every bar [activity] restyled, as it's destroyed: its listeners come off, a backdrop
     * catch-up still waiting is dropped and the recorded backdrop is discarded. A bar that only came
     * off its window for a while isn't touched here, so it keeps its glass when it comes back.
     */
    static void forget(Activity activity) {
        try {
            for (Map.Entry<View, WeakReference<Glass>> entry : new java.util.ArrayList<>(applied.entrySet())) {
                View bar = entry.getKey();
                WeakReference<Glass> held = entry.getValue();
                if (bar == null || !ownedBy(bar, activity)) continue;
                applied.remove(bar);
                Glass glass = held == null ? null : held.get();
                if (glass != null) glass.dispose();
            }
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, "forget", failure);
        }
    }

    /** Whether [view] belongs to [activity]: made with its context, or in its window. */
    static boolean ownedBy(View view, Activity activity) {
        Context context = view.getContext();
        while (context != null) {
            if (context == activity) return true;
            if (!(context instanceof ContextWrapper)) break;
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == context) break;
            context = base;
        }
        Window window = activity.getWindow();
        View decor = window == null ? null : window.peekDecorView();
        return decor != null && view.getRootView() == decor;
    }

    /**
     * Whether [bar] lies wholly to one side of its window, as when Instagram moves its main screens, the bar
     * with them, aside for the story camera (#646). It still counts as shown then, but isn't on the screen.
     */
    static boolean besideTheWindow(View bar) {
        int width = bar.getRootView().getWidth();
        if (width <= 0 || bar.getWidth() <= 0) return false;
        int[] at = new int[2];
        bar.getLocationInWindow(at);
        return at[0] >= width || at[0] + bar.getWidth() <= 0;
    }

    static final class Watcher implements Application.ActivityLifecycleCallbacks {
        @Override public void onActivityResumed(@NonNull Activity activity) {
            nowInFront(activity);
            apply(activity);
            // Ahead of the activity's screens, which read the navigation bar's height as they resume (#196).
            if (floatingBarResuming(activity)) FullScreenBars.takeNavBarHeight();
        }

        @Override public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) { }
        @Override public void onActivityStarted(@NonNull Activity activity) { }
        @Override public void onActivityPaused(@NonNull Activity activity) {
            nowBehind(activity);
            restoreAll();
            // A chat opening in its own activity reads the navigation bar's height before its window asks (#196).
            FullScreenBars.giveBackBarHeights();
        }
        @Override public void onActivityStopped(@NonNull Activity activity) { }
        @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle state) { }
        @Override public void onActivityDestroyed(@NonNull Activity activity) {
            forget(activity);
        }
    }

    /** One restyled bar. */
    /**
     * When the bar last searched for its shadow or content view and missed, and how many redraws the
     * misses since both were last found have asked for.
     */
    static final class Misses {
        private long missedAt = Long.MIN_VALUE / 2;
        private int redraws;

        /** Whether it's been [RESEARCH_MS] since the last miss. */
        boolean lookAgain(long now) {
            return now - missedAt >= RESEARCH_MS;
        }

        /**
         * Notes a draw's look: [missed] when a search found nothing, [bothKnown] when both views are
         * held. True when the bar should draw again after [RESEARCH_MS] to look once more.
         */
        boolean looked(long now, boolean missed, boolean bothKnown) {
            if (missed) {
                missedAt = now;
                if (redraws >= MISS_REDRAWS) return false;
                redraws++;
                return true;
            }
            if (bothKnown) redraws = 0;
            return false;
        }
    }

    private static final class Glass implements ViewTreeObserver.OnPreDrawListener,
            View.OnAttachStateChangeListener, GlassTabSlide.Host, GlassScrollHide.Shrinker {
        private final ViewGroup bar;
        private final float density;
        private final boolean blurWanted;
        private final boolean haptics;
        private final HapticStyle hapticStyle;
        private final GlassHeight height;
        /** How round the pill and its highlight are, outside the liquid look (#144). */
        private final GlassCorners corners;
        /** How much higher the pill sits, in pixels, by the lift chosen. */
        private final int lift;
        /**
         * The room under the pill, as of the last frame: the lift, plus the navigation bar's height while
         * Instagram is answered 0 for it, so the pill stays above the gesture handle (#144).
         */
        private int room;
        /**
         * Whether Instagram was last asked for its insets with this pill floating and shown in front, or
         * null when it's to be asked again. Instagram only reads the navigation bar's height when the
         * window's insets go round, so a pill that shows or hides has them sent round again.
         */
        @Nullable private Boolean insetsShown;
        /** Instagram's bottom sheet holder in the bar's window, as last found, and when it was last looked for. */
        private WeakReference<View> sheetHolder = new WeakReference<>(null);
        private long sheetLookedAt = -SHEET_LOOK_MS;
        /** The bottom margin {@link #liftSheets} gave the sheet holder and each of its neighbours. */
        private final WeakHashMap<View, Integer> sheetLifts = new WeakHashMap<>();
        /** Instagram's story viewer (#224) and open chat (#632) in the bar's window, as last found. */
        private final ShownOnTop story = new ShownOnTop(STORY_ROOT);
        private final ShownOnTop chat = new ShownOnTop(CHAT_ROOT);
        /** Whether this hid the bar over a story or a chat, so this shows it again, and only then (#224). */
        private boolean steppedAside;
        /**
         * Hides the bar while a list scrolls down, with that switch on, and on Reels after the wait picked
         * for it (#170). Null with the switch off and the wait on Never.
         */
        @Nullable private final GlassScrollHide scrollHide;
        /**
         * Carries the capsule along with a finger slid across the pill, with that switch on (#136), and hands a
         * drag on a reel's seek bar strip to the strip either way (#526).
         */
        private final GlassTabSlide slide;
        /** The window the slide watches once a reel's strip turns up, kept while Slide across the tabs is off. */
        @Nullable private WeakReference<Window> stripWindow;
        private boolean stripWatched;
        /** Where a sliding finger holds the capsule's middle, in the bar's pixels, or NaN while none does. */
        private float dragX = Float.NaN;
        /** Where the slide under way began, in the bar's pixels, or NaN while there is none: the glass leans from here. */
        private float dragFrom = Float.NaN;
        /** Where a finger is down on the pill, in the bar's own pixels, and whether one is: the glass lights up under it. */
        private float touchX, touchY;
        private boolean touching;
        /**
         * A tapped tab that opens once the capsule has glided to it, and what opens it (Switch after the glide), and the tab
         * the capsule stays on until Instagram marks it selected, and until when, on the uptime clock.
         */
        @Nullable private View glideTab;
        @Nullable private Runnable glideOpen;
        @Nullable private View stayTab;
        private long stayUntil;
        private final Runnable glideLate = this::openGlide;
        /**
         * The colour the glass had before it changed shade, and when it began to fade into [base] on the frame clock,
         * 0 when it isn't changing. The glass goes from light to dark and back over {@link #SHADE_FADE_MS}, not at once.
         */
        private int fromBase;
        private long fadeAt;
        private final RectF touchArea = new RectF();
        /** Whether this slide has had its tick: one tick for a change of tab, however many tabs the capsule crosses. */
        private boolean tickedThisSlide;
        private final boolean floating;
        private final PillDrawable pill = new PillDrawable();
        private int base;
        /** How the blur's recordings have gone lately, so one that fails is tried again ({@link BlurTries}, #262). */
        private final BlurTries tries = new BlurTries();
        /** The padding Instagram gave the bar, and what this last put on it, to tell their changes from ours. */
        private int originalLeft, originalRight, originalTop, originalBottom;
        private int lastLeft = -1, lastRight = -1, lastTop = -1, lastBottom = -1;
        /** The height this last gave the bar. */
        private int lastHeight = -1;
        /** How far each side of the pill is kept clear, as of the last layout. */
        private int outer;
        /** The bottom margin Instagram gave the content, as first seen, to tell its changes from ours. */
        private int contentMargin = -1;
        /** The height Instagram gave the bar, before this changed it: what it sizes the screens above it by. */
        private int originalBarHeight = -1;
        /** The tab that was selected as of the last frame, to notice a change the bar's own drawing can't see. */
        @Nullable private WeakReference<View> lastSelected;
        /** The line above the bar and the screens' container, found once: looking them up costs a walk of the whole screen. */
        @Nullable private WeakReference<View> shadowRef;
        @Nullable private WeakReference<View> contentRef;
        /** When the shadow or the content was last missed, so a miss isn't repeated every frame. */
        private final Misses misses = new Misses();
        /** The Reels viewers given a margin under a floating pill, with the margin each was given. */
        private final WeakHashMap<View, Integer> lifted = new WeakHashMap<>();
        /** Instagram's touch strip for the seek bar, found once: Instagram keeps one and moves it between reels. */
        @Nullable private WeakReference<View> stripRef;
        private long reelsLookedAt = Long.MIN_VALUE / 2;
        /** Whether the debug line about a bigger bar than Instagram's usual one was written for this bar. */
        private boolean fatBarSaid;
        /** How many looks in a row saw a band over the pill ({@link #closeTheBand}). */
        private int bandLooks;
        /** The margin the last look gave the Reels viewers, or -1 before the first. */
        private int reelsWanted = -1;
        /** Whether the last look kept the pill's slot under the Reels viewers ({@link #reelsKeepTheSlot}). */
        private boolean reelsKept;
        /** Whether the last look had the reels run behind the pill ({@link #reelsRunBehind}, #372). */
        private boolean reelsBehind;
        /** The pill's slot at the last look ({@link #reelsMargin}). */
        private int reelsSlot;
        /** Where {@link #navUnder} reads a viewer's place in its window. */
        private final int[] viewerAt = new int[2];
        /** Every Reels viewer the last look met. */
        private final java.util.Set<View> viewers = java.util.Collections.newSetFromMap(new WeakHashMap<>());
        /** The views raised over a reel to clear the pill (#221), each with the translation it was given. */
        private final WeakHashMap<View, Float> raised = new WeakHashMap<>();
        /** The bands whose content is scrolled up over a reel to clear the pill, each with the scroll it was given. */
        private final WeakHashMap<View, Integer> scrolled = new WeakHashMap<>();
        /** The view to raise for each caption or seek bar, found once per view Instagram mounts. */
        private final WeakHashMap<View, View> bands = new WeakHashMap<>();
        /** The footers laid over a reel's bottom (#260), each with the top margin it was given. */
        private final WeakHashMap<View, Integer> overlapped = new WeakHashMap<>();
        private final java.util.ArrayList<View> anchors = new java.util.ArrayList<>();
        private final java.util.ArrayList<View> footerViews = new java.util.ArrayList<>();
        private final java.util.Set<View> raisedNow = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        /** Whether a footer's margin changed in this frame's look, so the frame is laid out again before it's drawn. */
        private boolean footerMoved;
        private long footerRedrawAt = Long.MIN_VALUE / 2;
        /** Whether a Reels viewer's margin changed in this frame's look, so the frame is laid out again before it's drawn. */
        private boolean reelsMoved;
        /**
         * Whether this frame's look gave the bar a new height or new padding, so the frame is laid out again before it's
         * drawn. Instagram puts its own back as a screen opens, and a frame drawn before the bar is laid out by ours
         * shows the pill and the tabs where neither is meant to be.
         */
        private boolean barReshaped;
        /** When a frame was last held back for a layout ({@link #HOLD_BACK_MS}). */
        private long heldBackAt = Long.MIN_VALUE / 2;
        /**
         * Puts back a raised view's translation and scroll as it comes off the window: Instagram mounts
         * the same views again elsewhere, and one would carry the lift there.
         */
        private final View.OnAttachStateChangeListener putBack = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(@NonNull View view) {
            }

            @Override public void onViewDetachedFromWindow(@NonNull View view) {
                lower(view);
            }
        };
        private final Rect reelsRect = new Rect();
        /** The liquid look (#65): a round pill and highlight, Search in a circle of its own, and the compact row on a scroll. */
        private final boolean liquid;
        /** Whether the pill's rim bends what's behind it (#369), the liquid pill's or the standard one's (#391). */
        private final boolean refract;
        /** How far the liquid bar has shrunk to its compact row: 0 is the whole bar, 1 the tab you're on and Search. */
        private float compact;
        @Nullable private ValueAnimator compacting;
        /** Whether the standard pill shrinks as a list scrolls down (#638): the look off and the switch on as the bar was built. */
        private final boolean scales;
        /** The standard pill's shrink as a list scrolls down (#638), on its way to {@link #SHRUNK_SCALE} or back. */
        @Nullable private ValueAnimator scaling;
        private final RectF scaleArea = new RectF();
        /** The translation and alpha the liquid look gave each tab, and the tabs it put out of a touch's reach, so only what it did is undone. */
        /** The badge backgrounds whose ring this bar has made clear. */
        private final java.util.Set<Drawable> rings = java.util.Collections.newSetFromMap(new WeakHashMap<>());
        private final WeakHashMap<View, Float> shifted = new WeakHashMap<>();
        /** The translation down the liquid look gave each tab to put its icon in the pill's middle, so only that is undone. */
        private final WeakHashMap<View, Float> dropped = new WeakHashMap<>();
        private final WeakHashMap<View, Float> faded = new WeakHashMap<>();
        private final WeakHashMap<View, Boolean> tucked = new WeakHashMap<>();
        /** Where the liquid look puts the tabs, in the bar's pixels, as of the last frame: the pill holding them and Search's circle, empty without one. */
        private final RectF holder = new RectF();
        private final RectF circle = new RectF();
        private final RectF whole = new RectF();
        private final java.util.ArrayList<View> order = new java.util.ArrayList<>();
        private boolean countedApart;
        /** The ColorOS 17 look, in place of the liquid one ({@link CouiBar}): read as the bar is built. */
        private final boolean coui;
        @Nullable private final CouiBar couiBar;
        @Nullable private final CouiMotion couiMotion;
        /** The tabs the ColorOS look moved or scaled, and the icons it dimmed or marked, so only what it did is undone. */
        private final java.util.Set<View> couiMoved = java.util.Collections.newSetFromMap(new WeakHashMap<>());
        private final java.util.Set<ImageView> couiDimmed = java.util.Collections.newSetFromMap(new WeakHashMap<>());
        private final java.util.Set<ImageView> couiMarked = java.util.Collections.newSetFromMap(new WeakHashMap<>());
        private final java.util.ArrayList<View> couiOrder = new java.util.ArrayList<>();
        private final RectF couiArea = new RectF();
        /** The tab a sliding finger is over, or null. */
        @Nullable private View couiHover;
        /** The bar's parent, let draw past its children's bounds for the ColorOS pill, and whether it clipped before. */
        @Nullable private ViewGroup unclipped;
        private boolean unclippedBefore;

        Glass(ViewGroup bar) {
            this.bar = bar;
            this.density = bar.getResources().getDisplayMetrics().density;
            this.blurWanted = Settings.GLASS_TAB_BAR_BLUR.get() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
            this.floating = Settings.GLASS_TAB_BAR_FLOAT.get();
            this.haptics = Settings.GLASS_TAB_BAR_HAPTICS.get();
            this.hapticStyle = Settings.GLASS_TAB_BAR_HAPTIC_STYLE.get();
            this.height = Settings.GLASS_TAB_BAR_HEIGHT.get();
            this.corners = Settings.GLASS_TAB_BAR_CORNERS.get();
            this.lift = liftPx(Settings.GLASS_TAB_BAR_LIFT.get(), floating, density);
            this.room = lift;
            this.coui = Settings.GLASS_TAB_BAR_COUI.get();
            this.liquid = !coui && Settings.GLASS_TAB_BAR_LIQUID.get();
            this.refract = !coui && Settings.GLASS_TAB_BAR_REFRACT.get();
            boolean hideOnScroll = Settings.GLASS_TAB_BAR_HIDE_ON_SCROLL.get();
            // The liquid look shrinks the bar as a list scrolls down, unless a scroll is to take it away altogether
            // or the pill is to keep its full size (#256). Without the look, the pill only shrinks when asked to (#638).
            boolean shrinkOnScroll = !coui && !hideOnScroll && (liquid
                    ? !Settings.GLASS_TAB_BAR_KEEP_SIZE.get() : Settings.GLASS_TAB_BAR_SHRINK_ON_SCROLL.get());
            this.scales = shrinkOnScroll && !(liquid && compactRowOnScroll);
            GlassReelsHide hideOnReels = Settings.GLASS_TAB_BAR_REELS_HIDE.get();
            long reelsMillis = hideOnReels == null ? 0L : hideOnReels.millis;
            this.scrollHide = hideOnScroll || shrinkOnScroll || reelsMillis > 0
                    ? new GlassScrollHide(bar, () -> !HushgramPause.isPaused(), hideOnScroll || shrinkOnScroll, reelsMillis,
                            shrinkOnScroll ? this : null) : null;
            // Sliding across the tabs is part of how ColorOS's bar moves.
            this.slide = new GlassTabSlide(bar, this, () -> !HushgramPause.isPaused(),
                    coui || Settings.GLASS_TAB_BAR_SLIDE.get());
            this.couiBar = coui ? new CouiBar(bar, density) : null;
            this.couiMotion = coui ? new CouiMotion(bar, density, this::couiFrame) : null;
            this.base = baseColor(bar.getBackground());
            this.fromBase = base;
            this.originalLeft = bar.getPaddingLeft();
            this.originalRight = bar.getPaddingRight();
            this.originalTop = bar.getPaddingTop();
            this.originalBottom = bar.getPaddingBottom();
            // A side already padded by a glass before is not what Instagram made: start from what Instagram gave it.
            boolean shapedBefore = false;
            Shape leftBefore = givenPadding(LEFT, originalLeft);
            if (leftBefore != null) {
                originalLeft = leftBefore.originalPadding[LEFT];
                lastLeft = bar.getPaddingLeft();
                shapedBefore = true;
            }
            Shape topBefore = givenPadding(TOP, originalTop);
            if (topBefore != null) {
                originalTop = topBefore.originalPadding[TOP];
                lastTop = bar.getPaddingTop();
                shapedBefore = true;
            }
            Shape rightBefore = givenPadding(RIGHT, originalRight);
            if (rightBefore != null) {
                originalRight = rightBefore.originalPadding[RIGHT];
                lastRight = bar.getPaddingRight();
                shapedBefore = true;
            }
            Shape bottomBefore = givenPadding(BOTTOM, originalBottom);
            if (bottomBefore != null) {
                originalBottom = bottomBefore.originalPadding[BOTTOM];
                lastBottom = bar.getPaddingBottom();
                shapedBefore = true;
            }
            ViewGroup.LayoutParams firstParams = bar.getLayoutParams();
            Shape tallBefore = firstParams == null || firstParams.height <= 0 ? null : givenHeight(firstParams.height);
            if (tallBefore != null) {
                originalBarHeight = tallBefore.originalHeight;
                shapedBefore = true;
            }
            if (shapedBefore) HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_SHAPE_KEPT);
            diagnose("glass on: blurWanted=" + blurWanted + " floating=" + floating + " base="
                    + Integer.toHexString(base) + " height=" + bar.getLayoutParams().height
                    + " density=" + density + " sdk=" + Build.VERSION.SDK_INT + " coui=" + coui, null);
            if (bar instanceof LinearLayout) ((LinearLayout) bar).setGravity(Gravity.CENTER_VERTICAL);
            bar.setClipChildren(false);
            // The ColorOS look moves the tabs with the pill, into the bar's padding too.
            if (coui) bar.setClipToPadding(false);
            keep();
            bar.setBackground(pill);
            pill.attachLayer();
            bar.addOnAttachStateChangeListener(this);
            if (bar.isAttachedToWindow()) bar.getViewTreeObserver().addOnPreDrawListener(this);
        }

        private int dp(int value) {
            return Math.round(value * density);
        }

        void watchScrolling(Window window) {
            if (scrollHide == null) return;
            try {
                GlassScrollHide.install(window, scrollHide);
                HookStatus.counted(FamilyNames.GLASS_TAB_BAR, "scroll hide watching");
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.GLASS_TAB_BAR, "scroll hide", failure);
            }
        }

        void restoreScrolling() {
            if (scrollHide != null) scrollHide.restoreNow();
        }

        /**
         * With Slide across the tabs on, [window]'s touches go through the slide from now on. With it off, only
         * once a reel's seek bar strip turns up ({@link #watchTheStrip}), so a screen without one stays as it was.
         */
        void watchSlides(Window window) {
            stripWindow = new WeakReference<>(window);
            try {
                // The window's touches go through the slide even with Slide across the tabs off: it lights the glass
                // under a finger, and passes every touch on that isn't a slide, or a drag on a reel's seek bar strip.
                GlassTabSlide.install(window, slide);
                stripWatched = true;
                HookStatus.counted(FamilyNames.GLASS_TAB_BAR, GlassTabSlide.COUNT_WATCHING);
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.GLASS_TAB_BAR, "tab slide", failure);
            }
        }

        /** Has the window's touches go through the slide once a reel's strip shows, with Slide across the tabs off (#526). */
        private void watchTheStrip() {
            if (stripWatched || slide.slides()) return;
            Window window = stripWindow == null ? null : stripWindow.get();
            if (window == null) return;
            stripWatched = true;
            try {
                GlassTabSlide.install(window, slide);
                HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_STRIP_WATCHED);
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.GLASS_TAB_BAR, "seek bar strip", failure);
            }
        }

        @Override public boolean onPill(float x, float y) {
            // The compact row has no tabs to slide across, and a drag on a reel's seek bar strip is the seek bar's.
            // A shrunk standard pill's tabs aren't where the unscaled bounds say until it's full size again.
            return compact <= 0f && scaling == null && bar.getScaleX() == pill.leanScale && bar.getScaleY() == pill.leanScaleY && pill.pillBounds(touchArea) && touchArea.contains(x, y) && stripAt(x, y) == null;
        }

        @Override public float local(float x) {
            return pill.localX(x);
        }

        @Nullable
        @Override public View stripAt(float x, float y) {
            View strip = stripRef == null ? null : stripRef.get();
            return onTheStrip(strip, bar, x, y) ? strip : null;
        }

        /**
         * Shrinks the liquid bar to its compact row as a list scrolls down, or grows it back (#65), sliding over
         * {@link #COMPACT_MS} unless [now] or the phone's animations are off. It won't shrink while paused, with no
         * tab marked selected or with Search selected, which has no tab to shrink to. Without the look it scales the
         * standard pill instead, and only when that was asked for (#638).
         */
        @Override public boolean shrink(boolean on, boolean now) {
            if (!liquid || !compactRowOnScroll) return scale(on, now);
            if (on) {
                if (!liquidNow()) return false;
                View selected = selectedTab();
                if (selected == null || (searchInOwnCircle && selected == searchTab())) return false;
            }
            float target = on ? 1f : 0f;
            ValueAnimator running = compacting;
            compacting = null;
            if (running != null) running.cancel();
            if (now || !animationsOn() || compact == target) {
                compact = target;
                bar.invalidate();
                return true;
            }
            ValueAnimator animator = ValueAnimator.ofFloat(compact, target);
            animator.setDuration(COMPACT_MS);
            animator.setInterpolator(new DecelerateInterpolator());
            animator.addUpdateListener(step -> {
                compact = (float) step.getAnimatedValue();
                bar.invalidate();
            });
            compacting = animator;
            animator.start();
            return true;
        }

        /**
         * The standard pill's shrink (#638): the whole bar scales down to {@link #SHRUNK_SCALE} toward the pill's
         * bottom edge as a list scrolls down, or back to full size, over {@link #COMPACT_MS} unless [now] or the
         * phone's animations are off. Every tab stays, smaller. It won't shrink with the switch off or while paused.
         */
        private boolean scale(boolean on, boolean now) {
            if (on && (!scales || HushgramPause.isPaused())) return false;
            float target = on ? (liquid ? LIQUID_SHRUNK_SCALE : SHRUNK_SCALE) : 1f;
            ValueAnimator running = scaling;
            scaling = null;
            if (running != null) running.cancel();
            if (pill.pillBounds(scaleArea)) {
                bar.setPivotX(scaleArea.centerX());
                bar.setPivotY(scaleArea.bottom);
            } else {
                bar.setPivotX(bar.getWidth() / 2f);
                bar.setPivotY(bar.getHeight());
            }
            if (now || !animationsOn() || bar.getScaleX() == target) {
                scaleTo(target);
                return true;
            }
            ValueAnimator animator = ValueAnimator.ofFloat(bar.getScaleX(), target);
            animator.setDuration(COMPACT_MS);
            animator.setInterpolator(new DecelerateInterpolator());
            animator.addUpdateListener(step -> scaleTo((float) step.getAnimatedValue()));
            animator.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator done) {
                    if (scaling == done) scaling = null;
                }
            });
            scaling = animator;
            animator.start();
            return true;
        }

        private void scaleTo(float scale) {
            bar.setScaleX(scale);
            bar.setScaleY(scale);
        }

        /** Whether the liquid look shows right now: switched on, and HushGram not paused. */
        private boolean liquidNow() {
            return liquid && !HushgramPause.isPaused();
        }

        /** Instagram's Search tab among the bar's children while it shows, or null. */
        @Nullable
        private View searchTab() {
            int search = id(bar.getContext(), SEARCH_TAB);
            if (search == 0) return null;
            for (int i = 0; i < bar.getChildCount(); i++) {
                View child = bar.getChildAt(i);
                if (child.getId() == search) return child.getVisibility() == View.VISIBLE ? child : null;
            }
            return null;
        }

        /**
         * Works out the liquid look's shapes for the pill [pillArea] into {@link #holder} and {@link #circle}:
         * with {@link #searchInOwnCircle} on, Search's circle beside the pill holding the other tabs when [search]
         * shows and there's room, or else the whole pill holding every tab. Says whether Search got its circle.
         */
        private boolean liquidShapes(RectF pillArea, @Nullable View search) {
            boolean rtl = bar.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            if (searchInOwnCircle && search != null
                    && splitOffSearch(pillArea, dp(SEARCH_GAP_DP), rtl, holder, circle)) return true;
            holder.set(pillArea);
            circle.setEmpty();
            return false;
        }

        /**
         * Puts the tabs where the liquid look draws them (#65), by their translation only, so nothing is laid
         * out again: Search in its circle and the other tabs spread across the pill beside it. On the way to
         * the compact row the tab you're on slides into a circle at the pill's start while the others fade, and
         * once there they're put out of a touch's reach. With the look off or HushGram paused, whatever this
         * moved goes back.
         */
        private void arrangeTabs() {
            if (coui) {
                couiTabs();
                return;
            }
            if (!liquidNow() || !pill.pillBounds(whole)) {
                if (!shifted.isEmpty() || !faded.isEmpty() || !tucked.isEmpty() || !dropped.isEmpty()) putTabsBack();
                return;
            }
            View search = searchTab();
            boolean apart = liquidShapes(whole, search);
            if (apart && !countedApart) {
                countedApart = true;
                HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_SEARCH_APART);
            }
            boolean rtl = bar.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            View selected = selectedTab();
            order.clear();
            for (int i = 0; i < bar.getChildCount(); i++) {
                View tab = bar.getChildAt(i);
                if (apart && tab == search) continue;
                if (tab.getVisibility() == View.VISIBLE || tucked.containsKey(tab)) order.add(tab);
            }
            java.util.Collections.sort(order, (one, other) -> Integer.compare(one.getLeft(), other.getLeft()));
            float inner = dp(INNER_DP);
            float from = apart && rtl ? holder.left + inner : bar.getPaddingLeft();
            float to = apart && !rtl ? holder.right - inner : bar.getWidth() - bar.getPaddingRight();
            float size = Math.min(holder.height(), holder.width());
            float start = rtl ? holder.right - size / 2f : holder.left + size / 2f;
            for (int k = 0; k < order.size(); k++) {
                View tab = order.get(k);
                float middle = (tab.getLeft() + tab.getRight()) / 2f;
                float wanted = apart ? slotMiddle(from, to, order.size(), k) : middle;
                float alpha = 1f;
                boolean tuck = false;
                if (compact > 0f) {
                    if (tab == selected) {
                        wanted += (start - wanted) * compact;
                    } else {
                        alpha = 1f - compact;
                        tuck = compact >= 1f;
                    }
                }
                place(tab, wanted - middle, alpha, tuck);
                fitIcon(tab, whole.centerY());
            }
            if (apart) {
                place(search, circle.centerX() - (search.getLeft() + search.getRight()) / 2f, 1f, false);
                fitIcon(search, whole.centerY());
            }
            order.clear();
        }

        /**
         * Moves [tab] up or down to put its icon in the middle of the pill, at [middle]. Instagram's own bar can lay an
         * icon out lower in its tab than the middle (the bar it floats itself puts more room over a tab's icon than
         * under it), and the tab fills the pill, so the icon sat below the pill's middle. The icon is measured as it is
         * laid out, wherever that puts it, rather than worked out from the bar's padding.
         */
        private void fitIcon(View tab, float middle) {
            float fit = iconFit(middle, tab.getTop(), iconMiddle(tab), density);
            Float had = dropped.get(tab);
            if (fit == 0f) {
                if (had != null) {
                    dropped.remove(tab);
                    if (tab.getTranslationY() == had) tab.setTranslationY(0f);
                }
                return;
            }
            if (tab.getTranslationY() != fit) tab.setTranslationY(fit);
            dropped.put(tab, fit);
        }

        /** Gives [tab] the liquid look's [shift] and [alpha], and takes it out of a touch's reach when [tuck]. */
        private void place(View tab, float shift, float alpha, boolean tuck) {
            float x = Math.round(shift);
            if (tab.getTranslationX() != x) tab.setTranslationX(x);
            if (x == 0f) shifted.remove(tab);
            else shifted.put(tab, x);
            if (tab.getAlpha() != alpha) tab.setAlpha(alpha);
            if (alpha >= 1f) faded.remove(tab);
            else faded.put(tab, alpha);
            if (tuck) {
                if (tab.getVisibility() == View.VISIBLE) {
                    tab.setVisibility(View.INVISIBLE);
                    tucked.put(tab, Boolean.TRUE);
                }
            } else if (tucked.remove(tab) != null && tab.getVisibility() == View.INVISIBLE) {
                tab.setVisibility(View.VISIBLE);
            }
        }

        /** Undoes what the liquid look did to the tabs, wherever nothing else changed it since. */
        private void putTabsBack() {
            for (Map.Entry<View, Float> entry : new java.util.ArrayList<>(shifted.entrySet())) {
                View tab = entry.getKey();
                if (tab != null && tab.getTranslationX() == entry.getValue()) tab.setTranslationX(0f);
            }
            shifted.clear();
            for (Map.Entry<View, Float> entry : new java.util.ArrayList<>(dropped.entrySet())) {
                View tab = entry.getKey();
                if (tab != null && tab.getTranslationY() == entry.getValue()) tab.setTranslationY(0f);
            }
            dropped.clear();
            for (Map.Entry<View, Float> entry : new java.util.ArrayList<>(faded.entrySet())) {
                View tab = entry.getKey();
                if (tab != null && tab.getAlpha() == entry.getValue()) tab.setAlpha(1f);
            }
            faded.clear();
            for (View tab : new java.util.ArrayList<>(tucked.keySet())) {
                if (tab != null && tab.getVisibility() == View.INVISIBLE) tab.setVisibility(View.VISIBLE);
            }
            tucked.clear();
        }

        /** Whether the ColorOS look shows right now: switched on, and HushGram not paused. */
        private boolean couiNow() {
            return coui && !HushgramPause.isPaused();
        }

        /** The bar's height above the room under it: the ColorOS bar's 56 dp, or what the height setting gives. */
        private int pillSlot() {
            return coui ? dp(CouiBar.HEIGHT_DP) + 2 * gap()
                    : barHeightPx(height, barBasePx(originalBarHeight, floating, density), density);
        }

        /** The room kept under the pill: the lift setting's, and for the ColorOS bar at least its own 8 dp. */
        private int underRoom() {
            return coui ? Math.max(lift, dp(CouiBar.GAP_DP) - gap()) : lift;
        }

        private int shownTabs() {
            int shown = 0;
            for (int i = 0; i < bar.getChildCount(); i++) {
                if (bar.getChildAt(i).getVisibility() == View.VISIBLE) shown++;
            }
            return shown;
        }

        /** Lets the ColorOS pill draw past the bar's bounds as a finger moves it. */
        private void letPast(ViewGroup parent) {
            if (unclipped == parent) return;
            if (unclipped != null) unclipped.setClipChildren(unclippedBefore);
            unclipped = parent;
            unclippedBefore = parent.getClipChildren();
            parent.setClipChildren(false);
        }

        /**
         * Puts the tabs where the ColorOS bar has them, each icon in the middle of the pill and lit as ColorOS lights it
         * (strong on the tab you're on, which a finger sliding over another tab moves to that one), and carries them
         * with the pill as a finger moves it. With HushGram paused, whatever this did goes back.
         */
        private void couiTabs() {
            if (!couiNow() || couiMotion == null || !pill.pillBounds(couiArea)) {
                putCouiBack();
                return;
            }
            couiOrder.clear();
            for (int i = 0; i < bar.getChildCount(); i++) {
                View tab = bar.getChildAt(i);
                if (tab.getVisibility() == View.VISIBLE) couiOrder.add(tab);
            }
            int count = couiOrder.size();
            if (count == 0) return;
            java.util.Collections.sort(couiOrder, (one, other) -> Integer.compare(one.getLeft(), other.getLeft()));
            float padding = dp(CouiBar.PADDING_DP);
            // Items 8 dp apart, closer on a narrow screen, so none gets narrower than 48 dp.
            float space = count == 1 ? 0f : Math.max(0f, Math.min(dp(CouiBar.SPACE_DP),
                    (couiArea.width() - 2 * padding - count * dp(CouiBar.MIN_ITEM_DP)) / (count - 1)));
            float item = (couiArea.width() - 2 * padding - (count - 1) * space) / count;
            float middleX = couiArea.centerX(), middleY = couiArea.centerY();
            View lit = litTab();
            boolean marking = lit != null && !lit.isSelected();
            CouiMotion moving = couiMotion;
            for (int k = 0; k < count; k++) {
                View tab = couiOrder.get(k);
                float slot = couiArea.left + padding + item / 2f + k * (item + space);
                float homeX = slot - (tab.getLeft() + tab.getRight()) / 2f;
                float homeY = iconFit(middleY, tab.getTop(), iconMiddle(tab), density);
                float down = (tab.getTop() + tab.getBottom()) / 2f + homeY;
                couiPlace(tab, homeX + moving.tx + (slot - middleX) * (moving.sx - 1f),
                        homeY + moving.ty + (down - middleY) * (moving.sy - 1f), moving.sx, moving.sy);
                couiIcon(tab, tab == lit, marking);
            }
            couiOrder.clear();
        }

        private void couiPlace(View tab, float x, float y, float sx, float sy) {
            if (tab.getTranslationX() != x) tab.setTranslationX(x);
            if (tab.getTranslationY() != y) tab.setTranslationY(y);
            if (tab.getScaleX() != sx) tab.setScaleX(sx);
            if (tab.getScaleY() != sy) tab.setScaleY(sy);
            couiMoved.add(tab);
        }

        /** Gives [tab]'s icon its strength, and while a finger is over another tab, its filled or outline picture. */
        private void couiIcon(View tab, boolean on, boolean marking) {
            int id = id(tab.getContext(), TabIcons.ICON);
            View found = id == 0 ? null : tab.findViewById(id);
            if (!(found instanceof ImageView)) return;
            ImageView icon = (ImageView) found;
            int alpha = on ? CouiBar.ON_ALPHA : CouiBar.OFF_ALPHA;
            if (icon.getImageAlpha() != alpha) icon.setImageAlpha(alpha);
            couiDimmed.add(icon);
            // Marking the icon alone leaves the tab itself as Instagram has it.
            if (icon == tab) return;
            if (marking) {
                if (icon.isSelected() != on) icon.setSelected(on);
                couiMarked.add(icon);
            } else if (couiMarked.remove(icon) && icon.isSelected() != tab.isSelected()) {
                icon.setSelected(tab.isSelected());
            }
        }

        /**
         * The tab the ColorOS bar lights: the one a sliding finger is over, else one just opened that Instagram hasn't
         * marked yet, else the one you're on.
         */
        @Nullable
        private View litTab() {
            if (couiHover != null && couiHover.getParent() == bar) return couiHover;
            View selected = selectedTab();
            if (stayTab != null && stayTab != selected && stayTab.getParent() == bar
                    && SystemClock.uptimeMillis() < stayUntil) {
                return stayTab;
            }
            return selected;
        }

        /** Undoes what the ColorOS look did to the tabs and their icons. */
        private void putCouiBack() {
            for (View tab : new java.util.ArrayList<>(couiMoved)) {
                if (tab == null) continue;
                tab.setTranslationX(0f);
                tab.setTranslationY(0f);
                tab.setScaleX(1f);
                tab.setScaleY(1f);
            }
            couiMoved.clear();
            for (ImageView icon : new java.util.ArrayList<>(couiDimmed)) {
                if (icon != null) icon.setImageAlpha(255);
            }
            couiDimmed.clear();
            for (ImageView icon : new java.util.ArrayList<>(couiMarked)) {
                View tab = icon;
                while (tab != null && tab.getParent() != bar) {
                    tab = tab.getParent() instanceof View ? (View) tab.getParent() : null;
                }
                if (tab != null) icon.setSelected(tab.isSelected());
            }
            couiMarked.clear();
        }

        /** A frame of the ColorOS pill's movement: the tabs go with it, and the pill is drawn where it is now. */
        private void couiFrame() {
            try {
                couiTabs();
                bar.invalidate();
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.GLASS_TAB_BAR, "ColorOS motion", failure);
                if (couiMotion != null) couiMotion.stop();
            }
        }

        /** A slide over the ColorOS bar: the tab under the finger takes the light, with a tick. */
        private void couiOver(float x) {
            View over = couiHover;
            if (Float.isNaN(x)) {
                over = null;
            } else if (couiNow() && pill.pillBounds(couiArea) && touchY >= couiArea.top && touchY <= couiArea.bottom) {
                over = slide.tabAt(pill.localX(x));
            }
            if (over == couiHover) return;
            boolean first = couiHover == null && over == selectedTab();
            couiHover = over;
            if (over != null && !first) couiTick();
            couiTabs();
        }

        /** The tick and click for a tab a slide crosses, as the settings have them; ColorOS's own tick with the system style. */
        private void couiTick() {
            if (haptics && (hapticStyle != HapticStyle.SYSTEM || !bar.performHapticFeedback(CouiBar.COLOR_OS_TICK))) {
                Haptics.tick(bar, hapticStyle, Settings.GLASS_TAB_BAR_HAPTIC_STRENGTH.get());
            }
            if (Settings.GLASS_TAB_BAR_TAP_SOUND.get()) TapSound.click(bar, Settings.GLASS_TAB_BAR_TAP_SOUND_VOLUME.get());
        }

        @Override public void follow(float x) {
            // The glass leans with how far the finger goes from where the slide began, not with where it is.
            if (Float.isNaN(x)) dragFrom = Float.NaN;
            else if (Float.isNaN(dragX) || Float.isNaN(dragFrom)) dragFrom = x;
            dragX = x;
            // A slide is a touch like any other, so the wait to hide the bar on Reels starts over.
            if (scrollHide != null) scrollHide.arm();
            if (coui) couiOver(x);
            bar.invalidate();
        }

        @Override public void touch(float x, float y) {
            touchX = x;
            touchY = y;
            touching = true;
            if (couiMotion != null && couiNow() && animationsOn() && pill.pillBounds(couiArea)) {
                long now = SystemClock.uptimeMillis();
                if (couiMotion.isDown()) couiMotion.move(x, y, now);
                else couiMotion.down(x, y, couiArea, now);
            }
            bar.invalidate();
        }

        @Override public void touchEnd() {
            touching = false;
            if (couiMotion != null) couiMotion.up(SystemClock.uptimeMillis());
            bar.invalidate();
        }

        @Override public boolean glideTo(View tab, Runnable open) {
            if (!springMotion || !liquidNow() || !animationsOn() || !pill.springNow || tab.getParent() != bar) return false;
            // A tap still gliding opens its tab before this one starts to.
            openGlide();
            glideTab = tab;
            glideOpen = open;
            bar.removeCallbacks(glideLate);
            bar.postDelayed(glideLate, GLIDE_MAX_MS);
            bar.invalidate();
            return true;
        }

        @Override public void glideNow() {
            openGlide();
        }

        @Override public void opened(View tab) {
            if (tab == null || tab.isSelected()) return;
            // Instagram marks a tab selected a moment after its click: the capsule waits on it till then.
            stayTab = tab;
            stayUntil = SystemClock.uptimeMillis() + GLIDE_STAY_MS;
            bar.invalidate();
        }

        /** Opens the tab that was tapped and waited for the capsule, now, or does nothing with none waiting. */
        private void openGlide() {
            Runnable open = glideOpen;
            glideOpen = null;
            glideTab = null;
            bar.removeCallbacks(glideLate);
            if (open != null) open.run();
        }

        /** Lets go of a tap that was waiting for the capsule, unopened. */
        private void dropGlide() {
            glideOpen = null;
            glideTab = null;
            stayTab = null;
            bar.removeCallbacks(glideLate);
        }

        /**
         * Takes [next] as the colour Instagram gave the bar. When that is the other shade, the glass fades over to it
         * from what it shows now rather than flipping, as the glass on an iPhone does when what is behind it changes.
         */
        private void takeBase(int next) {
            if (next == base) return;
            long now = AnimationUtils.currentAnimationTimeMillis();
            if (isDark(next) != isDark(base) && bar.isAttachedToWindow() && pill.drawn) {
                float half = shadeMix(now);
                fromBase = half >= 1f ? base : blend(fromBase, base, half);
                fadeAt = now;
            } else {
                fromBase = next;
                fadeAt = 0;
            }
            base = next;
            bar.invalidate();
        }

        /** How far the glass is through changing shade at [now], 0 to 1, eased; 1 once it has settled. */
        float shadeMix(long now) {
            if (fadeAt == 0) return 1f;
            float t = (now - fadeAt) / SHADE_FADE_MS;
            if (t >= 1f) {
                fadeAt = 0;
                return 1f;
            }
            return shadeEase(t);
        }

        /**
         * The bar's activity is in front again. Going to the background dropped the wait on Reels, and
         * a reel that plays on untouched would never start another.
         */
        void cameToTheFront() {
            if (scrollHide != null) scrollHide.arm();
            // Another window may have had the navigation bar's real height since, so Instagram is asked again.
            insetsShown = null;
        }

        /** Whether this is a floating pill that shows in [activity]'s window, not moved aside with its screens. */
        boolean floatsShownIn(Activity activity) {
            return floating && bar.isShown() && !besideTheWindow(bar) && ownedBy(bar, activity);
        }

        /** Whether Instagram's bottom sheet holder in the bar's window shows a sheet. */
        boolean underASheet() {
            View holder = sheetHolder();
            if (!(holder instanceof ViewGroup) || !holder.isShown()) return false;
            ViewGroup sheets = (ViewGroup) holder;
            for (int i = 0; i < sheets.getChildCount(); i++) {
                View sheet = sheets.getChildAt(i);
                if (sheet.getVisibility() == View.VISIBLE && sheet.getHeight() > 0) return true;
            }
            return false;
        }

        /**
         * Instagram's bottom sheet holder in the bar's window, or null. Instagram adds it with the first
         * sheet and keeps it, hidden, from then on, so it's looked for at most every {@link #SHEET_LOOK_MS}
         * while there isn't one.
         */
        @Nullable
        private View sheetHolder() {
            View root = bar.getRootView();
            View holder = sheetHolder.get();
            if (holder == null || holder.getRootView() != root) {
                long now = SystemClock.uptimeMillis();
                if (holder == null && now - sheetLookedAt < SHEET_LOOK_MS) return null;
                sheetLookedAt = now;
                holder = find(root, SHEET_HOLDER);
                sheetHolder = new WeakReference<>(holder);
            }
            return holder;
        }

        /**
         * Keeps Instagram's bottom sheets (comments, share, a post's menu) the navigation bar's height
         * above the edge while Instagram is answered 0 for it ({@link #sheetRoom}). A sheet's own box,
         * like a reel's comment field, sat by the height Instagram kept, so it went under the navigation
         * bar (#209). Giving Instagram the real height while a sheet showed moved every screen under it,
         * and the Reels viewer's video stopped on its cover (#222), so the room goes on the sheet holder
         * and its neighbours, such as a sheet's footer, as a bottom margin. The dimmed backdrop still
         * covers the window. Set ahead of the next sheet, since the holder stays once Instagram adds it.
         * Returns whether anything moved.
         */
        private boolean liftSheets() {
            if (!floating && sheetLifts.isEmpty()) return false;
            View holder = sheetHolder();
            if (holder == null || !(holder.getParent() instanceof ViewGroup)) return false;
            int wanted = HushgramPause.isPaused() ? 0 : sheetRoom(floating);
            int dimmer = id(holder.getContext(), SHEET_DIMMER);
            int moved = sheetsAboveTheNavigationBar((ViewGroup) holder.getParent(), dimmer, wanted, sheetLifts);
            if (moved == 0) return false;
            HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_SHEETS_LIFTED);
            movedForReels("lifted the sheets", moved, wanted);
            return true;
        }

        /** Whether Instagram's story viewer shows on top in the bar's window ({@link #onTop}, #224). */
        boolean overAStory() {
            return story.in(bar.getRootView());
        }

        /** Whether a chat shows on top in the bar's window ({@link #onTop}, #632). */
        boolean overAChat() {
            return chat.in(bar.getRootView());
        }

        /**
         * Hides the bar while a story shows on top in its window, or a chat under a floating pill, when
         * Instagram left the bar showing, so the pill is off the reply box and Instagram is told the
         * navigation bar's real height again (#224, #632). A docked bar keeps its place under a chat,
         * whose box Instagram lays out above it. The bar shows again once the screen goes, if it's still
         * as this left it.
         */
        private void stepAside() {
            boolean overAStory = !HushgramPause.isPaused() && overAStory();
            if (overAStory || (floating && !HushgramPause.isPaused() && overAChat())) {
                if (bar.getVisibility() == View.VISIBLE) {
                    bar.setVisibility(View.INVISIBLE);
                    steppedAside = true;
                    HookStatus.counted(FamilyNames.GLASS_TAB_BAR, overAStory ? COUNT_STORY_ASIDE : COUNT_CHAT_ASIDE);
                }
            } else {
                showAgain();
            }
        }

        /** Shows the bar again if this hid it over a story or a chat and nothing changed it since. */
        private void showAgain() {
            if (!steppedAside) return;
            steppedAside = false;
            if (bar.getVisibility() == View.INVISIBLE) bar.setVisibility(View.VISIBLE);
        }

        /**
         * Whether this is a floating pill set to show in [activity], whether or not its window shows yet:
         * a stopped activity's window is still hidden while it resumes.
         */
        boolean floatsIn(Activity activity) {
            return floating && bar.getVisibility() == View.VISIBLE && !besideTheWindow(bar) && ownedBy(bar, activity);
        }

        /**
         * Sends the window's insets round again when this floating pill shows or hides in front, or its
         * activity came back, so Instagram reads the navigation bar's height again ({@link #navBarHeight}).
         * A bottom sheet coming up over it or going changes nothing Instagram reads (#222).
         */
        private void askForInsetsWhenShownChanges() {
            if (!floating) return;
            Activity now = front.get();
            boolean shown = now != null && !HushgramPause.isPaused() && floatsShownIn(now);
            if (insetsShown != null && insetsShown == shown) return;
            insetsShown = shown;
            View root = bar.getRootView();
            root.post(root::requestApplyInsets);
            HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_INSETS_AGAIN);
        }

        /** The clear space above and under the pill. */
        private int gap() {
            return dp(FIT_GAP_DP);
        }

        /** How far a compact pill is drawn in from the top and bottom, beyond the gap. */
        private int pillInset() {
            return coui ? 0 : pillInsetPx(height, bar.getHeight() - room, gap(), density);
        }

        /** Makes the ring of each badge on [tab] clear, as {@link #clearRing} does. */
        private void clearBadgeRings(View tab) {
            for (String name : BADGES) {
                int badge = id(tab.getContext(), name);
                View found = badge == 0 ? null : tab.findViewById(badge);
                if (found != null && clearRing(found, dp(BADGE_RING_DP), rings)) {
                    HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_BADGE_RING);
                }
            }
        }

        /** The colour Instagram gave the bar, or white or black by the theme when it wasn't a plain one. */
        private int baseColor(@Nullable Drawable background) {
            if (background instanceof ColorDrawable) return ((ColorDrawable) background).getColor() | 0xff000000;
            int night = bar.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            return night == Configuration.UI_MODE_NIGHT_YES ? Color.BLACK : Color.WHITE;
        }

        /** Puts back what Instagram changed since the last frame. */
        private void keep() {
            Drawable background = bar.getBackground();
            if (background != pill && background != null) {
                takeBase(baseColor(background));
                bar.setBackground(pill);
            }
            // Instagram's newer bar marks the selected tab with a dark capsule, that tab's own
            // background. The pill draws its own capsule, and theirs would sit on top of it. A bare
            // ripple is the tab's touch feedback, not a capsule, and stays, but not under the ColorOS
            // look, whose light under the finger is its feedback.
            for (int i = 0; i < bar.getChildCount(); i++) {
                View tab = bar.getChildAt(i);
                clearBadgeRings(tab);
                Drawable own = tab.getBackground();
                if (own == null || (!coui && touchFeedbackOnly(own))) continue;
                tab.setBackground(null);
                HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_TAB_BACKGROUND);
                diagnose("tab background taken off: " + own.getClass().getName(), null);
            }
            View parent = bar.getParent() instanceof View ? (View) bar.getParent() : null;
            int width = parent != null && parent.getWidth() > 0 ? parent.getWidth()
                    : bar.getResources().getDisplayMetrics().widthPixels;
            outer = coui ? CouiBar.outerPx(width, shownTabs(), density) : outerPx(width, density);
            room = underRoom() + navRoom(floating);
            if (coui && parent instanceof ViewGroup) letPast((ViewGroup) parent);

            // Height: the bar's own, which is what Instagram keeps every screen's own controls above, and
            // the room asked for under a floating pill.
            ViewGroup.LayoutParams params = bar.getLayoutParams();
            if (params != null && params.height > 0) {
                if (originalBarHeight < 0) originalBarHeight = params.height;
                int wanted = pillSlot() + room;
                if (params.height != wanted) {
                    params.height = wanted;
                    bar.setLayoutParams(params);
                    barReshaped = true;
                }
            }

            // Padding: a side that changed and nobody here changed is Instagram's, and becomes the new starting point
            // for that side alone, as long as it isn't one this put on a bar before (Instagram handing back what it read
            // off the bar), which would add this's own on top of itself.
            boolean adopted = false;
            int nowLeft = bar.getPaddingLeft();
            int nowTop = bar.getPaddingTop();
            int nowRight = bar.getPaddingRight();
            int nowBottom = bar.getPaddingBottom();
            if (nowLeft != lastLeft && !gavePadding(LEFT, nowLeft)) {
                originalLeft = nowLeft;
                adopted = true;
            }
            if (nowTop != lastTop && !gavePadding(TOP, nowTop)) {
                originalTop = nowTop;
                adopted = true;
            }
            if (nowRight != lastRight && !gavePadding(RIGHT, nowRight)) {
                originalRight = nowRight;
                adopted = true;
            }
            if (nowBottom != lastBottom && !gavePadding(BOTTOM, nowBottom)) {
                originalBottom = nowBottom;
                adopted = true;
            }
            // A floating pill is the whole of the bar's look, so the tabs fill exactly the pill: none of Instagram's
            // own padding goes on top of it (a bar Instagram floats itself pads each side about 24 dp for a pill of
            // its own, more under than over, which sank the icons below the pill's middle). A docked bar goes on from
            // Instagram's padding, up to a point: past it is Instagram's float, or the glass's own padding handed back.
            // The ColorOS pill is its own bar, docked or not: its tabs keep to its 12 dp, with no padding of
            // Instagram's on top.
            int left = coui ? outer + dp(CouiBar.PADDING_DP)
                    : (floating ? 0 : paddingKeptPx(originalLeft, density)) + outer + dp(INNER_DP);
            int right = coui ? outer + dp(CouiBar.PADDING_DP)
                    : (floating ? 0 : paddingKeptPx(originalRight, density)) + outer + dp(INNER_DP);
            int above = (coui || floating ? 0 : originalTop) + gap();
            int under = (coui || floating ? 0 : originalBottom) + gap() + room;
            if (originalLeft != paddingKeptPx(originalLeft, density) || originalRight != paddingKeptPx(originalRight, density)
                    || originalTop != paddingKeptPx(originalTop, density) || originalBottom != paddingKeptPx(originalBottom, density)
                    || originalBarHeight != barBasePx(originalBarHeight, floating, density)) {
                if (!fatBarSaid) {
                    fatBarSaid = true;
                    Logger.printDebug(() -> "Glass tab bar: Instagram's bar is bigger than its usual one, padding "
                            + originalLeft + "," + originalTop + "," + originalRight + "," + originalBottom + " height "
                            + originalBarHeight + ", the pill is sized from the usual one");
                }
            }
            if (left != bar.getPaddingLeft() || right != bar.getPaddingRight()
                    || above != bar.getPaddingTop() || under != bar.getPaddingBottom()) {
                bar.setPadding(left, above, right, under);
                barReshaped = true;
            }
            int gaveHeight = params != null && params.height > 0 ? params.height : -1;
            if (adopted || left != lastLeft || right != lastRight || above != lastTop || under != lastBottom
                    || gaveHeight != lastHeight) {
                remember(new Shape(originalBarHeight, gaveHeight, new int[] {originalLeft, originalTop, originalRight, originalBottom},
                        new int[] {left, above, right, under}));
            }
            lastLeft = left;
            lastRight = right;
            lastTop = above;
            lastBottom = under;
            lastHeight = gaveHeight;

            if (parent != null) {
                // A view that was never found is searched for again every RESEARCH_MS, not every
                // frame: a bar without a shadow or a content view would otherwise walk its parent on
                // each draw. One that was found and came off the window is looked for at once.
                long now = SystemClock.uptimeMillis();
                boolean lookAgain = misses.lookAgain(now);
                boolean missed = false;
                View shadow = shadowRef == null ? null : shadowRef.get();
                if (shadow == null || !shadow.isAttachedToWindow()) {
                    if (shadowRef != null || lookAgain) {
                        shadow = find(parent, TAB_BAR_SHADOW);
                        shadowRef = shadow == null ? null : new WeakReference<>(shadow);
                        missed |= shadow == null;
                    } else {
                        shadow = null;
                    }
                }
                if (shadow != null && shadow.getVisibility() != View.GONE) shadow.setVisibility(View.GONE);
                View content = contentRef == null ? null : contentRef.get();
                if (content == null || !content.isAttachedToWindow()) {
                    if (contentRef != null || lookAgain) {
                        content = find(parent, CONTENT);
                        contentRef = content == null ? null : new WeakReference<>(content);
                        missed |= content == null;
                    } else {
                        content = null;
                    }
                }
                if (misses.looked(now, missed, shadowRef != null && contentRef != null)) {
                    bar.postInvalidateDelayed(RESEARCH_MS);
                }
                if (content != null && content.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) content.getLayoutParams();
                    if (contentMargin < 0) contentMargin = margins.bottomMargin;
                    if (floating) {
                        if (margins.bottomMargin != 0) {
                            margins.bottomMargin = 0;
                            content.setLayoutParams(margins);
                        }
                    } else if (params != null && params.height > contentMargin && contentMargin > 0
                            && margins.bottomMargin == contentMargin) {
                        // The bar is taller than the one Instagram laid the content out for; stop the content at its top.
                        margins.bottomMargin = params.height;
                        content.setLayoutParams(margins);
                    }
                }
                if (content instanceof ViewGroup) keepScreensAboveTheBar((ViewGroup) content, params);
                if (floating) {
                    keepReelsAboveTheSlot(parent, now);
                    raiseReels(parent.getContext());
                    keepTheStripOnTheReel(parent);
                }
            }
            arrangeTabs();
        }

        /**
         * Under a floating pill each Reels viewer stops at the top of the pill's slot ({@link #reelsMargin})
         * and keeps that one size whether the pill shows, slides off (Hide the tab bar on Reels, #170) or
         * Instagram hides the bar for a paused reel. A viewer that grew and shrank with the pill rescaled
         * the video with every slide (#221). One run on behind the pill, down to the navigation bar, had
         * the reel centred that much lower, with a wide black band over it (#280), and had the glass
         * drawing the reel's video into its blur (#222). The views are walked for viewers at most every
         * {@link #REELS_LOOK_MS}, and at once when the margin they want changes, so a viewer is never left
         * a frame at a size Instagram's own layout just gave it. Where Instagram hides the bar outside the
         * Reels tab, as over a reel opened from a feed post, the viewers get Instagram's 0 back
         * ({@link #reelsKeepTheSlot}, #347). With a Reels auto-hide the reel runs behind the pill, so it
         * neither leaves a band while the pill is away nor moves as it slides ({@link #reelsRunBehind}).
         */
        private void keepReelsAboveTheSlot(View holder, long now) {
            if (originalBarHeight <= 0) return;
            boolean keep = reelsKeepTheSlot(bar, id(holder.getContext(), REELS_TAB));
            int slot = reelsMargin(pillSlot() + underRoom());
            boolean behind = reelsRunBehind(Settings.GLASS_TAB_BAR_REELS_BEHIND.get(),
                    Settings.GLASS_TAB_BAR_REELS_HIDE.get());
            int wanted = reelsViewerMargin(keep, behind, slot);
            if (wanted == reelsWanted && keep == reelsKept && behind == reelsBehind && slot == reelsSlot
                    && now - reelsLookedAt < REELS_LOOK_MS) {
                return;
            }
            reelsLookedAt = now;
            reelsWanted = wanted;
            reelsKept = keep;
            reelsBehind = behind;
            reelsSlot = slot;
            viewers.clear();
            int moved = reelsAboveTheBar(holder, bar, id(holder.getContext(), REELS_ROOT), wanted, lifted, viewers);
            // A viewer that stops above the pill leaves black under it: Reels keeps the reel's blurred picture there.
            if (keep && !behind) {
                for (View viewer : viewers) ReelBlurBars.adopt(viewer);
            }
            if (moved > 0) {
                reelsMoved = true;
                HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_REELS_LIFTED);
                movedForReels("lifted the Reels viewer", moved, wanted);
            }
            if (keep && !behind && moved == 0) {
                if (closeTheBand(holder, wanted) > 0) reelsMoved = true;
            } else {
                bandLooks = 0;
            }
        }

        /**
         * Closes the band a Reels viewer leaves over the pill. The viewer is given the pill's slot as its
         * margin and ends where the pill starts, so a viewer that ends well above the pill has a margin on it
         * that isn't the slot's: Instagram's own on a bar it floats itself, which no rule here knew by its
         * size. It's found by measuring where the viewer and the bar are in the window, never by a size,
         * and only when the same band is seen by two looks in a row with no sheet, chat or story over it.
         * What's over the viewer comes off the views around it first, nearest first, and then the viewer's
         * own margin when that isn't the one this gave. Returns how much was taken off.
         */
        private int closeTheBand(View holder, int slotMargin) {
            if (viewers.isEmpty() || holder.isLayoutRequested() || !bar.isShown() || bar.getHeight() <= 0
                    || holder.getWidth() <= 0 || underASheet() || overAStory() || overAChat()) {
                bandLooks = 0;
                return 0;
            }
            holder.getLocationInWindow(viewerAt);
            int barTop = viewerAt[1] + bar.getTop();
            int windowLeft = viewerAt[0];
            int windowRight = windowLeft + holder.getWidth();
            View found = null;
            int worst = 0;
            for (View viewer : viewers) {
                if (!viewer.isShown() || viewer.getWidth() <= 0 || viewer.getHeight() <= 0) continue;
                viewer.getLocationInWindow(viewerAt);
                if (viewerAt[0] >= windowRight || viewerAt[0] + viewer.getWidth() <= windowLeft) continue;
                int band = bandAbove(barTop, viewerAt[1] + viewer.getHeight());
                if (band > worst) {
                    worst = band;
                    found = viewer;
                }
            }
            if (found == null || worst < dp(BAND_DP)) {
                bandLooks = 0;
                return 0;
            }
            if (++bandLooks < BAND_LOOKS) return 0;
            bandLooks = 0;
            int taken = closeBandAbove(found, holder, worst);
            if (taken < worst && found.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams own = (ViewGroup.MarginLayoutParams) found.getLayoutParams();
                Integer ours = lifted.get(found);
                if (own.bottomMargin > slotMargin && (ours == null || ours != own.bottomMargin)) {
                    taken += Math.min(own.bottomMargin - slotMargin, worst - taken);
                    own.bottomMargin = slotMargin;
                    found.setLayoutParams(own);
                    if (slotMargin != 0) lifted.put(found, slotMargin);
                }
            }
            final int band = worst;
            final int closed = taken;
            Logger.printDebug(() -> "Glass tab bar: a Reels viewer ended " + band + " px over the pill, " + closed + " px closed");
            return taken;
        }

        /**
         * Gives the Reels viewers their margin for the bar heights Instagram's screens were just told
         * ({@link GlassTabBar#heightsTold}), when this is a floating pill in [activity].
         */
        void keepReelsForNewHeights(Activity activity) {
            if (!floating || !bar.isAttachedToWindow() || !ownedBy(bar, activity) || !(bar.getParent() instanceof View)) return;
            keepReelsAboveTheSlot((View) bar.getParent(), SystemClock.uptimeMillis());
        }

        /**
         * Raises the caption, buttons and seek bar of each reel in the viewers ({@link #reelBand}) by the
         * height of any footer Instagram shows under that viewer, such as a paused reel's controls (#260).
         * The footer is laid over the reel's bottom ({@link #overlapFooter}) rather than shrinking it. A
         * view raised before and no longer met is put back. A band is raised by scrolling its content
         * ({@link #lift}).
         */
        private void raiseReels(Context context) {
            int info = id(context, REEL_INFO), scrubber = id(context, SCRUBBER);
            int footers = id(context, REEL_FOOTERS), media = id(context, REEL_MEDIA);
            raisedNow.clear();
            for (View viewer : viewers) {
                if (viewer == null || !viewer.isAttachedToWindow()) continue;
                anchors.clear();
                footerViews.clear();
                reelAnchors(viewer, info, scrubber, footers, anchors, footerViews, 0);
                int footer = 0;
                for (View view : footerViews) footer += overlapFooter(view);
                footer += reelsBandLift(reelsKept, reelsBehind, reelsSlot, reelsKept ? 0 : navUnder(viewer));
                for (View anchor : anchors) {
                    View band = bands.get(anchor);
                    if (band == null || !holds(band, anchor)) {
                        band = reelBand(anchor, media, viewer);
                        if (band == null) continue;
                        bands.put(anchor, band);
                    }
                    if (raisedNow.add(band) && lift(band, -footer)) {
                        HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_REEL_RAISED);
                    }
                }
            }
            anchors.clear();
            footerViews.clear();
            if (!raisedNow.containsAll(raised.keySet()) || !raisedNow.containsAll(scrolled.keySet())) {
                java.util.ArrayList<View> gone = new java.util.ArrayList<>(raised.keySet());
                gone.addAll(scrolled.keySet());
                for (View view : gone) {
                    if (view != null && !raisedNow.contains(view)) lower(view);
                }
            }
            raisedNow.clear();
        }

        /**
         * How far [viewer] reaches into the navigation bar at its window's foot ({@link #intoTheNavigationBar}).
         * The bar counts at its full height whether it shows or Full screen Reels hides it, since a swipe up
         * from that strip still leaves the app. Measured on the viewer, since what Instagram was last told
         * about the bar says nothing once Full screen Reels hides it as the reel opens (#450). Without the
         * window's insets, the height Instagram was answered 0 for ({@link #navUnpadded}), and where the phone
         * reports no bar, as a Samsung with its gesture hint hidden does, the height it's taken to have
         * ({@link FullScreenBars#unreportedNavHeight}, #633).
         */
        private int navUnder(View viewer) {
            WindowInsets insets = viewer.getRootWindowInsets();
            View root = viewer.getRootView();
            if (insets == null || root == null) return navUnpadded();
            int nav = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
                    : insets.getStableInsetBottom();
            if (nav <= 0) nav = FullScreenBars.unreportedNavHeight();
            viewer.getLocationInWindow(viewerAt);
            return intoTheNavigationBar(viewerAt[1] + viewer.getHeight(), root.getHeight(), nav);
        }

        /**
         * Raises [band], a reel's caption, buttons or seek bar, by [by] up the screen (negative): its content
         * scrolls up as far as the room over its highest child allows ({@link #roomAbove}), and only the rest
         * is a translation. Says whether that changed it.
         *
         * <p>The bands are Litho's views, inside the reel's LithoView. As Litho animates one of its views, after
         * a sheet over the reel closes, say, it ends by putting it where its layout says inside the LithoView,
         * adding up the translations of the views on the way and not their scrolls. A band moved by translation
         * had each animated child pushed back down by the band's lift, so the caption and buttons dropped by the
         * pill's height and stayed there (#221).
         */
        private boolean lift(View band, int by) {
            int scroll = band instanceof ViewGroup ? Math.max(0, Math.min(-by, roomAbove((ViewGroup) band))) : 0;
            boolean changed = scrollUp(band, scroll);
            // A band Instagram scrolls itself is moved by translation alone.
            if (!scrolled.containsKey(band)) scroll = 0;
            return raise(band, by + scroll) | changed;
        }

        /**
         * Scrolls [view]'s content [by] up and says whether that changed it. A scroll that is neither 0 nor the
         * last one this gave is Instagram's: the view is left to it and taken up again once it's back at 0.
         */
        private boolean scrollUp(View view, int by) {
            Integer ours = scrolled.get(view);
            int now = view.getScrollY();
            if (ours == null ? now != 0 : now != ours) {
                if (ours != null) {
                    scrolled.remove(view);
                    unwatch(view);
                }
                return false;
            }
            if (by == 0) {
                if (ours != null) unscroll(view);
                return false;
            }
            watch(view);
            scrolled.put(view, by);
            if (now == by) return false;
            view.scrollTo(view.getScrollX(), by);
            return true;
        }

        /** Whether [view] is [anchor] or holds it, a few levels up at most. */
        private static boolean holds(View view, View anchor) {
            View at = anchor;
            for (int depth = 0; depth < 16 && at != null; depth++) {
                if (at == view) return true;
                at = at.getParent() instanceof View ? (View) at.getParent() : null;
            }
            return false;
        }

        /**
         * Lays [footer], Instagram's container for what shows under a reel (a paused reel's controls, a
         * comment box), over the reel's bottom by a top margin of minus its height, so the reel keeps its
         * size. A top margin that is neither 0 nor one this gave is Instagram's, and that footer is left
         * alone. Returns the footer's height when it's laid over the reel, or 0.
         */
        private int overlapFooter(View footer) {
            if (!(footer.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) return 0;
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) footer.getLayoutParams();
            Integer ours = overlapped.get(footer);
            if (margins.topMargin != 0 && (ours == null || ours != margins.topMargin)) return 0;
            int height = footer.getHeight();
            if (margins.topMargin != -height) {
                margins.topMargin = -height;
                footer.setLayoutParams(margins);
                footerMoved = true;
                if (height > 0) HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_FOOTER_OVERLAID);
                Logger.printDebug(() -> "Glass tab bar: laid the Reels footer over the reel (top margin " + -height + ")");
            }
            if (height == 0) overlapped.remove(footer);
            else overlapped.put(footer, -height);
            return height;
        }

        /**
         * Moves [view] by [lift] up the screen (a negative translation) and says whether that changed it.
         * A translation that is neither 0 nor the last one this gave is Instagram's: the view is left to it
         * and taken up again once Instagram puts it back to 0.
         */
        private boolean raise(View view, int lift) {
            Float ours = raised.get(view);
            float now = view.getTranslationY();
            if (ours == null ? now != 0f : now != ours) {
                if (ours != null) forget(view);
                return false;
            }
            if (lift == 0) {
                if (ours != null) unraise(view);
                return false;
            }
            watch(view);
            raised.put(view, (float) lift);
            if (now == lift) return false;
            view.setTranslationY(lift);
            return true;
        }

        /** Puts back the translation and the scroll [view] was given, where it still has them, and forgets it. */
        private void lower(View view) {
            unraise(view);
            unscroll(view);
        }

        private void unraise(View view) {
            Float ours = raised.get(view);
            forget(view);
            if (ours != null && view.getTranslationY() == ours) view.setTranslationY(0f);
        }

        private void unscroll(View view) {
            Integer ours = scrolled.remove(view);
            unwatch(view);
            if (ours != null && view.getScrollY() == ours) view.scrollTo(view.getScrollX(), 0);
        }

        private void forget(View view) {
            raised.remove(view);
            unwatch(view);
        }

        /** Has [view] put back as it comes off the window, before it's first raised or scrolled. */
        private void watch(View view) {
            if (!raised.containsKey(view) && !scrolled.containsKey(view)) view.addOnAttachStateChangeListener(putBack);
        }

        /** Stops watching [view] once it's neither raised nor scrolled. */
        private void unwatch(View view) {
            if (!raised.containsKey(view) && !scrolled.containsKey(view)) view.removeOnAttachStateChangeListener(putBack);
        }

        /**
         * Keeps Instagram's touch strip on the seek bar of the reel in front ({@link #stripOnTheReel}), or,
         * with no seek bar, on the viewer's bottom.
         */
        private void keepTheStripOnTheReel(View holder) {
            if (viewers.isEmpty()) return;
            if (holder.isLayoutRequested()) {
                // A margin changed this frame, so the reel and the strip are where they were. Look again after the layout.
                bar.postInvalidateDelayed(REELS_LOOK_MS);
                return;
            }
            View strip = stripRef == null ? null : stripRef.get();
            if (strip == null || !strip.isAttachedToWindow()) {
                strip = find(holder, TOUCH_STRIP);
                stripRef = strip == null ? null : new WeakReference<>(strip);
            }
            if (strip != null) watchTheStrip();
            if (strip != null && stripOnTheReel(strip, viewers, id(holder.getContext(), SCRUBBER), dp(STRIP_BELOW_DP),
                    FullScreenBars.systemStripTop(holder), reelsRect)) {
                HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_STRIP_KEPT);
            }
        }

        /**
         * Instagram sizes each main screen (Home's pager, Reels and the rest) to stop where its own tab bar
         * did, by a bottom margin as tall as that bar. The pill is taller, so a reel's seek bar and the
         * bottom of every other screen would run in under it. Any child of the content with exactly that
         * margin gets the pill's height instead, and none at all while the content runs behind the bar. A
         * margin of anything else, such as 0 while Instagram hides its bar, is left alone. Where the tabs
         * swipe sideways, Home's pager is the content's sibling, beside the bar, and gets the same.
         */
        private void keepScreensAboveTheBar(ViewGroup content, @Nullable ViewGroup.LayoutParams params) {
            if (originalBarHeight <= 0 || params == null || params.height <= 0) return;
            int wanted = floating ? 0 : params.height;
            if (wanted == originalBarHeight) return;
            movedForReels("put the screens above the bar",
                    screensAboveTheBar(content, id(content.getContext(), SWIPE_PAGER), originalBarHeight, wanted, lifted), wanted);
        }

        @Override public boolean onPreDraw() {
            Trace.beginSection("hushgram:preDraw");
            boolean layOutAgain = false;
            long now = SystemClock.uptimeMillis();
            try {
                stepAside();
                footerMoved = false;
                reelsMoved = false;
                barReshaped = false;
                keep();
                // Laid out at the height or padding Instagram just gave it, the bar would show for a frame as it is
                // about to stop being: held back, it is first laid out as the glass has it.
                if (barReshaped) layOutAgain = true;
                if (footerMoved) {
                    // Instagram laid this frame out with the reel shrunk over the footer (#260). Hold the
                    // frame back for the layout the footer's new margin asks for, so the shrunk reel never shows.
                    if (now - footerRedrawAt >= FOOTER_REDRAW_MS) {
                        footerRedrawAt = now;
                        layOutAgain = true;
                    }
                }
                // A Reels viewer laid out at a size it's about to lose isn't shown at it either.
                if (reelsMoved) layOutAgain = true;
                askForInsetsWhenShownChanges();
                // Moved sheets hold the frame back for their new layout too, so a sheet never shows on the
                // navigation bar first. They move once when the holder first turns up and when the room changes.
                if (liftSheets()) layOutAgain = true;
                // A tab's own selected state redraws that tab, not the bar behind it, so the capsule would
                // wait for something else to redraw the bar. Look at it every frame instead.
                View selected = selectedTab();
                View before = lastSelected == null ? null : lastSelected.get();
                if (selected != before) {
                    lastSelected = selected == null ? null : new WeakReference<>(selected);
                    if (scrollHide != null) scrollHide.show();
                    bar.invalidate();
                }
            } catch (Throwable failure) {
                // Reported, and the frame and the blur go on: neither depends on what threw (#262).
                HookStatus.threw(FamilyNames.GLASS_TAB_BAR, "draw", failure);
                diagnose("pre-draw failed", failure);
            } finally {
                Trace.endSection();
            }
            recordUnder();
            if (!layOutAgain) return true;
            if (now - heldBackAt < HOLD_BACK_MS) return true;
            heldBackAt = now;
            return false;
        }

        /**
         * Something on screen is drawing a frame, so the glass records what's under it again, at most every
         * RECORD_EVERY_MS, and once more shortly after a frame it skipped so it never stays behind. Only its
         * own render node is recorded, not a view, so this asks for no frame of its own: the screen stops
         * drawing as soon as nothing else changes. Off screen the bar is still drawn, so a video that starts
         * under it is still kept out. A recording that throws leaves the pill on its plain tint only until
         * one works again ({@link BlurTries}, #262).
         */
        private void recordUnder() {
            if (!blurWanted) return;
            // Moved aside with the main screens for the story camera, nothing under it is on the screen (#646).
            if (HushgramPause.isPaused() || besideTheWindow(bar)) {
                pill.cancelCatchUp();
                return;
            }
            try {
                if (scrollHide == null || !scrollHide.isOffScreen()) pill.recordIfDue();
                else pill.recordIfSurfaceAppeared();
            } catch (Throwable failure) {
                blurFailed("blur", failure);
            }
        }

        /**
         * A blur recording that threw: reported, tried again shortly, and after {@link #BLUR_TRIES} in a row
         * left to rest on the plain tint for {@link #BLUR_REST_MS}. Before, one failure turned the blur off for
         * as long as the bar lived, and the pill sat on the dark tint from then on (#262).
         */
        private void blurFailed(String what, Throwable failure) {
            HookStatus.threw(FamilyNames.GLASS_TAB_BAR, what, failure);
            diagnose(what + " failed", failure);
            if (tries.failed(SystemClock.uptimeMillis())) HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_BLUR_RESTED);
            pill.retrySoon();
        }

        /** The tab Instagram marks selected, or null. */
        @Nullable
        private View selectedTab() {
            for (int i = 0; i < bar.getChildCount(); i++) {
                View child = bar.getChildAt(i);
                if (child.getVisibility() == View.VISIBLE && child.isSelected()) return child;
            }
            return null;
        }

        @Override public void onViewAttachedToWindow(@NonNull View view) {
            bar.getViewTreeObserver().addOnPreDrawListener(this);
        }

        @Override public void onViewDetachedFromWindow(@NonNull View view) {
            if (scrollHide != null) scrollHide.restoreNow();
            showAgain();
            bar.getViewTreeObserver().removeOnPreDrawListener(this);
            // A lean in the middle of its spring would be carried to wherever Instagram mounts the bar next.
            dropGlide();
            pill.dropLean();
            if (couiMotion != null) couiMotion.stop();
            couiHover = null;
            // A catch-up waiting in the queue would hold this bar after it's gone; the next frame
            // after it comes back arranges another.
            pill.cancelCatchUp();
        }

        /** For good: the bar's activity is destroyed. Its listeners come off and the backdrop is let go. */
        void dispose() {
            bar.removeOnAttachStateChangeListener(this);
            bar.getViewTreeObserver().removeOnPreDrawListener(this);
            ValueAnimator running = compacting;
            compacting = null;
            if (running != null) running.cancel();
            ValueAnimator shrinking = scaling;
            scaling = null;
            if (shrinking != null) shrinking.cancel();
            if (!liquid) scaleTo(1f);
            dropGlide();
            pill.dropLean();
            pill.discard();
            if (couiMotion != null) couiMotion.stop();
            couiHover = null;
            putCouiBack();
            if (unclipped != null) {
                unclipped.setClipChildren(unclippedBefore);
                unclipped = null;
            }
            if (couiBar != null) couiBar.discard();
        }

        /** What shows behind the tabs. */
        private final class PillDrawable extends Drawable {
            private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF rect = new RectF();
            private final RectF capsule = new RectF();
            /** The liquid look's pill as drawn this frame, on its way to the compact row, the edge being drawn, and both shapes. */
            private final RectF shrunk = new RectF();
            private final RectF outline = new RectF();
            private final Path shapes = new Path();
            /** The pill's bounds as of the last recording, kept apart from what the drawing is using. */
            private final RectF area = new RectF();
            /** Where the last recording took the glass's backdrop from ({@link #backdropSource}). */
            private final Matrix source = new Matrix();
            @Nullable private RenderNode node;
            /**
             * What was recorded under the bar, with no blur on it, drawn into [node] to be blurred and into
             * [clearNode] to be seen almost as it is, through the lens.
             */
            @Nullable private RenderNode contentNode;
            @Nullable private RenderNode clearNode;
            private boolean clearBroken;
            private boolean recorded;
            private float nodeLeft, nodeTop;
            private int nodeWidth = -1;
            private int nodeHeight = -1;
            /** The blur slider's dp the node's effect was made for (#391). */
            private int nodeBlurDp = -1;
            private boolean drawingBackdrop;
            private float sheenTop = Float.NaN;
            private float sheenBottom = Float.NaN;
            private boolean sheenDark;
            /** Where the capsule is sliding from and to, and when the slide started, on the frame clock. */
            private float fromLeft = Float.NaN, fromRight, toLeft, toRight, nowLeft, nowRight;
            private long slideStart;
            /** How fast the capsule's middle is moving, in px a second, smoothed, and where it was when that was last worked out. */
            private float motion, lastMid = Float.NaN;
            private long lastMotionAt;
            /** While a finger slides the liquid bubble it trails the finger a little: where it is, where the finger is, and when. */
            private float chaseLeft = Float.NaN, chaseGoal;
            private long chaseAt;
            /** How far the glass is pulled toward a finger that is past an end of the bar, in px, and how fast it is going. */
            private float pull, pullSpeed;
            /** Which end the glass is pulled toward, 1 for the right and -1 for the left, or 0 when it isn't. */
            private int pullSide;
            private long pullAt;
            /** The most the pull can reach now, in px, from which the capsule's squash is measured. */
            private float pullLimit = 1f;
            /**
             * How far the glass leans toward a finger sliding along the bar, in px (positive to the right), how fast it
             * is going, when it was last moved, whether it still is, and the most it leans now.
             */
            private float lean, leanSpeed, leanLimit = 1f;
            private long leanAt;
            private boolean leanMoving;
            /** What the lean has put on the bar itself: how far it moved and how much it stretched. Nothing but this is undone. */
            private float leanShiftPx;
            float leanScale = 1f;
            /** How much the bar is scaled up and down by what the glass did to it, which is the whole bar's swell under a finger. */
            float leanScaleY = 1f;
            /** How far the whole bar has swollen under a finger, 0 to 1 of {@link #BAR_SWELL}. */
            private float barSwell;
            /**
             * The springs the capsule and the bar move on ({@link #springMotion}), when they were last moved on the frame
             * clock, whether they drive the capsule this frame, and the capsule at rest on the selected tab: its edges.
             */
            private final GlassSprings.Motion springs = new GlassSprings.Motion();
            private long motionAt;
            private boolean springNow;
            private float restLeft, restRight;
            /**
             * The light under a finger on the pill: how strong it is, 0 to 1, where it sits, in the bar's pixels, when it was
             * last moved, and whether it still is. Its paints, and its gradients, made once for each shade.
             */
            private float touchGlow, glowX, glowY;
            private long glowAt;
            private boolean glowMoving;
            private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint glowRim = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Matrix glowMatrix = new Matrix();
            private final Path glowPath = new Path();
            @Nullable private RadialGradient glowLight, glowDark, rimLight, rimDark;
            /** What the reel behind the glass is lit like, 0 to 255, eased, or NaN while there is no picture of it to tell by. */
            private float lumaSmooth = Float.NaN;
            private long lumaAt;
            private boolean lumaMoving;
            /** Whether the pill has been drawn, so a change of shade fades from something and not from nothing. */
            boolean drawn;
            /** Where the reel's blurred picture goes in the backdrop of a floating pill: left, top, right, bottom. */
            private final float[] underStrip = new float[4];
            /** When a finger took hold of the bubble, and how big it was then, so it swells up from there over the spring. */
            private long heldAt;
            private float heldFrom = 1f;
            /**
             * The liquid bubble is painted over the tabs, in the bar's overlay, so it can show them magnified: where
             * the last frame put it, whether it should be drawn, and whether that has failed on this phone.
             */
            private final RectF layerRect = new RectF();
            private final Path layerPath = new Path();
            private final RectF layerBounds = new RectF();
            private float layerCorner, layerAlpha, layerEnergy;
            /** The lens's shadow and the shine that slides across it. */
            private final Paint enchantPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Matrix enchantMatrix = new Matrix();
            @Nullable private LinearGradient enchantGlint;
            private boolean enchantBroken;
            private int layerColor;
            /** The tabs as they are, recorded each frame, and the lens that bends them as glass would. */
            @Nullable private RenderNode iconsNode;
            @Nullable private GlassLens iconsLens;
            private boolean layerOn, layerBroken, layerAdded;
            private final Drawable layer = new Drawable() {
                @Override public void draw(@NonNull Canvas canvas) {
                    paintBubbleLayer(canvas);
                }

                @Override public void setAlpha(int alpha) { }

                @Override public void setColorFilter(@Nullable android.graphics.ColorFilter colorFilter) { }

                @Override public int getOpacity() {
                    return android.graphics.PixelFormat.TRANSLUCENT;
                }
            };
            /** The size the liquid look's bubble is drawn at now, and at when the slide it is in began (#289). */
            private float bubbleNow = 1f, bubbleFrom = 1f;
            /** Whether the blurred backdrop was drawn into the pill this frame, which the bubble's lens needs. */
            private boolean blurShown;
            @Nullable private GlassLens lens;
            /** The rims of the liquid pill and of Search's circle (#369), a render node each, as both draw in one frame. */
            @Nullable private GlassLens rimLens, circleRim;
            private final Paint bubbleSheen = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint bubbleRim = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Matrix bubbleMatrix = new Matrix();
            private int bubbleShade;
            /** The tab the capsule's middle was over when it last ticked, or -1 before the first frame. */
            private int tickedTab = -1;
            private boolean reported;

            PillDrawable() {
                stroke.setStyle(Paint.Style.STROKE);
                WeakReference<PillDrawable> held = new WeakReference<>(this);
                catchUp = () -> {
                    PillDrawable current = held.get();
                    if (current != null) current.catchUp();
                };
            }

            @Override public void draw(@NonNull Canvas canvas) {
                Trace.beginSection("hushgram:pillDraw");
                try {
                    drawPill(canvas);
                } finally {
                    Trace.endSection();
                }
            }

            /** Puts the pill's bounds in [into], in the bar's coordinates, and says whether it has any. */
            private boolean pillBounds(RectF into) {
                float left = outer;
                float top = gap() + pillInset();
                float right = bar.getWidth() - outer;
                float bottomEdge = bar.getHeight() - room - gap() - pillInset();
                if (right - left <= 0 || bottomEdge - top <= 0) return false;
                into.set(left, top, right, bottomEdge);
                return true;
            }

            /**
             * Moves the pull on a spring toward [want], in px, signed: where a finger past an end of the bar has it,
             * or 0 when none is. It lags the finger a little and, let go of, springs back past the bar's own shape
             * and settles. Without the bubble there is no pull at all.
             */
            private void stepPull(long now, float want, boolean bubble) {
                if (!bubble) {
                    pull = 0f;
                    pullSpeed = 0f;
                    pullSide = 0;
                    pullAt = 0;
                    return;
                }
                int side = want > 0f ? 1 : want < 0f ? -1 : 0;
                float goal = Math.abs(want);
                if (pullSide == 0) {
                    if (side == 0) {
                        pullAt = 0;
                        return;
                    }
                    pullSide = side;
                    pull = 0f;
                    pullSpeed = 0f;
                } else if (side != pullSide) {
                    // Let go of, or gone to the other end: back to none first, and across only once it is.
                    goal = 0f;
                    if (side != 0 && Math.abs(pull) < density * 0.5f) {
                        pullSide = side;
                        pull = 0f;
                        pullSpeed = 0f;
                        goal = Math.abs(want);
                    }
                }
                long gap = pullAt == 0 ? 0L : Math.min(48L, Math.max(0L, now - pullAt));
                pullAt = now;
                float seconds = gap / 1000f;
                int steps = Math.max(1, (int) Math.ceil(seconds / 0.004f));
                float step = seconds / steps;
                float swing = (float) (2d * Math.PI / EDGE_PULL_PERIOD_S);
                float stiffness = swing * swing;
                float damping = 2f * EDGE_PULL_DAMPING * swing;
                for (int i = 0; i < steps; i++) {
                    pullSpeed += (stiffness * (goal - pull) - damping * pullSpeed) * step;
                    pull += pullSpeed * step;
                }
                if (goal == 0f && Math.abs(pull) < 0.25f && Math.abs(pullSpeed) < 4f) {
                    pull = 0f;
                    pullSpeed = 0f;
                    pullSide = 0;
                    pullAt = 0;
                }
            }

            /** Ends the lean at once and lets the bar go back to where Instagram has it. */
            void dropLean() {
                lean = 0f;
                leanSpeed = 0f;
                leanAt = 0;
                leanMoving = false;
                carryLean(null);
            }

            /**
             * Leans the whole bar, not only the pill drawn behind it, so the tabs go with the glass: from [pillArea]'s far
             * end the bar is stretched and moved by the glass's lean, the end the finger is on most. The tabs, the pill,
             * its light and its rim are all drawn on the unleaned bar and carried by it. Null, or no lean, lets the bar
             * go back to where Instagram has it, unless something else has moved it since.
             */
            private void carryLean(@Nullable RectF pillArea) {
                float shift = 0f;
                float stretch = 1f;
                float pivot = 0f;
                boolean wide = pillArea != null && pillArea.width() > 1f;
                if (wide && Math.abs(lean) > 0.05f) {
                    float dir = lean > 0f ? 1f : -1f;
                    float travel = Math.abs(lean);
                    shift = dir * LEAN_FAR * travel;
                    stretch = 1f + (LEAN_NEAR - LEAN_FAR) * travel / pillArea.width();
                    pivot = dir > 0f ? pillArea.left : pillArea.right;
                }
                // The whole bar swells while a finger is on it, about the middle of the pill, and the lean is carried on
                // top of that: swelling first and leaning after is one stretch about the lean's pivot and one shift.
                float gain = springNow ? BAR_SWELL_DP * density / Math.max(1f, pillArea == null ? 1f : pillArea.width()) : BAR_SWELL;
                float swell = wide && barSwell > 0.002f ? 1f + gain * barSwell : 1f;
                float scaleX = stretch * swell;
                float pivotX = pivot;
                if (swell != 1f) {
                    float middle = pillArea.centerX();
                    if (stretch == 1f && shift == 0f) pivotX = middle;
                    else shift += (middle - pivot) * stretch * (1f - swell);
                }
                if (shift == leanShiftPx && scaleX == leanScale && swell == leanScaleY) return;
                // Instagram or another patch moved the bar since: it is theirs now, and left as it is.
                if (bar.getTranslationX() != leanShiftPx || bar.getScaleX() != leanScale || bar.getScaleY() != leanScaleY) {
                    leanShiftPx = 0f;
                    leanScale = 1f;
                    leanScaleY = 1f;
                    return;
                }
                if (shift == 0f && scaleX == 1f && swell == 1f) {
                    bar.setTranslationX(0f);
                    bar.setScaleX(1f);
                    bar.setScaleY(1f);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) bar.resetPivot();
                    else {
                        bar.setPivotX(bar.getWidth() / 2f);
                        bar.setPivotY(bar.getHeight() / 2f);
                    }
                } else {
                    bar.setPivotX(pivotX);
                    if (swell != 1f) bar.setPivotY(pillArea.centerY());
                    bar.setScaleX(scaleX);
                    bar.setScaleY(swell);
                    bar.setTranslationX(shift);
                }
                leanShiftPx = shift;
                leanScale = scaleX;
                leanScaleY = swell;
            }

            /**
             * Where [x], in the bar's pixels as a finger on the screen has them, is on the bar as it is laid out: with the
             * lean and then the whole bar's swell taken out of it, so it can be matched to the tabs and to the pill.
             */
            float localX(float x) {
                return unswelledX(unleanedX(x, lean, rect.left, rect.right), rect.centerX(), leanScaleY);
            }

            /**
             * Moves the glass's lean on a spring toward where a finger sliding along the bar has it, or toward none
             * when no finger does: it follows the finger loosely and, let go of, snaps back past where the pill is and
             * rings a little before it settles. [active] is false where there's no bubble to lean with.
             */
            private void stepLean(long now, boolean active) {
                if (springNow && active) {
                    // The bar is pushed along by the rubber spring, which a finger past the capsule's reach pulls on.
                    float limit = leanLimitPx(outer, density);
                    leanLimit = limit;
                    lean = Math.max(-limit, Math.min(limit, springs.rubber.value));
                    leanSpeed = springs.rubber.velocity;
                    leanAt = 0;
                    leanMoving = !springs.rubber.atRest();
                    return;
                }
                boolean held = !Float.isNaN(dragX);
                float want = 0f;
                if (active && held) {
                    // How far the finger has gone since the slide began, not where it is: a finger that just landed, on
                    // any tab, leans nothing, and the glass stretches only as the finger is dragged along.
                    leanLimit = leanLimitPx(outer, density);
                    float from = Float.isNaN(dragFrom) ? dragX : dragFrom;
                    want = leanGoal(leanTravel(dragX - from, density * LEAN_DEAD_DP), LEAN_GAIN, leanLimit);
                }
                if (!active) {
                    lean = 0f;
                    leanSpeed = 0f;
                }
                if (want == 0f && lean == 0f && leanSpeed == 0f) {
                    leanAt = 0;
                    leanMoving = false;
                    return;
                }
                long gap = leanAt == 0 ? 0L : Math.min(48L, Math.max(0L, now - leanAt));
                leanAt = now;
                float seconds = gap / 1000f;
                int steps = Math.max(1, (int) Math.ceil(seconds / 0.004f));
                float step = seconds / steps;
                float swing = (float) (2d * Math.PI / LEAN_PERIOD_S);
                float stiffness = swing * swing;
                float damping = 2f * (held ? LEAN_DAMPING_HELD : LEAN_DAMPING_FREE) * swing;
                for (int i = 0; i < steps; i++) {
                    leanSpeed += (stiffness * (want - lean) - damping * leanSpeed) * step;
                    lean += leanSpeed * step;
                }
                if (want == 0f && Math.abs(lean) < 0.25f && Math.abs(leanSpeed) < 4f) {
                    lean = 0f;
                    leanSpeed = 0f;
                    leanAt = 0;
                }
                leanMoving = Math.abs(lean - want) > 0.1f || Math.abs(leanSpeed) > 2f;
            }

            private void drawPill(@NonNull Canvas canvas) {
                layerOn = false;
                if (!pillBounds(rect)) return;
                if (couiNow() && couiBar != null) {
                    drawCoui(canvas, couiBar);
                    return;
                }
                if (liquidNow()) {
                    drawLiquid(canvas);
                    return;
                }
                springNow = false;
                springs.reset();
                motionAt = 0;
                stepPull(0L, 0f, false);
                stepLean(0L, false);
                carryLean(null);
                long now = AnimationUtils.currentAnimationTimeMillis();
                float mix = shadeMix(now);
                stepGlow(now);
                stepLuma(now);
                drawn = true;
                float radius = cornerPx(corners, false, rect.height(), density);
                boolean dark = isDark(base);
                underlay(canvas);
                // Light glass has nothing under it to stand out against, so it gets a soft shadow.
                float lit = lightShare(mix);
                if (lit > 0.01f) shadow(canvas, rect, radius, lit);
                boolean blurred = false;
                if (blurWanted && !tries.resting(SystemClock.uptimeMillis())) {
                    // The backdrop is recorded wider than the pill, for a stretched end ({@link #LEAN_REACH_DP}), so it
                    // is cut to the pill here.
                    int saved = canvas.save();
                    shapes.rewind();
                    shapes.addRoundRect(rect, radius, radius, Path.Direction.CW);
                    canvas.clipPath(shapes);
                    blurred = drawBackdrop(canvas);
                    canvas.restoreToCount(saved);
                }
                // The standard pill's rim bends too, round its own corners (#391). Paused, it's the plain pill.
                if (blurred && refract && !HushgramPause.isPaused()) paintRim(canvas, rect, radius);
                fill.setColor(fillNow(blurred, mix));
                canvas.drawRoundRect(rect, radius, radius, fill);

                keepSheen(dark);
                canvas.drawRoundRect(rect, radius, radius, sheen);
                if (touchGlow > 0f) {
                    glowPath.rewind();
                    glowPath.addRoundRect(rect, radius, radius, Path.Direction.CW);
                    paintGlow(canvas, glowPath, rect, glowX, dark);
                }

                drawCapsule(canvas, rect, cornerPx(corners, true, rect.height() - 2 * dp(HIGHLIGHT_INSET_DP), density), 1f);

                stroke.setStrokeWidth(Math.max(1f, density));
                stroke.setColor(mixColor(edge(fromBase), edge(base), mix));
                rect.inset(density / 2f, density / 2f);
                canvas.drawRoundRect(rect, radius, radius, stroke);
                if (touchGlow > 0f) paintTouchRim(canvas, rect, radius, glowX, dark);
                if (glowMoving || lumaMoving || mix < 1f) invalidateSelf();
            }

            /**
             * The liquid look (#65): the pill holding the tabs and Search's circle beside it, both fully round,
             * over the one blurred backdrop clipped to the two, with the standard pill's tint, sheen and edge. A
             * highlight as round marks the tab you're on. On the way to the compact row the pill shrinks to a
             * circle round that tab, and its highlight fades.
             */
            private void drawLiquid(@NonNull Canvas canvas) {
                boolean dark = isDark(base);
                View search = searchTab();
                boolean apart = liquidShapes(rect, search);
                shrunkHolder(holder, bar.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL, compact, shrunk);
                float round = shrunk.height() / 2f;
                long now = AnimationUtils.currentAnimationTimeMillis();
                float mix = shadeMix(now);
                stepGlow(now);
                stepLuma(now);
                drawn = true;
                // A finger sliding along the bar pulls the glass toward it: the pill leans that way, its end by the
                // finger moving most and the other end least, so it is stretched as well as moved, and the tabs on it
                // go with it, as the icons on an iPhone's bar do ({@link #carryLean}).
                stepMotion(now, shrunk, compact <= 0f && !(apart && selectedTab() == search));
                if (springNow) barSwell = Math.max(0f, springs.hold.value);
                stepLean(now, compact <= 0f);
                carryLean(rect);
                // What is behind the glass is drawn once the bar's lean is known, so it holds still under it.
                underlay(canvas);
                float lit = lightShare(mix);
                if (lit > 0.01f) {
                    shadow(canvas, shrunk, round, lit);
                    if (apart) shadow(canvas, circle, circle.height() / 2f, lit);
                }
                shapes.rewind();
                shapes.addRoundRect(shrunk, round, round, Path.Direction.CW);
                if (apart) shapes.addOval(circle, Path.Direction.CW);
                boolean blurred = false;
                if (blurWanted && !tries.resting(SystemClock.uptimeMillis())) {
                    int saved = canvas.save();
                    canvas.clipPath(shapes);
                    blurred = drawBackdrop(canvas);
                    canvas.restoreToCount(saved);
                }
                blurShown = blurred;
                if (blurred && refract) paintRims(canvas, apart);
                fill.setColor(fillNow(blurred, mix));
                canvas.drawPath(shapes, fill);
                keepSheen(dark);
                canvas.drawPath(shapes, sheen);
                // The finger's light on the glass, in the pill's own coordinates, so the lean carries it along.
                float fingerX = touchGlow > 0f ? localX(glowX) : 0f;
                if (touchGlow > 0f) {
                    // The whole glass lights up under a finger, and the light is brightest where the finger is.
                    paintWash(canvas, shapes, dark);
                    paintGlow(canvas, shapes, shrunk, fingerX, dark);
                }

                View selected = selectedTab();
                RectF within = apart && selected != null && selected == search ? circle : shrunk;
                drawCapsule(canvas, within, Math.max(0f, within.height() / 2f - dp(HIGHLIGHT_INSET_DP)), 1f - compact);

                stroke.setStrokeWidth(Math.max(1f, density));
                stroke.setColor(mixColor(edge(fromBase), edge(base), mix));
                float half = density / 2f;
                outline.set(shrunk);
                outline.inset(half, half);
                canvas.drawRoundRect(outline, outline.height() / 2f, outline.height() / 2f, stroke);
                if (apart) {
                    outline.set(circle);
                    outline.inset(half, half);
                    canvas.drawOval(outline, stroke);
                }
                if (touchGlow > 0f) {
                    outline.set(shrunk);
                    outline.inset(half, half);
                    paintRimWash(canvas, outline, outline.height() / 2f, dark);
                    paintTouchRim(canvas, outline, outline.height() / 2f, fingerX, dark);
                    if (apart) {
                        outline.set(circle);
                        outline.inset(half, half);
                        paintRimWash(canvas, outline, outline.height() / 2f, dark);
                        paintTouchRim(canvas, outline, outline.height() / 2f, fingerX, dark);
                    }
                }
                if (leanMoving || glowMoving || lumaMoving || mix < 1f || (springNow && springs.busy())) invalidateSelf();
            }

            /**
             * Moves the springs the capsule and the bar run on ({@link #springMotion}) on to [now] and says where they are
             * sent: the capsule's middle goes after a finger down on the pill from the moment it lands, kept where the capsule
             * can reach ({@link GlassSprings#clamp}), or after the tab that was tapped and is about to open, or the one just
             * opened and not yet marked selected, or the selected tab. The bar is held out while a finger is on it, and pushed
             * sideways by the part of the way the finger has gone past where the capsule can. [within] is the pill the
             * capsule is in and [on] says whether the springs drive it at all this frame (not on the way to the compact row,
             * or with Search in a circle of its own, nor with the springs switched off).
             */
            private void stepMotion(long now, RectF within, boolean on) {
                View selected = selectedTab();
                springNow = on && springMotion && selected != null && within.width() > 1f;
                if (!springNow) {
                    springs.reset();
                    motionAt = 0;
                    return;
                }
                float inset = dp(HIGHLIGHT_INSET_DP);
                float grow = dp(HIGHLIGHT_GROW_DP);
                restLeft = Math.max(within.left + inset, selected.getLeft() + selected.getTranslationX() - grow);
                restRight = Math.min(within.right - inset, selected.getRight() + selected.getTranslationX() + grow);
                float restWidth = Math.max(1f, restRight - restLeft);
                float min = within.left + inset + restWidth / 2f;
                float max = within.right - inset - restWidth / 2f;
                float aim = (restLeft + restRight) / 2f;
                boolean held = false;
                float pushed = 0f;
                boolean ours = bar.getScaleX() == leanScale && bar.getScaleY() == leanScaleY;
                long uptime = SystemClock.uptimeMillis();
                View stay = stayTab;
                if (stay != null && (stay.isSelected() || uptime >= stayUntil || stay.getParent() != bar)) {
                    stayTab = null;
                    stay = null;
                }
                if (!Float.isNaN(dragX)) {
                    // The finger on the pill is not where it is on the screen, as the bar leans and swells under it.
                    float finger = localX(dragX);
                    aim = GlassSprings.clamp(finger, min, max);
                    held = true;
                    float over = finger - aim;
                    float dead = density * EDGE_PULL_DEAD_DP;
                    over = Math.abs(over) <= dead ? 0f : over - Math.signum(over) * dead;
                    pushed = GlassSprings.rubberBand(over, leanLimitPx(outer, density), EDGE_PULL_RUBBER);
                } else if (touching && ours) {
                    aim = GlassSprings.clamp(localX(touchX), min, max);
                    held = true;
                } else if (glideTab != null && glideTab.getParent() == bar) {
                    aim = GlassSprings.clamp(middleOf(glideTab), min, max);
                } else if (stay != null) {
                    aim = GlassSprings.clamp(middleOf(stay), min, max);
                }
                springs.aim(aim);
                springs.grip(held || touching, pushed);
                float seconds = motionAt == 0 ? 0f : Math.min(0.064f, Math.max(0L, now - motionAt) / 1000f);
                motionAt = now;
                if (!animationsOn()) {
                    springs.settle();
                } else {
                    springs.step(seconds, within.width());
                }
                if (glideTab != null && !touching && Float.isNaN(dragX)) {
                    float reach = glideReach(glideTab);
                    if (Math.abs(springs.x.value - springs.x.target) <= reach) {
                        // The capsule is there: the tab opens, after this frame, from the view's own queue.
                        bar.post(glideLate);
                    }
                }
            }

            /** Where [tab]'s middle is, in the bar's pixels as it is laid out. */
            private float middleOf(View tab) {
                return tab.getLeft() + tab.getTranslationX() + tab.getWidth() / 2f;
            }

            /** How near, in px, the capsule has to be to [tab] for it to open: a share of the gap between two tabs. */
            private float glideReach(View tab) {
                int shown = 0;
                for (int i = 0; i < bar.getChildCount(); i++) {
                    View child = bar.getChildAt(i);
                    if (child.getVisibility() == View.VISIBLE && child.getWidth() > 0) shown++;
                }
                float gap = rect.width() / Math.max(2, shown);
                return GLIDE_ARRIVED * gap;
            }

            /** The ColorOS bar: its glass over what's under the bar, or a solid pill without the blur. */
            private void drawCoui(@NonNull Canvas canvas, CouiBar colorOs) {
                drawn = true;
                underlay(canvas);
                boolean frosted = blurWanted && !tries.resting(SystemClock.uptimeMillis())
                        && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && canvas.isHardwareAccelerated();
                if (frosted && (contentNode == null || !recorded)) recordBackdrop();
                colorOs.draw(canvas, rect, isDark(base), base, frosted && recorded ? contentNode : null, nodeLeft,
                        nodeTop, DOWNSAMPLE, couiMotion);
            }

            /**
             * What shows round the pill: over Instagram's bar, the reel blurred while Blur the bars around
             * a reel has one ({@link #strip}, #258) or else the bar's own colour with a reel's ambient light
             * over it ({@link #glow}, #487), and nothing round a floating pill.
             */
            private void underlay(@NonNull Canvas canvas) {
                // What is round the pill is behind the glass, so it stays where it is on the screen while the bar leans.
                int saved = canvas.save();
                try {
                    holdStill(canvas);
                    underlayStill(canvas);
                } finally {
                    canvas.restoreToCount(saved);
                }
            }

            private void underlayStill(@NonNull Canvas canvas) {
                // The content stops above the bar, so something has to fill round the pill. A floating
                // pill has the screens running on behind it, all but Reels, which stop above its slot: the
                // reel runs on there, blurred, where it would be black.
                if (floating) {
                    if (stripUnder.test(bar)) strip.paint(canvas, 0, 0, bar.getWidth(), bar.getHeight());
                    return;
                }
                if (!strip.paint(canvas, 0, 0, bar.getWidth(), bar.getHeight())) {
                    fill.setColor(base);
                    canvas.drawRect(0, 0, bar.getWidth(), bar.getHeight(), fill);
                    glow.paint(canvas, bar);
                }
            }

            /** How much of the glass is light now, 0 to 1: the shade it is in, and the one it is leaving, by how far through it is. */
            private float lightShare(float mix) {
                return (isDark(base) ? 0f : mix) + (isDark(fromBase) ? 0f : 1f - mix);
            }

            /**
             * The glass's fill now: the tint of the shade it left fading into the one it is in, each firmer where the
             * reel behind it is the shade it has to read against ({@link #contrastBoost}).
             */
            private int fillNow(boolean blurred, float mix) {
                float scale = opacityScale();
                int to = tint(base, blurred, scale * contrastBoost(isDark(base), lumaSmooth));
                if (mix >= 1f) return to;
                int from = tint(fromBase, blurred, scale * contrastBoost(isDark(fromBase), lumaSmooth));
                return mixColor(from, to, mix);
            }

            /** Eases how bright the reel behind the glass is, from the picture of it Reels keeps, or forgets it with none. */
            private void stepLuma(long now) {
                float target = backdropLuma.of(bar);
                if (!(target >= 0f)) {
                    lumaSmooth = Float.NaN;
                    lumaAt = 0;
                    lumaMoving = false;
                    return;
                }
                if (Float.isNaN(lumaSmooth) || lumaAt == 0) {
                    lumaSmooth = target;
                } else {
                    long gap = Math.min(64L, Math.max(0L, now - lumaAt));
                    lumaSmooth += (target - lumaSmooth) * (1f - (float) Math.exp(-gap / LUMA_FOLLOW_MS));
                }
                lumaAt = now;
                lumaMoving = Math.abs(target - lumaSmooth) > 1.5f;
            }

            /**
             * Moves the light toward the finger on the pill and up or down to the strength it has: quick to come on, slow
             * to fade, timed by the frame clock. It lands where the finger does, and stays where it was as it fades.
             */
            private void stepGlow(long now) {
                long gap = glowAt == 0 ? 0L : Math.min(64L, Math.max(0L, now - glowAt));
                glowAt = now;
                if (touching) {
                    if (touchGlow <= 0.001f) {
                        glowX = touchX;
                        glowY = touchY;
                    } else {
                        float follow = 1f - (float) Math.exp(-gap / GLOW_FOLLOW_MS);
                        glowX += (touchX - glowX) * follow;
                        glowY += (touchY - glowY) * follow;
                    }
                }
                touchGlow = glowStep(touchGlow, touching ? 1f : 0f, gap);
                barSwell = swellStep(barSwell, touching ? 1f : 0f, gap);
                glowMoving = touching || touchGlow > 0.002f;
                if (!glowMoving) {
                    touchGlow = 0f;
                    barSwell = 0f;
                    glowAt = 0;
                }
            }

            /**
             * Lights [shape], the pill [box], with the finger's glow centred at [x] across and level with the finger: bright
             * under it and falling away as a smoother step does, to nothing {@link #GLOW_RADIUS_H} pill heights out. Light
             * on dark glass, a faint shade on light glass, which has no brighter to go.
             */
            private void paintGlow(Canvas canvas, Path shape, RectF box, float x, boolean dark) {
                RadialGradient shader = dark ? glowDark : glowLight;
                if (shader == null) {
                    shader = new RadialGradient(0f, 0f, 1f, falloff(dark ? 0xffffff : 0x000000), FALLOFF_AT, Shader.TileMode.CLAMP);
                    if (dark) glowDark = shader;
                    else glowLight = shader;
                }
                float radius = box.height() * GLOW_RADIUS_H;
                glowMatrix.setScale(radius, radius);
                glowMatrix.postTranslate(x, glowCenterY(glowY, box.top, box.bottom));
                shader.setLocalMatrix(glowMatrix);
                glowPaint.setShader(shader);
                glowPaint.setStyle(Paint.Style.FILL);
                glowPaint.setAlpha(Math.round(255f * touchGlow * (dark ? GLOW_DARK : GLOW_LIGHT)));
                canvas.drawPath(shape, glowPaint);
            }

            /**
             * Lights all of [shape], the glass, a little, whatever the finger's place: the whole bar brightens under a
             * finger on it, as the glass on an iPhone does, and not only the part the finger is near. Light on dark glass,
             * a faint shade on light glass.
             */
            private void paintWash(Canvas canvas, Path shape, boolean dark) {
                glowPaint.setShader(null);
                glowPaint.setStyle(Paint.Style.FILL);
                glowPaint.setColor(dark ? 0xffffffff : 0xff000000);
                glowPaint.setAlpha(Math.round(255f * touchGlow * (dark ? WASH_DARK : WASH_LIGHT)));
                canvas.drawPath(shape, glowPaint);
            }

            /** Lights the whole edge of the glass, [edge] with corners of [corner], as {@link #paintWash} lights its face. */
            private void paintRimWash(Canvas canvas, RectF edge, float corner, boolean dark) {
                glowRim.setShader(null);
                glowRim.setStyle(Paint.Style.STROKE);
                glowRim.setStrokeWidth(Math.max(1f, density * RIM_DP));
                glowRim.setColor(dark ? 0xffffffff : 0xff000000);
                glowRim.setAlpha(Math.round(255f * touchGlow * (dark ? RIM_WASH_DARK : RIM_WASH_LIGHT)));
                canvas.drawRoundRect(edge, corner, corner, glowRim);
            }

            /**
             * Lights the edge of the glass, [edge] with corners of [corner], near the finger at [x]: the rim the light
             * from the finger catches, brightest straight across from it and gone {@link #GLOW_RIM_H} pill heights away.
             */
            private void paintTouchRim(Canvas canvas, RectF edge, float corner, float x, boolean dark) {
                RadialGradient shader = dark ? rimDark : rimLight;
                if (shader == null) {
                    shader = new RadialGradient(0f, 0f, 1f, falloff(dark ? 0xffffff : 0x000000), FALLOFF_AT, Shader.TileMode.CLAMP);
                    if (dark) rimDark = shader;
                    else rimLight = shader;
                }
                float radius = edge.height() * GLOW_RIM_H;
                glowMatrix.setScale(radius, radius);
                glowMatrix.postTranslate(x, edge.centerY());
                shader.setLocalMatrix(glowMatrix);
                glowRim.setShader(shader);
                glowRim.setStyle(Paint.Style.STROKE);
                glowRim.setStrokeWidth(Math.max(1f, density * RIM_DP));
                glowRim.setAlpha(Math.round(255f * touchGlow * (dark ? RIM_DARK : RIM_LIGHT)));
                canvas.drawRoundRect(edge, corner, corner, glowRim);
            }

            /** The soft shadow light glass gets round [shape], whose corners are [radius], at [share] of its strength. */
            private void shadow(@NonNull Canvas canvas, RectF shape, float radius, float share) {
                int alpha = Math.max(1, Math.round(0x06 * Math.min(1f, share)));
                for (int i = 6; i >= 1; i--) {
                    float spread = i * density * 0.8f;
                    fill.setColor(alpha << 24);
                    capsule.set(shape.left - spread, shape.top - spread / 3f + density,
                            shape.right + spread, shape.bottom + spread);
                    canvas.drawRoundRect(capsule, radius + spread, radius + spread, fill);
                }
            }

            /** Makes the sheen's gradient again when the pill's height or the glass's shade changed. */
            private void keepSheen(boolean dark) {
                if (sheenTop != rect.top || sheenBottom != rect.bottom || sheenDark != dark) {
                    sheenTop = rect.top;
                    sheenBottom = rect.bottom;
                    sheenDark = dark;
                    sheen.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                            sheenTop(dark), 0x00ffffff, Shader.TileMode.CLAMP));
                }
            }

            /**
             * The lighter capsule behind the selected tab, kept inside [within] with corners of [corner] and drawn
             * at [share] of its strength. When the tab changes it slides to the new one over {@link #SLIDE_MS},
             * eased out, timed by the frame clock rather than by counting frames, so a dropped frame doesn't make
             * it jump and it takes as long at 120 Hz as at 60. The liquid look's bubble slides there instead on a critically damped
             * spring ({@link #slideSpring}), quick and never past the tab, stretching and flattening with its speed; a finger
             * holding it swells it by {@link #BUBBLE_HELD_SWELL} on a bouncier one ({@link #springProgress}). Below full strength,
             * on the way to the liquid look's compact row, it stays on the tab as the tab moves.
             */
            private void drawCapsule(Canvas canvas, RectF within, float corner, float share) {
                View selected = selectedTab();
                if (selected == null) return;
                float grow = dp(HIGHLIGHT_GROW_DP);
                float inset = dp(HIGHLIGHT_INSET_DP);
                float targetLeft = Math.max(within.left + inset, selected.getLeft() + selected.getTranslationX() - grow);
                float targetRight = Math.min(within.right - inset, selected.getRight() + selected.getTranslationX() + grow);
                long now = AnimationUtils.currentAnimationTimeMillis();
                if (springNow && share >= 1f) {
                    drawSpringCapsule(canvas, within, corner, now, targetLeft, targetRight);
                    return;
                }
                float pullWant = 0f;
                if (Float.isNaN(dragX)) {
                    chaseLeft = Float.NaN;
                    heldAt = 0;
                } else if (heldAt == 0) {
                    heldAt = now;
                    heldFrom = bubbleNow;
                }
                if (!Float.isNaN(dragX)) {
                    // A finger slides it (#136): it sits on the finger, as wide as the selected tab's, and
                    // ticks for each tab it crosses. Once the finger lifts it slides from here to the tab.
                    float width = targetRight - targetLeft;
                    // The glass leans, so where the finger is on the pill is not where it is on the screen.
                    float finger = localX(dragX);
                    float goal = followLeft(finger, width, rect.left + inset, rect.right - inset);
                    // Past the end of what the capsule can reach the finger pulls on it, never past the room at the bar's sides.
                    pullLimit = pullLimitPx(outer, inset, width, density, lean);
                    if (share >= 1f) pullWant = edgePull(finger, width, rect.left + inset, rect.right - inset, pullLimit,
                            density * EDGE_PULL_DEAD_DP);
                    if (!liquidNow() || Float.isNaN(chaseLeft) || now - chaseAt > 100) {
                        chaseLeft = goal;
                        chaseAt = now;
                    } else if (now > chaseAt) {
                        // The bubble is a drop of liquid, so it lags the finger a little and catches up.
                        chaseLeft += (goal - chaseLeft) * (1f - (float) Math.exp(-(now - chaseAt) / BUBBLE_CHASE_MS));
                        chaseAt = now;
                    }
                    chaseGoal = goal;
                    fromLeft = nowLeft = toLeft = chaseLeft;
                    fromRight = nowRight = toRight = toLeft + width;
                    slideStart = now - SPRING_MS;
                    tickedThisSlide = false;
                    bubbleNow = bubbleFrom = heldFrom + (1f + BUBBLE_HELD_SWELL - heldFrom) * springProgress(now - heldAt);
                } else if (Float.isNaN(fromLeft) || share < 1f) {
                    fromLeft = nowLeft = toLeft = targetLeft;
                    fromRight = nowRight = toRight = targetRight;
                    slideStart = now - SPRING_MS;
                    bubbleNow = bubbleFrom = 1f;
                } else if (Math.abs(targetLeft - toLeft) > 0.5f || Math.abs(targetRight - toRight) > 0.5f) {
                    tickedThisSlide = false;
                    fromLeft = nowLeft;
                    fromRight = nowRight;
                    toLeft = targetLeft;
                    toRight = targetRight;
                    slideStart = slideStartAt(now);
                    bubbleFrom = bubbleNow;
                }
                boolean bubble = liquidNow() && share > 0f;
                stepPull(now, pullWant, bubble);
                long elapsed = now - slideStart;
                float progress = bubble ? slideSpring(elapsed) : slideProgress(elapsed);
                if (Float.isNaN(dragX)) bubbleNow = bubble ? bubbleScale(elapsed, bubbleFrom) : 1f;
                else if (!bubble) bubbleNow = bubbleFrom = 1f;
                nowLeft = fromLeft + (toLeft - fromLeft) * progress;
                nowRight = fromRight + (toRight - fromRight) * progress;
                if (progress > 1f) {
                    // Past the tab, on the spring's way back: the bubble squashes against the pill's end rather than leave it.
                    capsule.set(Math.max(nowLeft, within.left + inset), within.top + inset,
                            Math.min(nowRight, within.right - inset), within.bottom - inset);
                } else {
                    capsule.set(nowLeft, within.top + inset, nowRight, within.bottom - inset);
                }
                // The tabs lean with the glass, so the tab the bubble is over is where it is on the unleaned bar.
                tick((nowLeft + nowRight) / 2f);
                // The bubble stretches along its way and gives up a little height, as a drop of liquid does
                // when it's pulled: the faster it is really moving, whether a finger drags it or the spring
                // carries it, the more, and more at the edge it leads with. At rest it's as it was.
                float mid = (nowLeft + nowRight) / 2f;
                if (!bubble) {
                    motion = 0f;
                    lastMid = Float.NaN;
                } else if (Float.isNaN(lastMid) || now - lastMotionAt > 100) {
                    motion = 0f;
                    lastMid = mid;
                    lastMotionAt = now;
                } else if (now > lastMotionAt) {
                    long gap = now - lastMotionAt;
                    float measured = (mid - lastMid) * 1000f / gap;
                    motion += (measured - motion) * (1f - (float) Math.exp(-gap / BUBBLE_MOTION_MS));
                    lastMid = mid;
                    lastMotionAt = now;
                }
                float wider = stretchDp(motion / density);
                boolean stretching = bubble && wider * density > 0.5f;
                if (stretching) {
                    float extra = wider * density;
                    float lead = motion >= 0f ? BUBBLE_STRETCH_LEAD : 1f - BUBBLE_STRETCH_LEAD;
                    float squash = capsule.height() * (1f - squashKept(wider)) / 2f;
                    float stretchedLeft = capsule.left - extra * (1f - lead);
                    float stretchedRight = capsule.right + extra * lead;
                    // The stretch doesn't carry an edge out past the end of what the bubble is in, but a bubble
                    // that is already out of it, on its way to or from Search's circle, is left whole.
                    if (capsule.left >= within.left && stretchedLeft < within.left) stretchedLeft = within.left;
                    if (capsule.right <= within.right && stretchedRight > within.right) stretchedRight = within.right;
                    capsule.set(stretchedLeft, capsule.top + squash, stretchedRight, capsule.bottom - squash);
                    corner = Math.min(corner, capsule.height() / 2f);
                }
                // Pulled by a finger past the end of the bar, the capsule reaches out toward it and thins a little.
                if (bubble && pullSide != 0 && pull != 0f) {
                    float reach = pull * EDGE_PULL_CAPSULE;
                    if (pullSide > 0) capsule.right += reach;
                    else capsule.left -= reach;
                    float thinned = Math.max(0f, Math.min(1f, pull / pullLimit));
                    float squash = capsule.height() * EDGE_PULL_SQUASH * thinned / 2f;
                    capsule.set(capsule.left, capsule.top + squash, capsule.right, capsule.bottom - squash);
                    corner = Math.min(corner, capsule.height() / 2f);
                }
                int color = mixColor(highlight(fromBase), highlight(base), shadeMix(now));
                if (share < 1f) color = (color & 0x00ffffff) | (scaledAlpha(Color.alpha(color), Math.max(0f, share)) << 24);
                fill.setColor(color);
                if (bubble && bubbleNow != 1f) {
                    float swell = (bubbleNow - 1f) / 2f;
                    float wasLeft = capsule.left;
                    float wasTop = capsule.top;
                    float wasRight = capsule.right;
                    float wasBottom = capsule.bottom;
                    capsule.inset(-capsule.width() * swell, -capsule.height() * swell);
                    if (swell > 0f) {
                        // As on an iPhone, a swollen capsule fills the pill it is in out to a hair's breadth of its edge and
                        // no further: the first and last tab's capsule stays flush with the pill's end rather than coming
                        // out past it. An edge that was already outside the pill (pulled by a finger, or on its way to
                        // Search's circle) is left to grow.
                        float rim = density * SWELL_RIM_DP;
                        capsule.set(heldLow(capsule.left, wasLeft, within.left, rim),
                                heldLow(capsule.top, wasTop, within.top, rim),
                                heldHigh(capsule.right, wasRight, within.right, rim),
                                heldHigh(capsule.bottom, wasBottom, within.bottom, rim));
                    }
                    corner = Math.min(corner * bubbleNow, capsule.height() / 2f);
                }
                // Whatever pulled, swelled and leaned it, the capsule stops a few dp short of the bar's own edge, as drawn.
                if (bubble && (pullSide != 0 || lean != 0f || bubbleNow > 1.02f)) {
                    float edge = density * EDGE_PULL_MARGIN_DP;
                    float farRight = localX(bar.getWidth() - edge);
                    float farLeft = localX(edge);
                    if (capsule.right > farRight) capsule.right = Math.max(capsule.left + 1f, farRight);
                    if (capsule.left < farLeft) capsule.left = Math.min(capsule.right - 1f, farLeft);
                }
                // How much the capsule has let go of its flat fill: held by a finger, or on the move, or stretched.
                float held = bubble ? Math.max(0f, Math.min(1f, (bubbleNow - 1f) / BUBBLE_HELD_SWELL)) : 0f;
                float lifted = 0f;
                if (bubble) {
                    float travelPx = (toLeft + toRight - fromLeft - fromRight) / 2f;
                    float slide = elapsed < SLIDE_SPRING_MS && Math.abs(travelPx) > density * 6f
                            ? (float) Math.sin(Math.PI * Math.min(1d, elapsed / (SLIDE_SPRING_MS * 0.9d))) : 0f;
                    float moving = Math.max((float) Math.sqrt(Math.min(1f, Math.max(0f, wider - 0.3f) / LENS_MOVE_DP)), slide);
                    float raw = Math.max(held, moving);
                    lifted = raw * raw * (3f - 2f * raw);
                }
                if (LENS_OVER_TABS && bubble && share >= 1f && layerAdded && !layerBroken && canvas.isHardwareAccelerated()) {
                    // As on iOS 26: at rest the selected tab has a flat capsule, and the glass lens only lifts off
                    // it while a finger holds it or it is on its way, then settles back into the capsule.
                    // How much the lens is on the move, from how far it is stretched and from the slide it is on, so
                    // an ordinary move shows it as well as a fast one.
                    float travelPx = (toLeft + toRight - fromLeft - fromRight) / 2f;
                    float slide = elapsed < SLIDE_SPRING_MS && Math.abs(travelPx) > density * 6f
                            ? (float) Math.sin(Math.PI * Math.min(1d, elapsed / (SLIDE_SPRING_MS * 0.9d))) : 0f;
                    float move = Math.max((float) Math.sqrt(Math.min(1f, Math.max(0f, wider - 0.3f) / LENS_MOVE_DP)), 0.85f * slide);
                    float raw = Math.max(held, move);
                    float lift = raw * raw * (3f - 2f * raw);
                    // How much the glass bends and smears what's under it: clear at rest, a little when held, most on the move.
                    layerEnergy = Math.max(move * move * (3f - 2f * move), 0.45f * held);
                    if (lift > 0.01f) {
                        // Over the tabs, so the lens can bend them (#paintBubbleLayer).
                        layerRect.set(capsule);
                        layerCorner = corner;
                        layerColor = color;
                        layerAlpha = lift;
                        layerOn = true;
                        layer.setBounds(0, 0, bar.getWidth(), bar.getHeight());
                    }
                    if (lift < 0.99f) {
                        fill.setColor((color & 0x00ffffff) | (scaledAlpha(Color.alpha(color), 1f - lift) << 24));
                        canvas.drawRoundRect(capsule, corner, corner, fill);
                    }
                } else {
                    if (bubble && LENS_OVER_TABS) paintLens(canvas, corner);
                    if (bubble && !LENS_OVER_TABS) {
                        if (share > 0f) paintCapsule(canvas, corner, color, lifted);
                    } else {
                        fill.setColor(color);
                        if (share > 0f) canvas.drawRoundRect(capsule, corner, corner, fill);
                        if (bubble) paintBubble(canvas, corner, share);
                    }
                }
                boolean chasing = bubble && !Float.isNaN(chaseLeft) && Math.abs(chaseGoal - chaseLeft) > 0.5f;
                boolean swelling = bubble && heldAt != 0 && now - heldAt < SPRING_MS;
                if (stretching || chasing || swelling || layerOn || (bubble && pullSide != 0) || elapsed < (bubble ? SPRING_MS : SLIDE_MS)) invalidateSelf();
            }

            /**
             * The capsule on its springs ({@link #springMotion}, {@link #stepMotion}): its middle is where the capsule's
             * spring is, kept inside the pill so it never comes out of its ends, and it is as wide as the spring that
             * stretches it with its speed says and as high as that leaves it, so what it gains across it gives up in
             * height, as a drop of liquid does. The whole bar swelling under a finger carries it, so it needs no swell of
             * its own. [targetLeft] and [targetRight] are its edges at rest on the selected tab.
             */
            private void drawSpringCapsule(Canvas canvas, RectF within, float corner, long now, float targetLeft,
                    float targetRight) {
                float inset = dp(HIGHLIGHT_INSET_DP);
                float restWidth = Math.max(1f, targetRight - targetLeft);
                float restHeight = Math.max(1f, within.height() - 2f * inset);
                float stretch = Math.max(1f, springs.width.value);
                float width = Math.min(restWidth * stretch, Math.max(1f, within.width() - 2f * inset));
                float height = restHeight / (float) Math.sqrt(stretch);
                float middle = GlassSprings.clamp(springs.x.value, within.left + inset + width / 2f, within.right - inset - width / 2f);
                float centerY = within.centerY();
                capsule.set(middle - width / 2f, centerY - height / 2f, middle + width / 2f, centerY + height / 2f);
                corner = Math.min(corner, height / 2f);
                // The tab the capsule is over ticks under a sliding finger, one tick for each tab it passes. Landing on a tab,
                // and a glide after a tap or a lift, are silent but keep the tab it is over, so the next slide doesn't tick for it.
                tickedThisSlide = Float.isNaN(dragX);
                tick(middle);
                // What the old slide kept is kept level with where the capsule is, in case the springs are handed back to it.
                fromLeft = nowLeft = toLeft = middle - width / 2f;
                fromRight = nowRight = toRight = middle + width / 2f;
                slideStart = now - SPRING_MS;
                chaseLeft = Float.NaN;
                heldAt = 0;
                bubbleNow = bubbleFrom = 1f;
                pull = 0f;
                pullSpeed = 0f;
                pullSide = 0;
                int color = mixColor(highlight(fromBase), highlight(base), shadeMix(now));
                float held = Math.max(0f, Math.min(1f, springs.hold.value));
                float widerDp = (stretch - 1f) * restWidth / density;
                float moving = (float) Math.sqrt(Math.min(1f, Math.max(0f, widerDp - 0.3f) / LENS_MOVE_DP));
                float raw = Math.max(held, moving);
                paintCapsule(canvas, corner, color, raw * raw * (3f - 2f * raw));
                if (springs.busy()) invalidateSelf();
            }

            /**
             * The lens under the bubble (#289): the blurred backdrop magnified a little, on Android 13 and newer and
             * only where the pill is blurred. The pill's tint goes back over it so the bubble reads as part of the pill.
             */
            private boolean paintLens(Canvas canvas, float corner) {
                if (!blurShown || !GlassLens.supported()) return false;
                GlassLens made = lens;
                if (made == null) {
                    made = new GlassLens();
                    lens = made;
                }
                RenderNode clear = clearNode;
                made.energy(layerOn ? layerEnergy : 0f);
                made.look(density, isDark(base), base);
                holdStill(made);
                if (made.paint(canvas, clear != null ? clear : node, nodeLeft, nodeTop, DOWNSAMPLE, bar.getWidth(), bar.getHeight(), capsule, corner)) {
                    // Clear glass takes no tint of the pill's: it shows what is behind it.
                    if (clear == null) {
                        fill.setColor(tint(base, true, opacityScale()));
                        canvas.drawRoundRect(capsule, corner, corner, fill);
                    }
                    return true;
                }
                return false;
            }

            /** Puts the layer the bubble is painted in on the bar, over its tabs. */
            private void attachLayer() {
                if (layerAdded) return;
                try {
                    bar.getOverlay().add(layer);
                    layerAdded = true;
                } catch (Throwable failure) {
                    layerBroken = true;
                    diagnose("bubble layer not added", failure);
                }
            }

            /**
             * The liquid bubble over the tabs: the lens and its tint, which hide the tabs under it, then those
             * tabs again a little bigger and in the accent colour, only where the bubble is, and then its light
             * and rim. If anything about that fails the bubble goes back to being drawn under the tabs.
             */
            private void paintBubbleLayer(@NonNull Canvas canvas) {
                if (!layerOn || layerBroken || bar.getBackground() != this) return;
                int faded = -1;
                try {
                    capsule.set(layerRect);
                    if (layerAlpha < 0.99f) {
                        layerBounds.set(capsule);
                        layerBounds.inset(-dp(14), -dp(14));
                        faded = canvas.saveLayerAlpha(layerBounds, Math.round(255f * layerAlpha));
                    }
                    float corner = layerCorner;
                    if (!enchantBroken) {
                        try {
                            paintShadow(canvas, corner);
                        } catch (Throwable failure) {
                            enchantBroken = true;
                            diagnose("lens shadow failed", failure);
                        }
                    }
                    if (!paintLens(canvas, corner)) {
                        fill.setColor(base | 0xff000000);
                        canvas.drawRoundRect(capsule, corner, corner, fill);
                    }
                    // The lens is clear glass: only a faint lift of colour over it, so what's seen through it shows.
                    fill.setColor((layerColor & 0x00ffffff) | (scaledAlpha(Color.alpha(layerColor), LENS_FILL_SHARE) << 24));
                    canvas.drawRoundRect(capsule, corner, corner, fill);
                    if (!bendTabs(canvas, corner)) magnifyTabs(canvas, corner);
                    paintBubble(canvas, corner, 0.5f);
                    if (!enchantBroken) {
                        try {
                            paintEnchant(canvas, corner);
                        } catch (Throwable failure) {
                            enchantBroken = true;
                            diagnose("lens enchantment failed", failure);
                        }
                    }
                } catch (Throwable failure) {
                    layerBroken = true;
                    layerOn = false;
                    diagnose("bubble layer failed", failure);
                    bar.invalidate();
                } finally {
                    if (faded >= 0) canvas.restoreToCount(faded);
                }
            }

            /**
             * The selected tab's capsule as iOS 26 draws it: at rest the glass's colour a little darker, flat, with a
             * soft edge; while it is held or slides ([lifted] 0 to 1) it goes pale across the middle and keeps the darker
             * colour as a soft rim a few dp deep, as a clear lens does. The tabs over it stay as they are.
             */
            private void paintCapsule(@NonNull Canvas canvas, float corner, int color, float lifted) {
                int alpha = Color.alpha(color);
                boolean dark = isDark(base);
                float middle = 1f - (dark ? 0.45f : 0.64f) * lifted;
                fill.setColor((color & 0x00ffffff) | (scaledAlpha(alpha, middle) << 24));
                canvas.drawRoundRect(capsule, corner, corner, fill);
                enchantPaint.setShader(null);
                enchantPaint.setStyle(Paint.Style.STROKE);
                enchantPaint.setColor(color | 0xff000000);
                float line = density * 1.1f;
                enchantPaint.setStrokeWidth(line);
                float left = capsule.left, top = capsule.top, right = capsule.right, bottom = capsule.bottom;
                // The edge is soft: two faint rings just outside it.
                for (int ring = 0; ring < 2; ring++) {
                    float out = density * (0.45f + ring * 0.95f);
                    layerBounds.set(left - out, top - out, right + out, bottom + out);
                    enchantPaint.setAlpha(Math.round(alpha * (0.34f - 0.16f * ring)));
                    canvas.drawRoundRect(layerBounds, corner + out, corner + out, enchantPaint);
                }
                // The rim kept while lifted: strongest at the edge, gone five dp in.
                if (lifted > 0.01f) {
                    for (int ring = 0; ring < 5; ring++) {
                        float in = density * (0.55f + ring * 1.0f);
                        if (right - left <= 2f * in || bottom - top <= 2f * in) break;
                        layerBounds.set(left + in, top + in, right - in, bottom - in);
                        float fade = 1f - ring / 5f;
                        enchantPaint.setAlpha(Math.round(alpha * (dark ? 0.5f : 0.9f) * lifted * fade * fade));
                        canvas.drawRoundRect(layerBounds, Math.max(0f, corner - in), Math.max(0f, corner - in), enchantPaint);
                    }
                }
            }

            /**
             * The soft shadow the lens casts on the bar round it, a little more below it, as a piece of glass lifted off
             * the surface does.
             */
            private void paintShadow(@NonNull Canvas canvas, float corner) {
                enchantPaint.setShader(null);
                enchantPaint.setStyle(Paint.Style.STROKE);
                enchantPaint.setColor(0xff000000);
                enchantPaint.setStrokeWidth(density * 2.2f);
                for (int ring = 0; ring < 6; ring++) {
                    float reach = density * (1.2f + ring * 1.9f);
                    float fade = 1f - ring / 6f;
                    layerBounds.set(capsule);
                    layerBounds.inset(-reach, -reach);
                    layerBounds.offset(0f, density * 1.6f);
                    enchantPaint.setAlpha(Math.round(255f * 0.085f * fade * fade));
                    canvas.drawRoundRect(layerBounds, corner + reach, corner + reach, enchantPaint);
                }
            }

            /**
             * A broad soft band of light across the glass, which slides over it as the lens slides over the bar, as the
             * shine on glass does when it moves under a light. It grows with how much the lens is moving.
             */
            private void paintEnchant(@NonNull Canvas canvas, float corner) {
                if (enchantGlint == null) {
                    enchantGlint = new LinearGradient(0f, 0f, density * 150f, 0f,
                            new int[] {0x00ffffff, 0x30ffffff, 0x5cffffff, 0x30ffffff, 0x00ffffff},
                            new float[] {0f, 0.32f, 0.5f, 0.68f, 1f}, Shader.TileMode.REPEAT);
                }
                layerPath.rewind();
                layerPath.addRoundRect(capsule, corner, corner, Path.Direction.CW);
                int saved = canvas.save();
                canvas.clipPath(layerPath);
                enchantMatrix.setRotate(-24f);
                enchantMatrix.postTranslate(capsule.centerX() * 1.35f, capsule.top);
                enchantGlint.setLocalMatrix(enchantMatrix);
                enchantPaint.setStyle(Paint.Style.FILL);
                enchantPaint.setShader(enchantGlint);
                enchantPaint.setAlpha(Math.round(255f * (0.35f + 0.65f * layerEnergy)));
                canvas.drawRect(capsule, enchantPaint);
                enchantPaint.setShader(null);
                canvas.restoreToCount(saved);
            }

            /**
             * The tabs seen through the lens: recorded as they are, then run through the lens's edge shader, so
             * they keep their size and place, and an icon that crosses the lens's edge bends and curls in there
             * as it would through glass, with no second copy of it. Says whether it drew.
             */
            private boolean bendTabs(@NonNull Canvas canvas, float corner) {
                if (!GlassLens.supported()) return false;
                int width = bar.getWidth();
                int height = bar.getHeight();
                if (width <= 0 || height <= 0) return false;
                RenderNode icons = iconsNode;
                if (icons == null) {
                    icons = new RenderNode("hushgram-glass-icons");
                    iconsNode = icons;
                }
                icons.setPosition(0, 0, width, height);
                Canvas recording = icons.beginRecording(width, height);
                try {
                    for (int i = 0; i < bar.getChildCount(); i++) {
                        View tab = bar.getChildAt(i);
                        if (tab.getVisibility() != View.VISIBLE || tab.getWidth() <= 0 || tab.getHeight() <= 0) continue;
                        int saved = recording.save();
                        recording.translate(tab.getLeft() + tab.getTranslationX(), tab.getTop() + tab.getTranslationY());
                        tab.draw(recording);
                        recording.restoreToCount(saved);
                    }
                } finally {
                    icons.endRecording();
                }
                GlassLens made = iconsLens;
                if (made == null) {
                    // The tabs stay their size and place and only curl in at the lens's edge.
                    made = GlassLens.edge(LENS_EDGE_PULL);
                    iconsLens = made;
                }
                made.energy(layerEnergy);
                return made.paint(canvas, icons, 0f, 0f, 1f, width, height, capsule, corner);
            }

            /** The fallback for [bendTabs]: each tab the bubble covers, [LENS_MAGNIFY] times bigger about its middle, clipped to it. */
            private void magnifyTabs(@NonNull Canvas canvas, float corner) {
                float middleX = capsule.centerX();
                float middleY = capsule.centerY();
                layerPath.rewind();
                layerPath.addRoundRect(capsule, corner, corner, Path.Direction.CW);
                int clipSave = canvas.save();
                canvas.clipPath(layerPath);
                for (int i = 0; i < bar.getChildCount(); i++) {
                    View tab = bar.getChildAt(i);
                    if (tab.getVisibility() != View.VISIBLE || tab.getWidth() <= 0 || tab.getHeight() <= 0) continue;
                    float left = tab.getLeft() + tab.getTranslationX();
                    float top = tab.getTop() + tab.getTranslationY();
                    float bigLeft = middleX + LENS_MAGNIFY * (left - middleX);
                    float bigRight = middleX + LENS_MAGNIFY * (left + tab.getWidth() - middleX);
                    if (bigRight < capsule.left || bigLeft > capsule.right) continue;
                    int saved = canvas.save();
                    canvas.translate(middleX, middleY);
                    canvas.scale(LENS_MAGNIFY, LENS_MAGNIFY);
                    canvas.translate(-middleX, -middleY);
                    canvas.translate(left, top);
                    tab.draw(canvas);
                    canvas.restoreToCount(saved);
                }
                canvas.restoreToCount(clipSave);
            }

            /**
             * Bend light at the edges (#369): on Android 13 and newer, over the blurred backdrop already in the
             * pill, the band at the rim of the pill, and of Search's circle when it stands [apart], mirrored the
             * way the edge of glass bends what's behind it. The pill's tint goes over it with the rest.
             */
            private void paintRims(Canvas canvas, boolean apart) {
                if (!GlassLens.supported()) return;
                paintRim(canvas, shrunk, shrunk.height() / 2f);
                if (!apart) return;
                GlassLens searchRim = circleRim;
                if (searchRim == null) {
                    searchRim = new GlassLens(true);
                    circleRim = searchRim;
                }
                holdStill(searchRim);
                searchRim.paint(canvas, node, nodeLeft, nodeTop, DOWNSAMPLE, bar.getWidth(), bar.getHeight(), circle,
                        circle.height() / 2f);
            }

            /** The pill's rim over [box] with [corner] corners, the liquid pill's or the standard one's (#391). */
            private void paintRim(Canvas canvas, RectF box, float corner) {
                if (!GlassLens.supported()) return;
                GlassLens pillRim = rimLens;
                if (pillRim == null) {
                    pillRim = new GlassLens(true);
                    rimLens = pillRim;
                }
                holdStill(pillRim);
                pillRim.paint(canvas, node, nodeLeft, nodeTop, DOWNSAMPLE, bar.getWidth(), bar.getHeight(), box, corner);
            }

            /**
             * The raised look of the liquid look's bubble (#289): light at its top edge fading down inside it, and a
             * brighter rim, bright at the top and faint at the bottom, drawn at [share] of their strength. Light and
             * dark glass each get the shades that read on them.
             */
            private void paintBubble(Canvas canvas, float corner, float share) {
                boolean dark = isDark(base);
                int shade = dark ? 1 : 2;
                if (bubbleShade != shade) {
                    bubbleShade = shade;
                    bubbleSheen.setShader(new LinearGradient(0, 0, 0, 1,
                            dark ? 0x40ffffff : 0x8cffffff, 0x00ffffff, Shader.TileMode.CLAMP));
                    bubbleRim.setStyle(Paint.Style.STROKE);
                    bubbleRim.setShader(new LinearGradient(0, 0, 0, 1,
                            dark ? 0xb0ffffff : 0xf0ffffff, dark ? 0x28ffffff : 0x66ffffff, Shader.TileMode.CLAMP));
                }
                bubbleMatrix.setScale(1f, Math.max(1f, capsule.height()));
                bubbleMatrix.postTranslate(0f, capsule.top);
                bubbleSheen.getShader().setLocalMatrix(bubbleMatrix);
                bubbleRim.getShader().setLocalMatrix(bubbleMatrix);
                int alpha = scaledAlpha(255, Math.max(0f, Math.min(1f, share)));
                bubbleSheen.setAlpha(alpha);
                bubbleRim.setAlpha(alpha);
                canvas.drawRoundRect(capsule, corner, corner, bubbleSheen);
                float stroke = Math.max(1f, density * 1.25f);
                bubbleRim.setStrokeWidth(stroke);
                float half = stroke / 2f;
                capsule.inset(half, half);
                canvas.drawRoundRect(capsule, Math.max(0f, corner - half), Math.max(0f, corner - half), bubbleRim);
                capsule.inset(-half, -half);
            }

            /**
             * A light tick, and the click when Tap sound on the tab bar is on (#640), each time the capsule's middle
             * moves over a different tab, wherever the tab was moved to.
             */
            private void tick(float middle) {
                int over = -1;
                for (int i = 0; i < bar.getChildCount(); i++) {
                    View child = bar.getChildAt(i);
                    float shift = child.getTranslationX();
                    if (child.getVisibility() == View.VISIBLE
                            && middle >= child.getLeft() + shift && middle < child.getRight() + shift) {
                        over = i;
                        break;
                    }
                }
                if (over < 0 || over == tickedTab) return;
                boolean first = tickedTab < 0;
                tickedTab = over;
                if (first || tickedThisSlide) return;
                boolean sound = Settings.GLASS_TAB_BAR_TAP_SOUND.get();
                if (!haptics && !sound) return;
                tickedThisSlide = true;
                if (haptics) Haptics.tick(bar, hapticStyle, Settings.GLASS_TAB_BAR_HAPTIC_STRENGTH.get());
                if (sound) TapSound.click(bar, Settings.GLASS_TAB_BAR_TAP_SOUND_VOLUME.get());
            }

            /** Draws the backdrop node recorded for this frame into the pill, and says whether it did. */
            private boolean drawBackdrop(Canvas canvas) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !canvas.isHardwareAccelerated()) return false;
                if (node == null || !recorded) recordBackdrop();
                RenderNode backdrop = node;
                if (backdrop == null || !recorded) return false;
                canvas.save();
                holdStill(canvas);
                canvas.translate(nodeLeft, nodeTop);
                canvas.scale(DOWNSAMPLE, DOWNSAMPLE);
                canvas.drawRenderNode(backdrop);
                canvas.restore();
                return true;
            }

            /**
             * Draws on in [canvas] as if the bar were not carried by the glass's lean, so what is drawn there stays where
             * it is on the screen while the bar leans over it. The glass is the bar's background, and the bar is stretched
             * and moved as the finger pulls on it ({@link #carryLean}): what is behind glass is not carried with it, so what
             * the glass shows of what is behind it is drawn through this, the screen's own place for it. The caller
             * saves and restores.
             */
            private void holdStill(Canvas canvas) {
                float scale = bar.getScaleX();
                float shift = bar.getTranslationX();
                float scaleY = bar.getScaleY();
                boolean level = !(scaleY > 0f) || scaleY == 1f;
                if (!(scale > 0f) || (scale == 1f && shift == 0f && level)) return;
                canvas.translate(stillShift(bar.getPivotX(), scale, shift), level ? 0f : stillShift(bar.getPivotY(), scaleY, 0f));
                canvas.scale(1f / scale, level ? 1f : 1f / scaleY);
            }

            /** Tells [made] where the bar's lean puts the screen, so it draws the backdrop where it is on the screen. */
            private void holdStill(GlassLens made) {
                float scale = bar.getScaleX();
                float shift = bar.getTranslationX();
                float scaleY = bar.getScaleY();
                boolean level = !(scaleY > 0f) || scaleY == 1f;
                if (!(scale > 0f) || (scale == 1f && shift == 0f)) {
                    made.still(0f, 1f);
                } else {
                    made.still(stillShift(bar.getPivotX(), scale, shift), 1f / scale);
                }
                if (level) made.stillY(0f, 1f);
                else made.stillY(stillShift(bar.getPivotY(), scaleY, 0f), 1f / scaleY);
            }

            private long lastRecorded;
            private boolean catchUpPending;
            /** A real frame permits at most three automatic captures, including one after a rest. */
            private int catchUpsLeft = BLUR_TRIES;
            private final Runnable catchUp;
            /** How many frames have asked for a recording, and how many had when the waiting catch-up was arranged. */
            private int framesSeen;
            private int framesAtCatchUp;

            private void catchUp() {
                catchUpPending = false;
                if (!bar.isAttachedToWindow() || HushgramPause.isPaused() || catchUpsLeft <= 0) return;
                if (tries.resting(SystemClock.uptimeMillis())) {
                    retrySoon();
                    return;
                }
                if (framesSeen != framesAtCatchUp) {
                    // The screen is still drawing, and its frames record the glass when it's due. Recording here
                    // and asking for a frame of its own added a frame between theirs, a third more on Reels (#672).
                    // This waits until they stop, and then the last one is caught up.
                    arrangeCatchUp(RECORD_EVERY_MS + 4);
                    return;
                }
                catchUpsLeft--;
                recordBackdrop();
                // A permanent failure must not request frames that renew its own retry budget.
                if (recorded) bar.invalidate();
            }

            private void arrangeCatchUp(long delay) {
                catchUpPending = true;
                framesAtCatchUp = framesSeen;
                bar.postDelayed(catchUp, delay);
            }

            /** One bounded recovery chain, with a single wake at the end of any failure rest. */
            void retrySoon() {
                if (catchUpPending || catchUpsLeft <= 0 || !bar.isAttachedToWindow() || HushgramPause.isPaused()) return;
                arrangeCatchUp(Math.max(RECORD_EVERY_MS, tries.waitLeft(SystemClock.uptimeMillis())));
            }

            /** Drops a catch-up still waiting, so the next frame can arrange a new one. */
            void cancelCatchUp() {
                bar.removeCallbacks(catchUp);
                catchUpPending = false;
            }

            /** Drops a waiting catch-up and lets go of the recorded backdrop and the views it left out. */
            void discard() {
                cancelCatchUp();
                catchUpsLeft = 0;
                RenderNode backdrop = node;
                node = null;
                recorded = false;
                if (backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) backdrop.discardDisplayList();
                RenderNode content = contentNode;
                RenderNode clear = clearNode;
                contentNode = null;
                clearNode = null;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    if (content != null) content.discardDisplayList();
                    if (clear != null) clear.discardDisplayList();
                }
                if (lens != null) lens.discard();
                if (rimLens != null) rimLens.discard();
                if (circleRim != null) circleRim.discard();
                leftOut.clear();
                surfaces.clear();
                skipped.clear();
                frames.clear();
                reelFrames.clear();
                hadSurfaces = false;
                videoCopied = false;
            }

            /** Copies of the frames playing in the SurfaceViews under the bar, drawn in their places (#144). */
            private final SurfaceFrames frames = new SurfaceFrames(DOWNSAMPLE);
            /** Copies of the reels playing behind a floating pill, drawn where the viewers were left out (#583). */
            private final ReelFrames reelFrames = new ReelFrames();
            /** Where the last recording's strip started and how tall it was, in the bar's parent, and its blur's reach. */
            private float stripTop;
            private float stripTall;
            private float stripPad;
            /** Whether a frame has been copied since a SurfaceView last came under the bar, for the report's count. */
            private boolean videoCopied;
            private final Runnable frameLanded = () -> {
                if (!videoCopied) {
                    videoCopied = true;
                    HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_VIDEO_COPIED);
                }
                // A SurfaceView's new frames don't redraw a view, so the landed copy asks for the frame that records it.
                if (bar.isAttachedToWindow()) bar.invalidate();
            };

            /**
             * Asks for a fresh copy of each SurfaceView's frame in [parent] that crosses the strip the glass shows,
             * from [top] and [tall] high, leaving out those inside a Reels viewer the glass doesn't draw (#222).
             */
            private void askFrames(ViewGroup parent, float top, float tall) {
                long now = SystemClock.uptimeMillis();
                Rect place = new Rect();
                for (View view : leftOut) {
                    if (!(view instanceof android.view.SurfaceView) || insideSkipped(view)) continue;
                    place.set(0, 0, view.getWidth(), view.getHeight());
                    try {
                        parent.offsetDescendantRectToMyCoords(view, place);
                    } catch (IllegalArgumentException gone) {
                        continue;
                    }
                    if (place.bottom <= top || place.top >= top + tall) continue;
                    frames.ask((android.view.SurfaceView) view, now, frameLanded);
                }
            }

            private boolean insideSkipped(View view) {
                for (View viewer : skipped) {
                    if (viewer instanceof ViewGroup && under(view, (ViewGroup) viewer)) return true;
                }
                return false;
            }

            /** Records the backdrop if it's been long enough and this frame isn't late, or arranges to once it can. */
            void recordIfDue() {
                catchUpsLeft = BLUR_TRIES;
                framesSeen++;
                long now = SystemClock.uptimeMillis();
                long since = now - lastRecorded;
                // The animation clock holds the frame's start while it lays out and draws, so this is how far in we are.
                long inFrame = now - AnimationUtils.currentAnimationTimeMillis();
                if (shouldRecord(recorded, since, inFrame) || surfaceAppeared()) {
                    lastRecorded = now;
                    // This frame catches the glass up, so a catch-up still waiting would only record it again a
                    // few milliseconds later and draw a frame of its own for it (#672).
                    cancelCatchUp();
                    recordBackdrop();
                    copyReels(now);
                } else if (!catchUpPending) {
                    arrangeCatchUp(Math.max(RECORD_EVERY_MS - since, 0) + 4);
                }
            }

            /**
             * Copies the reel behind a floating pill for the next recording ({@link ReelFrames}). A playing
             * reel draws a frame of its own every time, so this runs off those and never asks for one. It's
             * not done while drawing, which a TextureView's copy doesn't allow. Only a reel behind the pill
             * itself is copied: one that only reaches the blur's edge above it, as Reels does with Run Reels
             * behind off, cost a copy eight times a second for a few blurred rows (#672).
             */
            private void copyReels(long now) {
                if (!floating || !recorded || skipped.isEmpty() || !(bar.getParent() instanceof ViewGroup)) return;
                ViewGroup parent = (ViewGroup) bar.getParent();
                float top = stripTop + stripPad;
                float tall = Math.max(0f, stripTall - 2 * stripPad);
                for (View viewer : skipped) reelFrames.copy(viewer, parent, top, tall, now);
            }

            /** Each SurfaceView under the bar, and the views down to it, that the last recording left out. */
            private final java.util.Set<View> leftOut = new java.util.HashSet<>();
            private final java.util.Set<View> surfaces = new java.util.HashSet<>();
            /** The Reels viewers the last recording left out ({@link #leaveOut}). */
            private final java.util.Set<View> skipped = new java.util.HashSet<>();
            /** Whether the last recording had a SurfaceView to leave out. */
            private boolean hadSurfaces;

            void recordIfSurfaceAppeared() {
                if (!surfaceAppeared()) return;
                catchUpsLeft = BLUR_TRIES;
                lastRecorded = SystemClock.uptimeMillis();
                recordBackdrop();
            }

            /**
             * Whether a SurfaceView under the bar isn't one the last recording left out, such as a feed video
             * started with a tap. The recording draws the views under the bar as they are when the frame draws,
             * so it would draw that video too: it has to be recorded again in this frame, not when it's due.
             */
            private boolean surfaceAppeared() {
                if (!recorded || !(bar.getParent() instanceof ViewGroup)) return false;
                ViewGroup parent = (ViewGroup) bar.getParent();
                int barIndex = parent.indexOfChild(bar);
                if (barIndex <= 0) return false;
                surfacePaths(parent, barIndex, surfaces);
                return !leftOut.containsAll(surfaces);
            }

            /**
             * The same backdrop with hardly any blur, for the lens: clear glass shows what is behind it, bent at its
             * edge, and not a frosted copy of it. If this fails the lens uses the blurred backdrop.
             */
            private void recordClear(RenderNode content, int width, int height) {
                if (clearBroken || !LENS_OVER_TABS) return;
                try {
                    RenderNode clear = clearNode;
                    if (clear == null) {
                        clear = new RenderNode("hushgram-glass-clear");
                        ColorMatrix vivid = new ColorMatrix();
                        vivid.setSaturation(1.2f);
                        clear.setRenderEffect(RenderEffect.createChainEffect(
                                RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(vivid)),
                                RenderEffect.createBlurEffect(0.8f, 0.8f, Shader.TileMode.CLAMP)));
                        clearNode = clear;
                    }
                    clear.setPosition(0, 0, width, height);
                    Canvas drawing = clear.beginRecording(width, height);
                    try {
                        drawing.drawRenderNode(content);
                    } finally {
                        clear.endRecording();
                    }
                } catch (Throwable failure) {
                    clearBroken = true;
                    clearNode = null;
                    diagnose("clear backdrop failed", failure);
                }
            }

            /**
             * Records what's under the bar into this drawable's own render node, to be blurred into the pill.
             *
             * <p>The screen isn't copied: the views drawn under the bar (in 450 the tab pager, beside an empty
             * content container) are recorded once more into the node, which keeps a reference to each of
             * them, the way a transition draws a view in a second place. The blur and the colour run on that
             * node on the GPU, at a quarter of the size, and nothing is read back. It's called as each frame
             * is about to draw, so it moves with what's under it, and because it records a render node and
             * not a view, it never asks for a frame of its own. A floating pill shows what's right behind it,
             * since the screens run on under it (#262). A docked bar shows the strip of screen just above it,
             * upside down, as if the glass reflected it: Instagram's screens stop above that bar, so the strip
             * has what you're looking at ({@link #backdropSource}).
             */
            void recordBackdrop() {
                if (drawingBackdrop || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
                if (!bar.isAttachedToWindow() || HushgramPause.isPaused()) {
                    cancelCatchUp();
                    return;
                }
                if (tries.resting(SystemClock.uptimeMillis())) {
                    // A frame drops the catch-up it finds before it records, so the wake at the end of the rest
                    // is arranged again here, and a still screen still gets its blur back.
                    retrySoon();
                    return;
                }
                if (!(bar.getParent() instanceof ViewGroup) || !pillBounds(area)) return;
                ViewGroup parent = (ViewGroup) bar.getParent();
                int barIndex = parent.indexOfChild(bar);
                if (barIndex <= 0) return;
                Trace.beginSection("hushgram:recordBackdrop");
                drawingBackdrop = true;
                try {
                    float scale = 1f / DOWNSAMPLE;
                    // The blur slider is read each recording, so a move shows on the next frame (#391).
                    int blurDp = Settings.GLASS_TAB_BAR_BLUR_RADIUS.get();
                    float pad = GlassBlur.radiusPx(blurDp, density);
                    // The ColorOS pill moves and stretches under a finger, so what's further round it is recorded for
                    // its glass too.
                    if (coui) pad = Math.max(pad, density * CouiBar.REACH_DP);
                    float radius = cornerPx(corners, false, area.height(), density);
                    // The pill's stretched end reaches past the pill, so the backdrop does too, to the sides: it is
                    // drawn still on the screen while the bar leans, and the end the lean pushes out has glass behind it.
                    float reach = density * LEAN_REACH_DP;
                    float wide = area.width() + 2 * (pad + reach);
                    float tall = area.height() + 2 * pad;
                    int width = Math.max(1, (int) Math.ceil(wide * scale));
                    int height = Math.max(1, (int) Math.ceil(tall * scale));
                    RenderNode backdrop = node;
                    if (backdrop == null) {
                        backdrop = new RenderNode("hushgram-glass");
                        backdrop.setClipToOutline(true);
                        node = backdrop;
                        nodeBlurDp = -1;
                    }
                    boolean newBlur = blurDp != nodeBlurDp;
                    if (newBlur) {
                        float blur = GlassBlur.effectRadius(blurDp, density, scale);
                        ColorMatrix saturate = new ColorMatrix();
                        saturate.setSaturation(1.5f);
                        ColorFilter colour = new ColorMatrixColorFilter(saturate);
                        backdrop.setRenderEffect(RenderEffect.createChainEffect(
                                RenderEffect.createColorFilterEffect(colour),
                                RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)));
                        nodeBlurDp = blurDp;
                    }
                    // The outline sits the blur's reach inside the node, so a new radius moves it too.
                    if (newBlur || width != nodeWidth || height != nodeHeight) {
                        backdrop.setPosition(0, 0, width, height);
                        Outline outline = new Outline();
                        float inner = pad * scale;
                        // The outline is the pill's, wider by the reach on each side for the end a lean pushes out.
                        outline.setRoundRect(Math.round(inner), Math.round(inner), Math.round(width - inner),
                                Math.round(height - inner), radius * scale);
                        backdrop.setOutline(outline);
                        nodeWidth = width;
                        nodeHeight = height;
                    }
                    nodeLeft = area.left - pad - reach;
                    nodeTop = area.top - pad;

                    float x0 = bar.getLeft() + area.left - pad - reach;
                    float top = backdropSource(source, floating, scale, x0, bar.getTop(), bar.getY() + area.top, pad, tall);
                    RenderNode content = contentNode;
                    if (content == null) {
                        content = new RenderNode("hushgram-glass-source");
                        contentNode = content;
                    }
                    content.setPosition(0, 0, width, height);
                    Canvas recording = content.beginRecording(width, height);
                    boolean found;
                    Throwable leftOutDraw;
                    try {
                        recording.concat(source);
                        recording.clipRect(x0, top, x0 + wide, top + tall);
                        found = surfacePaths(parent, barIndex, leftOut);
                        if (found && !hadSurfaces) HookStatus.counted(FamilyNames.GLASS_TAB_BAR, COUNT_VIDEO_LEFT_OUT);
                        hadSurfaces = found;
                        // A Reels viewer stops above a floating pill and is left out, so the glass never
                        // draws the reel's video a second time (#222).
                        skipped.clear();
                        for (View viewer : viewers) {
                            if (viewer != null) leaveOut(viewer, parent, leftOut, skipped);
                        }
                        frames.keepOnly(leftOut);
                        reelFrames.keepOnly(skipped);
                        stripTop = top;
                        stripTall = tall;
                        stripPad = pad;
                        // A Reels viewer that stops above a floating pill leaves nothing behind it but black: the glass
                        // shows the reel blurred where it ran on, as the bar's own colour shows it.
                        float[] under = null;
                        if (floating && stripUnder.test(bar)) {
                            underStrip[0] = bar.getX();
                            underStrip[1] = bar.getY() - pad;
                            underStrip[2] = bar.getX() + bar.getWidth();
                            underStrip[3] = bar.getY() + bar.getHeight();
                            under = underStrip;
                        }
                        leftOutDraw = drawUnderBar(recording, base, parent, barIndex, top, tall, leftOut, skipped,
                                frames::frameOf, reelFrames, under);
                    } finally {
                        content.endRecording();
                    }
                    Canvas blurring = backdrop.beginRecording(width, height);
                    try {
                        blurring.drawRenderNode(content);
                    } finally {
                        backdrop.endRecording();
                    }
                    recordClear(content, width, height);
                    recorded = true;
                    tries.worked();
                    if (couiBar != null) couiBar.refresh(content, nodeLeft, nodeTop);
                    if (leftOutDraw != null) HookStatus.threw(FamilyNames.GLASS_TAB_BAR, "blur view", leftOutDraw);
                    // A landed video copy requests a frame, so only successful recordings may ask for one.
                    if (found) askFrames(parent, top, tall);
                    else videoCopied = false;
                    report("backdrop recorded under " + barIndex + " views: pill " + Math.round(area.width()) + "x"
                            + Math.round(area.height()) + " as " + width + "x" + height);
                } catch (Throwable failure) {
                    // A recording cut short isn't shown: the pill draws its tint, or this frame tries again.
                    recorded = false;
                    blurFailed("blur", failure);
                } finally {
                    drawingBackdrop = false;
                    Trace.endSection();
                }
            }

            private void report(String what) {
                if (reported) return;
                reported = true;
                diagnose(what, null);
            }

            @Override public void setAlpha(int alpha) { }
            @Override public void setColorFilter(@Nullable ColorFilter colorFilter) { }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        }
    }

    /**
     * How a glass bar's blur recordings have gone lately (#262). A recording that throws, such as one
     * drawing a view Instagram is recycling as a list scrolls, leaves the pill on its plain tint only
     * until the next one works. After {@link #BLUR_TRIES} in a row the blur rests on the tint for
     * {@link #BLUR_REST_MS}, so a view that throws every time it's drawn doesn't cost a failure each
     * frame, and then tries again. Before, one failure turned the blur off for as long as the bar lived.
     * Main thread.
     */
    public static final class BlurTries {
        private int failedInARow;
        private long restUntil = Long.MIN_VALUE;

        /** Whether the blur rests at [now], drawing the plain tint and recording nothing. */
        public boolean resting(long now) {
            return now < restUntil;
        }

        long waitLeft(long now) {
            return resting(now) ? restUntil - now : 0;
        }

        /** A recording failed at [now]. Says whether that was one too many in a row and the blur rests. */
        public boolean failed(long now) {
            if (++failedInARow < BLUR_TRIES) return false;
            failedInARow = 0;
            restUntil = now + BLUR_REST_MS;
            return true;
        }

        /** A recording worked, so the count of failures starts over. */
        public void worked() {
            failedInARow = 0;
        }
    }

    /**
     * Whether the glass records its backdrop in this frame: always the first time; otherwise once
     * {@link #RECORD_EVERY_MS} have passed since the last recording, unless the frame is already
     * {@link #LATE_FRAME_MS} into its work, which only waits as long as {@link #MAX_STALE_MS}.
     */
    static boolean shouldRecord(boolean recordedBefore, long sinceLastMs, long inFrameMs) {
        if (!recordedBefore) return true;
        if (sinceLastMs < RECORD_EVERY_MS) return false;
        return inFrameMs <= LATE_FRAME_MS || sinceLastMs >= MAX_STALE_MS;
    }

    /**
     * How far the capsule has got through a slide that started [elapsed] ms ago: eased out, so it starts
     * quick and settles, and 1 once {@link #SLIDE_MS} has passed.
     */
    static float slideProgress(long elapsed) {
        if (elapsed >= SLIDE_MS) return 1f;
        if (elapsed <= 0) return 0f;
        float t = elapsed / (float) SLIDE_MS;
        float rest = 1f - t;
        return 1f - rest * rest * rest;
    }

    /**
     * How far the liquid look's bubble has got through a spring that started [elapsed] ms ago (#289): a damped
     * spring's way from 0 to 1, going a little over 1 and coming back, and exactly 1 once {@link #SPRING_MS}
     * has passed, by when it's close enough that the last step doesn't show.
     */
    static float springProgress(long elapsed) {
        if (elapsed >= SPRING_MS) return 1f;
        if (elapsed <= 0) return 0f;
        double t = elapsed / 1000d;
        double fade = SPRING_DAMPING * SPRING_SPEED;
        double swing = SPRING_SPEED * Math.sqrt(1d - SPRING_DAMPING * SPRING_DAMPING);
        return (float) (1d - Math.exp(-fade * t) * (Math.cos(swing * t) + fade / swing * Math.sin(swing * t)));
    }

    /**
     * How far the liquid look's capsule has got through its slide to a new tab [elapsed] ms after it began: a critically
     * damped spring from 0 to 1 that never goes past 1, as the catalog app's bottom tabs slide their capsule, and exactly
     * 1 once {@link #SLIDE_SPRING_MS} has passed.
     */
    static float slideSpring(long elapsed) {
        if (elapsed >= SLIDE_SPRING_MS) return 1f;
        if (elapsed <= 0) return 0f;
        double x = SLIDE_SPRING_SPEED * elapsed / 1000d;
        return (float) (1d - (1d + x) * Math.exp(-x));
    }

    /** How much larger the liquid look's bubble is while it moves between tabs, and under a finger (#289). */
    static final float BUBBLE_SWELL = 0.04f;
    /**
     * How much bigger the bubble is than the bar around it while a finger holds it: only a little (the whole bar swells
     * with it, {@link #BAR_SWELL}), as on an iPhone, where the capsule that sits flush in the bar stays inside it. It
     * grows across and up and down by the same share, never past {@link #SWELL_RIM_DP} short of the pill's edge.
     */
    static final float BUBBLE_HELD_SWELL = 0.05f;
    /**
     * How much the whole bar swells while a finger is on it, the glass, its tabs and the capsule together, as the bar on
     * an iPhone does when it is pressed or slid along (a clip of Instagram's measures a little under a tenth). It comes
     * up over {@link #BAR_SWELL_ATTACK_MS} and settles back over {@link #BAR_SWELL_RELEASE_MS}.
     */
    static final float BAR_SWELL = 0.08f;
    static final float BAR_SWELL_ATTACK_MS = 70f;
    static final float BAR_SWELL_RELEASE_MS = 150f;
    /** How far short of the pill's own edge, in dp, a swollen capsule stops (a resting one is {@link #HIGHLIGHT_INSET_DP} in). */
    static final float SWELL_RIM_DP = 1.5f;

    /**
     * Where the low edge (left or top) of a capsule swollen out to [swollen] ends up, given that it was at [was] before and
     * the pill it is in begins at [edge]: no nearer the pill's edge than [rim], and never moved in from [was]. An edge that
     * was already out past the pill's is left as swollen.
     */
    static float heldLow(float swollen, float was, float edge, float rim) {
        if (was < edge) return swollen;
        return Math.max(swollen, Math.min(was, edge + rim));
    }

    /** {@link #heldLow} for the high edge (right or bottom): the pill ends at [edge]. */
    static float heldHigh(float swollen, float was, float edge, float rim) {
        if (was > edge) return swollen;
        return Math.min(swollen, Math.max(was, edge - rim));
    }
    /**
     * How much of a held capsule's swell the edge pull leaves room for: a little more than {@link #BUBBLE_HELD_SWELL}, so
     * the pull stops short of where the swollen capsule would touch the bar's edge, which it is also held short of where
     * it is drawn.
     */
    static final float PULL_ROOM_SWELL = 0.18f;
    /** How much the lens magnifies the tabs under it when the shader can't (none), and how much of the highlight's colour it keeps. */
    static final float LENS_MAGNIFY = 1f;
    static final float LENS_FILL_SHARE = 0.2f;
    /** How far in at the lens's very edge the tabs are drawn in, as a multiple of where they would sit. */
    static final float LENS_EDGE_PULL = 0.8f;
    /** The stretch, in dp, at which the lens counts as fully lifted off the tab's capsule. */
    static final float LENS_MOVE_DP = 4f;
    /**
     * Whether the selected tab's bubble is a glass lens over the tabs that bends them (#289), as in 0.0.21 to 0.0.31, or,
     * as in the iOS 26 tab bar the look was matched to, a soft flat capsule under crisp tabs that goes pale in the middle
     * and keeps a darker soft rim while it is held or on its way.
     */
    static final boolean LENS_OVER_TABS = false;

    /**
     * The size of the liquid look's bubble [elapsed] ms into a slide that began at size [from]: it swells to
     * {@link #BUBBLE_SWELL} over 1 mid-slide, eases back to 1 as it settles, and carries on from [from] when
     * it was already bigger, such as a finger letting go of it. 1 once the slide is over, or with none.
     */
    static float bubbleScale(long elapsed, float from) {
        if (elapsed >= (from > 1f ? SPRING_MS : SLIDE_MS)) return 1f;
        float t = Math.max(0f, elapsed) / (float) SLIDE_MS;
        float swell = t < 1f ? 1f + BUBBLE_SWELL * (float) Math.sin(Math.PI * t) : 1f;
        if (from <= 1f) return swell;
        // Let go of while bigger, it springs back to its size, a little under it and then to it, as jelly does.
        float carried = 1f + (from - 1f) * (1f - springProgress(elapsed));
        return t < 1f ? Math.max(swell, carried) : carried;
    }

    /** How much wider the liquid look's bubble gets for each dp a second it travels, up to {@link #BUBBLE_STRETCH_MAX_DP}. */
    static final float BUBBLE_STRETCH_DP_PER_DPS = 0.03f;
    /** The most the bubble stretches, in dp of width, however fast it goes. */
    static final float BUBBLE_STRETCH_MAX_DP = 20f;
    /** The share of its height the bubble gives up at the full stretch. */
    static final float BUBBLE_SQUASH_MAX = 0.20f;
    /** The share of the stretch that goes on the edge the bubble leads with; the rest trails behind. */
    static final float BUBBLE_STRETCH_LEAD = 0.65f;

    /**
     * The glass is elastic, as the whole menu is under a finger on ColorOS and as iOS 26's is: a finger that
     * slides along the bar pulls the pill toward it, a little the nearer the finger is to an end of the bar, on
     * a spring that follows it loosely and, let go of, snaps back past where the pill is and rings a little before
     * it settles. The most it leans, in dp, is this, and never more than the room the bar leaves at its sides.
     */
    static final float LEAN_MAX_DP = 8f;
    /**
     * How much of the finger's distance from where the slide began the glass leans by, before it is held to the
     * most. The glass leans with how far the finger has gone along the bar, never with where on the bar it is: a
     * finger that lands anywhere and has not moved leans nothing.
     */
    static final float LEAN_GAIN = 0.06f;
    /** How far, in dp, the finger has to go from where the slide began before the glass starts to lean at all. */
    static final float LEAN_DEAD_DP = 4f;
    /**
     * How far, in dp, past the pill's ends the blurred backdrop is recorded, for the end the lean pushes out and a
     * spring that rings a little past it, so the pill's stretched end has glass behind it as well.
     */
    static final float LEAN_REACH_DP = 12f;
    /** The share of the lean the pill's end toward the finger moves by, and the end away from it: the rest stretches it. */
    static final float LEAN_NEAR = 1f;
    /** Both ends move by all of it, so the pill is pushed along as it is and not stretched. */
    static final float LEAN_FAR = 1f;
    /** The lean's spring: how long one swing takes, in seconds, and how much of the swing a finger holding on damps. */
    static final float LEAN_PERIOD_S = 0.30f;
    static final float LEAN_DAMPING_HELD = 0.5f;
    /** How much of it is damped once the finger lets go: less, so the glass snaps back and rings (0.28 goes over by a third). */
    static final float LEAN_DAMPING_FREE = 0.28f;

    /**
     * A finger that slides the capsule past either end of the bar also pulls on the capsule itself, as it does
     * on iOS 26: the capsule stretches out toward the finger, harder to pull the farther it goes. Let go, it
     * springs back, a touch past, and settles. The most it reaches, in dp, is this, and never more than the
     * room the bar leaves at its sides once the pill's own lean is taken out of it.
     */
    static final float EDGE_PULL_MAX_DP = 10f;
    /** How hard the capsule is to pull: at 0.55 a drag as long as the limit pulls it just over a third of the way there. */
    static final float EDGE_PULL_RUBBER = 0.55f;
    /** The share of the pull the capsule's leading edge reaches out by. */
    static final float EDGE_PULL_CAPSULE = 1f;
    /** How far short of the bar's own edge, in dp, a pulled capsule stops. */
    static final float EDGE_PULL_MARGIN_DP = 2f;
    /** The share of its height the capsule gives up at the full pull. */
    static final float EDGE_PULL_SQUASH = 0.10f;
    /** The pull's spring: how long one swing takes, in seconds, and how much of the swing is damped (0.45 goes a fifth past). */
    static final float EDGE_PULL_PERIOD_S = 0.26f;
    static final float EDGE_PULL_DAMPING = 0.45f;
    /** How far past the end, in dp, a finger can be before it pulls: a finger on the last tab doesn't. */
    static final float EDGE_PULL_DEAD_DP = 2f;

    /**
     * How far the glass leans, in px, for a finger [offset] px from the pill's middle (positive to the right):
     * [gain] of the offset, held softly to [limit], so it leans the same way a finger goes, more the nearer an
     * end, and never past [limit].
     */
    static float leanGoal(float offset, float gain, float limit) {
        if (limit <= 0f) return 0f;
        return limit * (float) Math.tanh(gain * offset / limit);
    }

    /**
     * The most, in dp, that a tab's icon is moved to the middle of the pill. An icon further off than that sits in a
     * layout this doesn't understand, and is left where Instagram put it.
     */
    static final int ICON_FIT_MAX_DP = 20;

    /**
     * Where the middle of [tab]'s icon is, from the top of [tab], as Instagram laid it out and without any
     * translation, or NaN when it shows none. An icon is the picture an image view draws, where it draws it: inside
     * the view's own padding, so a tab that is itself an image view with more padding over the icon than under it
     * is measured by where the icon is, not by where the view is. The badges that sit on a tab are left out, and so
     * is an image that fills the tab (a capsule or a ripple, not an icon).
     */
    static float iconMiddle(View tab) {
        float[] span = {Float.MAX_VALUE, -Float.MAX_VALUE};
        spanOfIcons(tab, 0f, tab.getHeight() * 0.9f, span);
        return span[0] > span[1] ? Float.NaN : (span[0] + span[1]) / 2f;
    }

    private static final RectF ICON_SCRATCH = new RectF();

    private static void spanOfIcons(View view, float top, float tallest, float[] span) {
        if (view.getVisibility() != View.VISIBLE || isBadge(view)) return;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                spanOfIcons(child, top + child.getTop() - group.getScrollY(), tallest, span);
            }
        } else if (view instanceof ImageView && view.getWidth() > 0 && view.getHeight() > 0 && view.getAlpha() > 0f) {
            ImageView image = (ImageView) view;
            Drawable drawn = image.getDrawable();
            if (drawn == null) return;
            // Where the picture is drawn: its bounds through the view's image matrix, inside the padding.
            ICON_SCRATCH.set(drawn.getBounds());
            image.getImageMatrix().mapRect(ICON_SCRATCH);
            float inner = top + image.getPaddingTop();
            float from = Math.max(inner + ICON_SCRATCH.top, inner);
            float to = Math.min(inner + ICON_SCRATCH.bottom, top + image.getHeight() - image.getPaddingBottom());
            if (!(to > from) || to - from > tallest) return;
            span[0] = Math.min(span[0], from);
            span[1] = Math.max(span[1], to);
        }
    }

    private static boolean isBadge(View view) {
        int id = view.getId();
        if (id == View.NO_ID || id == 0) return false;
        for (String name : BADGES) {
            if (id == id(view.getContext(), name)) return true;
        }
        return false;
    }

    /**
     * How far, in px, a tab is moved down to put its icon in the middle of the pill: [middle], the pill's, less where
     * the icon is. 0 for a tab with no icon, one already within a pixel of it, and one past [ICON_FIT_MAX_DP].
     */
    static float iconFit(float middle, float tabTop, float iconMiddle, float density) {
        if (Float.isNaN(iconMiddle)) return 0f;
        float fit = middle - (tabTop + iconMiddle);
        if (Math.abs(fit) < 1f || Math.abs(fit) > ICON_FIT_MAX_DP * density) return 0f;
        return Math.round(fit);
    }

    /**
     * How far a finger that has gone [moved] px along the bar from where its slide began counts toward the lean
     * (positive toward the right): what it has gone past the dead zone of [dead] px, and none of it within.
     */
    static float leanTravel(float moved, float dead) {
        float past = Math.abs(moved) - Math.max(0f, dead);
        if (!(past > 0f)) return 0f;
        return moved < 0f ? -past : past;
    }

    /**
     * Where [x], a point on the screen, sits on a bar that is stretched by [scale] about [pivot] and moved by [shift],
     * as the glass leans it: the place on the bar that is drawn at [x] once the bar is carried. What the glass shows
     * of what's behind it is drawn there, so it stays where it is on the screen while the bar, and the glass with it,
     * leans over it.
     */
    static float stillX(float x, float pivot, float scale, float shift) {
        if (!(scale > 0f)) return x;
        return stillShift(pivot, scale, shift) + x / scale;
    }

    /** What {@link #stillX} adds to a point on the screen, after it is divided by the bar's scale. */
    static float stillShift(float pivot, float scale, float shift) {
        if (!(scale > 0f)) return 0f;
        return pivot * (1f - 1f / scale) - shift / scale;
    }

    /** The most the glass leans, in px, in a bar whose pill is kept [outer] px clear of its sides: half the room there. */
    static float leanLimitPx(float outer, float density) {
        return Math.max(0f, Math.min(density * LEAN_MAX_DP, (outer - density * EDGE_PULL_MARGIN_DP) * 0.5f));
    }

    /**
     * Where [x] on the pill, which runs from [left] to [right], is drawn when the glass leans [lean] px, positive
     * toward the right: the end the finger is on moves by all of it, the other end by {@link #LEAN_FAR} of it,
     * and the pill between is stretched.
     */
    static float leanedX(float x, float lean, float left, float right) {
        if (lean == 0f || right <= left) return x;
        float dir = lean > 0f ? 1f : -1f;
        float pull = Math.abs(lean);
        float far = dir > 0f ? left : right;
        float scale = 1f + (LEAN_NEAR - LEAN_FAR) * pull / (right - left);
        return far + (x - far) * scale + dir * LEAN_FAR * pull;
    }

    /** Where on the pill, un-leaned, the drawn [x] is: {@link #leanedX} the other way. */
    static float unleanedX(float x, float lean, float left, float right) {
        if (lean == 0f || right <= left) return x;
        float dir = lean > 0f ? 1f : -1f;
        float pull = Math.abs(lean);
        float far = dir > 0f ? left : right;
        float scale = 1f + (LEAN_NEAR - LEAN_FAR) * pull / (right - left);
        return far + (x - far - dir * LEAN_FAR * pull) / scale;
    }

    /** Where on the bar, laid out, the drawn [x] is when the whole bar is swollen by [swell] about [middle]: the swelling the other way. */
    static float unswelledX(float x, float middle, float swell) {
        if (!(swell > 0f) || swell == 1f) return x;
        return middle + (x - middle) / swell;
    }

    /** The whole bar's swell [step] ms on, from [swell] toward [want] (0 or 1): quick up, quicker down. */
    static float swellStep(float swell, float want, float gapMs) {
        float tau = want > swell ? BAR_SWELL_ATTACK_MS : BAR_SWELL_RELEASE_MS;
        return want + (swell - want) * (float) Math.exp(-Math.max(0f, gapMs) / tau);
    }

    /**
     * How far the capsule is pulled, in the same units as [overdrag] and [limit], by a finger [overdrag] past where
     * the capsule can go: the iOS rubber band, which gives at first almost as far as the finger goes and then
     * ever less, and never passes [limit].
     */
    static float rubberBand(float overdrag, float limit) {
        float distance = Math.max(0f, overdrag);
        if (limit <= 0f) return 0f;
        return limit * (1f - 1f / (1f + EDGE_PULL_RUBBER * distance / limit));
    }

    /**
     * How far a finger at [finger] pulls the capsule when it slides one [width] wide that can only go between
     * [min] and [max], in px, never more than [limit]: negative toward the left end, positive toward the right,
     * and 0 while the capsule can follow the finger, or when it has no room to move at all, and within [dead] of
     * the end.
     */
    static float edgePull(float finger, float width, float min, float max, float limit, float dead) {
        if (limit <= 0f || max - min <= width) return 0f;
        float left = finger - width / 2f;
        float over = left < min ? left - min : Math.max(0f, left + width - max);
        float distance = Math.abs(over) - dead;
        if (distance <= 0f) return 0f;
        float pulled = rubberBand(distance, limit);
        return over < 0f ? -pulled : pulled;
    }

    /**
     * The most, in px, the capsule can be pulled for one [width] wide that is held by a finger (so swollen by
     * {@link #PULL_ROOM_SWELL}) to still stop {@link #EDGE_PULL_MARGIN_DP} short of the bar's edge, when the pill
     * is kept [outer] clear of it, the capsule sits [inset] inside the pill, and the glass leans [lean] px
     * already. At most {@link #EDGE_PULL_MAX_DP}, and at least a little, so a tight bar still gives.
     */
    static float pullLimitPx(float outer, float inset, float width, float density, float lean) {
        float room = outer - density * EDGE_PULL_MARGIN_DP - Math.abs(lean) * LEAN_NEAR;
        float used = Math.max(0f, PULL_ROOM_SWELL / 2f * width - inset);
        float limit = (room - used) / (EDGE_PULL_CAPSULE * (1f + PULL_ROOM_SWELL / 2f));
        return Math.max(density * 1.5f, Math.min(density * EDGE_PULL_MAX_DP, limit));
    }

    /**
     * The glass lights up under a finger on it, as the glass in the X app does: a soft light centred on the finger that
     * falls away as a smoother step, and the glass's rim brightens where the finger is nearest. It comes on over this many
     * ms, fades over this many once the finger lifts, and trails a finger that moves by this many.
     */
    static final float GLOW_ATTACK_MS = 90f;
    static final float GLOW_RELEASE_MS = 360f;
    static final float GLOW_FOLLOW_MS = 55f;
    /** How far the light reaches, and how far the rim's light does, in the pill's heights. */
    static final float GLOW_RADIUS_H = 1.5f;
    static final float GLOW_RIM_H = 2.4f;
    /** How much the whole glass, and its whole edge, lights up under a finger wherever it is, on dark glass and on light. */
    static final float WASH_DARK = 0.10f;
    static final float WASH_LIGHT = 0.05f;
    static final float RIM_WASH_DARK = 0.30f;
    static final float RIM_WASH_LIGHT = 0.12f;
    /** The light's strength at the finger, as a share of full, on dark glass and on light glass, which shows a faint shade. */
    static final float GLOW_DARK = 0.30f;
    static final float GLOW_LIGHT = 0.12f;
    /** The rim's strength, in the same terms, and how thick it is in dp. */
    static final float RIM_DARK = 0.85f;
    static final float RIM_LIGHT = 0.30f;
    static final float RIM_DP = 1.6f;
    /** Where the stops of a smoother step's falloff are, from the middle out to the edge. */
    static final float[] FALLOFF_AT = {0f, 0.25f, 0.5f, 0.75f, 1f};
    /** The share of the light left at each of those stops: one less a smoother step. */
    static final float[] FALLOFF_LEFT = {1f, 0.8965f, 0.5f, 0.1035f, 0f};

    /** How long the glass takes to go from light to dark or back, in ms: the iPhone's takes about this. */
    static final float SHADE_FADE_MS = 220f;
    /** How long the reel's brightness takes to be followed, in ms. */
    static final float LUMA_FOLLOW_MS = 260f;

    /** [rgb] at each stop of the falloff, so a gradient built on them fades out smoothly. */
    static int[] falloff(int rgb) {
        int[] colours = new int[FALLOFF_LEFT.length];
        for (int i = 0; i < colours.length; i++) colours[i] = (Math.round(255f * FALLOFF_LEFT[i]) << 24) | (rgb & 0x00ffffff);
        return colours;
    }

    /** The light's strength after [gapMs] more, from [glow] toward [want]: fast up, slow down. */
    static float glowStep(float glow, float want, float gapMs) {
        float tau = want > glow ? GLOW_ATTACK_MS : GLOW_RELEASE_MS;
        return want + (glow - want) * (float) Math.exp(-Math.max(0f, gapMs) / tau);
    }

    /** Where the light sits up and down for a finger at [y], between [top] and [bottom]: halfway to the finger from the middle. */
    static float glowCenterY(float y, float top, float bottom) {
        float middle = (top + bottom) / 2f;
        return middle + 0.5f * (Math.max(top, Math.min(bottom, y)) - middle);
    }

    /** [from] to [to] by [share], channel by channel, alpha too. */
    static int mixColor(int from, int to, float share) {
        if (share >= 1f) return to;
        if (share <= 0f) return from;
        return Color.argb(
                Math.round(Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * share),
                Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * share),
                Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * share),
                Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * share));
    }

    /** [t], 0 to 1, eased in and out. */
    static float shadeEase(float t) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        return t * t * (3f - 2f * t);
    }

    /**
     * How much firmer the glass's fill is for the reel behind it, whose brightness is [luma], 0 to 255, or NaN or less
     * than 0 when it isn't known: 1 for none. Dark glass over a bright picture goes up to half as strong again, so the
     * white icons on it still read; light glass over a dark one up to a third.
     */
    static float contrastBoost(boolean dark, float luma) {
        if (!(luma >= 0f)) return 1f;
        if (dark) return 1f + 0.5f * shadeEase((luma - 70f) / 70f);
        return 1f + 0.35f * shadeEase((60f - luma) / 45f);
    }

    /** The reel's blurred picture, shown under a floating pill whose Reels viewer stops above it. Swapped in tests. */
    static volatile java.util.function.Predicate<View> stripUnder = ReelBlurBars::stripShownUnder;

    /** How bright the reel behind a bar is, 0 to 255, or -1 when it isn't known. */
    interface BarLuma {
        float of(View bar);
    }

    static volatile BarLuma backdropLuma = ReelBlurBars::stripLumaUnder;

    /** How long, in ms, the bubble's speed is averaged over, and how long it takes to catch up with a finger. */
    static final float BUBBLE_MOTION_MS = 40f;
    static final float BUBBLE_CHASE_MS = 70f;

    /**
     * How fast the bubble's spring is moving [elapsed] ms into it, in progress a second: the slope of
     * {@link #springProgress}, worked out from the same sum. 0 as it starts and once it has rested.
     */
    static float springVelocity(long elapsed) {
        if (elapsed >= SPRING_MS || elapsed <= 0) return 0f;
        double t = elapsed / 1000d;
        double fade = SPRING_DAMPING * SPRING_SPEED;
        double swing = SPRING_SPEED * Math.sqrt(1d - SPRING_DAMPING * SPRING_DAMPING);
        return (float) (Math.exp(-fade * t) * Math.sin(swing * t) * (fade * fade + swing * swing) / swing);
    }

    /** How many dp wider the bubble is while it travels [speedDpPerSecond] dp a second, either way. */
    static float stretchDp(float speedDpPerSecond) {
        return Math.min(BUBBLE_STRETCH_MAX_DP, BUBBLE_STRETCH_DP_PER_DPS * Math.abs(speedDpPerSecond));
    }

    /** The share of its height the bubble keeps while it is [stretchDp] dp wider than it is at rest. */
    static float squashKept(float stretchDp) {
        return 1f - BUBBLE_SQUASH_MAX * Math.min(1f, stretchDp / BUBBLE_STRETCH_MAX_DP);
    }

    /**
     * Where the capsule's left edge goes while a finger slides it (#136): [width] wide, centered on
     * [finger], and kept between [min] and [max]. With no room to move it stays at [min].
     */
    static float followLeft(float finger, float width, float min, float max) {
        if (max - min <= width) return min;
        return Math.max(min, Math.min(max - width, finger - width / 2f));
    }

    /**
     * When a slide that begins now counts as having started: now, or {@link #SPRING_MS} ago when the
     * phone's animations are off (Remove animations under accessibility, or an animator scale of 0),
     * so the capsule lands on the new tab in one frame instead of sliding there.
     */
    static long slideStartAt(long now) {
        return animationsOn() ? now : now - SPRING_MS;
    }

    @Nullable static Boolean animationsOnForTests;

    static boolean animationsOn() {
        Boolean forTests = animationsOnForTests;
        return forTests != null ? forTests : ValueAnimator.areAnimatorsEnabled();
    }

    /**
     * The tick when the capsule passes a tab, in the {@link HapticStyle} chosen.
     *
     * <p>{@link HapticStyle#SHORT} is a single pulse of the motor's own, {@link #SHORT_MS} long at
     * {@link #SHORT_AMPLITUDE} of 255: an iPhone's tick comes and goes in one quick tap, and a motor rings on
     * after a gentler signal of the same length, so the pulse is kept short rather than weak. A phone whose
     * motor can't be driven at a chosen strength plays the light tick instead. {@link HapticStyle#SYSTEM} plays the
     * phone's own click effect, which a maker tunes to the motor: crisper and stronger than the selection haptic
     * of a view, which the phone may soften to an ordinary buzz. {@link HapticStyle#SOFT} is the tick
     * primitive at {@link #SOFT_SCALE} of its strength and {@link HapticStyle#FULL} at all of it, or the built-in
     * tick on a phone that can't play primitives.
     *
     * <p>They play on a thread of their own, with the touch usage on Android 13 and newer, so they follow
     * the phone's touch feedback setting and never hold up a frame; a call to the system on the UI thread can take
     * a few milliseconds. Older Android uses the view's own haptics for the light and full ticks. Ticks closer
     * together than {@link #MIN_TICK_GAP_MS} are dropped.
     *
     * <p>Haptic strength (#640) moves each style off its own tick, as {@link #plan} works out: lighter is the
     * built-in tick, a weaker pulse or a smaller primitive, and stronger is the built-in heavy click, a harder
     * and then longer pulse, or the click primitive. A motor that runs at only one strength can only be made
     * stronger by running it longer, so above 100% it plays a pulse of {@link #PULSE_MS} times the strength.
     */
    static final class Haptics {
        /** How much of the phone's tick primitive the light tick plays. */
        static final float SOFT_SCALE = 0.45f;
        /** The short pulse: how long, and how hard of 255. */
        static final int SHORT_MS = 4;
        static final int SHORT_AMPLITUDE = 170;
        /** At 100% strength, how long the pulse is on a motor that runs at only one strength. */
        static final int PULSE_MS = 15;
        static final long MIN_TICK_GAP_MS = 35;
        private static final int TICK_PRIMITIVE = 1;
        private static final int CLICK_PRIMITIVE = 2;

        private static Handler handler;
        private static long lastTick;
        private static int primitives = -1;

        private Haptics() {
        }

        /** Whether a tick at [now] is far enough after the one at [last] to play. */
        static boolean farEnough(long now, long last) {
            return now - last >= MIN_TICK_GAP_MS;
        }

        /**
         * What one tick plays: a built-in effect, a pulse, or a primitive at a scale. Worked out apart from the
         * vibrator, so a test can read it.
         */
        static final class Plan {
            /** A built-in effect, or -1. */
            final int effect;
            /** A pulse's length and strength, read when there's no effect or primitive. */
            final int ms;
            final int amplitude;
            /** A primitive and its scale, or -1. */
            final int primitive;
            final float scale;

            private Plan(int effect, int ms, int amplitude, int primitive, float scale) {
                this.effect = effect;
                this.ms = ms;
                this.amplitude = amplitude;
                this.primitive = primitive;
                this.scale = scale;
            }

            static Plan effect(int id) {
                return new Plan(id, 0, 0, -1, 0f);
            }

            static Plan pulse(int ms, int amplitude) {
                return new Plan(-1, ms, amplitude, -1, 0f);
            }

            static Plan primitive(int id, float scale) {
                return new Plan(-1, 0, 0, id, scale);
            }

            android.os.VibrationEffect build() {
                if (primitive >= 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    return android.os.VibrationEffect.startComposition().addPrimitive(primitive, scale).compose();
                }
                if (effect >= 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    return android.os.VibrationEffect.createPredefined(effect);
                }
                return android.os.VibrationEffect.createOneShot(ms, amplitude);
            }
        }

        /**
         * The tick [style] plays at [percent] strength on Android [sdk], on a motor with or without
         * [amplitudeControl] that can or can't play the tick and click primitives. At 100% each style plays
         * the tick it always has.
         */
        static Plan plan(HapticStyle style, int percent, int sdk, boolean amplitudeControl,
                         boolean tickPrimitive, boolean clickPrimitive) {
            float strength = percent / 100f;
            if (!amplitudeControl && percent > 100) {
                return Plan.pulse(Math.round(PULSE_MS * strength), android.os.VibrationEffect.DEFAULT_AMPLITUDE);
            }
            if (style == HapticStyle.SYSTEM && sdk >= Build.VERSION_CODES.Q) {
                return Plan.effect(percent < 100 ? android.os.VibrationEffect.EFFECT_TICK
                        : percent > 100 ? android.os.VibrationEffect.EFFECT_HEAVY_CLICK
                        : android.os.VibrationEffect.EFFECT_CLICK);
            }
            if (style == HapticStyle.SHORT && amplitudeControl) {
                // Past the motor's top strength, the rest goes into the length.
                float wanted = SHORT_AMPLITUDE * strength;
                return Plan.pulse(Math.max(SHORT_MS, Math.round(SHORT_MS * wanted / 255f)),
                        Math.max(1, Math.min(255, Math.round(wanted))));
            }
            if (sdk >= Build.VERSION_CODES.R && tickPrimitive) {
                float scale = (style == HapticStyle.FULL ? 1f : SOFT_SCALE) * strength;
                if (scale > 1f && clickPrimitive) {
                    return Plan.primitive(android.os.VibrationEffect.Composition.PRIMITIVE_CLICK, Math.min(1f, scale / 2f));
                }
                return Plan.primitive(android.os.VibrationEffect.Composition.PRIMITIVE_TICK, Math.min(1f, scale));
            }
            // Android 9 has no predefined effects, so a motor without amplitude control gets the short pulse.
            if (sdk >= Build.VERSION_CODES.Q) {
                return Plan.effect(percent > 100 ? android.os.VibrationEffect.EFFECT_HEAVY_CLICK
                        : android.os.VibrationEffect.EFFECT_TICK);
            }
            return Plan.pulse(SHORT_MS, android.os.VibrationEffect.DEFAULT_AMPLITUDE);
        }

        static void tick(View view, HapticStyle style, int percent) {
            try {
                long now = android.os.SystemClock.uptimeMillis();
                if (!farEnough(now, lastTick)) return;
                lastTick = now;
                if (style == HapticStyle.SYSTEM && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    return;
                }
                Context context = view.getContext().getApplicationContext();
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && style != HapticStyle.SHORT
                        && style != HapticStyle.SYSTEM) {
                    view.performHapticFeedback(style == HapticStyle.FULL ? HapticFeedbackConstants.CLOCK_TICK
                            : HapticFeedbackConstants.TEXT_HANDLE_MOVE);
                    return;
                }
                handler().post(() -> play(context, style, percent));
            } catch (Throwable failure) {
                diagnose("haptic failed", failure);
            }
        }

        private static void play(Context context, HapticStyle style, int percent) {
            try {
                android.os.Vibrator vibrator = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                        ? context.getSystemService(android.os.VibratorManager.class).getDefaultVibrator()
                        : (android.os.Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
                if (vibrator == null || !vibrator.hasVibrator()) return;
                if (primitives < 0) {
                    primitives = Build.VERSION.SDK_INT < Build.VERSION_CODES.R ? 0
                            : (vibrator.areAllPrimitivesSupported(android.os.VibrationEffect.Composition.PRIMITIVE_TICK)
                                    ? TICK_PRIMITIVE : 0)
                            | (vibrator.areAllPrimitivesSupported(android.os.VibrationEffect.Composition.PRIMITIVE_CLICK)
                                    ? CLICK_PRIMITIVE : 0);
                }
                // Before Android 10 the system tick never gets here: tick() plays it through the view.
                android.os.VibrationEffect effect = plan(style, percent, Build.VERSION.SDK_INT,
                        vibrator.hasAmplitudeControl(), (primitives & TICK_PRIMITIVE) != 0,
                        (primitives & CLICK_PRIMITIVE) != 0).build();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    vibrator.vibrate(effect, android.os.VibrationAttributes.createForUsage(
                            android.os.VibrationAttributes.USAGE_TOUCH));
                } else {
                    vibrator.vibrate(effect);
                }
            } catch (Throwable failure) {
                diagnose("haptic failed", failure);
            }
        }

        private static synchronized Handler handler() {
            if (handler == null) {
                android.os.HandlerThread thread = new android.os.HandlerThread("hushgram-haptics");
                thread.start();
                handler = new Handler(thread.getLooper());
            }
            return handler;
        }
    }

    /**
     * The click when the capsule moves to another tab (#640): the phone's own key click at a volume of our
     * own, which plays whether the phone's touch sounds are on or not. It goes out on the system stream, so
     * the phone's system volume still applies and silent and vibrate mode keep it quiet. It plays on the
     * haptics thread, and clicks closer together than {@link Haptics#MIN_TICK_GAP_MS} are dropped.
     */
    static final class TapSound {
        private static long lastClick;

        private TapSound() {
        }

        /**
         * The click's volume at [percent] of the slider. The system takes a raw scalar, and an ear hears
         * loudness on a curve, so the slider's share is squared: 70% is about the phone's own click.
         */
        static float volumeOf(int percent) {
            float share = Math.max(0f, Math.min(1f, percent / 100f));
            return share * share;
        }

        static void click(View view, int percent) {
            try {
                long now = android.os.SystemClock.uptimeMillis();
                if (!Haptics.farEnough(now, lastClick)) return;
                lastClick = now;
                Context context = view.getContext().getApplicationContext();
                float volume = volumeOf(percent);
                Haptics.handler().post(() -> play(context, volume));
            } catch (Throwable failure) {
                diagnose("tap sound failed", failure);
            }
        }

        private static void play(Context context, float volume) {
            try {
                android.media.AudioManager audio =
                        (android.media.AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
                if (audio != null) audio.playSoundEffect(android.media.AudioManager.FX_KEY_CLICK, volume);
            } catch (Throwable failure) {
                diagnose("tap sound failed", failure);
            }
        }
    }
}
