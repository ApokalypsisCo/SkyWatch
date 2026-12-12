package com.skywatch.atak.core;

import java.util.Locale;

/** Published request limits of the online feeds (checked 5 December 2026) and polling advice. */
public final class Limits {
    public static final int LOL_DAILY = 500;
    public static final int LOL_FLOOR_SEC = 30;

    private Limits() {
    }

    public static int suggestedPollSec(String provider) {
        return "LOL".equals(provider) ? 60 : 5;
    }

    /** Hours of continuous polling that adsb.lol's daily allowance covers. */
    public static double lolHours(int pollSec) {
        return LOL_DAILY * Math.max(pollSec, LOL_FLOOR_SEC) / 3600.0;
    }

    public static String advice(String provider, int pollSec) {
        String fi = "adsb.fi: at most 1 request per second; personal, non-commercial use only.";
        String lol = "adsb.lol: " + LOL_DAILY + " requests per day per IP address without a key, resetting at "
                + "00:00 UTC. It is never asked more often than every " + LOL_FLOOR_SEC + " s.";
        StringBuilder b = new StringBuilder("Request limits\n").append(fi).append('\n').append(lol)
                .append("\nOther devices or apps on the same IP address (including some mobile networks) "
                        + "share these limits.\n");
        b.append("Suggested poll time: ").append(suggestedPollSec(provider)).append(" s");
        if ("LOL".equals(provider))
            b.append(String.format(Locale.US, " (about %.0f hours a day; 175 s lasts all day). At your %d s "
                    + "the allowance lasts about %.1f hours.", lolHours(60), pollSec, lolHours(pollSec)));
        else if ("AUTO".equals(provider))
            b.append(" (10 s saves data and battery). adsb.lol is only used when adsb.fi fails.");
        else
            b.append(" (10 s saves data and battery).");
        return b.toString();
    }
}
