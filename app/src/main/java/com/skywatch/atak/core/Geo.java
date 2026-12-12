package com.skywatch.atak.core;

public final class Geo {
    public static final double R = 6371008.8;
    public static final double NM = 1852.0;
    public static final double KT_TO_MS = 0.514444;

    private Geo() {
    }

    public static double distance(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2)
                + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * R * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    public static double bearing(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dl = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dl) * Math.cos(p2);
        double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }

    public static double[] destination(double lat, double lon, double brg, double meters) {
        double d = meters / R, b = Math.toRadians(brg);
        double p1 = Math.toRadians(lat), l1 = Math.toRadians(lon);
        double p2 = Math.asin(Math.sin(p1) * Math.cos(d) + Math.cos(p1) * Math.sin(d) * Math.cos(b));
        double l2 = l1 + Math.atan2(Math.sin(b) * Math.sin(d) * Math.cos(p1),
                Math.cos(d) - Math.sin(p1) * Math.sin(p2));
        return new double[] { Math.toDegrees(p2), (Math.toDegrees(l2) + 540) % 360 - 180 };
    }

    /** Signed difference a - b in the range -180..180. */
    public static double angleDiff(double a, double b) {
        double d = (a - b) % 360;
        if (d > 180)
            d -= 360;
        if (d < -180)
            d += 360;
        return d;
    }

    /** Shortest distance from point P to the great circle segment A-B, metres. */
    public static double distanceToSegment(double pLat, double pLon, double aLat, double aLon,
            double bLat, double bLon) {
        double ab = distance(aLat, aLon, bLat, bLon);
        double ap = distance(aLat, aLon, pLat, pLon);
        if (ab < 1)
            return ap;
        double d13 = ap / R;
        double diff = Math.toRadians(angleDiff(bearing(aLat, aLon, pLat, pLon),
                bearing(aLat, aLon, bLat, bLon)));
        if (Math.cos(diff) < 0)
            return ap;
        double xt = Math.asin(Math.sin(d13) * Math.sin(diff));
        double along = Math.acos(Math.max(-1, Math.min(1, Math.cos(d13) / Math.cos(xt)))) * R;
        if (along > ab)
            return distance(bLat, bLon, pLat, pLon);
        return Math.abs(xt) * R;
    }

    public static String compass(double brg) {
        String[] n = { "N", "NE", "E", "SE", "S", "SW", "W", "NW" };
        return n[(int) Math.round(((brg % 360) + 360) % 360 / 45) % 8];
    }
}
