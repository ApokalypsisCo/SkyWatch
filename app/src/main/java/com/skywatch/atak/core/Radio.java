package com.skywatch.atak.core;

/**
 * Where the receiver could hear an aircraft if only terrain and the curve of the Earth were in the way. Uses the
 * usual 4/3 earth radius for radio waves. Buildings, trees, cables and the antenna itself are not known to it.
 */
public final class Radio {
    public static final double K = 4.0 / 3.0;
    public static final double MAX_M = 450000;

    private Radio() {
    }

    /** Ground height in metres above sea level, or NaN when unknown. */
    public interface Terrain {
        double elevation(double lat, double lon);
    }

    /** What the terrain hides along one bearing. */
    public static final class Profile {
        final double[] dist;
        final double[] blocked;     // largest elevation angle (radians-like slope) of anything nearer
        final double rxAlt;

        Profile(double[] d, double[] b, double rx) {
            dist = d;
            blocked = b;
            rxAlt = rx;
        }
    }

    static double[] steps() {
        java.util.ArrayList<Double> l = new java.util.ArrayList<Double>();
        for (double d = 500; d < 10000; d += 500)
            l.add(d);
        for (double d = 10000; d < 100000; d += 2000)
            l.add(d);
        for (double d = 100000; d <= MAX_M; d += 5000)
            l.add(d);
        double[] a = new double[l.size()];
        for (int i = 0; i < a.length; i++)
            a[i] = l.get(i);
        return a;
    }

    private static double ground(Terrain t, double lat, double lon) {
        double e = t == null ? Double.NaN : t.elevation(lat, lon);
        return Double.isNaN(e) ? 0 : e;
    }

    /** One profile per sector, along the middle of the sector. */
    public static Profile[] build(Terrain t, double lat, double lon, double antennaAglM, int sectors) {
        double rx = ground(t, lat, lon) + Math.max(0, antennaAglM);
        double[] d = steps();
        Profile[] out = new Profile[sectors];
        for (int s = 0; s < sectors; s++) {
            double brg = (s + 0.5) * 360.0 / sectors;
            double[] m = new double[d.length];
            double run = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < d.length; i++) {
                m[i] = run;      // the largest angle among samples nearer than this one
                double[] p = Geo.destination(lat, lon, brg, d[i]);
                double h = ground(t, p[0], p[1]);
                double slope = (h - rx - d[i] * d[i] / (2 * K * Geo.R)) / d[i];
                if (slope > run)
                    run = slope;
            }
            out[s] = new Profile(d, m, rx);
        }
        return out;
    }

    /** Farthest distance in metres at which an aircraft at this altitude (metres above sea level) is in view. */
    public static double expectedRange(Profile p, double aircraftAltM) {
        double best = 0;
        for (int i = 0; i < p.dist.length; i++) {
            double d = p.dist[i];
            double angle = (aircraftAltM - p.rxAlt - d * d / (2 * K * Geo.R)) / d;
            if (angle < p.blocked[i])
                break;
            best = d;
        }
        return best;
    }

    /** Range over flat ground at sea level, from the radio horizon alone. */
    public static double horizon(double antennaM, double aircraftAltM) {
        return Math.sqrt(2 * K * Geo.R * Math.max(0, antennaM)) + Math.sqrt(2 * K * Geo.R * Math.max(0, aircraftAltM));
    }
}
