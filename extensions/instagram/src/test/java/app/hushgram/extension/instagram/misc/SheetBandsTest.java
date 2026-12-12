/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;

/**
 * The list in a sheet, the comments, running on up under the sheet's top and down under its foot, so the glass
 * there has rows to blur. The sheet is as Instagram 454 lays a comments sheet out: a handle above the list, the
 * comment box under it, and the list between them taking what is left.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 33)
public class SheetBandsTest {
    private static final int WIDE = 1080;
    private static final int TALL = 2000;
    private static final int SHEET_HEIGHT = 1200;
    private static final int HEADER = 60;
    private static final int FOOTER = 200;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;

    private Activity activity;
    private FrameLayout root;
    private FrameLayout sheet;
    private ViewGroup content;
    private View header;
    private RecyclerView list;
    private View footer;
    private SheetBands bands;

    /** The comments' list, named as Instagram's is, with rows enough to scroll. */
    private static final class RecyclerView extends FrameLayout {
        boolean scrolls = true;

        RecyclerView(Context context) {
            super(context);
        }

        @Override
        public boolean canScrollVertically(int direction) {
            return scrolls;
        }
    }

    @Before
    public void open() {
        activity = Robolectric.buildActivity(Activity.class).setup().get();
        root = new FrameLayout(activity);
        sheet = new FrameLayout(activity);
        header = new View(activity);
        header.setBackgroundColor(Color.GRAY);
        footer = new View(activity);
        footer.setBackgroundColor(Color.DKGRAY);
        list = new RecyclerView(activity);
        for (int i = 0; i < 3; i++) {
            View row = new View(activity);
            row.setBackgroundColor(Color.RED);
            FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(MATCH, 300);
            at.topMargin = i * 300;
            list.addView(row, at);
        }
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        column.addView(header, new LinearLayout.LayoutParams(MATCH, HEADER));
        column.addView(list, new LinearLayout.LayoutParams(MATCH, 0, 1f));
        column.addView(footer, new LinearLayout.LayoutParams(MATCH, FOOTER));
        content = column;
        show();
        bands = new SheetBands(sheet);
    }

    private void show() {
        sheet.removeAllViews();
        root.removeAllViews();
        sheet.addView(content, new FrameLayout.LayoutParams(MATCH, MATCH));
        root.addView(sheet, new FrameLayout.LayoutParams(MATCH, SHEET_HEIGHT, Gravity.BOTTOM));
        activity.setContentView(root);
        layout();
    }

    private void layout() {
        ShadowLooper.idleMainLooper();
        // The window is taller than the screen the sheet sits in, so its foot is the sheet's own.
        activity.getWindow().getDecorView().layout(0, 0, WIDE, 2 * TALL);
        root.measure(View.MeasureSpec.makeMeasureSpec(WIDE, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(TALL, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, WIDE, TALL);
    }

    private static int windowTop(View view) {
        int[] at = new int[2];
        view.getLocationInWindow(at);
        return at[1];
    }

    /** The handle and the comment box stay where they were; the list is pulled out to the sheet's top and foot. */
    @Test
    public void theListRunsOnUnderTheTopAndTheFoot() {
        int top = windowTop(sheet);
        bands.follow(1000L);
        assertTrue(bands.reaching());
        assertEquals(HEADER, bands.topGap());
        assertEquals(FOOTER, bands.bottomGap());
        layout();
        assertEquals("the list starts at the sheet's top", top, windowTop(list));
        assertEquals("and ends at its foot", top + SHEET_HEIGHT, windowTop(list) + list.getHeight());
        assertEquals("the handle stays", top, windowTop(header));
        assertEquals("and so does the comment box", top + SHEET_HEIGHT - FOOTER, windowTop(footer));
        assertEquals(HEADER, list.getPaddingTop());
        assertEquals(FOOTER, list.getPaddingBottom());
        assertFalse("the list draws out there", list.getClipToPadding());
        assertFalse("and so does what holds it", content.getClipChildren());
        assertFalse(sheet.getClipChildren());

        bands.follow(1100L);
        if (bands.fading()) {
            assertNull("the rows fade into the bands, they aren't cut", list.getClipBounds());
        } else {
            assertEquals("only the middle of the list is drawn sharp", new Rect(0, HEADER, WIDE, SHEET_HEIGHT - FOOTER),
                    list.getClipBounds());
        }
    }

    /** Checked once the layout has had its time, the pull holds, and it isn't made twice. */
    @Test
    public void thePullHoldsOnceTheLayoutHasComeOut() {
        bands.follow(1000L);
        layout();
        bands.follow(2000L);
        assertTrue(bands.reaching());
        bands.follow(2500L);
        assertTrue(bands.reaching());
        assertEquals(HEADER, list.getPaddingTop());
        assertEquals(-HEADER, ((ViewGroup.MarginLayoutParams) list.getLayoutParams()).topMargin);
    }

    /** Everything goes back as it was. */
    @Test
    public void everythingIsGivenBack() {
        int top = windowTop(sheet);
        bands.follow(1000L);
        layout();
        bands.release();
        layout();
        assertFalse(bands.reaching());
        assertEquals(top + HEADER, windowTop(list));
        assertEquals(0, ((ViewGroup.MarginLayoutParams) list.getLayoutParams()).topMargin);
        assertEquals(0, ((ViewGroup.MarginLayoutParams) list.getLayoutParams()).bottomMargin);
        assertEquals(0, list.getPaddingTop());
        assertEquals(0, list.getPaddingBottom());
        assertTrue(list.getClipToPadding());
        assertTrue(content.getClipChildren());
        assertNull(list.getClipBounds());
    }

    /** A list that doesn't scroll has nothing to go behind the glass. */
    @Test
    public void aListThatDoesNotScrollIsLeftAlone() {
        list.scrolls = false;
        bands.follow(1000L);
        assertFalse(bands.reaching());
        assertEquals(0, ((ViewGroup.MarginLayoutParams) list.getLayoutParams()).topMargin);
    }

    /** A relative layout lays out by margins, so the list is pulled in it as in a frame. */
    @Test
    public void aRelativeLayoutIsPulledToo() {
        RelativeLayout relative = new RelativeLayout(activity);
        header.setId(101);
        footer.setId(103);
        RelativeLayout.LayoutParams head = new RelativeLayout.LayoutParams(MATCH, HEADER);
        head.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        RelativeLayout.LayoutParams foot = new RelativeLayout.LayoutParams(MATCH, FOOTER);
        foot.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        RelativeLayout.LayoutParams between = new RelativeLayout.LayoutParams(MATCH, MATCH);
        between.addRule(RelativeLayout.BELOW, 101);
        between.addRule(RelativeLayout.ABOVE, 103);
        ((ViewGroup) header.getParent()).removeAllViews();
        relative.addView(header, head);
        relative.addView(footer, foot);
        relative.addView(list, between);
        content = relative;
        show();
        bands = new SheetBands(sheet);
        int top = windowTop(sheet);
        bands.follow(1000L);
        assertTrue(bands.note(), bands.reaching());
        assertFalse("pulled, not strips inside the list", bands.inner());
        assertEquals(HEADER, bands.topGap());
        assertEquals(FOOTER, bands.bottomGap());
        layout();
        assertEquals("the list starts at the sheet's top", top, windowTop(list));
        assertEquals("and ends at its foot", top + SHEET_HEIGHT, windowTop(list) + list.getHeight());
    }

    /** A layout that puts the header on top, the footer at the foot and the list between, whatever the margins say. */
    private static final class Rigid extends ViewGroup {
        Rigid(Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int height = MeasureSpec.getSize(heightSpec);
            int[] heights = {HEADER, FOOTER, height - HEADER - FOOTER};
            for (int i = 0; i < getChildCount(); i++) {
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(heights[i], MeasureSpec.EXACTLY));
            }
            setMeasuredDimension(width, height);
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int width = right - left;
            int height = bottom - top;
            getChildAt(0).layout(0, 0, width, HEADER);
            getChildAt(1).layout(0, height - FOOTER, width, height);
            getChildAt(2).layout(0, HEADER, width, height - FOOTER);
        }

        @Override
        protected LayoutParams generateDefaultLayoutParams() {
            return new MarginLayoutParams(MATCH, MATCH);
        }

        @Override
        public LayoutParams generateLayoutParams(AttributeSet attrs) {
            return new MarginLayoutParams(getContext(), attrs);
        }

        @Override
        protected LayoutParams generateLayoutParams(LayoutParams params) {
            return new MarginLayoutParams(params);
        }

        @Override
        protected boolean checkLayoutParams(LayoutParams params) {
            return params instanceof MarginLayoutParams;
        }
    }

    /**
     * A layout this doesn't pull, since the list's parent isn't one that lays out by margins, is left as Instagram has
     * it, and the list gets the strips inside it instead.
     */
    @Test
    public void aLayoutThisDoesNotMoveGetsStripsInsideTheList() {
        Rigid rigid = new Rigid(activity);
        ((ViewGroup) header.getParent()).removeAllViews();
        rigid.addView(header, new ViewGroup.MarginLayoutParams(MATCH, HEADER));
        rigid.addView(footer, new ViewGroup.MarginLayoutParams(MATCH, FOOTER));
        rigid.addView(list, new ViewGroup.MarginLayoutParams(MATCH, MATCH));
        content = rigid;
        show();
        bands = new SheetBands(sheet);
        int top = windowTop(list);
        bands.follow(1000L);
        assertTrue(bands.note(), bands.reaching());
        assertTrue("the strips are inside the list", bands.inner());
        assertTrue(bands.note(), bands.note().contains("inside the list"));
        assertTrue(bands.topGap() > 0);
        assertEquals(bands.topGap(), list.getPaddingTop());
        assertEquals(bands.bottomGap(), list.getPaddingBottom());
        assertFalse(list.getClipToPadding());
        layout();
        assertEquals("the list itself stays where it was", top, windowTop(list));
        bands.follow(1100L);
        if (bands.fading()) {
            assertNull("the rows fade into the strips, they aren't cut", list.getClipBounds());
        } else {
            assertEquals("only between the strips is drawn sharp", new Rect(0, bands.topGap(), WIDE, list.getHeight() - bands.bottomGap()),
                    list.getClipBounds());
        }

        bands.release();
        assertFalse(bands.reaching());
        assertFalse(bands.inner());
        assertEquals(0, list.getPaddingTop());
        assertEquals(0, list.getPaddingBottom());
        assertTrue(list.getClipToPadding());
        assertNull(list.getClipBounds());
    }

    /** Instagram setting its own padding on the list is taken as the list's own, and the strips are put on it again. */
    @Test
    public void paddingInstagramSetsOnTheListKeepsTheStrips() {
        aLayoutThisDoesNotMoveGetsStripsInsideTheList();
        bands = new SheetBands(sheet);
        bands.follow(5000L);
        assertTrue(bands.inner());
        int edge = bands.topGap();
        list.setPadding(0, 10, 0, 20);
        bands.follow(5100L);
        assertTrue("still there", bands.reaching());
        assertEquals(10 + edge, list.getPaddingTop());
        assertEquals(20 + edge, list.getPaddingBottom());
        bands.release();
        assertEquals("what Instagram set is what comes back", 10, list.getPaddingTop());
        assertEquals(20, list.getPaddingBottom());
    }

    /** A list whose padding Instagram keeps setting is let go, and not tried again. */
    @Test
    public void aListThatKeepsItsPaddingIsLetGoOfAndGivenUp() {
        aLayoutThisDoesNotMoveGetsStripsInsideTheList();
        bands = new SheetBands(sheet);
        long now = 5000L;
        bands.follow(now);
        assertTrue(bands.inner());
        for (int i = 0; i <= SheetBands.REAPPLY_LIMIT + 1; i++) {
            list.setPadding(0, 100 + i, 0, 100 + i);
            now += 10;
            bands.follow(now);
        }
        assertFalse("let go", bands.reaching());
        now += SheetBands.SEARCH_EVERY_MS + 10;
        bands.follow(now);
        assertFalse("and not tried again", bands.reaching());
        assertTrue(bands.note(), bands.note().contains("given up"));
        assertTrue("with why", bands.note().contains("padding"));
    }

    /**
     * A layout that puts the list where it likes, whatever its margins say, doesn't come out as asked: everything is put
     * back, and after a few tries the bands are strips inside the list.
     */
    @Test
    public void aLayoutThatDoesNotComeOutIsPutBackAndGetsStripsInside() {
        FrameLayout pinned = new FrameLayout(activity) {
            @Override
            protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                header.layout(0, 0, right - left, HEADER);
                list.layout(0, HEADER, right - left, bottom - top - FOOTER);
                footer.layout(0, bottom - top - FOOTER, right - left, bottom - top);
            }
        };
        ((ViewGroup) header.getParent()).removeAllViews();
        pinned.addView(header, new FrameLayout.LayoutParams(MATCH, HEADER));
        pinned.addView(list, new FrameLayout.LayoutParams(MATCH, MATCH));
        pinned.addView(footer, new FrameLayout.LayoutParams(MATCH, FOOTER));
        content = pinned;
        show();
        bands = new SheetBands(sheet);

        long now = 1000L;
        for (int round = 0; round <= SheetBands.RETRIES; round++) {
            bands.follow(now);
            assertTrue("pulled for a moment", bands.reaching());
            layout();
            now += SheetBands.SETTLE_MS + 10;
            bands.follow(now);
            assertFalse("then put back", bands.reaching());
            assertEquals(0, list.getPaddingTop());
            assertEquals(0, ((ViewGroup.MarginLayoutParams) list.getLayoutParams()).topMargin);
            now += SheetBands.SEARCH_EVERY_MS + 10;
        }
        bands.follow(now);
        assertTrue("the strips inside the list are all that is left", bands.reaching());
        assertTrue(bands.inner());
        assertEquals(bands.topGap(), list.getPaddingTop());
        assertEquals("the list itself is where Instagram puts it", 0, ((ViewGroup.MarginLayoutParams) list.getLayoutParams()).topMargin);
        assertTrue(bands.note(), bands.note().contains("inside the list"));
        assertTrue("and why the last pull let go is kept", bands.note().contains("px"));
    }

    /** What the last look found is kept, for the diagnostic report. */
    @Test
    public void whatWasFoundIsKeptForTheReport() {
        list.scrolls = false;
        bands.follow(1000L);
        assertTrue(bands.note(), bands.note().contains("does not scroll"));
        list.scrolls = true;
        bands.follow(1000L + SheetBands.SEARCH_EVERY_MS + 10);
        assertTrue(bands.note(), bands.note().startsWith("pulled"));
    }

    /** A view before the list in a frame, in a band, is brought to the front so it is touched before the list is. */
    @Test
    public void aHandleBeforeTheListInAFrameIsBroughtToTheFront() {
        FrameLayout frame = new FrameLayout(activity);
        ((ViewGroup) header.getParent()).removeAllViews();
        frame.addView(header, new FrameLayout.LayoutParams(MATCH, HEADER, Gravity.TOP));
        FrameLayout.LayoutParams between = new FrameLayout.LayoutParams(MATCH, MATCH);
        between.topMargin = HEADER;
        between.bottomMargin = FOOTER;
        frame.addView(list, between);
        frame.addView(footer, new FrameLayout.LayoutParams(MATCH, FOOTER, Gravity.BOTTOM));
        content = frame;
        show();
        bands = new SheetBands(sheet);
        assertTrue(frame.indexOfChild(header) < frame.indexOfChild(list));
        bands.follow(1000L);
        assertTrue(bands.reaching());
        assertTrue("the handle is over the list now", frame.indexOfChild(header) > frame.indexOfChild(list));
        layout();
        assertEquals(windowTop(sheet), windowTop(list));
    }

    /** Instagram's lines in the bands are clear while the glass is on, and back when it goes. */
    @Test
    public void aLineInABandIsClearedAndGivenBack() {
        View line = new View(activity);
        line.setBackgroundColor(Color.WHITE);
        content.addView(line, 1, new LinearLayout.LayoutParams(MATCH, 1));
        layout();
        bands.follow(1000L);
        assertTrue(bands.reaching());
        assertEquals(0f, line.getAlpha(), 0f);
        assertEquals("the handle is not a line", 1f, header.getAlpha(), 0f);
        bands.release();
        assertEquals(1f, line.getAlpha(), 0f);
    }

    /** A list that leaves the sheet is let go of. */
    @Test
    public void aListThatLeavesIsLetGo() {
        bands.follow(1000L);
        assertTrue(bands.reaching());
        content.removeView(list);
        bands.follow(1100L);
        assertFalse(bands.reaching());
    }

    /** The rows in the bands are blurred on the GPU: a canvas that isn't one draws nothing and doesn't throw. */
    @Test
    public void aSoftwareCanvasDrawsNothing() {
        bands.follow(1000L);
        layout();
        Bitmap bitmap = Bitmap.createBitmap(WIDE, SHEET_HEIGHT, Bitmap.Config.ARGB_8888);
        bands.draw(new Canvas(bitmap), Color.BLACK);
        assertEquals(0, Color.alpha(bitmap.getPixel(10, 10)));
        assertTrue("the rows are cut or faded at the bands", list.getClipBounds() != null || bands.fading());
    }

    /** The rows fade into the bands where the phone has shaders, and are cut at them, with why, where it can't. */
    @Test
    public void theRowsFadeIntoTheBandsOrAreCutAtThemAndWhy() {
        bands.follow(1000L);
        layout();
        bands.follow(1100L);
        assertTrue(bands.note(), bands.note().contains("fade") || bands.note().contains("ink effect"));
        if (bands.fading()) {
            assertTrue(bands.note(), bands.note().contains("rows fade into the bands over"));
        } else {
            assertTrue(bands.note(), bands.note().contains("cut at the bands"));
            assertNotNull(list.getClipBounds());
        }
        bands.release();
        assertFalse(bands.fading());
        assertNull(list.getClipBounds());
    }

    /** A list that has the ink effect itself keeps its one effect, and is cut at the bands. */
    @Test
    public void aListWithTheInkEffectIsCutAtTheBands() {
        // The list as a screen of the sheet: wide and tall enough to count, and a direct child of it.
        ((ViewGroup) list.getParent()).removeView(list);
        sheet.removeAllViews();
        sheet.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, SHEET_HEIGHT));
        layout();
        bands = new SheetBands(sheet);
        bands.follow(1000L);
        layout();
        bands.follow(1100L);
        if (bands.reaching()) {
            assertFalse(bands.note(), bands.fading());
            assertTrue(bands.note(), bands.note().contains("ink effect itself"));
            assertNotNull(list.getClipBounds());
        }
    }

    @Test
    public void theListIsTheWidestAndTallestRecyclerView() {
        assertEquals(list, SheetBands.listIn(sheet));
        assertTrue(SheetBands.isRecycler(list));
        assertFalse(SheetBands.isRecycler(header));
    }
}
