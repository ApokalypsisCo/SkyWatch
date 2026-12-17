package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Watchlist entries as a small file that can be sent to teammates and imported on their device. */
public final class WatchShare {
    public static final int MAX = 500;

    private WatchShare() {
    }

    public static String export(List<Config.Watch> list) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("skywatch", "watchlist");
        List<Object> l = new ArrayList<Object>();
        for (Config.Watch w : list) {
            Map<String, Object> o = new LinkedHashMap<String, Object>();
            o.put("kind", w.kind.name());
            o.put("value", w.value);
            o.put("aff", w.affiliation == 0 ? "" : String.valueOf(w.affiliation));
            o.put("detect", w.detectAlert);
            l.add(o);
        }
        m.put("entries", l);
        return Json.write(m);
    }

    /** Parses a file made by export(); returns null if it is not a SkyWatch watchlist. */
    public static List<Config.Watch> parse(String text) {
        Object root;
        try {
            root = Json.parse(text);
        } catch (RuntimeException e) {
            return null;
        }
        if (!(root instanceof Map) || !"watchlist".equals(((Map<?, ?>) root).get("skywatch")))
            return null;
        Object es = ((Map<?, ?>) root).get("entries");
        if (!(es instanceof List))
            return null;
        List<Config.Watch> out = new ArrayList<Config.Watch>();
        for (Object x : (List<?>) es) {
            if (!(x instanceof Map) || out.size() >= MAX)
                continue;
            Map<?, ?> o = (Map<?, ?>) x;
            Config.Watch w = new Config.Watch();
            for (Config.WatchKind k : Config.WatchKind.values())
                if (k.name().equals(o.get("kind")))
                    w.kind = k;
            w.value = Json.str(o, "value", "").trim().toUpperCase(java.util.Locale.US);
            if (w.value.length() == 0 || w.value.length() > 60)
                continue;
            String a = Json.str(o, "aff", "");
            w.affiliation = a.length() == 1 && "fhnu".indexOf(a.charAt(0)) >= 0 ? a.charAt(0) : 0;
            w.detectAlert = Json.bool(o, "detect", true);
            out.add(w);
        }
        return out;
    }

    /** Adds entries that are not already in the list; returns how many were added. */
    public static int merge(List<Config.Watch> into, List<Config.Watch> add) {
        int n = 0;
        for (Config.Watch w : add) {
            boolean have = false;
            for (Config.Watch e : into)
                if (e.kind == w.kind && e.value.equals(w.value)) {
                    have = true;
                    break;
                }
            if (!have && into.size() < MAX) {
                into.add(w);
                n++;
            }
        }
        return n;
    }
}
