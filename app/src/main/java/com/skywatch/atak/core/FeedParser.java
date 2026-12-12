package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Parses the readsb / ADS-B Exchange v2 JSON used by adsb.fi, adsb.lol and local aircraft.json files. */
public final class FeedParser {

    private FeedParser() {
    }

    public static List<Report> parse(String body, String source) {
        Object root = Json.parse(body);
        if (!(root instanceof Map))
            throw new IllegalArgumentException("not an aircraft feed");
        Map<?, ?> m = (Map<?, ?>) root;
        Object list = m.get("ac");
        if (list == null)
            list = m.get("aircraft");
        if (!(list instanceof List)) {
            if (m.containsKey("ac"))
                return new ArrayList<Report>();
            throw new IllegalArgumentException("feed has no aircraft list");
        }
        List<Report> out = new ArrayList<Report>();
        for (Object o : (List<?>) list) {
            if (!(o instanceof Map))
                continue;
            Map<?, ?> a = (Map<?, ?>) o;
            int icao = parseHex(Json.str(a, "hex", ""));
            if (icao < 0)
                continue;
            Report r = new Report(icao, source);
            r.callsign = Json.str(a, "flight", "").trim();
            r.reg = Json.str(a, "r", "").trim();
            r.typeCode = Json.str(a, "t", "").trim();
            r.desc = Json.str(a, "desc", "").trim();
            r.operator = Json.str(a, "ownOp", "").trim();
            r.squawk = Json.str(a, "squawk", "").trim();
            r.emitter = Json.str(a, "category", "").trim();
            r.dbFlags = (int) Json.num(a, "dbFlags", 0);
            r.lat = Json.num(a, "lat", Double.NaN);
            r.lon = Json.num(a, "lon", Double.NaN);
            r.ageSec = Json.num(a, "seen_pos", Json.num(a, "seen", 0));
            if ("ground".equals(a.get("alt_baro"))) {
                r.onGround = true;
                r.altFt = 0;
            } else {
                r.altFt = Json.num(a, "alt_baro", Double.NaN);
                if (!Double.isNaN(r.altFt))
                    r.onGround = false;
            }
            r.geomAltFt = Json.num(a, "alt_geom", Double.NaN);
            r.speedKt = Json.num(a, "gs", Double.NaN);
            r.track = Json.num(a, "track", Json.num(a, "true_heading", Double.NaN));
            r.vertFpm = Json.num(a, "baro_rate", Json.num(a, "geom_rate", Double.NaN));
            r.snapshot = true;
            // nav_heading is only the number set on the autopilot panel. Feeds list the engaged modes
            // (autopilot, vnav, althold, approach, lnav, tcas) but have no "heading" mode, so heading mode
            // is taken as: autopilot engaged and neither lnav nor approach (the flight plan) flying it
            Object modes = a.get("nav_modes");
            boolean autopilot = false, plan = false;
            if (modes instanceof List)
                for (Object mo : (List<?>) modes) {
                    if ("autopilot".equals(mo))
                        autopilot = true;
                    else if ("lnav".equals(mo) || "approach".equals(mo))
                        plan = true;
                }
            if (autopilot && !plan) {
                r.selectedHeading = Json.num(a, "nav_heading", Double.NaN);
                r.headingTrusted = !Double.isNaN(r.selectedHeading);
            }
            out.add(r);
        }
        return out;
    }

    /** @return the 24-bit address (bit 24 set for non-ICAO "~" addresses) or -1. */
    public static int parseHex(String h) {
        h = h.trim().toLowerCase(Locale.US);
        int extra = 0;
        if (h.startsWith("~")) {
            extra = 0x1000000;
            h = h.substring(1);
        }
        if (h.length() == 0 || h.length() > 6)
            return -1;
        for (int i = 0; i < h.length(); i++)
            if (Character.digit(h.charAt(i), 16) < 0)
                return -1;
        return Integer.parseInt(h, 16) | extra;
    }
}
