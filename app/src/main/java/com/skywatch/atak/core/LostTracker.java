package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Remembers aircraft that were on the display and then stopped being received, so that they can stay on the
 * map at their last known position for a while. Which aircraft are remembered is set by a mode.
 */
public final class LostTracker {
    public static final int OFF = 0, WATCHED = 1, APPROACH = 2, BOTH = 3, ALL = 4;
    public static final String[] MODE_NAMES = { "off", "watched aircraft", "approach alerts", "watched + approach alerts",
            "all aircraft shown" };
    /** Choices for how long a lost aircraft stays, in minutes; 0 means until cleared. */
    public static final int[] MINUTES = { 5, 10, 15, 30, 60, 120, 240, 0 };
    private static final int MAX_LOST = 100;
    private static final int MAX_APPROACH = 1000;

    public static final class Lost {
        public final Aircraft a;
        public final long lostAt;

        Lost(Aircraft a, long lostAt) {
            this.a = a;
            this.lostAt = lostAt;
        }
    }

    private final Map<Integer, Aircraft> previous = new HashMap<Integer, Aircraft>();
    private final Set<Integer> previousWatched = new HashSet<Integer>();
    private final Set<Integer> approach = new HashSet<Integer>();
    private final Map<Integer, Lost> lost = new LinkedHashMap<Integer, Lost>();

    /** An approach alert fired for this aircraft. */
    public void approachAlerted(int icao) {
        if (approach.size() >= MAX_APPROACH)
            approach.clear();
        approach.add(icao);
    }

    /**
     * Called once per cycle with the aircraft now shown, and which of them match the watch list.
     * minutes is how long a lost aircraft stays (0: until cleared).
     */
    public void update(List<Aircraft> shown, Set<Integer> watchedNow, int mode, int minutes, long now) {
        Set<Integer> present = new HashSet<Integer>();
        for (Aircraft a : shown)
            present.add(a.icao);
        if (mode != OFF) {
            for (Map.Entry<Integer, Aircraft> e : previous.entrySet()) {
                int icao = e.getKey();
                Aircraft a = e.getValue();
                if (present.contains(icao) || lost.containsKey(icao) || !a.hasPosition())
                    continue;
                if (qualifies(icao, previousWatched.contains(icao), mode))
                    lost.put(icao, new Lost(a, now));
            }
        } else {
            lost.clear();
        }
        Iterator<Map.Entry<Integer, Lost>> it = lost.entrySet().iterator();
        while (it.hasNext()) {
            Lost l = it.next().getValue();
            if (present.contains(l.a.icao) || (minutes > 0 && now - l.lostAt > minutes * 60000L))
                it.remove();
        }
        while (lost.size() > MAX_LOST)
            lost.remove(lost.keySet().iterator().next());
        previous.clear();
        previousWatched.clear();
        for (Aircraft a : shown)
            previous.put(a.icao, a);
        previousWatched.addAll(watchedNow);
    }

    private boolean qualifies(int icao, boolean watched, int mode) {
        switch (mode) {
        case WATCHED:
            return watched;
        case APPROACH:
            return approach.contains(icao);
        case BOTH:
            return watched || approach.contains(icao);
        case ALL:
            return true;
        default:
            return false;
        }
    }

    /** Lost aircraft, the most recently lost first. */
    public List<Lost> list() {
        List<Lost> out = new ArrayList<Lost>(lost.values());
        Collections.sort(out, new Comparator<Lost>() {
            @Override
            public int compare(Lost x, Lost y) {
                return x.lostAt < y.lostAt ? 1 : x.lostAt > y.lostAt ? -1 : 0;
            }
        });
        return out;
    }

    public Lost get(int icao) {
        return lost.get(icao);
    }

    public int size() {
        return lost.size();
    }

    public void forget(int icao) {
        lost.remove(icao);
    }

    public void clear() {
        lost.clear();
    }

    /** The source was restarted or the store emptied: nothing that vanishes now is a lost aircraft. */
    public void resetTracking() {
        previous.clear();
        previousWatched.clear();
    }
}
