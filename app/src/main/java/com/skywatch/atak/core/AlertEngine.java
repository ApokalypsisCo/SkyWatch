package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Turns aircraft positions into ring, approach, detection and emergency alerts. Not thread safe. */
public final class AlertEngine {
    private static final long FORGET_MS = 10 * 60000L;
    private static final long REENTRY_MS = 60000L;

    public enum Kind {
        EMERGENCY, RING, APPROACH, DETECTED, EXIT, FOLLOW
    }

    public static final class Center {
        public final double lat, lon, speedMs, track;

        public Center(double lat, double lon, double speedMs, double track) {
            this.lat = lat;
            this.lon = lon;
            this.speedMs = speedMs;
            this.track = track;
        }
    }

    /** Destination of a scheduled flight, when a route lookup knows it. */
    public static final class Route {
        public final String label;
        public final double destLat, destLon;

        public Route(String label, double lat, double lon) {
            this.label = label;
            this.destLat = lat;
            this.destLon = lon;
        }
    }

    public static final class Event {
        public Kind kind;
        public int icao;
        public String title, text;
        public Config.Pattern pattern;
        public int priority;
        public long time;
    }

    private static final class RingState {
        boolean inside;
        long exitTime;
    }

    private static final class State {
        final Map<Config.Ring, RingState> rings = new IdentityHashMap<Config.Ring, RingState>();
        long seen;
        String emergency = "";
        boolean detected;
        int approachHits;
        boolean approachSent;
        long approachLast;
    }

    private final Map<Integer, State> states = new HashMap<Integer, State>();
    private final Map<Integer, Predictor.Result> predictions = new HashMap<Integer, Predictor.Result>();
    private final Map<Integer, String> routeNotes = new HashMap<Integer, String>();

    public void reset() {
        states.clear();
        predictions.clear();
        routeNotes.clear();
    }

    public Predictor.Result prediction(int icao) {
        return predictions.get(icao);
    }

    public String routeNote(int icao) {
        return routeNotes.get(icao);
    }

    public List<Event> evaluate(List<Aircraft> list, Center c, Config cfg, TypeTable types,
            Map<Integer, Route> routes, long now) {
        return evaluate(list, c, cfg, types, routes, null, now);
    }

    /**
     * @param reach extra reach in metres per aircraft (an add-on's stand-off distance), or null to alert on the
     *              aircraft itself. An aircraft with reach counts as inside a ring, or the approach area, when its
     *              reach touches it.
     */
    public List<Event> evaluate(List<Aircraft> list, Center c, Config cfg, TypeTable types,
            Map<Integer, Route> routes, Map<Integer, Double> reach, long now) {
        List<Event> out = new ArrayList<Event>();
        predictions.clear();
        routeNotes.clear();
        for (Aircraft a : list) {
            Category cat = Classifier.classify(a, types);
            Config.Rule rule = cfg.rule(cat);
            Config.Watch watch = cfg.match(a);
            State s = states.get(a.icao);
            if (s == null) {
                s = new State();
                states.put(a.icao, s);
            }
            s.seen = now;

            if (cfg.emergencyEnabled) {
                String e = emergency(a.squawk);
                if (e != null && !a.squawk.equals(s.emergency)) {
                    s.emergency = a.squawk;
                    out.add(event(Kind.EMERGENCY, a, cat, "Squawk " + a.squawk + " " + e, c, cfg,
                            cfg.emergencyPattern, 100, now));
                }
            }
            if (cfg.muted(watch))
                continue;      // its folder has alerts switched off (an emergency squawk is still reported above)
            if (!s.detected && ((watch != null && watch.detectAlert) || (watch == null && rule.detectAlert))) {
                s.detected = true;
                out.add(event(Kind.DETECTED, a, cat, watch != null ? "Watchlist aircraft detected"
                        : cat.title + " detected", c, cfg, cfg.detectPattern, 30, now));
            }
            double[] p = a.positionAt(now);
            if (p == null || c == null)
                continue;
            if (a.onGround && !cfg.groundAircraft)
                continue;
            double extra = 0;
            if (reach != null) {
                Double r = reach.get(a.icao);
                if (r != null && r > 0)
                    extra = r;
            }
            double d = Geo.distance(c.lat, c.lon, p[0], p[1]);
            double dr = Math.max(0, d - extra);         // distance that counts for rings and approach
            double approachM = cfg.approachRadiusM + extra;
            String reachNote = extra > 0 ? " (stand-off " + cfg.distance(extra) + ")" : "";

            // rings are sorted from smallest to largest: report only the innermost new entry
            boolean reported = false;
            boolean insideApproach = d <= approachM;
            for (int i = 0; i < cfg.rings.size(); i++) {
                Config.Ring ring = cfg.rings.get(i);
                if (!ring.enabled || !applies(ring, cat, rule, watch))
                    continue;
                RingState rs = s.rings.get(ring);
                if (rs == null) {
                    rs = new RingState();
                    s.rings.put(ring, rs);
                }
                boolean altOk = ring.maxAltFt <= 0 || Double.isNaN(a.altFt) || a.altFt <= ring.maxAltFt;
                if (!rs.inside && dr <= ring.radiusM && altOk) {
                    rs.inside = true;
                    if (!reported && (rs.exitTime == 0 || now - rs.exitTime >= (ring.cooldownSec > 0 ? ring.cooldownSec * 1000L : REENTRY_MS))) {
                        out.add(event(Kind.RING, a, cat, "Entered " + ring.name + " ring" + reachNote, c, cfg, ring.pattern,
                                60 - Math.min(i, 9), now));
                        reported = true;
                    }
                } else if (rs.inside && (dr > ring.radiusM * 1.05 + 100
                        || (ring.maxAltFt > 0 && a.altFt > ring.maxAltFt + 300))) {
                    rs.inside = false;
                    rs.exitTime = now;
                    if (ring.exitAlert)
                        out.add(event(Kind.EXIT, a, cat, "Left " + ring.name + " ring", c, cfg,
                                new Config.Pattern(1, 150, 100, false), 10, now));
                } else if (rs.inside) {
                    reported = true;    // already in an inner ring: outer ones stay quiet
                }
            }

            boolean wantsApproach = cfg.approachEnabled && (watch != null || rule.approachAlert);
            if (!wantsApproach)
                continue;
            Predictor.Result pr = insideApproach ? null
                    : Predictor.predict(a, c.lat, c.lon, c.speedMs, c.track, approachM,
                            cfg.approachHorizonSec, now);
            String why = null;
            if (pr != null) {
                predictions.put(a.icao, pr);
                why = "Approaching: inside " + cfg.distance(cfg.approachRadiusM) + " in " + clock(pr.secondsToEntry)
                        + ", closest " + cfg.distance(pr.closestMeters) + " (from " + pr.basis + ")" + reachNote;
            }
            Route route = routes == null ? null : routes.get(a.icao);
            if (route != null && !insideApproach && !a.onGround && a.speedKt > 60
                    && d <= a.speedKt * Geo.KT_TO_MS * cfg.approachHorizonSec
                    && !Double.isNaN(a.track)
                    && Math.abs(Geo.angleDiff(Geo.bearing(p[0], p[1], c.lat, c.lon), a.track)) < 60
                    // the route only says where the flight is going if the aircraft is flying towards it
                    && Math.abs(Geo.angleDiff(Geo.bearing(p[0], p[1], route.destLat, route.destLon), a.track)) < 45
                    && Geo.distanceToSegment(c.lat, c.lon, p[0], p[1], route.destLat, route.destLon)
                            <= approachM) {
                String note = "Route to " + route.label + " passes within " + cfg.distance(cfg.approachRadiusM);
                routeNotes.put(a.icao, note);
                if (why == null)
                    why = note;
            }
            if (why != null) {
                s.approachHits++;
                s.approachLast = now;
                if (s.approachHits >= 3 && !s.approachSent) {
                    s.approachSent = true;
                    out.add(event(Kind.APPROACH, a, cat, why, c, cfg, cfg.approachPattern, 45, now));
                }
            } else {
                s.approachHits = 0;
                if (s.approachSent && !insideApproach && now - s.approachLast > 90000)
                    s.approachSent = false;
            }
        }
        Iterator<State> it = states.values().iterator();
        while (it.hasNext())
            if (now - it.next().seen > FORGET_MS)
                it.remove();
        Collections.sort(out, new Comparator<Event>() {
            @Override
            public int compare(Event x, Event y) {
                return y.priority - x.priority;
            }
        });
        return out;
    }

    private static boolean applies(Config.Ring ring, Category cat, Config.Rule rule, Config.Watch watch) {
        if (ring.watchOnly)
            return watch != null;
        if (watch != null)
            return true;
        if (!ring.only.isEmpty())
            return ring.only.contains(cat);
        return rule.ringAlert;
    }

    public static String emergency(String squawk) {
        if ("7500".equals(squawk))
            return "(unlawful interference)";
        if ("7600".equals(squawk))
            return "(radio failure)";
        if ("7700".equals(squawk))
            return "(general emergency)";
        return null;
    }

    public static String clock(double sec) {
        int s = (int) Math.round(sec);
        return (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }

    /** A notice about an aircraft that is being followed beyond the detection range. */
    public static Event follow(Aircraft a, Category cat, String what, Center c, Config cfg, long now) {
        return event(Kind.FOLLOW, a, cat, what, c, cfg, cfg.approachPattern, 60, now);
    }

    private static Event event(Kind k, Aircraft a, Category cat, String what, Center c, Config cfg,
            Config.Pattern pattern, int priority, long now) {
        Event e = new Event();
        e.kind = k;
        e.icao = a.icao;
        e.title = what;
        StringBuilder b = new StringBuilder(a.label());
        if (a.typeCode.length() > 0)
            b.append(' ').append(a.typeCode);
        b.append(" - ").append(cat.title);
        double[] p = a.positionAt(now);
        if (p != null && c != null) {
            double brg = Geo.bearing(c.lat, c.lon, p[0], p[1]);
            b.append(", ").append(cfg.distance(Geo.distance(c.lat, c.lon, p[0], p[1]))).append(' ')
                    .append(Geo.compass(brg));
        }
        if (!Double.isNaN(a.altFt))
            b.append(", ").append(Math.round(a.altFt)).append(" ft");
        e.text = b.toString();
        e.pattern = pattern;
        e.priority = priority;
        e.time = now;
        return e;
    }
}
