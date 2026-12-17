package com.skywatch.atak.core;

/**
 * How far the receiver hears aircraft in each direction. The farthest contact is kept for every 10 degree sector
 * and altitude band, together with how many contacts back it up.
 */
public final class RangePlot {
    public static final int SECTORS = 36;
    /** Upper edge of each altitude band in feet; the last band is everything above, then one for unknown altitude. */
    public static final int[] EDGES = { 2000, 5000, 10000, 20000, Integer.MAX_VALUE };
    public static final int BANDS = EDGES.length;
    private static final int UNKNOWN = BANDS;          // aircraft that did not report an altitude
    public static final double MIN_M = 500, MAX_M = 600000;
    /** Contacts in a sector before "nothing heard" is taken to mean something. */
    public static final int ENOUGH_TRAFFIC = 30;

    private final float[][] far = new float[SECTORS][BANDS + 1];
    private final int[][] hits = new int[SECTORS][BANDS + 1];
    private final long[][] when = new long[SECTORS][BANDS + 1];
    private long total;

    public static final class Result {
        public final double[] distance = new double[SECTORS];     // metres, 0 = nothing heard
        public final int[] contacts = new int[SECTORS];
        public double farthest;
        public int sectorsHeard;
    }

    public static int sector(double bearing) {
        int s = (int) Math.floor((((bearing % 360) + 360) % 360) / (360.0 / SECTORS));
        return Math.min(SECTORS - 1, Math.max(0, s));
    }

    public static int band(double altFt) {
        if (Double.isNaN(altFt))
            return UNKNOWN;
        for (int i = 0; i < BANDS; i++)
            if (altFt <= EDGES[i])
                return i;
        return BANDS - 1;
    }

    public static String bandName(int i) {
        if (i < 0 || i >= BANDS)
            return "All altitudes";
        if (EDGES[i] == Integer.MAX_VALUE)
            return "above " + String.format(java.util.Locale.US, "%,d", EDGES[i - 1]) + " ft";
        return (i == 0 ? "0" : String.format(java.util.Locale.US, "%,d", EDGES[i - 1])) + " to "
                + String.format(java.util.Locale.US, "%,d", EDGES[i]) + " ft";
    }

    /** Text for the altitude choice: one band, or everything up to a band. */
    public static String label(int band, boolean bandOnly) {
        if (band < 0 || band >= BANDS)
            return "all altitudes";
        if (bandOnly)
            return bandName(band);
        return EDGES[band] == Integer.MAX_VALUE ? "all altitudes"
                : "up to " + String.format(java.util.Locale.US, "%,d", EDGES[band]) + " ft";
    }

    public synchronized void observe(double bearing, double distanceM, double altFt, long now) {
        if (!(distanceM >= MIN_M) || distanceM > MAX_M)
            return;
        int s = sector(bearing), b = band(altFt);
        if (distanceM > far[s][b]) {
            far[s][b] = (float) distanceM;
            when[s][b] = now;
        }
        hits[s][b]++;
        total++;
    }

    /**
     * @param upToBand highest altitude band to include (0..BANDS-1), or -1 for every aircraft
     * @param bandOnly only that one band instead of everything up to it
     */
    public synchronized Result query(int upToBand, boolean bandOnly) {
        Result r = new Result();
        for (int s = 0; s < SECTORS; s++) {
            for (int b = 0; b <= BANDS; b++) {
                boolean in;
                if (upToBand < 0 || (!bandOnly && upToBand >= BANDS - 1))
                    in = true;
                else if (bandOnly)
                    in = b == upToBand;
                else
                    in = b <= upToBand;
                if (!in)
                    continue;
                r.distance[s] = Math.max(r.distance[s], far[s][b]);
                r.contacts[s] += hits[s][b];
            }
            r.farthest = Math.max(r.farthest, r.distance[s]);
            if (r.distance[s] > 0)
                r.sectorsHeard++;
        }
        return r;
    }

    public synchronized long total() {
        return total;
    }

    /** Forgets maxima older than the given age, so an antenna that was moved does not keep old records. */
    public synchronized void forgetOlderThan(long maxAgeMs, long now) {
        for (int s = 0; s < SECTORS; s++)
            for (int b = 0; b <= BANDS; b++)
                if (far[s][b] > 0 && now - when[s][b] > maxAgeMs) {
                    far[s][b] = 0;
                    hits[s][b] = 0;
                }
    }

    public synchronized void clear() {
        for (int s = 0; s < SECTORS; s++)
            for (int b = 0; b <= BANDS; b++) {
                far[s][b] = 0;
                hits[s][b] = 0;
                when[s][b] = 0;
            }
        total = 0;
    }

    public synchronized String save() {
        StringBuilder b = new StringBuilder();
        for (int s = 0; s < SECTORS; s++)
            for (int k = 0; k <= BANDS; k++)
                if (far[s][k] > 0)
                    b.append(s).append(',').append(k).append(',').append(Math.round(far[s][k])).append(',')
                            .append(hits[s][k]).append(',').append(when[s][k]).append('\n');
        return b.toString();
    }

    public synchronized void load(String text) {
        clear();
        if (text == null)
            return;
        for (String line : text.split("\n")) {
            String[] f = line.trim().split(",");
            if (f.length != 5)
                continue;
            try {
                int s = Integer.parseInt(f[0]), k = Integer.parseInt(f[1]);
                if (s < 0 || s >= SECTORS || k < 0 || k > BANDS)
                    continue;
                far[s][k] = Float.parseFloat(f[2]);
                hits[s][k] = Integer.parseInt(f[3]);
                when[s][k] = Long.parseLong(f[4]);
                total += hits[s][k];
            } catch (NumberFormatException e) {
                // a damaged line is skipped
            }
        }
    }
}
