/*
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 */
package app.hushgram.extension.instagram.misc;

import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import app.hushgram.extension.shared.settings.preference.LogBufferManager;

/**
 * The [SHEET] section of the diagnostic report: how the last bottom sheets the glass worked on were laid out. The
 * glass can't be tried on a phone from here, so what Instagram puts in a sheet, which view paints its colour and what
 * lies behind it, is read off the sheet while it shows, a moment after it came up and again a little later, and kept
 * for the report, which is made after the sheet is gone.
 *
 * <p>Only the views' classes, ids, sizes and places are written: no text, no pictures and nothing about an account.
 * The two latest sheets are kept, each by its own number, the later capture replacing the earlier.
 */
public final class SheetReport {
    /** How many sheets are kept. */
    static final int KEEP = 2;
    /** The most lines one sheet's tree takes. */
    static final int MAX_LINES = 90;
    /** How deep into the sheet the tree goes. */
    static final int MAX_DEPTH = 14;
    /** A list shows this many of its rows, no deeper. */
    static final int LIST_ROWS = 2;

    /** How many looks are kept. */
    static final int KEEP_LOOKS = 12;
    /** How often, in ms, the sheet search writes what it found while there is no sheet to dress. */
    static final long LOOK_EVERY_MS = 1200L;
    /** The most views looked through for ones with "sheet" in their id, and the most written. */
    static final int LOOK_VIEWS = 2500;
    static final int LOOK_FOUND = 6;

    private static final class Entry {
        final int serial;
        List<String> lines;

        Entry(int serial, List<String> lines) {
            this.serial = serial;
            this.lines = lines;
        }
    }

    private static final List<Entry> KEPT = new ArrayList<>();
    /** What the search for a sheet found, each time that changed: the latest {@link #KEEP_LOOKS}, with when. */
    private static final List<String> LOOKS = new ArrayList<>();
    private static long firstLookAt = -1L;
    private static long lastLookAt = Long.MIN_VALUE / 2;
    private static String lastLook = "";

    /** The section, registered with the others when the settings open. */
    public static final LogBufferManager.ReportSection SECTION = new LogBufferManager.ReportSection() {
        @Override
        public String title() {
            return "SHEET";
        }

        @Override
        public List<String> lines() {
            return all();
        }
    };

    private SheetReport() {
    }

    /** Keeps [lines] as sheet number [serial]'s latest capture. */
    static synchronized void keep(int serial, List<String> lines) {
        for (Entry entry : KEPT) {
            if (entry.serial == serial) {
                entry.lines = lines;
                return;
            }
        }
        KEPT.add(new Entry(serial, lines));
        while (KEPT.size() > KEEP) KEPT.remove(0);
    }

    /** Forgets everything. For tests. */
    static synchronized void clearForTests() {
        KEPT.clear();
        LOOKS.clear();
        firstLookAt = -1L;
        lastLookAt = Long.MIN_VALUE / 2;
        lastLook = "";
    }

    /** Whether a look that costs something is due at [now] (uptime, ms): at most one in {@link #LOOK_EVERY_MS}. */
    static synchronized boolean lookDue(long now) {
        return now - lastLookAt >= LOOK_EVERY_MS;
    }

    /**
     * Writes what the search for a sheet found at [now] (uptime, ms), unless the last look found the same: the report
     * then reads as the history of the sheets, each look with the seconds since the first.
     */
    static synchronized void look(long now, String found) {
        lastLookAt = now;
        if (found.equals(lastLook)) return;
        lastLook = found;
        if (firstLookAt < 0L) firstLookAt = now;
        long seconds10 = Math.max(0L, now - firstLookAt) / 100L;
        LOOKS.add("look " + seconds10 / 10 + "." + seconds10 % 10 + " s after the first: " + found);
        while (LOOKS.size() > KEEP_LOOKS) LOOKS.remove(0);
    }

    static synchronized List<String> all() {
        List<String> out = new ArrayList<>(LOOKS);
        for (Entry entry : KEPT) out.addAll(entry.lines);
        return out;
    }

    /** The first frames of [failure], class, method and line, the glass's own or nearest, for the history of looks. */
    static String where(Throwable failure) {
        StackTraceElement[] frames = failure.getStackTrace();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < frames.length && i < 3; i++) {
            String className = frames[i].getClassName();
            if (i > 0) text.append(" from ");
            text.append(className.substring(className.lastIndexOf('.') + 1)).append('.').append(frames[i].getMethodName())
                    .append(" line ").append(frames[i].getLineNumber());
        }
        return frames.length == 0 ? "no frames" : text.toString();
    }

    /** The views under [root] that have "sheet" in their id, class, id and size, for the look at a window without a sheet. */
    static String sheetLike(View root) {
        List<String> found = new ArrayList<>();
        int total = 0;
        int seen = 0;
        ArrayDeque<View> pending = new ArrayDeque<>();
        pending.add(root);
        while (!pending.isEmpty() && seen < LOOK_VIEWS) {
            View view = pending.poll();
            seen++;
            String id = idName(view);
            if (id != null && id.toLowerCase(Locale.ROOT).contains("sheet")) {
                total++;
                if (found.size() < LOOK_FOUND) {
                    found.add(name(view.getClass()) + " id " + id + " " + view.getWidth() + "x" + view.getHeight()
                            + (view.isShown() ? " shown" : " not shown"));
                }
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) pending.add(group.getChildAt(i));
            }
        }
        if (found.isEmpty()) return "no view with sheet in its id among " + seen + " views";
        StringBuilder text = new StringBuilder(total + " with sheet in the id: ");
        for (int i = 0; i < found.size(); i++) {
            if (i > 0) text.append("; ");
            text.append(found.get(i));
        }
        return text.toString();
    }

    /**
     * The tree of [root], the sheet's box: one line for each view that shows, indented by depth, with its class, id, size
     * and place in the sheet, and what is not plain about it. [cleared] are the views whose fill the glass took off,
     * [inked] the views that have the ink effect.
     */
    static List<String> tree(View root, Set<View> cleared, Set<View> inked) {
        List<String> lines = new ArrayList<>();
        int[] origin = new int[2];
        root.getLocationInWindow(origin);
        walk(root, 0, origin, cleared, inked, lines);
        if (lines.size() >= MAX_LINES) lines.add("  more views left out");
        return lines;
    }

    private static void walk(View view, int depth, int[] origin, Set<View> cleared, Set<View> inked, List<String> lines) {
        if (lines.size() >= MAX_LINES || depth > MAX_DEPTH) return;
        lines.add(line(view, depth, origin, cleared, inked));
        if (view.getVisibility() != View.VISIBLE || !(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        boolean list = SheetBands.isRecycler(view);
        int shown = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (list && ++shown > LIST_ROWS) break;
            walk(child, depth + 1, origin, cleared, inked, lines);
        }
    }

    private static String line(View view, int depth, int[] origin, Set<View> cleared, Set<View> inked) {
        StringBuilder line = new StringBuilder("  ");
        for (int i = 0; i < depth; i++) line.append(' ');
        line.append(name(view.getClass()));
        String id = idName(view);
        if (id != null) line.append(" id ").append(id);
        int[] at = new int[2];
        view.getLocationInWindow(at);
        line.append(' ').append(view.getWidth()).append('x').append(view.getHeight())
                .append(" at ").append(at[0] - origin[0]).append(',').append(at[1] - origin[1]);
        if (view.getVisibility() != View.VISIBLE) line.append(view.getVisibility() == View.GONE ? " gone" : " invisible");
        if (view.getAlpha() < 1f) line.append(" alpha ").append(number(view.getAlpha()));
        if (view instanceof ViewGroup && !((ViewGroup) view).getClipChildren()) line.append(" no clip");
        Drawable background = view.getBackground();
        if (background != null) line.append(" background ").append(describe(background));
        if (cleared.contains(view)) line.append(" (its fill was taken off)");
        if (view.getForeground() != null) line.append(" foreground ").append(describe(view.getForeground()));
        if (inked.contains(view)) line.append(" ink");
        if (SheetBands.isRecycler(view)) line.append(" list");
        if (view instanceof ViewGroup) line.append(" children ").append(((ViewGroup) view).getChildCount());
        return line.toString();
    }

    /** A drawable's class, and the colour of a plain one, and whether the glass takes it for a fill. */
    private static String describe(Drawable drawable) {
        StringBuilder text = new StringBuilder(name(drawable.getClass()));
        if (drawable instanceof ColorDrawable) {
            text.append(' ').append(String.format(Locale.ROOT, "%08X", ((ColorDrawable) drawable).getColor()));
        }
        text.append(GlassSheets.fills(drawable) ? " fills" : " clear");
        return text.toString();
    }

    /** A class's own name, which for Instagram's renamed classes is the part after the package. */
    static String name(Class<?> type) {
        String simple = type.getSimpleName();
        if (!simple.isEmpty()) return simple;
        String full = type.getName();
        return full.substring(full.lastIndexOf('.') + 1);
    }

    @Nullable
    static String idName(View view) {
        int id = view.getId();
        if (id == View.NO_ID || (id >>> 24) == 0) return null;
        try {
            return view.getResources().getResourceEntryName(id);
        } catch (Exception unnamed) {
            return null;
        }
    }

    private static String number(float value) {
        return value == Math.rint(value) ? Integer.toString((int) value) : String.format(Locale.ROOT, "%.2f", value);
    }
}
