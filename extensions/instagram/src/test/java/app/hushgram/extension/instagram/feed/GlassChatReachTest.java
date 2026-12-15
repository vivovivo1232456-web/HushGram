/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/**
 * A chat's messages running on up under its header, so the glass header has messages to blur. The chat is as
 * Instagram 453 lays it out: the chat's root, with the message list in it, starts where the header ends, and the
 * header is drawn after it, both in the screen they share.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 37})
public class GlassChatReachTest {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WIDE = 1080;
    private static final int TALL = 2000;
    private static final int HEADER = 200;
    private static final int PADDING = 10;

    private Activity activity;
    private FrameLayout screen;
    private FrameLayout root;
    private RecyclerView list;
    private FrameLayout header;
    private long now;
    private final GlassChatReach reach = new GlassChatReach();

    /** The messages' list, named as Instagram's is. */
    private static final class RecyclerView extends FrameLayout {
        RecyclerView(Context context) {
            super(context);
        }
    }

    @Before
    public void open() {
        now = 1000L;
        GlassChatReach.clock = () -> now;
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class);
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar);
        activity = controller.setup().get();
        screen = new FrameLayout(activity);
        root = new FrameLayout(activity);
        list = new RecyclerView(activity);
        list.setPadding(0, PADDING, 0, 0);
        list.setClipToPadding(true);
        root.addView(list, new FrameLayout.LayoutParams(MATCH, MATCH));
        header = new FrameLayout(activity);
        FrameLayout.LayoutParams below = new FrameLayout.LayoutParams(MATCH, MATCH);
        below.topMargin = HEADER;
        screen.addView(root, below);
        screen.addView(header, new FrameLayout.LayoutParams(MATCH, HEADER));
        show();
    }

    @After
    public void close() {
        GlassChatReach.clock = android.os.SystemClock::uptimeMillis;
    }

    private void show() {
        activity.setContentView(screen);
        layout();
    }

    private void layout() {
        ShadowLooper.idleMainLooper();
        screen.measure(View.MeasureSpec.makeMeasureSpec(WIDE, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(TALL, View.MeasureSpec.EXACTLY));
        screen.layout(0, 0, WIDE, TALL);
    }

    private static int windowTop(View view) {
        int[] at = new int[2];
        view.getLocationInWindow(at);
        return at[1];
    }

    private static int margin(View view) {
        return ((ViewGroup.MarginLayoutParams) view.getLayoutParams()).topMargin;
    }

    /** The list is pulled up by the header's height and padded by it, the foot staying where it was. */
    @Test
    public void theMessagesRunUpUnderTheHeader() {
        assertEquals(HEADER, reach.reach(header, root));
        layout();
        assertEquals("the chat now starts at the header's top", 0, windowTop(root));
        assertEquals("and ends where it did", TALL, windowTop(root) + root.getHeight());
        assertEquals(PADDING + HEADER, list.getPaddingTop());
        assertFalse("the list draws up there", list.getClipToPadding());
        assertFalse("and so does what holds it", screen.getClipChildren());
        assertTrue(reach.reaching());

        now += 1000L;
        assertEquals("checked once the layout has had its time, it holds", HEADER, reach.reach(header, root));
        assertEquals(HEADER, reach.reach(header, root));
        assertEquals("no second pull", 0, margin(root));
    }

    /** Everything goes back as it was. */
    @Test
    public void everythingIsGivenBack() {
        reach.reach(header, root);
        layout();
        reach.retreat();
        layout();
        assertEquals(HEADER, margin(root));
        assertEquals(HEADER, windowTop(root));
        assertEquals(PADDING, list.getPaddingTop());
        assertTrue(list.getClipToPadding());
        assertTrue(screen.getClipChildren());
        assertFalse(reach.reaching());
    }

    /** A chat whose header is gone, hidden or not laid out has nothing taken. */
    @Test
    public void nothingIsTakenWithoutAShownHeader() {
        header.setVisibility(View.GONE);
        layout();
        assertEquals(0, reach.reach(header, root));
        assertEquals(HEADER, margin(root));
        assertEquals(0, reach.reach(header, null));
        assertEquals(HEADER, margin(root));
    }

    /** Messages already under the header, as another layout has them, are left where they are. */
    @Test
    public void messagesAlreadyUnderTheHeaderAreLeftAlone() {
        FrameLayout.LayoutParams under = (FrameLayout.LayoutParams) root.getLayoutParams();
        under.topMargin = 0;
        root.setLayoutParams(under);
        layout();
        assertEquals(0, reach.reach(header, root));
        assertEquals(PADDING, list.getPaddingTop());
    }

    /** A header drawn before the messages would be under them, so nothing is moved. */
    @Test
    public void aHeaderDrawnBeforeTheMessagesIsLeftAlone() {
        screen.removeView(header);
        screen.addView(header, 0, new FrameLayout.LayoutParams(MATCH, HEADER));
        layout();
        assertEquals(0, reach.reach(header, root));
        assertEquals(HEADER, margin(root));
        assertEquals(PADDING, list.getPaddingTop());
    }

    /** A parent that isn't a FrameLayout or a vertical LinearLayout can't take a negative margin, so the one above it is pulled. */
    @Test
    public void aViewInAnotherLayoutIsPulledByTheOneAboveItInAFrame() {
        screen.removeAllViews();
        RelativeLayout relative = new RelativeLayout(activity);
        relative.addView(root, new RelativeLayout.LayoutParams(MATCH, MATCH));
        FrameLayout.LayoutParams under = new FrameLayout.LayoutParams(MATCH, MATCH);
        under.topMargin = HEADER;
        screen.addView(relative, under);
        screen.addView(header, new FrameLayout.LayoutParams(MATCH, HEADER));
        layout();
        assertEquals(HEADER, reach.reach(header, root));
        layout();
        assertEquals(0, margin(relative));
        assertEquals(0, windowTop(relative));
    }

    /** With no view in a layout that takes a negative margin starting at the header's end, nothing is moved. */
    @Test
    public void aLayoutNoViewInItCanBePulledInIsLeftAlone() {
        screen.removeAllViews();
        root.removeView(list);
        RelativeLayout chat = new RelativeLayout(activity);
        chat.addView(list, new RelativeLayout.LayoutParams(MATCH, MATCH));
        RelativeLayout relative = new RelativeLayout(activity);
        relative.setPadding(0, HEADER, 0, 0);
        relative.addView(chat, new RelativeLayout.LayoutParams(MATCH, MATCH));
        screen.addView(relative, new FrameLayout.LayoutParams(MATCH, MATCH));
        screen.addView(header, new FrameLayout.LayoutParams(MATCH, HEADER));
        layout();
        assertEquals(HEADER, windowTop(list));
        assertEquals(0, reach.reach(header, chat));
        assertEquals(PADDING, list.getPaddingTop());
        assertEquals(HEADER, windowTop(list));
    }

    /** A vertical LinearLayout takes the pull too, and what is below stays where it was. */
    @Test
    public void aVerticalLinearLayoutIsPulledToo() {
        screen.removeAllViews();
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        View spacer = new View(activity);
        column.addView(spacer, new LinearLayout.LayoutParams(MATCH, HEADER));
        LinearLayout.LayoutParams weighted = new LinearLayout.LayoutParams(MATCH, 0, 1f);
        column.addView(root, weighted);
        screen.addView(column, new FrameLayout.LayoutParams(MATCH, MATCH));
        screen.addView(header, new FrameLayout.LayoutParams(MATCH, HEADER));
        layout();
        assertEquals(HEADER, windowTop(root));

        assertEquals(HEADER, reach.reach(header, root));
        layout();
        assertEquals(0, windowTop(root));
        assertEquals(TALL, windowTop(root) + root.getHeight());
        now += 1000L;
        assertEquals("the layout came out as asked", HEADER, reach.reach(header, root));
    }

    /** A layout that doesn't come out as asked is put back, and not tried again for that header. */
    @Test
    public void aLayoutThatDoesNotComeOutIsGivenBackAndNotTriedAgain() {
        screen.removeAllViews();
        FrameLayout stubborn = new FrameLayout(activity) {
            @Override
            protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                // Puts its child at the header's end, whatever margin it is given.
                View child = getChildAt(0);
                child.layout(0, HEADER, right - left, bottom - top);
            }
        };
        stubborn.addView(root, new FrameLayout.LayoutParams(MATCH, MATCH));
        screen.addView(stubborn, new FrameLayout.LayoutParams(MATCH, MATCH));
        screen.addView(header, new FrameLayout.LayoutParams(MATCH, HEADER));
        layout();
        // The stubborn parent starts at the window's top and its child at the header's end: the child is a candidate.
        assertEquals(HEADER, reach.reach(header, root));
        layout();
        now += 1000L;
        assertEquals("it didn't come out, so it's let go of", 0, reach.reach(header, root));
        assertEquals(0, margin(root));
        assertEquals(PADDING, list.getPaddingTop());
        assertEquals("and the header isn't tried again", 0, reach.reach(header, root));
        assertEquals(PADDING, list.getPaddingTop());
    }

    /** The list is the widest, tallest RecyclerView in the chat, wherever in it. */
    @Test
    public void theListIsTheBiggestRecyclerViewInTheChat() {
        RecyclerView small = new RecyclerView(activity);
        root.addView(small, new FrameLayout.LayoutParams(300, 100));
        layout();
        assertEquals(list, GlassChatReach.listIn(root));
        root.removeView(list);
        layout();
        assertNull("a narrow one is no chat's list", GlassChatReach.listIn(root));
    }
}
