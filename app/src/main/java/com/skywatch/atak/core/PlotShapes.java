package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.List;

/** Turns the range plot into outlines to draw on the map: what was heard, what was not, and what the terrain allows. */
public final class PlotShapes {
    public enum Kind {
        /** The area out to the farthest contact in each direction. */
        HEARD,
        /** What terrain and the horizon allow (drawn as an outline). */
        LIMIT,
        /** Directions where nothing was heard and there is not enough traffic to say why. */
        NODATA,
        /** Directions where the terrain allows more than was heard although there was plenty of traffic. */
        SUSPECT
    }

    public static final class Shape {
        public Kind kind;
        public double[] lat, lon;
    }

    private PlotShapes() {
    }

    /**
     * @param heard    the plot for the chosen altitudes
     * @param expected what terrain allows at that altitude per sector in metres, or null when not known
     * @param traffic  contacts per sector over all altitudes
     */
    public static List<Shape> build(double lat, double lon, RangePlot.Result heard, double[] expected, int[] traffic) {
        int n = RangePlot.SECTORS;
        List<Shape> out = new ArrayList<Shape>();
        double far = heard.farthest;
        double ref = Math.max(far, 25000);
        double[] star = new double[n];
        double[] outer = new double[n], inner = new double[n];
        Kind[] what = new Kind[n];
        boolean any = false;
        for (int s = 0; s < n; s++) {
            double h = heard.distance[s];
            star[s] = h;
            if (h > 0)
                any = true;
            double e = expected == null ? Double.NaN : expected[s];
            double lim = Double.isNaN(e) ? far : Math.min(e, far);
            boolean busy = traffic != null && traffic[s] >= RangePlot.ENOUGH_TRAFFIC;
            if (h <= 0) {
                if (expected != null && busy && lim > 0) {
                    what[s] = Kind.SUSPECT;
                    inner[s] = 0;
                    outer[s] = lim;
                } else {
                    what[s] = Kind.NODATA;
                    inner[s] = 0;
                    outer[s] = Double.isNaN(e) ? ref : Math.min(e, ref);
                }
            } else if (expected != null && busy && h < 0.7 * lim) {
                what[s] = Kind.SUSPECT;
                inner[s] = h;
                outer[s] = lim;
            }
        }
        if (any)
            out.add(star(lat, lon, star, Kind.HEARD));
        if (expected != null) {
            double[] cap = new double[n];
            for (int s = 0; s < n; s++)
                cap[s] = Math.min(expected[s], ref);
            out.add(star(lat, lon, cap, Kind.LIMIT));
        }
        for (Kind k : new Kind[] { Kind.NODATA, Kind.SUSPECT }) {
            int s = 0;
            // start at a sector that is not part of a run, so a run across north is kept in one piece
            int start = 0;
            for (int i = 0; i < n; i++)
                if (what[i] != k) {
                    start = i;
                    break;
                }
            for (int c = 0; c < n; c++) {
                s = (start + c) % n;
                if (what[s] != k)
                    continue;
                int len = 0;
                while (len < n && what[(s + len) % n] == k)
                    len++;
                if (len == n) {
                    out.add(star(lat, lon, outer, k));
                    break;
                }
                out.add(run(lat, lon, s, len, inner, outer, k));
                c += len - 1;
            }
        }
        return out;
    }

    private static double[] pt(double lat, double lon, double brg, double r) {
        return r <= 0 ? new double[] { lat, lon } : Geo.destination(lat, lon, brg, r);
    }

    private static Shape star(double lat, double lon, double[] r, Kind k) {
        int n = RangePlot.SECTORS;
        double w = 360.0 / n;
        Shape sh = new Shape();
        sh.kind = k;
        sh.lat = new double[n * 2];
        sh.lon = new double[n * 2];
        for (int s = 0; s < n; s++) {
            double[] a = pt(lat, lon, s * w, r[s]), b = pt(lat, lon, (s + 1) * w, r[s]);
            sh.lat[s * 2] = a[0];
            sh.lon[s * 2] = a[1];
            sh.lat[s * 2 + 1] = b[0];
            sh.lon[s * 2 + 1] = b[1];
        }
        return sh;
    }

    /** A band between inner and outer radius over len sectors starting at sector s. */
    private static Shape run(double lat, double lon, int s, int len, double[] inner, double[] outer, Kind k) {
        int n = RangePlot.SECTORS;
        double w = 360.0 / n;
        Shape sh = new Shape();
        sh.kind = k;
        sh.lat = new double[len * 4];
        sh.lon = new double[len * 4];
        int at = 0;
        for (int i = 0; i < len; i++) {
            int q = (s + i) % n;
            double[] a = pt(lat, lon, q * w, outer[q]), b = pt(lat, lon, (q + 1) * w, outer[q]);
            sh.lat[at] = a[0];
            sh.lon[at++] = a[1];
            sh.lat[at] = b[0];
            sh.lon[at++] = b[1];
        }
        for (int i = len - 1; i >= 0; i--) {
            int q = (s + i) % n;
            double[] b = pt(lat, lon, (q + 1) * w, inner[q]), a = pt(lat, lon, q * w, inner[q]);
            sh.lat[at] = b[0];
            sh.lon[at++] = b[1];
            sh.lat[at] = a[0];
            sh.lon[at++] = a[1];
        }
        return sh;
    }
}
