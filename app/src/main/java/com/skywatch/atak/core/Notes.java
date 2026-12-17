package com.skywatch.atak.core;

import java.util.LinkedHashMap;
import java.util.Map;

/** Short notes the user attaches to aircraft, by hex address. */
public final class Notes {
    private final Map<String, String> map = new LinkedHashMap<String, String>();

    public synchronized String get(String hex) {
        String s = map.get(hex);
        return s == null ? "" : s;
    }

    public synchronized void set(String hex, String note) {
        String n = note == null ? "" : note.trim().replace('\n', ' ');
        if (n.length() > 200)
            n = n.substring(0, 200);
        if (n.length() == 0)
            map.remove(hex);
        else if (map.size() < 2000 || map.containsKey(hex))
            map.put(hex, n);
    }

    public synchronized int size() {
        return map.size();
    }

    public synchronized java.util.List<String[]> list() {
        java.util.List<String[]> out = new java.util.ArrayList<String[]>();
        for (Map.Entry<String, String> e : map.entrySet())
            out.add(new String[] { e.getKey(), e.getValue() });
        return out;
    }

    public synchronized String toJson() {
        return Json.write(new LinkedHashMap<String, Object>(map));
    }

    public synchronized void fromJson(String text) {
        map.clear();
        try {
            Object o = Json.parse(text);
            if (o instanceof Map)
                for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet())
                    set(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
        } catch (RuntimeException e) {
            map.clear();
        }
    }
}
