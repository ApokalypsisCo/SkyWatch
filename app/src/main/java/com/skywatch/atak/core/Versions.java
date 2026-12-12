package com.skywatch.atak.core;

/** Dotted version numbers such as 1.23. */
public final class Versions {
    private Versions() {
    }

    /** Positive when a is newer than b, negative when older, 0 when equal. Non-numbers count as 0. */
    public static int compare(String a, String b) {
        String[] x = a.trim().split("\\."), y = b.trim().split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? part(x[i]) : 0, q = i < y.length ? part(y[i]) : 0;
            if (p != q)
                return p > q ? 1 : -1;
        }
        return 0;
    }

    private static int part(String s) {
        int n = 0, i = 0;
        while (i < s.length() && (s.charAt(i) < '0' || s.charAt(i) > '9'))
            i++;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9' && n < 100000000)
            n = n * 10 + (s.charAt(i++) - '0');
        return n;
    }
}
