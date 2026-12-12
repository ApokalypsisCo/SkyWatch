package com.skywatch.atak.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Reference performance figures by ICAO type designator. */
public final class TypeTable {

    public static final class Info {
        public String code, name, role, maxKt, ceilingFt, rangeNm, crew, seats, payload;
        public char kind;       // F fixed wing, H helicopter or tiltrotor, Q unmanned, L lighter than air

        public String summary() {
            StringBuilder b = new StringBuilder(name).append(" (").append(code).append(")\nRole: ").append(role);
            line(b, "Max speed", maxKt, " kt");
            line(b, "Service ceiling", ceilingFt, " ft");
            line(b, "Range", rangeNm, " nm");
            line(b, "Crew", crew, "");
            line(b, "Passengers / troops", seats, "");
            line(b, "Weapons / payload", payload, "");
            return b.toString();
        }

        private static void line(StringBuilder b, String k, String v, String unit) {
            if (v.length() > 0)
                b.append('\n').append(k).append(": ").append(v).append(unit);
        }
    }

    private final Map<String, Info> map = new HashMap<String, Info>();

    /** Lines are code|kind|name|role|maxKt|ceilingFt|rangeNm|crew|seats|payload. Later loads override. */
    public int load(InputStream in) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        int n = 0;
        try {
            String s;
            while ((s = r.readLine()) != null) {
                if (s.startsWith("#") || s.trim().length() == 0)
                    continue;
                String[] f = s.split("\\|", -1);
                if (f.length < 10)
                    continue;
                Info i = new Info();
                i.code = f[0].trim().toUpperCase(Locale.US);
                i.kind = f[1].trim().length() > 0 ? f[1].trim().charAt(0) : 'F';
                i.name = f[2].trim();
                i.role = f[3].trim();
                i.maxKt = f[4].trim();
                i.ceilingFt = f[5].trim();
                i.rangeNm = f[6].trim();
                i.crew = f[7].trim();
                i.seats = f[8].trim();
                i.payload = f[9].trim();
                map.put(i.code, i);
                n++;
            }
        } finally {
            r.close();
        }
        return n;
    }

    public Info get(String code) {
        return code == null ? null : map.get(code.toUpperCase(Locale.US));
    }

    public Map<String, Info> all() {
        return map;
    }
}
