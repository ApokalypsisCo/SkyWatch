package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The saved list of alerts, one CSV line each, so it survives restarts and can be exported. */
public final class History {
    public static final String HEADER = "time_ms,kind,hex,title,text";
    public static final int MAX = 2000;

    public static final class Entry {
        public long time;
        public String kind = "", hex = "", title = "", text = "";
    }

    private History() {
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace(',', ';').replace('\n', ' ').replace('\r', ' ');
    }

    public static String line(AlertEngine.Event e, String hex) {
        return e.time + "," + e.kind.name() + "," + clean(hex) + "," + clean(e.title) + "," + clean(e.text);
    }

    public static Entry parse(String line) {
        String[] f = line.split(",", 5);
        if (f.length < 5)
            return null;
        try {
            Entry e = new Entry();
            e.time = Long.parseLong(f[0]);
            e.kind = f[1];
            e.hex = f[2];
            e.title = f[3];
            e.text = f[4];
            return e;
        } catch (NumberFormatException x) {
            return null;
        }
    }

    /** The newest entries of a file's text, newest first. */
    public static List<Entry> parseAll(String text, int max) {
        String[] lines = text.split("\n");
        List<Entry> out = new ArrayList<Entry>();
        for (int i = lines.length - 1; i >= 0 && out.size() < max; i--) {
            Entry e = parse(lines[i].trim());
            if (e != null)
                out.add(e);
        }
        return out;
    }

    public static String when(long ms) {
        return new java.text.SimpleDateFormat("MMM d HH:mm", Locale.US).format(new java.util.Date(ms));
    }
}
