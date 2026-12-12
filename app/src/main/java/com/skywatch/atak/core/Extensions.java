package com.skywatch.atak.core;

import java.util.HashMap;
import java.util.Map;

/**
 * Extra reach that an add-on plugin reports for aircraft (for example a weapon stand-off distance).
 * Entries expire unless refreshed, so they vanish if the add-on stops or is removed.
 */
public final class Extensions {
    public static final long TTL_MS = 30000;
    public static final double MAX_METERS = 2000000;
    private static final int MAX_ENTRIES = 2000;

    public static final class Entry {
        public final double meters;
        public final String label;
        final long expires;

        Entry(double meters, String label, long expires) {
            this.meters = meters;
            this.label = label;
            this.expires = expires;
        }
    }

    private final Map<Integer, Entry> map = new HashMap<Integer, Entry>();

    /** Sets, replaces or (when meters is not above zero) removes the entry for an aircraft. */
    public synchronized void set(int icao, double meters, String label, long now) {
        if (!(meters > 0) || Double.isInfinite(meters)) {
            map.remove(icao);
            return;
        }
        if (map.size() >= MAX_ENTRIES && !map.containsKey(icao))
            return;
        String l = label == null ? "" : label.trim();
        if (l.length() > 60)
            l = l.substring(0, 60);
        map.put(icao, new Entry(Math.min(meters, MAX_METERS), l, now + TTL_MS));
    }

    public synchronized Entry get(int icao, long now) {
        Entry e = map.get(icao);
        if (e == null || e.expires < now) {
            map.remove(icao);
            return null;
        }
        return e;
    }

    /** Reach in metres for every aircraft that has an unexpired entry. */
    public synchronized Map<Integer, Double> reach(long now) {
        Map<Integer, Double> out = new HashMap<Integer, Double>();
        java.util.Iterator<Map.Entry<Integer, Entry>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Entry> e = it.next();
            if (e.getValue().expires < now)
                it.remove();
            else
                out.put(e.getKey(), e.getValue().meters);
        }
        return out;
    }

    public synchronized void clear() {
        map.clear();
    }
}
