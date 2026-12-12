/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.misc;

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
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;

import app.hushgram.extension.instagram.settings.Settings;
import app.hushgram.extension.shared.SettingsContextRule;
import app.hushgram.extension.shared.diagnostics.HookStatus;
import app.hushgram.extension.shared.settings.BaseSettings;
import app.hushgram.extension.shared.settings.HushgramPause;
import app.hushgram.extension.shared.settings.PauseForTests;

/**
 * Glass sheets and menus: Instagram's bottom sheet wears the glass while one shows, the fills in it come off,
 * and everything is as Instagram had it when the sheet goes, the switch is off or the phone is too old.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 37})
public class GlassSheetsTest {
    private static final int WIDE = 1080;
    private static final int TALL = 2000;
    private static final int SHEET_HEIGHT = 1200;
    private static final int HOLDER_ID = 0x7f000011;
    private static final int SHEET_ID = 0x7f000012;
    private static final int DIMMER_ID = 0x7f000013;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;

    @Rule public final SettingsContextRule settings = new SettingsContextRule();

    private Activity activity;
    private FrameLayout root;
    private View screen;
    private FrameLayout holder;
    private FrameLayout sheet;
    private LinearLayout content;
    private View divider;
    private View handle;
    private Drawable instagramsOwn;

    @Before
    public void prepare() {
        resetAll();
        SheetReport.clearForTests();
        GlassSheets.unfollow();
        GlassTabBar.idForTests(GlassSheets.HOLDER, HOLDER_ID);
        GlassTabBar.idForTests(GlassSheets.SHEET, SHEET_ID);
        GlassTabBar.idForTests(GlassTabBar.SHEET_DIMMER, DIMMER_ID);
        activity = Robolectric.buildActivity(Activity.class).setup().get();
        root = new FrameLayout(activity);
        screen = new View(activity);
        screen.setBackgroundColor(Color.RED);
        View dimmer = new View(activity);
        dimmer.setBackgroundColor(0x80000000);
        dimmer.setId(DIMMER_ID);
        holder = new FrameLayout(activity);
        holder.setId(HOLDER_ID);
        sheet = new FrameLayout(activity);
        sheet.setId(SHEET_ID);
        GradientDrawable grey = new GradientDrawable();
        grey.setColor(0xff262626);
        instagramsOwn = grey;
        sheet.setBackground(grey);
        handle = new View(activity);
        handle.setBackgroundColor(Color.GRAY);
        content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(0xff262626);
        divider = new View(activity);
        divider.setBackgroundColor(0xff444444);
        content.addView(divider, new LinearLayout.LayoutParams(MATCH, 3));
        sheet.addView(content, new FrameLayout.LayoutParams(MATCH, MATCH));
        sheet.addView(handle, new FrameLayout.LayoutParams(100, 10, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        holder.addView(sheet, new FrameLayout.LayoutParams(MATCH, SHEET_HEIGHT, Gravity.BOTTOM));
        root.addView(screen, new FrameLayout.LayoutParams(MATCH, MATCH));
        root.addView(dimmer, new FrameLayout.LayoutParams(MATCH, MATCH));
        root.addView(holder, new FrameLayout.LayoutParams(MATCH, MATCH));
        activity.setContentView(root);
        layout();
    }

    @After
    public void restore() {
        GlassSheets.unfollow();
        GlassTabBar.idForTests(GlassSheets.HOLDER, null);
        GlassTabBar.idForTests(GlassSheets.SHEET, null);
        GlassTabBar.idForTests(GlassTabBar.SHEET_DIMMER, null);
        resetAll();
    }

    private static void resetAll() {
        Settings.GLASS_SHEETS.resetToDefault();
        Settings.GLASS_TAB_BAR_BLUR_RADIUS.resetToDefault();
        BaseSettings.PAUSED.save(false);
        PauseForTests.resume();
        HookStatus.clear();
    }

    private void layout() {
        ShadowLooper.idleMainLooper();
        root.measure(View.MeasureSpec.makeMeasureSpec(WIDE, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(TALL, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, WIDE, TALL);
    }

    private void frame() {
        GlassSheets.check(activity);
    }

    private boolean glassy() {
        return sheet.getBackground() instanceof GlassSheets.SheetGlass;
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void offToStartLeavesTheSheetAsInstagramHasIt() {
        frame();
        assertFalse(glassy());
        assertSame(instagramsOwn, sheet.getBackground());
        assertFalse(GlassSheets.dressed());
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void aSheetWearsTheGlassAndItsFullWidthFillsComeOff() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertTrue(glassy());
        assertTrue(GlassSheets.dressed());
        assertNull("the sheet's own screen no longer hides the glass", content.getBackground());
        assertNotNull("a thin divider is not a surface", divider.getBackground());
        assertNotNull("the handle is not the sheet's width", handle.getBackground());
        assertTrue(HookStatus.report().toString(), HookStatus.report().toString().contains(GlassSheets.COUNT_SHEETS));
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void turningTheSwitchOffGivesEverythingBack() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertTrue(glassy());

        Settings.GLASS_SHEETS.save(false);
        frame();
        assertSame(instagramsOwn, sheet.getBackground());
        assertTrue("its fill is back", content.getBackground() instanceof ColorDrawable);
        assertFalse(GlassSheets.dressed());
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void aSheetThatGoesTakesItsGlassOffAndOneThatComesGetsItAgain() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertTrue(glassy());

        sheet.setVisibility(View.GONE);
        layout();
        frame();
        assertFalse(GlassSheets.dressed());
        assertSame("Instagram's background is back on the box it keeps", instagramsOwn, sheet.getBackground());

        sheet.setVisibility(View.VISIBLE);
        layout();
        frame();
        assertTrue(glassy());
        assertTrue(GlassSheets.dressed());
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void aBackgroundTheHostPutsBackIsCoveredAndGivenBackLater() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        GradientDrawable again = new GradientDrawable();
        again.setColor(0xff111111);
        sheet.setBackground(again);
        frame();
        assertTrue("the glass goes on again", glassy());

        Settings.GLASS_SHEETS.save(false);
        frame();
        assertSame("the latest one Instagram drew is the one that comes back", again, sheet.getBackground());
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void theViewsBeforeTheHolderAreRecordedAsTheBackdrop() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        String report = HookStatus.report().toString();
        assertTrue("no backdrop recorded: " + report, GlassSheets.recordedForTests());
        assertFalse(report, report.contains(GlassSheets.HOOK));
        int drawn = GlassSheets.drawnViewsForTests();
        assertTrue("the screen is recorded", drawn >= 1);
        // The black Instagram dims the screen with is not drawn into the glass, so taking it away changes nothing.
        root.removeViewAt(1);
        layout();
        GlassSheets.release();
        frame();
        assertEquals("the dimmer was left out", drawn, GlassSheets.drawnViewsForTests());

        // First in its parent, with nothing drawn before it, the holder has no screen to show.
        root.removeView(holder);
        root.addView(holder, 0, new FrameLayout.LayoutParams(MATCH, MATCH));
        layout();
        GlassSheets.release();
        frame();
        assertTrue(glassy());
        assertFalse(GlassSheets.recordedForTests());
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void aSheetThatMovesIsRecordedWhereItIs() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertTrue(GlassSheets.recordedForTests());
        sheet.setTranslationY(300f);
        frame();
        assertTrue("still showing the backdrop at the new place", GlassSheets.recordedForTests());
        assertTrue(glassy());
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void pauseTakesTheGlassOffAndResumingPutsItBack() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertTrue(glassy());

        BaseSettings.PAUSED.save(true);
        PauseForTests.pause(HushgramPause.Reason.SWITCH);
        frame();
        assertFalse(glassy());
        assertSame(instagramsOwn, sheet.getBackground());

        BaseSettings.PAUSED.save(false);
        PauseForTests.resume();
        frame();
        assertTrue(glassy());
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void aScreenWithoutInstagramsSheetHolderIsLeftAlone() {
        GlassTabBar.idForTests(GlassSheets.HOLDER, 0x7f0000ff);
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertFalse(glassy());
        assertFalse(GlassSheets.dressed());
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void aHolderShowingNoSheetIsLeftAlone() {
        holder.removeAllViews();
        layout();
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertFalse(GlassSheets.dressed());
    }

    /** Android 11 and older can't blur: the sheets stay as Instagram draws them. */
    @Test
    @Config(sdk = 28)
    public void anOlderPhoneLeavesTheSheetAlone() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertFalse(glassy());
        assertSame(instagramsOwn, sheet.getBackground());
        assertFalse(GlassSheets.on());
    }

    @Test
    public void aFillIsAnyBackgroundThatCoversWhatIsBehindIt() {
        assertTrue(GlassSheets.fills(new ColorDrawable(Color.RED)));
        assertTrue(GlassSheets.fills(new ColorDrawable(0x80000000)));
        assertFalse(GlassSheets.fills(new ColorDrawable(Color.TRANSPARENT)));
        assertFalse(GlassSheets.fills(null));
    }

    /** Instagram's sheets are rounded shapes filled with a gray, which a drawable calls translucent for its corners. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void aRoundedShapeWithAColourInItsMiddleIsAFill() {
        GradientDrawable rounded = new GradientDrawable();
        rounded.setColor(0xff191c1f);
        rounded.setCornerRadii(new float[] {40f, 40f, 40f, 40f, 0f, 0f, 0f, 0f});
        assertTrue(GlassSheets.fills(rounded));
        GradientDrawable almost = new GradientDrawable();
        almost.setColor(0xf2262626);
        almost.setCornerRadius(40f);
        assertTrue("a 95% gray covers the glass too", GlassSheets.fills(almost));
        GradientDrawable faint = new GradientDrawable();
        faint.setColor(0x20ffffff);
        faint.setCornerRadius(40f);
        assertFalse("a faint wash lets it show", GlassSheets.fills(faint));
        GradientDrawable outline = new GradientDrawable();
        outline.setColor(Color.TRANSPARENT);
        outline.setStroke(3, Color.WHITE);
        outline.setCornerRadius(40f);
        assertFalse("an outline has nothing in its middle", GlassSheets.fills(outline));
        GradientDrawable fresh = new GradientDrawable();
        fresh.setColor(0xff191c1f);
        fresh.setCornerRadius(20f);
        fresh.setBounds(1, 2, 3, 4);
        assertTrue(GlassSheets.fills(fresh));
        assertEquals("the bounds it had are put back", new android.graphics.Rect(1, 2, 3, 4), fresh.getBounds());
    }

    /** A screen inside the sheet a few levels down, a little narrower than it, is no less a cover. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void aFillSeveralLevelsDownAndNotQuiteTheSheetsWidthComesOff() {
        ViewGroup inner = content;
        for (int level = 0; level < 4; level++) {
            FrameLayout next = new FrameLayout(activity);
            inner.addView(next, new ViewGroup.LayoutParams(MATCH, MATCH));
            inner = next;
        }
        View screenFill = new View(activity);
        screenFill.setBackgroundColor(0xff191c1f);
        inner.addView(screenFill, new ViewGroup.LayoutParams(Math.round(WIDE * 0.9f), 400));
        layout();
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertNull(screenFill.getBackground());
    }

    /** Off the GPU there's no blur: a firmer tint from the theme's colour, rounded at the top only. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void aSoftwareCanvasGetsThePlainTintRoundedAtTheTop() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        GlassSheets.SheetGlass glass = GlassSheets.glassForTests();
        assertNotNull(glass);
        glass.setBounds(0, 0, 400, 600);
        Bitmap bitmap = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888);
        glass.draw(new Canvas(bitmap));
        assertEquals("outside the rounded corner nothing draws", 0, Color.alpha(bitmap.getPixel(1, 1)));
        assertTrue("the middle is tinted", Color.alpha(bitmap.getPixel(200, 300)) >= 0xd0);
        assertTrue("the foot is square", Color.alpha(bitmap.getPixel(1, 598)) >= 0xd0);
        assertFalse("no backdrop on a software canvas", glass.blurred);

        Outline outline = new Outline();
        glass.getOutline(outline);
        assertFalse(outline.isEmpty());
    }

    /** Instagram's screens may sit in another branch of the window than the sheet's holder: they are under it all the same. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void screensInAnotherBranchAreRecordedToo() {
        root.removeAllViews();
        FrameLayout screens = new FrameLayout(activity);
        screens.addView(screen, new FrameLayout.LayoutParams(MATCH, MATCH));
        FrameLayout overlay = new FrameLayout(activity);
        View dimmer = new View(activity);
        dimmer.setId(DIMMER_ID);
        dimmer.setBackgroundColor(0x80000000);
        overlay.addView(dimmer, new FrameLayout.LayoutParams(MATCH, MATCH));
        overlay.addView(holder, new FrameLayout.LayoutParams(MATCH, MATCH));
        root.addView(screens, new FrameLayout.LayoutParams(MATCH, MATCH));
        root.addView(overlay, new FrameLayout.LayoutParams(MATCH, MATCH));
        layout();
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertTrue("the screen under the overlay is recorded", GlassSheets.recordedForTests());
        assertEquals("only the screen, not the dimmer", 1, GlassSheets.drawnViewsForTests());
    }

    /** The sheet's screens are the views of its width that aren't a handle or a line. */
    @Test
    public void theSheetsScreensAreWhatGetsTheInkEffect() {
        java.util.List<View> targets = GlassSheets.inkTargets(sheet);
        assertEquals(1, targets.size());
        assertSame(content, targets.get(0));
        assertFalse(targets.contains(handle));
    }

    /** The shader names the two things it is given. */
    @Test
    public void theInkShaderTakesTheScreenAndTheShade() {
        assertTrue(GlassSheets.INK_SHADER.contains("uniform shader content;"));
        assertTrue(GlassSheets.INK_SHADER.contains("uniform float light;"));
        assertTrue(GlassSheets.INK_SHADER.contains("half4 main(float2 xy)"));
    }

    /** Android 12 can blur but has no shaders to write: the fills come off and nothing is given the ink effect. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 31)
    public void anAndroid12PhoneGetsTheFillsOffAndNoInk() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertTrue(glassy());
        assertNull(content.getBackground());
        assertEquals(0, GlassSheets.inkedForTests());
    }

    /** On Android 13 the screens are given the effect, or it is reported as failed; either way the glass stays and all comes off. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void theInkEffectIsTriedOnAndGivenBack() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        assertTrue(glassy());
        String report = HookStatus.report().toString();
        assertTrue(report, report.contains(GlassSheets.COUNT_INK) || report.contains(GlassSheets.COUNT_INK_FAILED));

        Settings.GLASS_SHEETS.save(false);
        frame();
        assertEquals(0, GlassSheets.inkedForTests());
        assertFalse(GlassSheets.dressed());
    }

    /** What the sheet looked like is kept for the report, which is made after it is gone. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void theSheetsLayoutIsKeptForTheDiagnosticReport() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        GlassSheets.reportForTests(GlassSheets.REPORT_FIRST_MS);
        String text = String.join("\n", SheetReport.all());
        assertTrue(text, text.contains("glass: backdrop"));
        assertTrue(text, text.contains("ink: "));
        assertTrue(text, text.contains("bands: "));
        assertTrue("the sheet's own views are listed", text.contains("LinearLayout"));
        assertTrue("and the fill the glass took off", text.contains("its fill was taken off"));

        Settings.GLASS_SHEETS.save(false);
        frame();
        assertFalse("the report outlives the sheet", SheetReport.all().isEmpty());
    }

    /** A sheet carries text over the picture, so its blur is twice the bar's slider and never under the sheets' own least. */
    @Test
    public void theSheetsBlurIsHeavierThanTheTabBars() {
        Settings.GLASS_TAB_BAR_BLUR_RADIUS.save(8);
        assertEquals(GlassSheets.SHEET_BLUR_DP, GlassSheets.sheetBlurDp());
        Settings.GLASS_TAB_BAR_BLUR_RADIUS.save(20);
        assertEquals(40, GlassSheets.sheetBlurDp());
        assertTrue(GlassSheets.SHEET_BLUR_DP > Settings.GLASS_TAB_BAR_BLUR_RADIUS.defaultValue);
    }

    /** What the search for a sheet found is kept as a history, a line each time it changed. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void theSearchForASheetKeepsAHistory() {
        Settings.GLASS_SHEETS.save(true);
        frame();
        String text = String.join("\n", SheetReport.all());
        assertTrue(text, text.contains("dressed sheet"));
        assertTrue(text, text.contains("in " + SheetReport.name(activity.getClass())));
        assertTrue("how full the holder and the box are", text.contains("views in the holder and"));

        holder.removeAllViews();
        layout();
        // The search writes what it finds about a window without a sheet only so often.
        ShadowLooper.idleMainLooper(SheetReport.LOOK_EVERY_MS + 100L, java.util.concurrent.TimeUnit.MILLISECONDS);
        frame();
        text = String.join("\n", SheetReport.all());
        assertTrue("and the sheet going", text.contains("the holder has no sheet"));
        assertTrue("with the views that have sheet in their id", text.contains("sheet in"));
    }

    /** A window without Instagram's holder says so, and what has sheet in its id instead. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void aWindowWithoutTheHolderSaysWhatItHasInstead() {
        GlassTabBar.idForTests(GlassSheets.HOLDER, 0x7f0000ff);
        Settings.GLASS_SHEETS.save(true);
        frame();
        String text = String.join("\n", SheetReport.all());
        assertTrue(text, text.contains("no sheet holder in"));
        assertTrue(text, text.contains("bottom_sheet") || text.contains("no view with sheet in its id"));
    }

    /**
     * A video on a SurfaceView under the sheet is a layer under the window, not in the views, so a copy of its frame
     * is drawn into the backdrop in its place to be blurred, and not left as a hole the sharp video shows through.
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = 33)
    public void aVideoOnASurfaceViewIsCopiedIntoTheBackdrop() {
        SurfaceFrames.Copier previousCopier = SurfaceFrames.copier;
        java.util.function.Predicate<android.view.SurfaceView> previousSurface = SurfaceFrames.hasSurface;
        try {
            SurfaceFrames.hasSurface = view -> true;
            SurfaceFrames.copier = (view, into, done) -> {
                into.eraseColor(Color.BLUE);
                done.copied(true);
            };
            android.view.SurfaceView video = new android.view.SurfaceView(activity);
            root.addView(video, 1, new FrameLayout.LayoutParams(MATCH, MATCH));
            layout();
            Settings.GLASS_SHEETS.save(true);
            frame();
            assertEquals("the SurfaceView is found under the sheet", 1, GlassSheets.surfaceViewsForTests());
            assertTrue("and its frame is copied", GlassSheets.videoCopiedForTests());
        } finally {
            SurfaceFrames.copier = previousCopier;
            SurfaceFrames.hasSurface = previousSurface;
        }
    }
}
