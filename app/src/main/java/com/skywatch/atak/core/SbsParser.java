package com.skywatch.atak.core;

/** BaseStation (port 30003) CSV lines as produced by dump1090, readsb and many receivers. */
public final class SbsParser {

    private SbsParser() {
    }

    public static Report parse(String line, String source) {
        String[] f = line.split(",", -1);
        if (f.length < 11 || !"MSG".equals(f[0]))
            return null;
        int icao = FeedParser.parseHex(f[4]);
        if (icao < 0)
            return null;
        Report r = new Report(icao, source);
        r.callsign = f[10].trim();
        r.altFt = num(f, 11);
        r.speedKt = num(f, 12);
        r.track = num(f, 13);
        r.lat = num(f, 14);
        r.lon = num(f, 15);
        r.vertFpm = num(f, 16);
        if (f.length > 17)
            r.squawk = f[17].trim();
        if (f.length > 21) {
            String g = f[21].trim();
            if (g.equals("-1") || g.equals("1"))
                r.onGround = true;
            else if (g.equals("0"))
                r.onGround = false;
        }
        return r;
    }

    private static double num(String[] f, int i) {
        if (i >= f.length || f[i].trim().length() == 0)
            return Double.NaN;
        try {
            return Double.parseDouble(f[i].trim());
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }
}
