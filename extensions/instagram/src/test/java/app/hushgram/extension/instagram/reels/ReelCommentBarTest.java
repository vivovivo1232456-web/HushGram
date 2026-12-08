/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.reels;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;

import java.util.concurrent.TimeUnit;

import app.hushgram.extension.instagram.settings.Settings;
import app.hushgram.extension.shared.SettingsContextRule;
import app.hushgram.extension.shared.diagnostics.HookStatus;
import app.hushgram.extension.shared.settings.BaseSettings;
import app.hushgram.extension.shared.settings.PauseForTests;

/**
 * The Add comment bar under a reel as glass: its footer shows the reel running on, blurred, in place of black,
 * its pill is glass and not a dark fill, and each of those is given back when the glass goes. The bar is as
 * Instagram 454 lays it out, in a footer under the viewer; how a real phone draws it needs a phone.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 37})
public class ReelCommentBarTest {
    @Rule public final SettingsContextRule settings = new SettingsContextRule();

    private static final int WIDTH = 1080;
    private static final int HEIGHT = 2000;
    private static final int PAGER_HEIGHT = 1700;
    private static final int FOOTER_HEIGHT = 220;
    private static final int COMPOSER = 0x7f0b0abc;
    private static final int FOOTER = 0x7f0b0def;

    private ActivityController<Activity> controller;
    private Activity activity;
    private Pager pager;
    private FrameLayout footer;
    private FrameLayout wrapper;
    private FrameLayout composer;
    private final ColorDrawable footerBlack = new ColorDrawable(Color.BLACK);
    private final ColorDrawable wrapperFill = new ColorDrawable(0xFF101010);
    private final GradientDrawable pillFill = new GradientDrawable();

    /** A pager that says it is in front, since a test activity's window can't be modelled further. */
    private static final class Pager extends FrameLayout {
        Pager(Activity activity) {
            super(activity);
        }

        @Override
        public int getWindowVisibility() {
            return View.VISIBLE;
        }
    }

    @Before
    public void open() {
        BaseSettings.PAUSED.save(false);
        PauseForTests.resume();
        Settings.GLASS_TAB_BAR.save(true);
        HookStatus.clear();
        ReelBlurBars.reset();
        ReelBlurBars.barInsets = view -> null;
        ReelBlurBars.source = (view, reuse, width, height) -> {
            Bitmap bitmap = reuse != null && reuse.getWidth() == width && reuse.getHeight() == height
                    ? reuse : Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(Color.rgb(200, 80, 40));
            return bitmap;
        };
        ReelCommentBar.composerId = COMPOSER;
        ReelCommentBar.footerId = 0;
        controller = Robolectric.buildActivity(Activity.class).setup().visible();
        activity = controller.get();

        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        pager = new Pager(activity);
        FrameLayout page = new FrameLayout(activity);
        page.setBackground(new ColorDrawable(Color.BLACK));
        page.addView(new TextureView(activity), new FrameLayout.LayoutParams(WIDTH, PAGER_HEIGHT));
        pager.addView(page, new FrameLayout.LayoutParams(WIDTH, PAGER_HEIGHT));
        column.addView(pager, new LinearLayout.LayoutParams(WIDTH, PAGER_HEIGHT));

        footer = new FrameLayout(activity);
        footer.setBackground(footerBlack);
        wrapper = new FrameLayout(activity);
        wrapper.setBackground(wrapperFill);
        composer = new FrameLayout(activity);
        composer.setId(COMPOSER);
        pillFill.setColor(0xFF202327);
        pillFill.setCornerRadius(100f);
        composer.setBackground(pillFill);
        FrameLayout.LayoutParams pill = new FrameLayout.LayoutParams(WIDTH - 96, 120, Gravity.CENTER);
        wrapper.addView(composer, pill);
        footer.addView(wrapper, new FrameLayout.LayoutParams(WIDTH, FOOTER_HEIGHT));
        column.addView(footer, new LinearLayout.LayoutParams(WIDTH, FOOTER_HEIGHT));
        activity.setContentView(column, new FrameLayout.LayoutParams(WIDTH, HEIGHT));
        layout();
    }

    @After
    public void close() throws Exception {
        ReelBlurBars.reset();
        controller.close();
        Settings.GLASS_TAB_BAR.resetToDefault();
        BaseSettings.PAUSED.save(false);
        PauseForTests.resume();
        HookStatus.clear();
    }

    private void layout() {
        ShadowLooper.idleMainLooper();
        View decor = activity.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, WIDTH, HEIGHT);
    }

    /** With the glass tab bar on, the footer takes the strip and the pill the glass, and the fill between is off. */
    @Test
    public void theFooterShowsTheStripAndThePillIsGlass() {
        assertTrue(ReelCommentBar.dress(pager));
        assertTrue("the footer shows the reel running on", footer.getBackground() instanceof ReelBlurBars.StripDrawable);
        assertTrue("the pill is glass", composer.getBackground() instanceof ReelCommentBar.GlassPill);
        assertNull("what would cover the strip is off", wrapper.getBackground());
        assertEquals(1, ReelCommentBar.dressedCount());
    }

    /** What the bar had is given back as it was, so a change of screen leaves Instagram's own look. */
    @Test
    public void everythingIsGivenBackAsItWas() {
        assertTrue(ReelCommentBar.dress(pager));
        ReelCommentBar.undress(pager);
        assertSame(footerBlack, footer.getBackground());
        assertSame(wrapperFill, wrapper.getBackground());
        assertSame(pillFill, composer.getBackground());
        assertEquals(0, ReelCommentBar.dressedCount());
    }

    /** A pass again changes nothing: the glass isn't put over itself, and what was covered stays what was covered. */
    @Test
    public void lookingAgainKeepsWhatWasCovered() {
        assertTrue(ReelCommentBar.dress(pager));
        assertTrue(ReelCommentBar.dress(pager));
        ReelCommentBar.undress(pager);
        assertSame(footerBlack, footer.getBackground());
        assertSame(pillFill, composer.getBackground());
        assertSame(wrapperFill, wrapper.getBackground());
    }

    /** Turning the glass tab bar off puts the bar back on the next look. */
    @Test
    public void withTheGlassTabBarOffTheBarIsInstagrams() {
        assertTrue(ReelCommentBar.dress(pager));
        Settings.GLASS_TAB_BAR.save(false);
        assertFalse(ReelCommentBar.dress(pager));
        assertSame(footerBlack, footer.getBackground());
        assertSame(pillFill, composer.getBackground());
        assertSame(wrapperFill, wrapper.getBackground());
    }

    /** A bar that isn't in a footer under the pager, as when the viewer reaches the bottom, is left as it is. */
    @Test
    public void aFooterOverThePagerIsLeftAlone() {
        ((LinearLayout.LayoutParams) footer.getLayoutParams()).topMargin = -600;
        footer.requestLayout();
        layout();
        assertFalse(ReelCommentBar.dress(pager));
        assertSame(footerBlack, footer.getBackground());
        assertSame(pillFill, composer.getBackground());
        assertSame(wrapperFill, wrapper.getBackground());
    }

    /**
     * The viewer a video on the feed opens lays the footer over the foot of a pager as tall as the window: it is
     * taken there as it is under the pager.
     */
    @Test
    public void aFooterLaidOverThePagersFootIsDressed() {
        ((LinearLayout.LayoutParams) footer.getLayoutParams()).topMargin = -FOOTER_HEIGHT;
        footer.requestLayout();
        layout();
        assertTrue(ReelCommentBar.dress(pager));
        assertTrue(footer.getBackground() instanceof ReelBlurBars.StripDrawable);
        assertTrue(composer.getBackground() instanceof ReelCommentBar.GlassPill);
        ReelCommentBar.undress(pager);
        assertSame(footerBlack, footer.getBackground());
        assertSame(pillFill, composer.getBackground());
    }

    /** A bar with no id, found by its words, still gets the footer's strip and the pill, which is the view above the text. */
    @Test
    public void aBarWithNoIdIsFoundByItsWords() {
        composer.setId(View.NO_ID);
        TextView words = new TextView(activity);
        words.setText("Add comment…");
        composer.addView(words, new FrameLayout.LayoutParams(400, 60, Gravity.CENTER));
        layout();
        assertTrue(ReelCommentBar.dress(pager));
        assertTrue("the footer shows the reel running on", footer.getBackground() instanceof ReelBlurBars.StripDrawable);
        assertTrue("the pill is glass", composer.getBackground() instanceof ReelCommentBar.GlassPill);
        assertNull("what would cover the strip is off", wrapper.getBackground());
        ReelCommentBar.undress(pager);
        assertSame(pillFill, composer.getBackground());
        assertSame(wrapperFill, wrapper.getBackground());
    }

    /** Words that aren't the Add comment bar, such as the comments sheet's own box, are not taken for it. */
    @Test
    public void otherWordsAreNotTakenForTheBar() {
        composer.setId(View.NO_ID);
        TextView words = new TextView(activity);
        words.setText("Add a comment for someone…");
        composer.addView(words, new FrameLayout.LayoutParams(400, 60, Gravity.CENTER));
        layout();
        assertFalse(ReelCommentBar.dress(pager));
        assertSame(footerBlack, footer.getBackground());
    }

    /** What counts as the bar's words: Add comment, in any case, with the ellipsis or without, in its text or its hint. */
    @Test
    public void theBarsWordsAreAddCommentAndNothingMore() {
        TextView text = new TextView(activity);
        for (String said : new String[] {"Add comment", "Add comment…", "Add comment...", "  add comment… "}) {
            text.setText(said);
            assertTrue(said, ReelCommentBar.says(text));
        }
        for (String said : new String[] {"Add a comment…", "Add comment for the whole thing", "Comment", ""}) {
            text.setText(said);
            assertFalse(said, ReelCommentBar.says(text));
        }
        text.setText("");
        text.setHint("Add comment…");
        assertTrue(ReelCommentBar.says(text));
    }

    /**
     * A bar with neither the id nor the words, in a footer by the name Instagram gives the black bar under a reel
     * opened from the feed, is found by that name, and its pill is the wide view with a fill in it. Looked at again
     * and again, as it is every second, it stays dressed.
     */
    @Test
    public void aFooterByItsNameIsDressedWhateverTheBarIsCalled() {
        composer.setId(View.NO_ID);
        footer.setId(FOOTER);
        ReelCommentBar.footerId = FOOTER;
        layout();
        for (int look = 0; look < 3; look++) {
            assertTrue("look " + look, ReelCommentBar.dress(pager));
            assertTrue(footer.getBackground() instanceof ReelBlurBars.StripDrawable);
            assertTrue(composer.getBackground() instanceof ReelCommentBar.GlassPill);
            assertNull(wrapper.getBackground());
        }
        assertEquals(1, ReelCommentBar.dressedCount());
        ReelCommentBar.undress(pager);
        assertSame(footerBlack, footer.getBackground());
        assertSame(pillFill, composer.getBackground());
    }

    /** A footer by that name with no pill in it, such as a paused reel's controls, is left alone. */
    @Test
    public void aNamedFooterWithNoBarInItIsLeftAlone() {
        composer.setId(View.NO_ID);
        composer.setBackground(null);
        footer.setId(FOOTER);
        ReelCommentBar.footerId = FOOTER;
        layout();
        assertFalse(ReelCommentBar.dress(pager));
        assertSame(footerBlack, footer.getBackground());
    }

    /** The bar is found by its id, and nothing is touched without it. */
    @Test
    public void aLayoutWithoutTheBarIsLeftAlone() {
        composer.setId(View.NO_ID);
        assertFalse(ReelCommentBar.dress(pager));
        assertSame(footerBlack, footer.getBackground());
    }

    /** The pager's own look at the viewer finds the bar and shows the strip in its footer, with no tab bar or bands. */
    @Test
    public void thePagersLookGivesTheFooterTheStrip() {
        ReelBlurBars.pager(pager, () -> true);
        ShadowLooper.idleMainLooper(ReelBlurBars.SETTLE_MILLIS + 50, TimeUnit.MILLISECONDS);
        assertNotNull("the reel's frame is kept for the footer", ReelBlurBars.stripFrame());
        assertTrue(footer.getBackground() instanceof ReelBlurBars.StripDrawable);
        assertTrue(composer.getBackground() instanceof ReelCommentBar.GlassPill);
    }

    /** The glass is nearly clear in the middle, lit along its top, and has nothing outside its rounded ends. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void theGlassIsNearlyClearInTheMiddleAndLitAlongTheTop() {
        ReelCommentBar.GlassPill glass = new ReelCommentBar.GlassPill(3f);
        int width = 600;
        int height = 120;
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        glass.setBounds(0, 0, width, height);
        glass.draw(new Canvas(bitmap));

        assertEquals("nothing outside the rounded end", 0, Color.alpha(bitmap.getPixel(2, 2)));
        int middle = Color.alpha(bitmap.getPixel(width / 2, height / 2));
        assertTrue("something is there: " + middle, middle > 0);
        assertTrue("but clear enough for the blur to show: " + middle, middle < 0x40);
        int top = Color.alpha(bitmap.getPixel(width / 2, 1));
        assertTrue("the top is lit more than the middle: " + top + " vs " + middle, top > middle + 0x20);
    }

    /** The pill keeps the padding and least size of the fill it covered, which the bar lays its text out by. */
    @Test
    public void thePillKeepsTheCoveredFillsSize() {
        ReelCommentBar.GlassPill glass = new ReelCommentBar.GlassPill(3f);
        glass.original = new ColorDrawable(Color.BLACK) {
            @Override public int getMinimumHeight() {
                return 77;
            }
        };
        assertEquals(77, glass.getMinimumHeight());
        glass.original = null;
        assertEquals(0, glass.getMinimumHeight());
    }
}
