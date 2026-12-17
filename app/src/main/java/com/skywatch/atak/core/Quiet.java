package com.skywatch.atak.core;

/** Quiet hours: a daily window, possibly across midnight, given as minutes after midnight. */
public final class Quiet {
    private Quiet() {
    }

    public static boolean active(boolean enabled, int startMin, int endMin, int nowMin) {
        if (!enabled || startMin == endMin)
            return false;
        if (startMin < endMin)
            return nowMin >= startMin && nowMin < endMin;
        return nowMin >= startMin || nowMin < endMin;
    }

    public static String clock(int min) {
        int m = ((min % 1440) + 1440) % 1440;
        return (m / 60 < 10 ? "0" : "") + m / 60 + ":" + (m % 60 < 10 ? "0" : "") + m % 60;
    }
}
