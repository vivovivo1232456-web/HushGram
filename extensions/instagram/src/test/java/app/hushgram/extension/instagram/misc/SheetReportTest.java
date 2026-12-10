/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The [SHEET] section of the diagnostic report: the last sheets' layouts, kept for after they are gone. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SheetReportTest {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;

    private Activity activity;

    @Before
    public void prepare() {
        SheetReport.clearForTests();
        activity = Robolectric.buildActivity(Activity.class).setup().get();
    }

    @After
    public void restore() {
        SheetReport.clearForTests();
    }

    @Test
    public void onlyTheLatestSheetsAreKeptAndALaterCaptureReplacesAnEarlierOne() {
        SheetReport.keep(1, Collections.singletonList("one"));
        SheetReport.keep(2, Collections.singletonList("two"));
        SheetReport.keep(2, Collections.singletonList("two again"));
        SheetReport.keep(3, Collections.singletonList("three"));
        assertEquals(Arrays.asList("two again", "three"), SheetReport.all());
    }

    @Test
    public void theSectionIsTheSheetOne() {
        assertEquals("SHEET", SheetReport.SECTION.title());
        SheetReport.keep(1, Collections.singletonList("a line"));
        assertEquals(Collections.singletonList("a line"), SheetReport.SECTION.lines());
    }

    @Test
    public void theTreeNamesEachViewAndWhatIsNotPlainAboutIt() {
        FrameLayout box = new FrameLayout(activity);
        LinearLayout column = new LinearLayout(activity);
        column.setBackgroundColor(Color.BLACK);
        View gone = new View(activity);
        gone.setVisibility(View.GONE);
        View faded = new View(activity);
        faded.setAlpha(0.5f);
        column.addView(gone, new LinearLayout.LayoutParams(MATCH, 10));
        column.addView(faded, new LinearLayout.LayoutParams(MATCH, 10));
        box.addView(column, new FrameLayout.LayoutParams(MATCH, MATCH));
        box.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        box.layout(0, 0, 400, 600);

        Set<View> cleared = new HashSet<>();
        cleared.add(column);
        Set<View> inked = new HashSet<>();
        inked.add(column);
        List<String> lines = SheetReport.tree(box, cleared, inked);
        String text = String.join("\n", lines);
        assertTrue(text, text.contains("FrameLayout 400x600 at 0,0"));
        assertTrue(text, text.contains("LinearLayout"));
        assertTrue(text, text.contains("background ColorDrawable FF000000 fills"));
        assertTrue(text, text.contains("its fill was taken off"));
        assertTrue(text, text.contains(" ink"));
        assertTrue(text, text.contains("gone"));
        assertTrue(text, text.contains("alpha 0.50"));
        assertTrue("indented by depth", lines.get(1).startsWith("   "));
    }

    @Test
    public void aHiddenViewsChildrenAreLeftOut() {
        FrameLayout box = new FrameLayout(activity);
        FrameLayout hidden = new FrameLayout(activity);
        hidden.setVisibility(View.GONE);
        hidden.addView(new View(activity), new FrameLayout.LayoutParams(MATCH, MATCH));
        box.addView(hidden, new FrameLayout.LayoutParams(MATCH, MATCH));
        List<String> lines = SheetReport.tree(box, new HashSet<View>(), new HashSet<View>());
        assertEquals("the box and the hidden view, not what is in it", 2, lines.size());
        assertFalse(String.join("\n", lines).contains("alpha"));
    }

    @Test
    public void aLongTreeIsCutOffWithALineSayingSo() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < SheetReport.MAX_LINES + 20; i++) box.addView(new View(activity));
        List<String> lines = SheetReport.tree(box, new HashSet<View>(), new HashSet<View>());
        assertEquals(SheetReport.MAX_LINES + 1, lines.size());
        assertTrue(lines.get(lines.size() - 1).contains("left out"));
    }
}
