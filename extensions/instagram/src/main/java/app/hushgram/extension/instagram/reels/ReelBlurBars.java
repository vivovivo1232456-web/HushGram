/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.reels;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

import app.hushgram.extension.instagram.misc.GlassTabBar;
import app.hushgram.extension.instagram.settings.FamilyNames;
import app.hushgram.extension.instagram.settings.Settings;
import app.hushgram.extension.shared.Logger;
import app.hushgram.extension.shared.Utils;
import app.hushgram.extension.shared.diagnostics.HookStatus;

/**
 * Helper for the "Blur the bars around Reels" patch.
 *
 * <p>A reel that isn't as tall as the screen leaves bars above and below it, or beside it, and
 * Instagram paints them black. While the switch is on, a small blurred copy of the playing video is
 * painted there instead.
 *
 * <p>The Reels viewer is a ViewPager2 and the patch hands it over once, right after the viewer stores
 * it. Every page's video is a {@link TextureView}, so its picture can be read back cheaply. This class
 * looks at the pager only when a scroll has settled and about once a second after that, never per frame:
 * for the page on screen it works out where the video sits, and when that leaves bars it copies the
 * frame at one sixteenth of the video's size, blurs the few thousand pixels on the CPU and paints the
 * result, stretched to cover, as the background of the page's own container, which is behind the
 * video. The blur is done in code on that tiny copy, so it looks the same on every Android version and
 * needs neither RenderEffect (Android 12 and up) nor a second path for Android 9 to 11.
 *
 * <p>Each visible page holds one tiny bitmap, and a page that scrolls away, detaches, turns out to be
 * full screen, or finds the switch off or HushGram paused gets its own background back and its
 * bitmaps recycled. The pager and the pages are held weakly, so nothing outlives the viewer. Every
 * failure leaves Instagram's own black.
 *
 * <p>The viewer stops above Instagram's own tab bar, which leaves a black strip under the reel (#197).
 * While that bar shows, the reel on screen is copied the same way whether it has bars or not, and the
 * strip shows it mirrored and blurred, so it reads as the reel running on ({@link #drawStrip}). A
 * docked glass pill paints that strip round itself (#258). A floating one has the reel itself running
 * on behind it (#221), so it gets no strip.
 *
 * <p>Instagram draws nothing in the status bar's band above the viewer or in the gesture bar's band
 * under the tab bar, so the black behind the viewer showed there (#258). While a reel is in front, the
 * background that black comes from also paints the same copy into those two bands ({@link #drawBands}):
 * the reel's top mirrored up under the clock, darker under white icons and lighter under dark ones so
 * the clock stays readable, and the strip running on under the tab bar. That background is the one of the viewer's nearest parent that
 * spans the window across both bands ({@link #bandsHost}): Instagram's swipe container, which fills the
 * window in black over the window root's own. It sits under the viewer and everything opened over it,
 * so a sheet or another screen covers it as it covered the black.
 */
public final class ReelBlurBars {
    /** The steps a failure is reported under. */
    static final String SCAN = "scan the pager";
    static final String HAND_OVER = "hand over the pager";

    /** Counted each time a backdrop was drawn or refreshed behind a reel with bars. */
    static final String DRAWN = "drew a blurred backdrop behind a reel with bars";
    /** Counted each time the page on screen had no bars, so it was left as it was. */
    static final String FULL_SCREEN = "left a full-screen reel as it was";
    /** Counted each time the video had no frame to copy yet, or only black. */
    static final String NO_FRAME = "no frame to copy yet";
    /** Counted each time a video had no container around it that spans the page. */
    static final String NO_CONTAINER = "found no container for the video";
    /** Counted each time the strip under the tab bar got a frame of the reel on screen. */
    static final String STRIP = "showed the reel under the tab bar";
    /** The step a failure painting that strip is reported under. */
    static final String DRAW_STRIP = "draw the strip under the tab bar";
    /** Counted each time the bands under the system bars got a frame of the reel on screen. */
    static final String BANDS = "showed the reel under the system bars";
    /** The step a failure painting those bands is reported under. */
    static final String DRAW_BANDS = "draw the reel under the system bars";
    /** The step a failure taking the strip and the bands away is reported under. */
    static final String DROP_STRIP = "take the reel away from the bars";

    /** Instagram's tab bar, whose strip under a reel {@link #drawStrip} fills. */
    static final String TAB_BAR = "tab_bar";
    /** The tab bar's id, looked up once, or -1 before that. Tests set their own, since a test app has none of Instagram's. */
    static volatile int tabBarId = -1;

    /** How long after the last scroll movement the page is looked at. */
    static final long SETTLE_MILLIS = 250;
    /** How long between looks while the viewer is on screen. */
    static final long REFRESH_MILLIS = 1000;
    /** The frame is copied at 1 over this much of the video's size. */
    static final int SCALE = 16;
    /** How much of a page a video has to leave empty, as a share of the page, to count as bars. */
    static final float BAR_SHARE = 0.04f;
    /** How far in from a page's sides a picture may start, in px, and still count as spanning it, so the bars above and below it are drawn live. */
    static final float SIDE_SLACK = 2f;
    /** The most views looked at in one pass, so a strange tree can't make a long one. */
    static final int MAX_VIEWS = 4000;
    /** A pixel whose colour parts are all at or under this counts as black when trimming. */
    static final int BLACK = 16;
    /** How far the blur reaches in the tiny copy, and how many times it runs. */
    static final int BLUR_RADIUS = 2;
    static final int BLUR_PASSES = 2;
    /** How much black goes over the blurred copy, so the video stays the brightest thing. */
    static final int DIM_ALPHA = 110;
    /**
     * How much goes over it under the status bar, where the clock and icons sit on it: black under
     * light icons, white under dark ones.
     */
    static final int STATUS_DIM_ALPHA = 150;

    /** Reads a video's current frame. Swapped in tests, since a stand-in video has no surface. */
    public interface FrameSource {
        /** The video's frame at [width] by [height], reusing [reuse] when it's the same size, or null when there is none. */
        @Nullable
        Bitmap frame(TextureView video, @Nullable Bitmap reuse, int width, int height);
    }

    public static final FrameSource TEXTURE = (video, reuse, width, height) -> {
        if (reuse != null && !reuse.isRecycled() && reuse.isMutable() && reuse.getWidth() == width && reuse.getHeight() == height) {
            return video.getBitmap(reuse);
        }
        return video.getBitmap(width, height);
    };

    static volatile FrameSource source = TEXTURE;

    /** Whether a bar wears the glass, and whether that glass floats. Swapped in tests, since a test bar has none. */
    static volatile Predicate<View> wearsGlass = GlassTabBar::wearsGlass;
    static volatile Predicate<View> floatingGlass = GlassTabBar::wearsFloatingGlass;

    /** The system bars' insets on [decor]'s window, or null with none known. Swapped in tests, whose window has none. */
    static volatile Function<View, Rect> barInsets = ReelBlurBars::systemBars;

    /** Whether [view]'s window asks for dark status bar icons. Swapped in tests, whose window asks for neither. */
    static volatile Predicate<View> darkStatusIcons = ReelBlurBars::asksForDarkStatusIcons;

    /** How many times a pager's loop has run, so tests can see it stop. */
    static volatile int rounds;

    /** The controller for each pager handed over, held weakly so a closed viewer's can go. */
    private static final Map<Object, Controller> CONTROLLERS = new WeakHashMap<>();

    private static volatile boolean logged;

    /**
     * The controller whose reel the strip under the tab bar shows, and the blurred frame it shows, or
     * null while there is none. Only touched on the main thread.
     */
    @Nullable private static Controller stripOwner;
    @Nullable private static Bitmap stripFrame;
    /** The tab bar the strip is under, and how bright the reel is there, 0 to 255, the black laid over it counted. */
    @Nullable private static WeakReference<View> stripBarShown;
    private static volatile float stripLuma = -1f;
    private static int[] lumaPixels = new int[0];
    /** How often, in ms, the strip under a bar is looked at again while a full-screen reel plays, so it follows the video. */
    static final long LIVE_MILLIS = 160;
    /**
     * How often, in ms, the strip's small copy is looked at again while the video itself is drawn blurred on the GPU every
     * frame ({@link #drawLive}): the copy is then only what the brightness of the reel behind the glass is read from.
     */
    static final long LUMA_MILLIS = 400;
    /**
     * How long after the last scroll movement the page is looked at while the strip is drawn live: the strip follows each
     * page as it moves, so the look only has to catch the settled page's brightness up, and has no reason to be slow.
     */
    static final long SETTLE_LIVE_MILLIS = 90;
    /** How often, in ms, the pages under the pager are looked for again while it scrolls, so a page that scrolls in is followed from its first frame. */
    static final long PAGES_MILLIS = 50;
    /** The most pages the live strip draws at once: the one leaving and the one coming, and one more for a fast flick. */
    static final int LIVE_PAGES = 3;
    /** How far the live strip is blurred, in dp. */
    static final float LIVE_BLUR_DP = 9f;
    /** The first Android that blurs a drawing on the GPU, which the live strip needs. */
    static final int LIVE_SDK = Build.VERSION_CODES.S;
    /**
     * The nodes the live strip is drawn through, one for each place it is drawn in a frame, handed out in turn. A node
     * holds what was drawn into it last, so two places in one frame can't share one.
     */
    private static final int LIVE_NODES = 16;
    private static final RenderNode[] liveNodes = new RenderNode[LIVE_NODES];
    private static int liveNext;
    @Nullable private static RenderEffect liveBlur;
    private static float liveBlurPx;
    /**
     * How far the cover drawn behind a picture smaller than its page is blurred, in dp of the screen. It is stretched
     * to fill the window, so what it shows is a good deal larger than the video is, and wants more blur than the bars
     * that only run the picture's edge on.
     */
    static final float COVER_BLUR_DP = 18f;
    /** The cover is worked out at 1 over this much of its size and scaled up, which blurs as wide at a sixteenth of the cost. */
    static final int COVER_DOWN = 4;
    @Nullable private static RenderEffect coverBlur;
    private static float coverBlurPx;
    /** Set once the live strip has thrown, so the small blurred copy is painted instead from then on. */
    private static volatile boolean liveFailed;
    /** The step a failure drawing the live strip is reported under. */
    static final String DRAW_LIVE = "draw the live reel under the tab bar";
    /** The step a failure drawing the live bars beside a reel that doesn't fill its page is reported under. */
    static final String DRAW_REFLECTION = "draw the live reel beside a reel with bars";
    /**
     * The videos the live strip is drawn from in one frame, each with how far its page is from rest in px, negative above
     * it, so the strip is the picture of what the pager shows at its edge as pages slide past.
     */
    static final class LivePages {
        final TextureView[] video = new TextureView[LIVE_PAGES];
        final float[] shift = new float[LIVE_PAGES];
        int count;

        void clear() {
            for (int i = 0; i < video.length; i++) video[i] = null;
            count = 0;
        }
    }

    /** The Reels pager found inside each Reels viewer the glass tab bar handed over, so each is looked through once. */
    private static final Map<View, WeakReference<ViewGroup>> PAGERS = new WeakHashMap<>();
    private static final Paint STRIP_PAINT = new Paint(Paint.FILTER_BITMAP_FLAG);
    private static final Paint STRIP_DIM = new Paint();
    private static final Paint STATUS_DIM = new Paint();
    private static final Paint STATUS_LIGHT = new Paint();

    /**
     * The bands under the system bars, in {@link #bandsHost}: the status bar's down to [bandTop], the
     * gesture bar's from [bandBottom], whose picture runs on from the strip that starts at [bandAnchor].
     * Set for the strip's owner. Only touched on the main thread.
     */
    private static int bandTop;
    private static int bandBottom = Integer.MAX_VALUE;
    private static int bandAnchor;
    /** The view whose background paints the bands. */
    @Nullable private static WeakReference<View> bandsHost;
    @Nullable private static BandsDrawable bandsBackground;

    static {
        STRIP_DIM.setColor(0xFF000000);
        STRIP_DIM.setAlpha(DIM_ALPHA);
        STATUS_DIM.setColor(0xFF000000);
        STATUS_DIM.setAlpha(STATUS_DIM_ALPHA);
        STATUS_LIGHT.setColor(0xFFFFFFFF);
        STATUS_LIGHT.setAlpha(STATUS_DIM_ALPHA);
    }

    private ReelBlurBars() {
    }

    /**
     * Paints the strip under the tab bar, [left] to [right] and [top] to [bottom] in [canvas]'s
     * coordinates, as the reel on screen running on: its frame mirrored so the bottom row meets the
     * strip's top edge, blurred, with the same black over it as the bars get (#197). Instagram's own bar
     * draws it through its background ({@link StripDrawable}). Paints nothing and says false with the switch off, HushGram paused, no
     * reel in front or no frame yet, so the caller paints what it would have. Never throws.
     */
    public static boolean drawStrip(Canvas canvas, float left, float top, float right, float bottom) {
        try {
            Controller owner = stripOwner;
            Bitmap shown = stripFrame;
            if (owner == null || shown == null || shown.isRecycled() || right <= left || bottom <= top
                    || !owner.inFrontNow() || !owner.on.getAsBoolean()) {
                return false;
            }
            LivePages live = owner.livePages();
            if (live != null && drawLive(canvas, live, shown, left, top, right, bottom, top, false)) {
                canvas.drawRect(left, top, right, bottom, STRIP_DIM);
                return true;
            }
            float scale = (right - left) / shown.getWidth();
            int saved = canvas.save();
            canvas.clipRect(left, top, right, bottom);
            canvas.translate(left, top + shown.getHeight() * scale);
            canvas.scale(scale, -scale);
            canvas.drawBitmap(shown, 0, 0, STRIP_PAINT);
            canvas.restoreToCount(saved);
            canvas.drawRect(left, top, right, bottom, STRIP_DIM);
            return true;
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.REEL_BLUR_BARS, DRAW_STRIP, failure);
            return false;
        }
    }

    /**
     * Paints the bands under the system bars, within [left] to [right] and [top] to [bottom] of the
     * canvas of the view whose background they are: above {@link #bandTop} the reel's top mirrored upward with
     * {@link #STATUS_DIM_ALPHA} over it in the colour that keeps the window's status bar icons readable,
     * and below {@link #bandBottom} the strip under the tab bar running on (#258). Paints nothing and
     * says false when {@link #drawStrip} would, or with neither band there. Never throws.
     */
    static boolean drawBands(Canvas canvas, float left, float top, float right, float bottom) {
        try {
            Controller owner = stripOwner;
            Bitmap shown = stripFrame;
            if (owner == null || shown == null || shown.isRecycled() || right <= left || bottom <= top
                    || !owner.inFrontNow() || !owner.on.getAsBoolean()) {
                return false;
            }
            float scale = (right - left) / shown.getWidth();
            LivePages live = owner.livePages();
            // A page whose picture doesn't fill it has no live pages, but its video still draws the bands.
            TextureView beside = live == null ? owner.besideVideo() : null;
            View host = bandsHost == null ? null : bandsHost.get();
            boolean drew = false;
            if (bandTop > top) {
                boolean liveTop = live != null && drawLive(canvas, live, shown, left, top, right, bandTop, bandTop, true);
                if (!liveTop && beside != null) liveTop = drawBeyond(canvas, host, beside, left, top, right, bandTop, true);
                if (!liveTop) {
                    int saved = canvas.save();
                    canvas.clipRect(left, top, right, bandTop);
                    canvas.translate(left, bandTop);
                    canvas.scale(scale, -scale);
                    canvas.drawBitmap(shown, 0, 0, STRIP_PAINT);
                    canvas.restoreToCount(saved);
                }
                boolean darkIcons = host != null && darkStatusIcons.test(host);
                canvas.drawRect(left, top, right, bandTop, darkIcons ? STATUS_LIGHT : STATUS_DIM);
                drew = true;
            }
            if (bandBottom < bottom) {
                boolean liveBottom = live != null && drawLive(canvas, live, shown, left, bandBottom, right, bottom, bandAnchor, false);
                if (!liveBottom && beside != null) liveBottom = drawBeyond(canvas, host, beside, left, bandBottom, right, bottom, false);
                if (!liveBottom) {
                    int saved = canvas.save();
                    canvas.clipRect(left, bandBottom, right, bottom);
                    canvas.translate(left, bandAnchor + shown.getHeight() * scale);
                    canvas.scale(scale, -scale);
                    canvas.drawBitmap(shown, 0, 0, STRIP_PAINT);
                    canvas.restoreToCount(saved);
                }
                canvas.drawRect(left, bandBottom, right, bottom, STRIP_DIM);
                drew = true;
            }
            return drew;
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.REEL_BLUR_BARS, DRAW_BANDS, failure);
            return false;
        }
    }

    /**
     * Draws the playing videos themselves, flipped and blurred on the GPU, into [left], [top], [right], [bottom] of
     * [canvas], so the strip follows every frame the video shows and not a small copy of it looked at a few times a
     * second. The strip is the reflection of the pager's edge: the edge sits at [anchor], and each page's video is laid
     * out as the page is, [LivePages#shift] from rest, so as the reels slide past the strip slides with them and what
     * comes into view at the edge is in the strip the same frame, with no wait for the scroll to settle. [above] means the
     * strip lies above the edge (the status bar's), otherwise below it. [behind], the small copy of the settled reel, is
     * laid under the videos, so a page whose video hasn't shown a frame yet leaves the strip as it was and not black. The
     * videos are {@link TextureView}s, whose pictures are textures the GPU keeps updating: a node that draws them only has
     * to be drawn again each frame, and a blur laid over the node blurs whatever it holds then. Says false, having drawn
     * nothing, where that can't be done (the canvas isn't the GPU's, the Android is older than {@link #LIVE_SDK}), and
     * for good once it has thrown.
     */
    static boolean drawLive(Canvas canvas, LivePages pages, @Nullable Bitmap behind, float left, float top, float right,
                            float bottom, float anchor, boolean above) {
        if (Build.VERSION.SDK_INT < LIVE_SDK || liveFailed || pages.count == 0 || !canvas.isHardwareAccelerated()) return false;
        try {
            int width = Math.round(right - left);
            int height = Math.round(bottom - top);
            if (width <= 0 || height <= 0) return false;
            RenderNode node = blurredNode(pages.video[0], width, height);
            int drawn = 0;
            Canvas recording = node.beginRecording(width, height);
            try {
                if (behind != null && !behind.isRecycled()) {
                    float scale = (right - left) / behind.getWidth();
                    int saved = recording.save();
                    recording.translate(0f, anchor - top + (above ? 0f : behind.getHeight() * scale));
                    recording.scale(scale, -scale);
                    recording.drawBitmap(behind, 0, 0, STRIP_PAINT);
                    recording.restoreToCount(saved);
                }
                for (int i = 0; i < pages.count; i++) {
                    TextureView video = pages.video[i];
                    if (video == null || video.getWidth() <= 0 || !video.isAvailable() || !video.isAttachedToWindow()) continue;
                    float scale = (right - left) / video.getWidth();
                    int saved = recording.save();
                    recording.translate(0f, anchor - top - pages.shift[i] * scale + (above ? 0f : video.getHeight() * scale));
                    recording.scale(scale, -scale);
                    video.draw(recording);
                    recording.restoreToCount(saved);
                    drawn++;
                }
            } finally {
                node.endRecording();
            }
            if (drawn == 0) return false;
            int saved = canvas.save();
            canvas.translate(left, top);
            canvas.clipRect(0, 0, width, height);
            canvas.drawRenderNode(node);
            canvas.restoreToCount(saved);
            return true;
        } catch (Throwable failure) {
            liveFailed = true;
            HookStatus.threw(FamilyNames.REEL_BLUR_BARS, DRAW_LIVE, failure);
            return false;
        }
    }

    /**
     * The next of the live nodes, [width] by [height] and set to blur whatever is drawn into it, for a place in the
     * frame that shows the video blurred. [video] only gives the density the blur is sized by.
     */
    private static RenderNode blurredNode(View video, int width, int height) {
        float blur = LIVE_BLUR_DP * video.getResources().getDisplayMetrics().density;
        if (liveBlur == null || liveBlurPx != blur) {
            liveBlur = RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP);
            liveBlurPx = blur;
        }
        return pooledNode(width, height, liveBlur);
    }

    /** The next of the live nodes, [width] by [height], blurring with [effect]. */
    private static RenderNode pooledNode(int width, int height, RenderEffect effect) {
        RenderNode node = liveNodes[liveNext];
        if (node == null) {
            node = new RenderNode("hushgram:live-strip");
            liveNodes[liveNext] = node;
        }
        liveNext = (liveNext + 1) % LIVE_NODES;
        node.setPosition(0, 0, width, height);
        node.setClipToBounds(true);
        node.setRenderEffect(effect);
        return node;
    }

    /**
     * Draws the playing [video] itself, stretched to cover [target]'s whole window and blurred on the GPU, into [left],
     * [top], [right], [bottom] of [canvas], which is [target]'s: the part of one backdrop that every piece of the screen
     * around a picture smaller than its page shares, the sides beside it, the status bar's band and the navigation bar's,
     * so they run on from each other and follow every frame the video shows, as the bars above and below a wide
     * picture do ({@link #drawReflection}). The video is placed as the small copy of it is: centred, at the larger of
     * the two scales that make it reach the window's edges. Says false, having drawn nothing, where {@link #drawLive}
     * would, and for good once it has thrown.
     */
    static boolean drawCover(Canvas canvas, TextureView video, @Nullable View target, float left, float top, float right,
                             float bottom) {
        if (target == null || Build.VERSION.SDK_INT < LIVE_SDK || liveFailed || !canvas.isHardwareAccelerated()) return false;
        try {
            int width = Math.round(right - left);
            int height = Math.round(bottom - top);
            View decor = target.getRootView();
            if (width <= 0 || height <= 0 || decor.getWidth() <= 0 || decor.getHeight() <= 0 || video.getWidth() <= 0
                    || video.getHeight() <= 0 || !video.isAvailable() || !video.isAttachedToWindow()) {
                return false;
            }
            Matrix transform = new Matrix();
            video.getTransform(transform);
            RectF content = new RectF(0, 0, video.getWidth(), video.getHeight());
            transform.mapRect(content);
            if (content.width() < 1f || content.height() < 1f) return false;
            int[] at = new int[2];
            target.getLocationInWindow(at);
            float scale = Math.max(decor.getWidth() / content.width(), decor.getHeight() / content.height());
            float density = video.getResources().getDisplayMetrics().density;
            float blur = COVER_BLUR_DP * density / COVER_DOWN;
            if (coverBlur == null || coverBlurPx != blur) {
                coverBlur = RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP);
                coverBlurPx = blur;
            }
            int nodeWidth = (width + COVER_DOWN - 1) / COVER_DOWN;
            int nodeHeight = (height + COVER_DOWN - 1) / COVER_DOWN;
            RenderNode node = pooledNode(nodeWidth, nodeHeight, coverBlur);
            Canvas recording = node.beginRecording(nodeWidth, nodeHeight);
            try {
                recording.scale(1f / COVER_DOWN, 1f / COVER_DOWN);
                recording.translate(decor.getWidth() / 2f - (at[0] + left) - content.centerX() * scale,
                        decor.getHeight() / 2f - (at[1] + top) - content.centerY() * scale);
                recording.scale(scale, scale);
                video.draw(recording);
            } finally {
                node.endRecording();
            }
            int saved = canvas.save();
            canvas.translate(left, top);
            canvas.clipRect(0, 0, width, height);
            canvas.scale(COVER_DOWN, COVER_DOWN);
            canvas.drawRenderNode(node);
            canvas.restoreToCount(saved);
            return true;
        } catch (Throwable failure) {
            liveFailed = true;
            HookStatus.threw(FamilyNames.REEL_BLUR_BARS, DRAW_REFLECTION, failure);
            return false;
        }
    }

    /**
     * Draws a band of [target]'s canvas, [left] to [right] and [top] to [bottom], above the page (the status bar's) when
     * [above], otherwise below it (the navigation bar's), from [video] of a page whose picture doesn't fill it: run on
     * from the picture's top or bottom edge when the picture spans the window, as the bars above and below it are, and
     * as one backdrop that covers the window ({@link #drawCover}) when it doesn't, as while comments are open
     * under a reel shrunk above them. Says false, having drawn nothing, where those would. Never throws.
     */
    static boolean drawBeyond(Canvas canvas, @Nullable View target, TextureView video, float left, float top, float right,
                              float bottom, boolean above) {
        try {
            if (target == null || !video.isAttachedToWindow() || video.getWidth() <= 0 || video.getHeight() <= 0) return false;
            RectF picture = new RectF();
            Rect box = new Rect();
            if (!pictureInWindow(video, picture, box)) return false;
            int[] at = new int[2];
            target.getLocationInWindow(at);
            float windowWidth = target.getRootView().getWidth();
            boolean spans = picture.left <= SIDE_SLACK && picture.right >= windowWidth - SIDE_SLACK;
            if (!spans) return drawCover(canvas, video, target, left, top, right, bottom);
            float axis = above ? Math.max(picture.top - at[1], bottom) : Math.min(picture.bottom - at[1], top);
            return drawReflection(canvas, video, left, top, right, bottom, axis, box.left - at[0], box.top - at[1],
                    picture.left - at[0], picture.right - at[0]);
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.REEL_BLUR_BARS, DRAW_REFLECTION, failure);
            return false;
        }
    }

    /**
     * Where [video]'s picture is, with the video's own transform applied and the scale of the views it sits in, and where
     * its view starts, both in its window's coordinates. False when it isn't in a window.
     */
    static boolean pictureInWindow(TextureView video, RectF picture, Rect box) {
        View root = video.getRootView();
        if (!(root instanceof ViewGroup) || video.getWidth() <= 0 || video.getHeight() <= 0) return false;
        box.set(0, 0, video.getWidth(), video.getHeight());
        try {
            ((ViewGroup) root).offsetDescendantRectToMyCoords(video, box);
        } catch (IllegalArgumentException gone) {
            return false;
        }
        Matrix transform = new Matrix();
        video.getTransform(transform);
        RectF content = new RectF(0, 0, video.getWidth(), video.getHeight());
        transform.mapRect(content);
        float across = box.width() / (float) video.getWidth();
        float down = box.height() / (float) video.getHeight();
        picture.set(content.left * across, content.top * down, content.right * across, content.bottom * down);
        picture.offset(box.left, box.top);
        return true;
    }

    /**
     * Draws the playing [video] itself, flipped about the horizontal line [axis] and blurred on the GPU, into [left],
     * [top], [right], [bottom] of [canvas]: the bar above or below a picture that doesn't fill its page, as the picture's
     * own edge run on, from every frame the video shows and not from a small copy looked at a few times a second. [axis]
     * is the picture's top edge for a bar above it and its bottom edge for one below; [videoLeft] and [videoTop] are where
     * the video's view starts, and [pictureLeft] and [pictureRight] the picture's sides, which are stretched across [left]
     * to [right]; all in [canvas]'s coordinates. Says false, having drawn nothing, where {@link #drawLive} would, and for
     * good once it has thrown.
     */
    static boolean drawReflection(Canvas canvas, TextureView video, float left, float top, float right, float bottom,
                                  float axis, float videoLeft, float videoTop, float pictureLeft, float pictureRight) {
        if (Build.VERSION.SDK_INT < LIVE_SDK || liveFailed || !canvas.isHardwareAccelerated()) return false;
        try {
            int width = Math.round(right - left);
            int height = Math.round(bottom - top);
            if (width <= 0 || height <= 0 || pictureRight <= pictureLeft || video.getWidth() <= 0 || video.getHeight() <= 0
                    || !video.isAvailable() || !video.isAttachedToWindow()) {
                return false;
            }
            RenderNode node = blurredNode(video, width, height);
            float across = (right - left) / (pictureRight - pictureLeft);
            Canvas recording = node.beginRecording(width, height);
            try {
                recording.translate((videoLeft - pictureLeft) * across, 2f * axis - videoTop - top);
                recording.scale(across, -1f);
                video.draw(recording);
            } finally {
                node.endRecording();
            }
            int saved = canvas.save();
            canvas.translate(left, top);
            canvas.clipRect(0, 0, width, height);
            canvas.drawRenderNode(node);
            canvas.restoreToCount(saved);
            return true;
        } catch (Throwable failure) {
            liveFailed = true;
            HookStatus.threw(FamilyNames.REEL_BLUR_BARS, DRAW_REFLECTION, failure);
            return false;
        }
    }

    /**
     * Paints the live bar that runs on from the bottom of the reel on screen into [bounds] of [target]'s canvas, for a
     * view that lies over the foot of a page whose picture doesn't fill it, as the Add comment bar's footer does: the
     * picture's bottom edge, or the view's own top where the picture runs under it, is the line the video is flipped about.
     * Says false, painting nothing, with no such reel in front or no way to draw it live, so the caller paints the
     * small copy of the strip. Never throws.
     */
    static boolean drawBeside(Canvas canvas, @Nullable View target, Rect bounds) {
        try {
            Controller owner = stripOwner;
            if (target == null || owner == null || bounds.isEmpty() || !owner.inFrontNow() || !owner.on.getAsBoolean()
                    || !owner.liveWanted()) {
                return false;
            }
            TextureView video = owner.sideVideo == null ? null : owner.sideVideo.get();
            if (video == null || !video.isAttachedToWindow() || video.getWidth() <= 0 || video.getHeight() <= 0) return false;
            int[] at = new int[2];
            target.getLocationInWindow(at);
            int targetLeft = at[0];
            int targetTop = at[1];
            video.getLocationInWindow(at);
            RectF picture = new RectF(0, 0, video.getWidth(), video.getHeight());
            Matrix transform = new Matrix();
            video.getTransform(transform);
            transform.mapRect(picture);
            picture.offset(at[0] - targetLeft, at[1] - targetTop);
            float axis = Math.min(picture.bottom, bounds.top);
            if (!drawReflection(canvas, video, bounds.left, bounds.top, bounds.right, bounds.bottom, axis,
                    at[0] - targetLeft, at[1] - targetTop, picture.left, picture.right)) {
                return false;
            }
            canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.bottom, STRIP_DIM);
            return true;
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.REEL_BLUR_BARS, DRAW_REFLECTION, failure);
            return false;
        }
    }

    /**
     * Where [video]'s picture is, with the video's own transform applied, and where its view starts, both in
     * [ancestor]'s coordinates. False when the video isn't under [ancestor].
     */
    static boolean placeIn(TextureView video, ViewGroup ancestor, Matrix scratch, RectF picture, Rect box) {
        box.set(0, 0, video.getWidth(), video.getHeight());
        try {
            ancestor.offsetDescendantRectToMyCoords(video, box);
        } catch (IllegalArgumentException gone) {
            return false;
        }
        video.getTransform(scratch);
        picture.set(0, 0, video.getWidth(), video.getHeight());
        scratch.mapRect(picture);
        // Views the video sits in may be scaled, as when comments shrink the reel above them: box is then smaller than the view.
        if (video.getWidth() > 0 && video.getHeight() > 0 && (box.width() != video.getWidth() || box.height() != video.getHeight())) {
            float across = box.width() / (float) video.getWidth();
            float down = box.height() / (float) video.getHeight();
            picture.set(picture.left * across, picture.top * down, picture.right * across, picture.bottom * down);
        }
        picture.offset(box.left, box.top);
        return true;
    }

    /** The system bars' insets on [decor]'s window while they show, or null before it has any. */
    @Nullable
    @SuppressWarnings("deprecation")
    static Rect systemBars(View decor) {
        WindowInsets insets = decor.getRootWindowInsets();
        if (insets == null) return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            return new Rect(bars.left, bars.top, bars.right, bars.bottom);
        }
        return new Rect(insets.getStableInsetLeft(), insets.getStableInsetTop(), insets.getStableInsetRight(), insets.getStableInsetBottom());
    }

    /**
     * Whether [view]'s window asks for dark status bar icons, through the older view flag (which
     * Instagram's Reels sets in light mode) or the insets controller.
     */
    @SuppressWarnings("deprecation")
    static boolean asksForDarkStatusIcons(View view) {
        if ((view.getWindowSystemUiVisibility() & View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR) != 0) return true;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false;
        WindowInsetsController controller = view.getWindowInsetsController();
        return controller != null && (controller.getSystemBarsAppearance() & WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS) != 0;
    }

    /**
     * The view whose background paints bands down to [top] and from [bottom] of the window round
     * [pager]: the nearest of its parents that spans the window's width and both bands, so no
     * background between it and the reel paints over them. On Instagram that is the swipe container,
     * whose black covered the window root's background (#258). The window root when no parent does.
     */
    static View bandsHost(View pager, int top, int bottom) {
        View root = pager.getRootView();
        int width = root.getWidth();
        int height = root.getHeight();
        int[] at = new int[2];
        for (ViewParent parent = pager.getParent(); parent instanceof View && parent != root; parent = parent.getParent()) {
            View view = (View) parent;
            view.getLocationInWindow(at);
            int viewBottom = at[1] + view.getHeight();
            boolean wide = at[0] <= 0 && at[0] + view.getWidth() >= width;
            boolean coversTop = top <= 0 || (at[1] <= 0 && viewBottom >= top);
            boolean coversBottom = bottom >= height || (at[1] <= bottom && viewBottom >= height);
            if (wide && coversTop && coversBottom) return view;
        }
        return root;
    }

    /**
     * Makes [host]'s background paint the bands down to [top] and from [bottom] of the window, the
     * gesture bar's running on from [anchor], keeping what it had under them. A background that
     * changed since, from Instagram or the system, is kept the same way. Another view holding them
     * gives them up first, so the new geometry isn't reset with it.
     */
    private static void showBands(View host, int top, int bottom, int anchor) {
        View held = bandsHost == null ? null : bandsHost.get();
        if (held != null && held != host) dropBands();
        Drawable current = host.getBackground();
        boolean holding = holdsBands(current);
        if (!holding && host == host.getRootView() && rootWrapped(current)) return;
        int[] at = new int[2];
        host.getLocationInWindow(at);
        bandTop = top - at[1];
        bandBottom = bottom - at[1];
        bandAnchor = anchor - at[1];
        if (bandsBackground == null) bandsBackground = new BandsDrawable();
        if (!holding) {
            bandsBackground.original = current;
            host.setBackground(bandsBackground);
            bandsHost = new WeakReference<>(host);
        }
        host.invalidate();
    }

    /** Gives the bands' view back the background it had, or at least has it drawn again without them. */
    private static void dropBands() {
        View host = bandsHost == null ? null : bandsHost.get();
        if (host != null && bandsBackground != null) {
            if (holdsBands(host.getBackground())) host.setBackground(bandsBackground.original);
            else host.invalidate();
        }
        if (bandsBackground != null) bandsBackground.original = null;
        bandsHost = null;
        bandTop = 0;
        bandBottom = Integer.MAX_VALUE;
    }

    /**
     * Whether [background] is the window root's own inset or blur layer round the background it was
     * given. Kept as the covered background, it would come back wrapped twice, so the root gets no
     * bands while it has one.
     */
    static boolean rootWrapped(@Nullable Drawable background) {
        if (background instanceof InsetDrawable) return true;
        if (!(background instanceof LayerDrawable)) return false;
        LayerDrawable layers = (LayerDrawable) background;
        Drawable first = layers.getNumberOfLayers() == 2 ? layers.getDrawable(0) : null;
        return first != null && first.getClass().getName().endsWith("BackgroundBlurDrawable");
    }

    /**
     * Whether [background] is the bands or holds them. The window root wraps what it's given in an
     * inset or a layer when its insets or blur change, and keeping that wrapper as the covered
     * background would have the bands draw themselves forever.
     */
    static boolean holdsBands(@Nullable Drawable background) {
        return holdsBands(background, 0);
    }

    private static boolean holdsBands(@Nullable Drawable background, int depth) {
        if (background == null || depth >= 8) return false;
        if (background instanceof BandsDrawable) return true;
        if (background instanceof LayerDrawable) {
            LayerDrawable layers = (LayerDrawable) background;
            for (int i = 0; i < layers.getNumberOfLayers(); i++) if (holdsBands(layers.getDrawable(i), depth + 1)) return true;
            return false;
        }
        return background instanceof DrawableWrapper && holdsBands(((DrawableWrapper) background).getDrawable(), depth + 1);
    }

    /** The bands' background while it paints them, for tests. */
    @Nullable
    static Drawable bandsBackground() {
        return bandsHost == null || bandsHost.get() == null ? null : bandsBackground;
    }

    /** The view whose background paints the bands, or null while none does, for tests. */
    @Nullable
    static View bandsHost() {
        return bandsHost == null || bandsBackground == null ? null : bandsHost.get();
    }

    /** The frame the strip under the tab bar shows, for tests. */
    @Nullable
    static Bitmap stripFrame() {
        return stripFrame;
    }

    private static int tabBarId(Context context) {
        int id = tabBarId;
        if (id == -1) {
            id = context.getResources().getIdentifier(TAB_BAR, "id", Utils.resourcePackage(context));
            tabBarId = id;
        }
        return id;
    }

    /**
     * Injected right after the Reels viewer keeps its pager. While the switch is on, starts watching
     * it. Never throws.
     */
    public static void pager(@Nullable Object pager) {
        pager(pager, ReelBlurBars::switchedOn);
    }

    static void pager(@Nullable Object pager, BooleanSupplier on) {
        try {
            HookStatus.invoked(FamilyNames.REEL_BLUR_BARS);
            if (!(pager instanceof ViewGroup) || !on.getAsBoolean()) return;
            ViewGroup group = (ViewGroup) pager;
            Controller controller;
            synchronized (CONTROLLERS) {
                if (CONTROLLERS.containsKey(group)) return;
                controller = new Controller(group, on);
                CONTROLLERS.put(group, controller);
            }
            controller.start();
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.REEL_BLUR_BARS, HAND_OVER, failure);
        }
    }

    static boolean switchedOn() {
        return Utils.settingsReady() && Settings.BLUR_REEL_BARS.get();
    }

    /** Whether a floating glass pill is on, which needs the reel's blurred picture under it where its viewer stops. */
    static boolean glassNeedsStrip() {
        return Utils.settingsReady() && Settings.GLASS_TAB_BAR.get() && Settings.GLASS_TAB_BAR_FLOAT.get();
    }

    /**
     * Takes the Reels pager inside [viewer], a Reels viewer the glass tab bar keeps above its pill's slot, and watches it
     * for the strip under the pill, with the switch Blur the bars around Reels off and without that patch's hook. A
     * floating pill leaves black under a reel that stops above it, where the reel should run on blurred, as on an iPhone.
     * Never throws.
     */
    public static void adopt(@Nullable View viewer) {
        try {
            if (!(viewer instanceof ViewGroup) || !glassNeedsStrip()) return;
            ViewGroup pager;
            synchronized (PAGERS) {
                WeakReference<ViewGroup> known = PAGERS.get(viewer);
                pager = known == null ? null : known.get();
                if (known == null) {
                    pager = findPager((ViewGroup) viewer);
                    PAGERS.put(viewer, new WeakReference<>(pager));
                }
            }
            if (pager == null) return;
            Controller controller;
            synchronized (CONTROLLERS) {
                controller = CONTROLLERS.get(pager);
                if (controller == null) {
                    controller = new Controller(pager, ReelBlurBars::stripWanted, ReelBlurBars::switchedOn);
                    CONTROLLERS.put(pager, controller);
                    controller.start();
                    return;
                }
            }
            controller.revive();
        } catch (Throwable failure) {
            HookStatus.threw(FamilyNames.REEL_BLUR_BARS, HAND_OVER, failure);
        }
    }

    /** Whether the strip is wanted: the switch is on, or a floating glass pill is. */
    static boolean stripWanted() {
        return switchedOn() || glassNeedsStrip();
    }

    /** The first ViewPager2 under [root], looked for breadth first, or null. */
    @Nullable
    private static ViewGroup findPager(ViewGroup root) {
        ArrayDeque<View> pending = new ArrayDeque<>();
        pending.add(root);
        int seen = 0;
        while (!pending.isEmpty() && seen++ < MAX_VIEWS) {
            View view = pending.poll();
            if (view instanceof ViewGroup) {
                if (view.getClass().getName().equals(PAGER_CLASS)) return (ViewGroup) view;
                ViewGroup parent = (ViewGroup) view;
                for (int i = 0; i < parent.getChildCount(); i++) pending.add(parent.getChildAt(i));
            }
        }
        return null;
    }

    static final String PAGER_CLASS = "androidx.viewpager2.widget.ViewPager2";

    /** Whether the reel's blurred picture is showing under [bar]: the bar the strip was last given to, in front. */
    public static boolean stripShownUnder(@Nullable View bar) {
        Controller owner = stripOwner;
        Bitmap shown = stripFrame;
        if (bar == null || owner == null || shown == null || shown.isRecycled()) return false;
        WeakReference<View> under = stripBarShown;
        return under != null && under.get() == bar && owner.inFrontNow();
    }

    /** How bright the reel behind [bar] is, 0 to 255, or -1 when no picture of it shows there. */
    public static float stripLumaUnder(@Nullable View bar) {
        return stripShownUnder(bar) ? stripLuma : -1f;
    }

    /**
     * How bright the lower quarter of [frame] is, 0 to 255, the way the eye weighs red, green and blue, with the
     * black the strip is drawn under counted: what the glass over it has to read against.
     */
    static float lumaBelow(Bitmap frame) {
        int width = frame.getWidth();
        int rows = Math.max(1, frame.getHeight() / 4);
        if (width <= 0 || frame.getHeight() <= 0) return -1f;
        if (lumaPixels.length < width * rows) lumaPixels = new int[width * rows];
        frame.getPixels(lumaPixels, 0, width, 0, frame.getHeight() - rows, width, rows);
        long sum = 0;
        int count = width * rows;
        for (int i = 0; i < count; i++) {
            int c = lumaPixels[i];
            sum += 2126 * ((c >> 16) & 0xff) + 7152 * ((c >> 8) & 0xff) + 722 * (c & 0xff);
        }
        float mean = sum / (10000f * count);
        return mean * (255 - DIM_ALPHA) / 255f;
    }

    /** Lets go of every pager and backdrop, for tests. */
    static void reset() {
        synchronized (CONTROLLERS) {
            for (Controller controller : new ArrayList<>(CONTROLLERS.values())) controller.stop();
            CONTROLLERS.clear();
        }
        source = TEXTURE;
        wearsGlass = GlassTabBar::wearsGlass;
        floatingGlass = GlassTabBar::wearsFloatingGlass;
        rounds = 0;
        logged = false;
        dropBands();
        barInsets = ReelBlurBars::systemBars;
        darkStatusIcons = ReelBlurBars::asksForDarkStatusIcons;
        bandsBackground = null;
        stripOwner = null;
        stripFrame = null;
        liveFailed = false;
        tabBarId = -1;
        ReelCommentBar.reset();
    }

    /**
     * Whether a pager is in front: attached, shown by every parent, and in a window the user can see.
     * isShown() ignores the window, so a stopped activity's pager still counted and its loop kept scanning.
     */
    static boolean inFront(boolean attached, boolean shown, int windowVisibility) {
        return attached && shown && windowVisibility == View.VISIBLE;
    }

    /** How many pagers still have a listener on their window's observer, for tests. */
    static int listenerCount() {
        int count = 0;
        synchronized (CONTROLLERS) {
            for (Controller controller : CONTROLLERS.values()) if (controller.listening) count++;
        }
        return count;
    }

    /** How many pagers are on the window's pre-draw callbacks, for tests. */
    static int drawListenerCount() {
        int count = 0;
        synchronized (CONTROLLERS) {
            for (Controller controller : CONTROLLERS.values()) if (controller.drawListening) count++;
        }
        return count;
    }

    /** The backdrops currently held across all pagers, for tests. */
    static int backdropCount() {
        int count = 0;
        synchronized (CONTROLLERS) {
            for (Controller controller : CONTROLLERS.values()) count += controller.backdrops.size();
        }
        return count;
    }

    /** Watches one Reels pager. Only ever touched on the main thread. */
    private static final class Controller implements Runnable, View.OnAttachStateChangeListener,
            ViewTreeObserver.OnScrollChangedListener, ViewTreeObserver.OnGlobalLayoutListener,
            ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnWindowFocusChangeListener {
        private final WeakReference<ViewGroup> pager;
        private final BooleanSupplier on;
        /** Whether bars beside a reel and the bands under the system bars are wanted too, not only the strip under the tab bar. */
        private final BooleanSupplier bars;
        /** Whether the loop stopped for the switch being off. {@link #revive} starts it again once it is on. */
        private boolean dormant;
        /** The full-screen reel whose frame the strip shows, looked at again every {@link #LIVE_MILLIS} while it plays. */
        @Nullable private WeakReference<TextureView> stripVideo;
        private boolean liveRunning;
        private final Runnable liveStrip = this::refreshStrip;
        /**
         * Whether the strip is drawn from the video itself every frame ({@link #drawLive}), which has the pager's window
         * ask this to redraw the tab bar and the bands as each frame is drawn.
         */
        private boolean liveOn;
        /**
         * The video of the page on screen whose picture doesn't fill it, which the bars beside the picture and the bar
         * laid over the page's foot are drawn from every frame ({@link #drawReflection}, {@link #drawBeside}).
         */
        @Nullable private WeakReference<TextureView> sideVideo;
        /** The full-screen reels' videos under the pager, each with the page holding it, looked for again while the pager scrolls. */
        private List<Page> pages = new ArrayList<>();
        private long pagesAt;
        private final LivePages livePages = new LivePages();
        private final Rect pageBox = new Rect();
        /** Whether this controller is on the window's observer. Off while the pager is detached. */
        boolean listening;
        /** Whether this controller is on the window's pre-draw callbacks. Only while the loop is asleep. */
        boolean drawListening;
        /** Whether the loop stopped because the pager wasn't in front. A layout, scroll, draw or window focus change wakes it. */
        private boolean asleep;
        final Map<View, Backdrop> backdrops = new WeakHashMap<>();
        /** The tab bar, found once, and a full-screen reel's frame kept for the strip under it. */
        @Nullable private WeakReference<View> barRef;
        @Nullable private Bitmap stripRaw;
        @Nullable private Bitmap stripBlurred;
        /** What this put on Instagram's own tab bar as its background, made the first time it's needed. */
        @Nullable private StripDrawable barBackground;

        Controller(ViewGroup pager, BooleanSupplier on) {
            this(pager, on, on);
        }

        Controller(ViewGroup pager, BooleanSupplier on, BooleanSupplier bars) {
            this.pager = new WeakReference<>(pager);
            this.on = on;
            this.bars = bars;
        }

        /** Starts the loop again if it stopped for the switch being off and it is on now. */
        void revive() {
            if (!dormant || !on.getAsBoolean()) return;
            dormant = false;
            start();
        }

        void start() {
            ViewGroup group = pager.get();
            if (group == null) return;
            group.removeOnAttachStateChangeListener(this);
            group.addOnAttachStateChangeListener(this);
            listen(group);
            schedule(group, SETTLE_MILLIS);
        }

        void stop() {
            ViewGroup group = pager.get();
            if (group != null) {
                group.removeOnAttachStateChangeListener(this);
                unlisten(group);
                group.removeCallbacks(this);
            }
            releaseAll();
        }

        private void listen(ViewGroup group) {
            ViewTreeObserver observer = group.getViewTreeObserver();
            if (!observer.isAlive()) return;
            observer.removeOnScrollChangedListener(this);
            observer.removeOnGlobalLayoutListener(this);
            observer.removeOnPreDrawListener(this);
            observer.removeOnWindowFocusChangeListener(this);
            observer.addOnScrollChangedListener(this);
            observer.addOnGlobalLayoutListener(this);
            observer.addOnWindowFocusChangeListener(this);
            listening = true;
            drawListening = false;
            if (asleep) watchDraws(group, true);
        }

        /** Takes this off the window's observer, which outlives the pager. */
        private void unlisten(ViewGroup group) {
            ViewTreeObserver observer = group.getViewTreeObserver();
            if (observer.isAlive()) {
                observer.removeOnScrollChangedListener(this);
                observer.removeOnGlobalLayoutListener(this);
                observer.removeOnPreDrawListener(this);
                observer.removeOnWindowFocusChangeListener(this);
            }
            listening = false;
            drawListening = false;
        }

        private static boolean inFront(View view) {
            return ReelBlurBars.inFront(view.isAttachedToWindow(), view.isShown(), view.getWindowVisibility());
        }

        /**
         * The videos the strip is drawn from, every frame, when it can be: real {@link TextureView}s on the GPU, playing in
         * front, where the Android can blur them, each with how far its page has been scrolled from rest. Null when the
         * small copy is what shows.
         */
        @Nullable
        LivePages livePages() {
            if (!liveOn || liveFailed) return null;
            ViewGroup group = pager.get();
            if (group == null) return null;
            LivePages out = livePages;
            out.clear();
            int height = group.getHeight();
            for (int i = 0; i < pages.size() && out.count < LIVE_PAGES; i++) {
                Page page = pages.get(i);
                TextureView video = page.video.get();
                ViewGroup container = page.container.get();
                if (video == null || container == null || !video.isAttachedToWindow() || !container.isAttachedToWindow()
                        || video.getWidth() <= 0 || video.getHeight() <= 0) {
                    continue;
                }
                pageBox.set(0, 0, container.getWidth(), container.getHeight());
                try {
                    group.offsetDescendantRectToMyCoords(container, pageBox);
                } catch (IllegalArgumentException gone) {
                    continue;
                }
                if (pageBox.bottom <= 0 || pageBox.top >= height) continue;
                out.video[out.count] = video;
                out.shift[out.count] = pageBox.top;
                out.count++;
            }
            return out.count == 0 ? null : out;
        }

        /** Whether the strip can be drawn from the video itself: the real frame source and an Android that blurs on the GPU. */
        private boolean canGoLive() {
            return liveWanted() && stripVideo != null;
        }

        /** Whether anything can be drawn from a video itself, apart from having a video: the real frame source and an Android that blurs on the GPU. */
        boolean liveWanted() {
            return Build.VERSION.SDK_INT >= LIVE_SDK && !liveFailed && source == TEXTURE;
        }

        /**
         * Whether a page with bars beside its picture has them drawn from the video every frame, which has the window ask
         * for that page and the Add comment bar to be drawn again as each frame is.
         */
        private boolean pageLive() {
            return !backdrops.isEmpty() && liveWanted();
        }

        /** Whether the pager is in front right now, asked as the strip is drawn, so another tab never shows a reel. */
        boolean inFrontNow() {
            ViewGroup group = pager.get();
            return group != null && inFront(group);
        }

        /**
         * Puts the pre-draw listener on the window's observer or takes it off. The observer is the whole
         * window's, so it is on only while the loop is asleep or this pager's bands show: an awake loop
         * has no other use for it, and a hidden pager would otherwise be asked about on every frame the
         * app draws. The bands need it because a pager turning invisible lays nothing out, and the
         * background holding them would show them over the next screen until the loop looked again.
         */
        private void watchDraws(ViewGroup group, boolean watch) {
            if (drawListening == watch) return;
            ViewTreeObserver observer = group.getViewTreeObserver();
            if (!observer.isAlive()) return;
            if (watch) observer.addOnPreDrawListener(this);
            else observer.removeOnPreDrawListener(this);
            drawListening = watch;
        }

        /** Starts the loop again if it stopped for the pager not being in front and it is back. */
        private void wake() {
            if (!asleep) return;
            ViewGroup group = pager.get();
            if (group == null || !inFront(group)) return;
            // Awake from here, so a draw every frame doesn't push the first look back each time.
            asleep = false;
            watchDraws(group, false);
            schedule(group, SETTLE_MILLIS);
        }

        private void schedule(ViewGroup group, long delay) {
            group.removeCallbacks(this);
            group.postDelayed(this, delay);
        }

        @Override
        public void onViewAttachedToWindow(@NonNull View view) {
            listen((ViewGroup) view);
            schedule((ViewGroup) view, SETTLE_MILLIS);
        }

        @Override
        public void onViewDetachedFromWindow(@NonNull View view) {
            view.removeCallbacks(this);
            unlisten((ViewGroup) view);
            releaseAll();
        }

        /**
         * The pager came back in front after the loop stopped for it, or left it, which takes the strip
         * and the bands away now: the background holding them isn't drawn again on its own.
         */
        @Override
        public void onGlobalLayout() {
            leftFront();
            wake();
        }

        /** Runs inside Instagram's layout, draw and scroll callbacks, so it never throws. */
        private void leftFront() {
            try {
                if (stripOwner == this && !inFrontNow()) dropStrip();
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.REEL_BLUR_BARS, DROP_STRIP, failure);
            }
        }

        /**
         * Drawing starts again after the pager went from invisible to visible, which lays nothing out, or
         * after its window came back. While the bands show, a frame after the pager went invisible takes
         * them away. Never cancels the draw.
         */
        @Override
        public boolean onPreDraw() {
            leftFront();
            wake();
            pulse();
            return true;
        }

        /**
         * Has the tab bar and the bands drawn again in the frame the window is drawing, so the strip shows the video's
         * newest frame. A view marked in the pre-draw is drawn in that same frame, and asks for none of its own.
         */
        private void pulse() {
            if (pageLive()) {
                for (View container : backdrops.keySet()) {
                    if (container != null && container.isShown()) container.invalidate();
                }
                ReelCommentBar.invalidate();
            }
            if (stripOwner != this || (!liveOn && besideVideo() == null)) return;
            View bar = barRef == null ? null : barRef.get();
            if (bar != null && bar.isShown()) bar.invalidate();
            View host = bandsHost == null ? null : bandsHost.get();
            if (host != null) host.invalidate();
            ReelCommentBar.invalidate();
        }

        /**
         * The video of the page on screen whose picture doesn't fill it, when the bands under the system bars can be drawn
         * from it every frame, or null.
         */
        @Nullable
        TextureView besideVideo() {
            if (!liveWanted()) return null;
            TextureView video = sideVideo == null ? null : sideVideo.get();
            return video != null && video.isAttachedToWindow() ? video : null;
        }

        /** The window gained focus, as it does coming back from the background. */
        @Override
        public void onWindowFocusChanged(boolean hasFocus) {
            if (hasFocus) wake();
        }

        /**
         * A scroll moved something. Looks once it has been quiet for a moment, and while the strip is live looks for the
         * pages under the pager as they scroll in, so each is followed from its first frame.
         */
        @Override
        public void onScrollChanged() {
            leftFront();
            ViewGroup group = pager.get();
            if (group == null) return;
            schedule(group, liveOn ? SETTLE_LIVE_MILLIS : SETTLE_MILLIS);
            if (liveOn && stripOwner == this && SystemClock.uptimeMillis() - pagesAt >= PAGES_MILLIS) {
                try {
                    lookAtPages(group);
                } catch (Throwable failure) {
                    HookStatus.threw(FamilyNames.REEL_BLUR_BARS, SCAN, failure);
                }
            }
        }

        /** Finds the full-screen reels' videos under the pager again, on or off the screen, for the live strip to follow. */
        private void lookAtPages(ViewGroup group) {
            boolean full = bars.getAsBoolean();
            List<Page> found = new ArrayList<>();
            for (TextureView video : videos(group)) {
                if (video.getWidth() <= 0 || video.getHeight() <= 0) continue;
                ViewGroup container = containerOf(video, group);
                if (container == null) continue;
                Rect picture = pictureIn(video, container);
                if (picture == null || !full || !hasBars(picture, container)) found.add(new Page(video, container));
            }
            pages = found;
            pagesAt = SystemClock.uptimeMillis();
        }

        @Override
        public void run() {
            ViewGroup group = pager.get();
            if (group == null) return;
            rounds++;
            try {
                if (!on.getAsBoolean()) {
                    dormant = true;
                    releaseAll();
                    return;
                }
                if (!inFront(group)) {
                    asleep = true;
                    watchDraws(group, true);
                    dropStrip();
                    ReelCommentBar.undress(group);
                    return;
                }
                asleep = false;
                watchDraws(group, liveOn || pageLive() || (stripOwner == this && bandsBackground() != null));
                scan(group);
                schedule(group, REFRESH_MILLIS);
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.REEL_BLUR_BARS, SCAN, failure);
                releaseAll();
            }
        }

        private void scan(ViewGroup group) {
            List<View> kept = new ArrayList<>();
            View bar = stripBar(group);
            // Bars beside a reel and the bands under the system bars are the switch's own: a floating glass pill alone
            // asks only for the strip under itself.
            boolean full = bars.getAsBoolean();
            Bands bands = full ? bands(group, bar) : null;
            // The Add comment bar's footer under the pager shows the strip too, with the glass tab bar on (#648).
            boolean comment = ReelCommentBar.dress(group);
            boolean wanted = bar != null || bands != null || comment;
            Bitmap strip = null;
            TextureView live = null;
            TextureView side = null;
            List<Page> found = new ArrayList<>();
            for (TextureView video : videos(group)) {
                if (video.getWidth() <= 0 || video.getHeight() <= 0) continue;
                ViewGroup container = containerOf(video, group);
                if (container == null) {
                    HookStatus.counted(FamilyNames.REEL_BLUR_BARS, NO_CONTAINER);
                    continue;
                }
                Rect picture = pictureIn(video, container);
                boolean fullScreen = picture == null || !full || !hasBars(picture, container);
                if (fullScreen) found.add(new Page(video, container));
                if (!onScreen(container, group)) continue;
                if (fullScreen) {
                    HookStatus.counted(FamilyNames.REEL_BLUR_BARS, FULL_SCREEN);
                    if (wanted && strip == null) {
                        strip = stripCopy(video);
                        if (strip != null) live = video;
                    }
                    continue;
                }
                if (paint(video, container)) {
                    kept.add(container);
                    if (side == null) side = video;
                    Backdrop backdrop = backdrops.get(container);
                    if (strip == null && backdrop != null) strip = backdrop.blurred;
                }
            }
            for (View container : new ArrayList<>(backdrops.keySet())) {
                if (!kept.contains(container)) release(container);
            }
            pages = found;
            pagesAt = SystemClock.uptimeMillis();
            stripVideo = live == null || strip == null ? null : new WeakReference<>(live);
            sideVideo = side == null ? null : new WeakReference<>(side);
            showStrip(bar, bands, strip, comment);
            // Bars drawn from the video every frame need the frame's pre-draw to ask for them, with or without a strip.
            if (pageLive()) watchDraws(group, true);
        }

        /**
         * Looks at the full-screen reel again for the strip, so the blur under the tab bar follows the video and not
         * only the page it was last settled on. Quick and small: a sixteenth of the frame, a few thousand pixels.
         */
        private void refreshStrip() {
            liveRunning = false;
            try {
                ViewGroup group = pager.get();
                TextureView video = stripVideo == null ? null : stripVideo.get();
                if (group == null || video == null || stripOwner != this || !on.getAsBoolean() || !inFront(group)
                        || !video.isAttachedToWindow() || video.getWidth() <= 0 || video.getHeight() <= 0) {
                    return;
                }
                Bitmap frame = stripCopy(video);
                if (frame == null) return;
                stripFrame = frame;
                stripLuma = lumaBelow(frame);
                View bar = barRef == null ? null : barRef.get();
                if (bar != null) bar.invalidate();
                View host = bandsHost == null ? null : bandsHost.get();
                if (host != null) host.invalidate();
                ReelCommentBar.invalidate();
                keepLive(group);
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.REEL_BLUR_BARS, SCAN, failure);
            }
        }

        private void keepLive(ViewGroup group) {
            if (liveRunning || stripVideo == null || stripVideo.get() == null) return;
            liveRunning = true;
            group.postDelayed(liveStrip, liveOn ? LUMA_MILLIS : LIVE_MILLIS);
        }

        /**
         * The bands under the system bars this pager leaves black, in the window. Null with neither: no
         * insets, or the viewer reaching both edges. A floating pill has the reel running on behind it
         * (#221), so its bottom stays as it is.
         */
        @Nullable
        private Bands bands(ViewGroup group, @Nullable View bar) {
            View decor = group.getRootView();
            int height = decor.getHeight();
            Rect insets = barInsets.apply(decor);
            if (insets == null || height <= 0) return null;
            int[] at = new int[2];
            group.getLocationInWindow(at);
            int top = Math.min(at[1], insets.top);
            int anchor;
            int edge;
            View shown = barRef == null ? null : barRef.get();
            if (bar != null) {
                bar.getLocationInWindow(at);
                anchor = at[1];
                edge = at[1] + bar.getHeight();
            } else if (shown != null && shown.isShown() && floatingGlass.test(shown)) {
                anchor = height;
                edge = height;
            } else {
                anchor = at[1] + group.getHeight();
                edge = anchor;
            }
            int bottom = Math.max(edge, height - insets.bottom);
            if (top <= 0 && bottom >= height) return null;
            return new Bands(top, bottom, anchor);
        }

        /**
         * Instagram's tab bar when the strip under the reel is this class's to fill: shown, and not a
         * floating glass pill with the reel running on behind it (#221). A floating pill under a viewer that
         * stops above it gets the strip as a docked one does, so the reel runs on there blurred, not black.
         * A glass pill paints the strip round itself (#258).
         */
        @Nullable
        private View stripBar(ViewGroup group) {
            View bar = barRef == null ? null : barRef.get();
            if (bar == null || !bar.isAttachedToWindow()) {
                int id = tabBarId(group.getContext());
                bar = id == 0 ? null : group.getRootView().findViewById(id);
                barRef = bar == null ? null : new WeakReference<>(bar);
            }
            if (bar == null || !bar.isShown()) return null;
            if (floatingGlass.test(bar) && !stopsAbove(group, bar)) return null;
            return bar;
        }

        /** Whether the pager ends where [bar] starts or above it, so nothing of the reel runs on behind the bar. */
        private static boolean stopsAbove(View group, View bar) {
            int[] pagerAt = new int[2];
            int[] barAt = new int[2];
            group.getLocationInWindow(pagerAt);
            bar.getLocationInWindow(barAt);
            float slack = 4f * group.getResources().getDisplayMetrics().density;
            return pagerAt[1] + group.getHeight() <= barAt[1] + slack;
        }

        /** A blurred copy of a full-screen reel for the strip, in the bitmaps kept for it, or null with no frame yet. */
        @Nullable
        private Bitmap stripCopy(TextureView video) {
            int width = Math.max(2, video.getWidth() / SCALE);
            int height = Math.max(2, video.getHeight() / SCALE);
            Bitmap raw = source.frame(video, stripRaw, width, height);
            if (raw == null) return null;
            if (stripRaw != null && stripRaw != raw) stripRaw.recycle();
            stripRaw = raw;
            Bitmap blurred = blur(raw, stripBlurred);
            if (blurred != null) stripBlurred = blurred;
            return blurred;
        }

        /**
         * Shows [frame] in the strip under [bar], in [bands] and under the Add comment bar when [comment], or takes
         * this controller's strip away with no frame or no place to show it.
         */
        private void showStrip(@Nullable View bar, @Nullable Bands bands, @Nullable Bitmap frame, boolean comment) {
            if (frame == null || (bar == null && bands == null && !comment)) {
                dropStrip();
                return;
            }
            stripOwner = this;
            stripFrame = frame;
            stripLuma = lumaBelow(frame);
            stripBarShown = bar == null ? null : new WeakReference<>(bar);
            if (bar != null) {
                if (!wearsGlass.test(bar)) {
                    if (barBackground == null) barBackground = new StripDrawable();
                    if (bar.getBackground() != barBackground) {
                        barBackground.original = bar.getBackground();
                        bar.setBackground(barBackground);
                    }
                }
                bar.invalidate();
                HookStatus.counted(FamilyNames.REEL_BLUR_BARS, STRIP);
            } else {
                restoreBar();
            }
            ViewGroup group = pager.get();
            liveOn = canGoLive();
            if (group != null) keepLive(group);
            if (bands != null && group != null) {
                showBands(bandsHost(group, bands.top, bands.bottom), bands.top, bands.bottom, bands.anchor);
                watchDraws(group, true);
                HookStatus.counted(FamilyNames.REEL_BLUR_BARS, BANDS);
            } else {
                dropBands();
                if (group != null) watchDraws(group, asleep || liveOn || pageLive());
            }
        }

        /**
         * Takes this controller's strip and bands away and recycles its copy: Instagram's own bar and the
         * bands' view get back the backgrounds they had.
         */
        void dropStrip() {
            View bar = barRef == null ? null : barRef.get();
            ViewGroup live = pager.get();
            if (live != null) live.removeCallbacks(liveStrip);
            liveRunning = false;
            liveOn = false;
            livePages.clear();
            pages = new ArrayList<>();
            if (stripOwner == this) {
                stripOwner = null;
                stripFrame = null;
                stripBarShown = null;
                stripLuma = -1f;
                if (bar != null) bar.invalidate();
                dropBands();
                ViewGroup group = pager.get();
                if (group != null) watchDraws(group, asleep || pageLive());
            }
            sideVideo = null;
            restoreBar();
            if (stripRaw != null) stripRaw.recycle();
            if (stripBlurred != null && stripBlurred != stripRaw) stripBlurred.recycle();
            stripRaw = null;
            stripBlurred = null;
        }

        /** Gives Instagram's own bar back the background it had under the strip. */
        private void restoreBar() {
            View bar = barRef == null ? null : barRef.get();
            if (bar != null && barBackground != null && bar.getBackground() == barBackground) {
                bar.setBackground(barBackground.original);
            }
            if (barBackground != null) barBackground.original = null;
        }

        /** Every visible TextureView under the pager. */
        private List<TextureView> videos(ViewGroup group) {
            List<TextureView> found = new ArrayList<>();
            ArrayDeque<View> pending = new ArrayDeque<>();
            pending.push(group);
            int seen = 0;
            while (!pending.isEmpty() && seen++ < MAX_VIEWS) {
                View view = pending.pop();
                if (view.getVisibility() != View.VISIBLE) continue;
                if (view instanceof TextureView) {
                    found.add((TextureView) view);
                } else if (view instanceof ViewGroup) {
                    ViewGroup parent = (ViewGroup) view;
                    for (int i = 0; i < parent.getChildCount(); i++) pending.push(parent.getChildAt(i));
                }
            }
            return found;
        }

        /**
         * The closest view around the video that spans the page, whose background is what shows in
         * the bars. Null when none does before the pager's own list of pages.
         */
        @Nullable
        private ViewGroup containerOf(View video, ViewGroup pagerView) {
            View view = video;
            while (view.getParent() instanceof ViewGroup) {
                ViewGroup parent = (ViewGroup) view.getParent();
                if (parent == pagerView) return null;
                if (parent.getWidth() >= pagerView.getWidth() * 0.9f && parent.getHeight() >= pagerView.getHeight() * 0.9f) {
                    return parent;
                }
                view = parent;
            }
            return null;
        }

        /** Whether [container] covers at least half of what shows of the pager, which is the page on screen. */
        private boolean onScreen(View container, View pagerView) {
            Rect shown = new Rect();
            Rect visible = new Rect();
            if (!pagerView.getGlobalVisibleRect(shown) || !container.getGlobalVisibleRect(visible)) return false;
            long area = (long) shown.width() * shown.height();
            return area > 0 && (long) visible.width() * visible.height() * 2 >= area;
        }

        /** Where the picture is, in the container's coordinates, with the video's own transform applied. */
        @Nullable
        private Rect pictureIn(TextureView video, ViewGroup container) {
            Matrix transform = new Matrix();
            video.getTransform(transform);
            RectF content = new RectF(0, 0, video.getWidth(), video.getHeight());
            transform.mapRect(content);
            Rect picture = new Rect();
            content.round(picture);
            container.offsetDescendantRectToMyCoords(video, picture);
            if (!picture.intersect(0, 0, container.getWidth(), container.getHeight())) return null;
            return picture;
        }

        private boolean hasBars(Rect picture, View container) {
            return container.getHeight() - picture.height() > container.getHeight() * BAR_SHARE
                    || container.getWidth() - picture.width() > container.getWidth() * BAR_SHARE;
        }

        /** Copies the frame, blurs it and sets it as the container's background. False when there was no frame. */
        private boolean paint(TextureView video, ViewGroup container) {
            Backdrop backdrop = backdrops.get(container);
            int width = Math.max(2, video.getWidth() / SCALE);
            int height = Math.max(2, video.getHeight() / SCALE);
            Bitmap raw = source.frame(video, backdrop == null ? null : backdrop.raw, width, height);
            Bitmap blurred = raw == null ? null : blur(raw, backdrop == null ? null : backdrop.blurred);
            if (blurred == null) {
                HookStatus.counted(FamilyNames.REEL_BLUR_BARS, NO_FRAME);
                return backdrop != null;
            }
            if (backdrop == null) {
                backdrop = new Backdrop(this);
                backdrops.put(container, backdrop);
                container.addOnAttachStateChangeListener(backdrop);
            }
            if (backdrop.raw != raw && backdrop.raw != null) backdrop.raw.recycle();
            backdrop.raw = raw;
            backdrop.blurred = blurred;
            backdrop.drawable.show(blurred);
            backdrop.drawable.follow(liveWanted() ? video : null, container);
            if (container.getBackground() != backdrop.drawable) {
                backdrop.original = container.getBackground();
                container.setBackground(backdrop.drawable);
            }
            HookStatus.counted(FamilyNames.REEL_BLUR_BARS, DRAWN);
            if (!logged) {
                logged = true;
                Logger.printDebug(() -> "Reels: drew a blurred backdrop behind a reel with bars");
            }
            return true;
        }

        void release(View container) {
            Backdrop backdrop = backdrops.remove(container);
            if (backdrop == null) return;
            container.removeOnAttachStateChangeListener(backdrop);
            if (container.getBackground() == backdrop.drawable) container.setBackground(backdrop.original);
            backdrop.free();
        }

        void releaseAll() {
            for (View container : new ArrayList<>(backdrops.keySet())) release(container);
            dropStrip();
            ReelCommentBar.undress(pager.get());
        }
    }

    /** A full-screen reel's video and the page that holds it, kept weakly: a page the pager recycles must be free to go. */
    private static final class Page {
        final WeakReference<TextureView> video;
        final WeakReference<ViewGroup> container;

        Page(TextureView video, ViewGroup container) {
            this.video = new WeakReference<>(video);
            this.container = new WeakReference<>(container);
        }
    }

    /**
     * Where the bands under the system bars run, in the window: the status bar's down to [top], the
     * gesture bar's from [bottom], with the strip under the tab bar starting at [anchor].
     */
    private static final class Bands {
        final int top;
        final int bottom;
        final int anchor;

        Bands(int top, int bottom, int anchor) {
            this.top = top;
            this.bottom = bottom;
            this.anchor = anchor;
        }
    }

    /** What one page holds: its two tiny bitmaps, the drawable showing one, and the background it covered. */
    private static final class Backdrop implements View.OnAttachStateChangeListener {
        private final Controller owner;
        final BackdropDrawable drawable = new BackdropDrawable();
        @Nullable Bitmap raw;
        @Nullable Bitmap blurred;
        @Nullable Drawable original;

        Backdrop(Controller owner) {
            this.owner = owner;
        }

        @Override
        public void onViewAttachedToWindow(@NonNull View view) {
        }

        /** The page went away with its views, so its bitmaps do too. */
        @Override
        public void onViewDetachedFromWindow(@NonNull View view) {
            owner.release(view);
        }

        void free() {
            drawable.follow(null, null);
            drawable.show(null);
            original = null;
            if (raw != null) raw.recycle();
            if (blurred != null && blurred != raw) blurred.recycle();
            raw = null;
            blurred = null;
        }
    }

    /** Paints the blurred copy stretched to cover the bounds, with a little black over it. */
    static final class BackdropDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint dim = new Paint();
        @Nullable private Bitmap bitmap;

        /** The video the bars are drawn from every frame and the page this is the background of, or null for the small copy alone. */
        @Nullable private WeakReference<TextureView> video;
        @Nullable private WeakReference<ViewGroup> page;
        /** Kept between frames, so drawing one allocates nothing. */
        private final Matrix transform = new Matrix();
        private final RectF picture = new RectF();
        private final Rect box = new Rect();

        BackdropDrawable() {
            dim.setColor(0xFF000000);
            dim.setAlpha(DIM_ALPHA);
        }

        void show(@Nullable Bitmap next) {
            bitmap = next;
            invalidateSelf();
        }

        @Nullable
        Bitmap bitmap() {
            return bitmap;
        }

        /**
         * Has the bars above and below the picture drawn from [video] itself every frame, over the small copy, with
         * [page] the view this is the background of. Null for the small copy alone.
         */
        void follow(@Nullable TextureView video, @Nullable ViewGroup page) {
            this.video = video == null ? null : new WeakReference<>(video);
            this.page = page == null ? null : new WeakReference<>(page);
        }

        /** Whether the bars are drawn from the video, for tests. */
        boolean follows() {
            return video != null && video.get() != null;
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Bitmap shown = bitmap;
            Rect bounds = getBounds();
            if (shown == null || shown.isRecycled() || bounds.isEmpty()) {
                canvas.drawColor(0xFF000000);
                return;
            }
            float scale = Math.max(bounds.width() / (float) shown.getWidth(), bounds.height() / (float) shown.getHeight());
            canvas.save();
            canvas.clipRect(bounds);
            canvas.translate(
                    bounds.left + (bounds.width() - shown.getWidth() * scale) / 2f,
                    bounds.top + (bounds.height() - shown.getHeight() * scale) / 2f);
            canvas.scale(scale, scale);
            canvas.drawBitmap(shown, 0, 0, paint);
            canvas.restore();
            canvas.drawRect(bounds, dim);
            drawLiveBars(canvas, bounds);
        }

        /**
         * Over the small copy, draws the bars above and below the picture from the video itself, flipped about the
         * picture's edges and blurred on the GPU, so they follow every frame ({@link #drawReflection}). A picture with
         * bars at its sides, or one that fills the page, keeps the small copy. Never throws.
         */
        private void drawLiveBars(Canvas canvas, Rect bounds) {
            try {
                TextureView source = video == null ? null : video.get();
                ViewGroup host = page == null ? null : page.get();
                if (source == null || host == null || !source.isAttachedToWindow() || source.getWidth() <= 0
                        || source.getHeight() <= 0 || !placeIn(source, host, transform, picture, box)) {
                    return;
                }
                if (picture.left > bounds.left + SIDE_SLACK || picture.right < bounds.right - SIDE_SLACK) {
                    // A picture smaller than its page, as when comments shrink it above them: the whole page behind it is the
                    // video, stretched to cover the window and blurred, live, the same backdrop the bands under the bars draw from.
                    if (drawCover(canvas, source, host, bounds.left, bounds.top, bounds.right, bounds.bottom)) {
                        canvas.drawRect(bounds, dim);
                    }
                    return;
                }
                if (picture.top > bounds.top + 1f
                        && drawReflection(canvas, source, bounds.left, bounds.top, bounds.right, picture.top, picture.top,
                        box.left, box.top, picture.left, picture.right)) {
                    canvas.drawRect(bounds.left, bounds.top, bounds.right, picture.top, dim);
                }
                if (picture.bottom < bounds.bottom - 1f
                        && drawReflection(canvas, source, bounds.left, picture.bottom, bounds.right, bounds.bottom, picture.bottom,
                        box.left, box.top, picture.left, picture.right)) {
                    canvas.drawRect(bounds.left, picture.bottom, bounds.right, bounds.bottom, dim);
                }
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.REEL_BLUR_BARS, DRAW_REFLECTION, failure);
            }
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
            return PixelFormat.OPAQUE;
        }
    }

    /**
     * Instagram's own tab bar's background while a reel shows above it: the strip ({@link #drawStrip}),
     * or the background it covered whenever the strip has nothing to show, so a tab switch never waits
     * for the next look to get the bar's colour back.
     */
    static final class StripDrawable extends Drawable {
        @Nullable Drawable original;
        /** The view lying over the foot of a page with bars, when this is its background, or null under a tab bar. */
        @Nullable private WeakReference<View> over;

        /**
         * Has this, as the background of [view], show the live bar that runs on from the bottom of the page under it
         * ({@link #drawBeside}) before the strip.
         */
        void over(@Nullable View view) {
            over = view == null ? null : new WeakReference<>(view);
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect bounds = getBounds();
            if (over != null && drawBeside(canvas, over.get(), bounds)) return;
            if (drawStrip(canvas, bounds.left, bounds.top, bounds.right, bounds.bottom)) return;
            Drawable covered = original;
            if (covered != null) {
                covered.setBounds(bounds);
                covered.draw(canvas);
            }
        }

        // The bar keeps the padding and least size the background it covered gave it.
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

    /**
     * The bands' view's background while a reel is in front: the background it covered, then the bands
     * under the system bars ({@link #drawBands}) over it. It answers the covered background's opacity,
     * since a window root takes its format from it, or translucent with none, since the bands alone
     * leave the rest of the view uncovered.
     */
    static final class BandsDrawable extends Drawable {
        @Nullable Drawable original;
        /** Set while drawing, so a covered background that somehow leads back here draws once. */
        private boolean drawing;

        @Override
        public void draw(@NonNull Canvas canvas) {
            if (drawing) return;
            drawing = true;
            try {
                Rect bounds = getBounds();
                Drawable covered = original;
                if (covered != null) {
                    covered.setBounds(bounds);
                    covered.draw(canvas);
                }
                drawBands(canvas, bounds.left, bounds.top, bounds.right, bounds.bottom);
            } catch (Throwable failure) {
                HookStatus.threw(FamilyNames.REEL_BLUR_BARS, DRAW_BANDS, failure);
            } finally {
                drawing = false;
            }
        }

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
            Drawable covered = original;
            return covered == null ? PixelFormat.TRANSLUCENT : covered.getOpacity();
        }
    }

    /**
     * The blurred picture of [raw], trimmed of black edges the video itself carries or the copy
     * picked up, in [reuse] when it's the same size. Null when nothing but black is left.
     */
    @Nullable
    static Bitmap blur(Bitmap raw, @Nullable Bitmap reuse) {
        int width = raw.getWidth();
        int height = raw.getHeight();
        int[] pixels = new int[width * height];
        raw.getPixels(pixels, 0, width, 0, 0, width, height);
        Rect kept = trim(pixels, width, height);
        if (kept == null) return null;
        int w = kept.width();
        int h = kept.height();
        int[] part = new int[w * h];
        for (int y = 0; y < h; y++) System.arraycopy(pixels, (kept.top + y) * width + kept.left, part, y * w, w);
        for (int pass = 0; pass < BLUR_PASSES; pass++) {
            part = boxBlur(part, w, h, BLUR_RADIUS, true);
            part = boxBlur(part, w, h, BLUR_RADIUS, false);
        }
        Bitmap out = reuse != null && !reuse.isRecycled() && reuse.isMutable() && reuse.getWidth() == w && reuse.getHeight() == h
                ? reuse : Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(part, 0, w, 0, 0, w, h);
        if (reuse != null && reuse != out) reuse.recycle();
        return out;
    }

    /**
     * The part of the picture inside its black edges, but never less than a quarter of each side,
     * or null when all of it is black.
     */
    @Nullable
    public static Rect trim(int[] pixels, int width, int height) {
        int top = 0;
        int bottom = height;
        int left = 0;
        int right = width;
        int minimumRows = Math.max(1, height / 4);
        int minimumColumns = Math.max(1, width / 4);
        while (bottom - top > minimumRows && darkRow(pixels, width, top, 0, width)) top++;
        while (bottom - top > minimumRows && darkRow(pixels, width, bottom - 1, 0, width)) bottom--;
        while (right - left > minimumColumns && darkColumn(pixels, width, left, top, bottom)) left++;
        while (right - left > minimumColumns && darkColumn(pixels, width, right - 1, top, bottom)) right--;
        for (int y = top; y < bottom; y++) {
            if (!darkRow(pixels, width, y, left, right)) return new Rect(left, top, right, bottom);
        }
        return null;
    }

    private static boolean darkRow(int[] pixels, int width, int y, int from, int to) {
        for (int x = from; x < to; x++) if (!dark(pixels[y * width + x])) return false;
        return true;
    }

    private static boolean darkColumn(int[] pixels, int width, int x, int from, int to) {
        for (int y = from; y < to; y++) if (!dark(pixels[y * width + x])) return false;
        return true;
    }

    private static boolean dark(int pixel) {
        return ((pixel >> 16) & 0xFF) <= BLACK && ((pixel >> 8) & 0xFF) <= BLACK && (pixel & 0xFF) <= BLACK;
    }

    /** One pass of a box blur along rows or columns, the edge pixel standing in past the edge. */
    public static int[] boxBlur(int[] in, int width, int height, int radius, boolean horizontal) {
        int[] out = new int[in.length];
        int length = horizontal ? width : height;
        int lines = horizontal ? height : width;
        int window = radius * 2 + 1;
        for (int line = 0; line < lines; line++) {
            for (int i = 0; i < length; i++) {
                int r = 0;
                int g = 0;
                int b = 0;
                for (int k = -radius; k <= radius; k++) {
                    int at = Math.min(length - 1, Math.max(0, i + k));
                    int pixel = horizontal ? in[line * width + at] : in[at * width + line];
                    r += (pixel >> 16) & 0xFF;
                    g += (pixel >> 8) & 0xFF;
                    b += pixel & 0xFF;
                }
                int value = 0xFF000000 | (r / window << 16) | (g / window << 8) | (b / window);
                if (horizontal) out[line * width + i] = value;
                else out[i * width + line] = value;
            }
        }
        return out;
    }
}
