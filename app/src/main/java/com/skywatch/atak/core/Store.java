package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Thread-safe merge of reports from all sources. */
public final class Store {
    public static final int MAX = 3000;

    public interface Enricher {
        void enrich(Aircraft a);
    }

    private final Map<Integer, Aircraft> map = new HashMap<Integer, Aircraft>();
    private Enricher enricher;
    private final Map<String, long[]> counts = new HashMap<String, long[]>();

    /** Number of reports received so far from each source. */
    public synchronized Map<String, Long> counts() {
        Map<String, Long> out = new HashMap<String, Long>();
        for (Map.Entry<String, long[]> e : counts.entrySet())
            out.put(e.getKey(), e.getValue()[0]);
        return out;
    }

    public synchronized void setEnricher(Enricher e) {
        enricher = e;
        for (Aircraft a : map.values())
            a.dbDone = false;
    }

    public synchronized void apply(Report r, long now) {
        long[] n = counts.get(r.source);
        if (n == null) {
            n = new long[1];
            counts.put(r.source, n);
        }
        n[0]++;
        Aircraft a = map.get(r.icao);
        if (a == null) {
            if (map.size() >= MAX)
                return;
            a = new Aircraft(r.icao);
            map.put(r.icao, a);
        }
        a.lastSeen = Math.max(a.lastSeen, now);
        if (r.callsign.length() > 0)
            a.callsign = r.callsign;
        if (r.squawk.length() > 0)
            a.squawk = r.squawk;
        else if (r.emergencyFeed && AlertEngine.emergency(a.squawk) != null)
            a.squawk = "";            // the emergency has ended
        if (r.emitter.length() > 0)
            a.emitter = r.emitter;
        if (r.reg.length() > 0 && a.reg.length() == 0)
            a.reg = r.reg;
        if (r.typeCode.length() > 0 && a.typeCode.length() == 0)
            a.typeCode = r.typeCode;
        if (r.desc.length() > 0 && a.desc.length() == 0)
            a.desc = r.desc;
        if (r.operator.length() > 0 && a.operator.length() == 0)
            a.operator = r.operator;
        a.dbFlags |= r.dbFlags;
        long t = now - (long) (r.ageSec * 1000);
        boolean newer = t >= a.posTime;
        if (!Double.isNaN(r.lat) && !Double.isNaN(r.lon) && Math.abs(r.lat) <= 90 && Math.abs(r.lon) <= 180
                && newer) {
            a.lat = r.lat;
            a.lon = r.lon;
            a.posTime = t;
            a.source = r.source;
        }
        // an old online snapshot must not overwrite fresher radio data
        if (newer || r.ageSec < 3) {
            if (!Double.isNaN(r.altFt))
                a.altFt = r.altFt;
            if (!Double.isNaN(r.geomAltFt))
                a.geomAltFt = r.geomAltFt;
            if (!Double.isNaN(r.speedKt))
                a.speedKt = r.speedKt;
            a.setTrack(r.track, now);
            if (!Double.isNaN(r.vertFpm))
                a.vertFpm = r.vertFpm;
            if (!Double.isNaN(r.selectedHeading)) {
                a.selectedHeading = r.selectedHeading;
                a.headingTrusted = r.headingTrusted;
            } else if (r.snapshot) {
                a.selectedHeading = Double.NaN;     // a full record without it: no longer valid
                a.headingTrusted = false;
            }
            if (r.onGround != null)
                a.onGround = r.onGround;
        }
        if (a.source.length() == 0)
            a.source = r.source;
        if (!a.dbDone && enricher != null) {
            enricher.enrich(a);
            a.dbDone = true;
        }
    }

    /** Removes aircraft not heard from within maxAgeMs and returns the survivors. */
    public synchronized List<Aircraft> snapshot(long now, long maxAgeMs) {
        List<Aircraft> out = new ArrayList<Aircraft>(map.size());
        Iterator<Aircraft> it = map.values().iterator();
        while (it.hasNext()) {
            Aircraft a = it.next();
            if (now - a.lastSeen > maxAgeMs || (a.posTime > 0 && now - a.posTime > maxAgeMs * 2))
                it.remove();
            else
                out.add(a);
        }
        return out;
    }

    public synchronized Aircraft get(int icao) {
        return map.get(icao);
    }

    public synchronized void clear() {
        map.clear();
    }
}
