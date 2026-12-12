package com.skywatch.atak.core;

/** Projects an aircraft forward and reports whether it will come within a radius of the centre. */
public final class Predictor {

    public static final class Result {
        public double secondsToEntry;   // time until the path first enters the radius
        public double closestMeters;
        public double secondsToClosest;
        public String basis;            // "track", "turn", "autopilot heading"
    }

    private Predictor() {
    }

    /**
     * @return null if the aircraft is already inside, too slow, or will not enter within the horizon.
     */
    public static Result predict(Aircraft a, double cLat, double cLon, double cSpeedMs, double cTrack,
            double radius, double horizonSec, long now) {
        double[] p = a.positionAt(now);
        if (p == null || a.onGround || Double.isNaN(a.speedKt) || Double.isNaN(a.track) || a.speedKt < 30)
            return null;
        if (Geo.distance(cLat, cLon, p[0], p[1]) <= radius)
            return null;
        boolean turning = Math.abs(a.turnRate) >= 0.5;
        Result r = run(p, a.speedKt * Geo.KT_TO_MS, a.track, turning ? a.turnRate : 0,
                cLat, cLon, cSpeedMs, cTrack, radius, horizonSec);
        if (r != null) {
            r.basis = turning ? "turn" : "track";
            return r;
        }
        if (a.headingTrusted && !Double.isNaN(a.selectedHeading) && Math.abs(Geo.angleDiff(a.selectedHeading, a.track)) > 10) {
            r = run(p, a.speedKt * Geo.KT_TO_MS, a.selectedHeading, 0, cLat, cLon, cSpeedMs, cTrack,
                    radius, horizonSec);
            if (r != null)
                r.basis = "autopilot heading";
        }
        return r;
    }

    private static Result run(double[] start, double speed, double track, double turnRate,
            double cLat, double cLon, double cSpeed, double cTrack, double radius, double horizon) {
        // Local flat plane centred on the observer; good to well under 1 % at these ranges.
        double d = Geo.distance(cLat, cLon, start[0], start[1]);
        double b = Math.toRadians(Geo.bearing(cLat, cLon, start[0], start[1]));
        double x = d * Math.sin(b), y = d * Math.cos(b);
        double cx = 0, cy = 0;
        double cvx = cSpeed > 1 && !Double.isNaN(cTrack) ? cSpeed * Math.sin(Math.toRadians(cTrack)) : 0;
        double cvy = cSpeed > 1 && !Double.isNaN(cTrack) ? cSpeed * Math.cos(Math.toRadians(cTrack)) : 0;
        double heading = track;
        double entry = -1, best = d, bestT = 0;
        final double step = 1.0;
        for (double t = step; t <= horizon + 120; t += step) {
            // a measured turn is only trusted for the first 45 seconds
            if (t <= 45)
                heading += turnRate * step;
            double h = Math.toRadians(heading);
            x += speed * Math.sin(h) * step;
            y += speed * Math.cos(h) * step;
            cx += cvx * step;
            cy += cvy * step;
            double dist = Math.hypot(x - cx, y - cy);
            if (dist < best) {
                best = dist;
                bestT = t;
            }
            if (entry < 0 && dist <= radius && t <= horizon)
                entry = t;
            if (entry < 0 && t > horizon)
                return null;
            if (entry >= 0 && dist > best + 500)
                break;
        }
        if (entry < 0)
            return null;
        Result r = new Result();
        r.secondsToEntry = entry;
        r.closestMeters = best;
        r.secondsToClosest = bestT;
        return r;
    }
}
