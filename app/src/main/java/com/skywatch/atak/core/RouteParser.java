package com.skywatch.atak.core;

import java.util.Map;

/** Reads an adsbdb.com callsign lookup. */
public final class RouteParser {

    private RouteParser() {
    }

    public static AlertEngine.Route parse(String body) {
        Object root = Json.parse(body);
        if (!(root instanceof Map))
            return null;
        Object response = ((Map<?, ?>) root).get("response");
        if (!(response instanceof Map))
            return null;
        Object route = ((Map<?, ?>) response).get("flightroute");
        if (!(route instanceof Map))
            return null;
        Object d = ((Map<?, ?>) route).get("destination");
        Object o = ((Map<?, ?>) route).get("origin");
        if (!(d instanceof Map))
            return null;
        Map<?, ?> dest = (Map<?, ?>) d;
        double lat = Json.num(dest, "latitude", Double.NaN), lon = Json.num(dest, "longitude", Double.NaN);
        if (Double.isNaN(lat) || Double.isNaN(lon))
            return null;
        String from = o instanceof Map ? Json.str((Map<?, ?>) o, "icao_code", "?") : "?";
        return new AlertEngine.Route(from + " to " + Json.str(dest, "icao_code", "?") + " "
                + Json.str(dest, "name", ""), lat, lon);
    }
}
