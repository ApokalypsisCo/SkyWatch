package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Recorded positions: one CSV line per sighting, replayed later or converted to KML. */
public final class Recording {
    public static final String HEADER = "time_ms,hex,callsign,reg,type,squawk,lat,lon,alt_ft,speed_kt,track,vert_fpm,ground";
    public static final int MAX_ROWS = 250000;

    public static final class Row {
        public long time;
        public int icao;
        public String hex = "", callsign = "", reg = "", type = "", squawk = "";
        public double lat, lon, altFt = Double.NaN, speedKt = Double.NaN, track = Double.NaN, vertFpm = Double.NaN;
        public boolean ground;
    }

    private Recording() {
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace(',', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static String num(double v, int dec) {
        return Double.isNaN(v) ? "" : String.format(Locale.US, "%." + dec + "f", v);
    }

    public static String line(long time, Aircraft a, double lat, double lon) {
        return time + "," + a.hex().replace("~", "") + "," + clean(a.callsign) + "," + clean(a.reg) + ","
                + clean(a.typeCode) + "," + clean(a.squawk) + "," + num(lat, 6) + "," + num(lon, 6) + ","
                + num(a.altFt, 0) + "," + num(a.speedKt, 0) + "," + num(a.track, 0) + "," + num(a.vertFpm, 0) + ","
                + (a.onGround ? "1" : "0");
    }

    private static double d(String s) {
        if (s.length() == 0)
            return Double.NaN;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /** Parses one line, or returns null for the header and damaged lines. */
    public static Row parse(String line) {
        String[] f = line.split(",", -1);
        if (f.length < 13)
            return null;
        try {
            Row r = new Row();
            r.time = Long.parseLong(f[0]);
            r.hex = f[1];
            r.icao = Integer.parseInt(f[1], 16);
            r.callsign = f[2];
            r.reg = f[3];
            r.type = f[4];
            r.squawk = f[5];
            r.lat = Double.parseDouble(f[6]);
            r.lon = Double.parseDouble(f[7]);
            if (Math.abs(r.lat) > 90 || Math.abs(r.lon) > 180)
                return null;
            r.altFt = d(f[8]);
            r.speedKt = d(f[9]);
            r.track = d(f[10]);
            r.vertFpm = d(f[11]);
            r.ground = "1".equals(f[12].trim());
            return r;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static List<Row> parseAll(String text, int max) {
        List<Row> out = new ArrayList<Row>();
        for (String l : text.split("\n")) {
            Row r = parse(l.trim());
            if (r != null) {
                out.add(r);
                if (out.size() >= max)
                    break;
            }
        }
        return out;
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** One line per aircraft (its path), coloured by nothing in particular, with altitude so Earth viewers can fly it. */
    public static String kml(List<Row> rows, String name) {
        Map<String, List<Row>> by = new LinkedHashMap<String, List<Row>>();
        for (Row r : rows) {
            List<Row> l = by.get(r.hex);
            if (l == null) {
                l = new ArrayList<Row>();
                by.put(r.hex, l);
            }
            l.add(r);
        }
        StringBuilder b = new StringBuilder();
        b.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n");
        b.append("<name>").append(xml(name)).append("</name>\n");
        for (Map.Entry<String, List<Row>> e : by.entrySet()) {
            List<Row> l = e.getValue();
            Row first = l.get(0), last = l.get(l.size() - 1);
            String label = first.callsign.length() > 0 ? first.callsign : first.reg.length() > 0 ? first.reg : e.getKey();
            b.append("<Placemark><name>").append(xml(label)).append("</name><description>")
                    .append(xml(e.getKey() + (first.type.length() > 0 ? " " + first.type : "")))
                    .append("</description>");
            b.append("<LineString><altitudeMode>absolute</altitudeMode><coordinates>");
            for (Row r : l) {
                double m = Double.isNaN(r.altFt) ? 0 : r.altFt * 0.3048;
                b.append(String.format(Locale.US, "%.6f,%.6f,%.0f ", r.lon, r.lat, m));
            }
            b.append("</coordinates></LineString></Placemark>\n");
            b.append("<Placemark><name>").append(xml(label)).append(" (last)</name><Point><coordinates>")
                    .append(String.format(Locale.US, "%.6f,%.6f", last.lon, last.lat))
                    .append("</coordinates></Point></Placemark>\n");
        }
        b.append("</Document></kml>\n");
        return b.toString();
    }

    /** One labelled marker per aircraft for a snapshot of a single moment; there is no path to draw. */
    public static String kmlSnapshot(List<Row> rows, String name) {
        StringBuilder b = new StringBuilder();
        b.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n");
        b.append("<name>").append(xml(name)).append("</name>\n");
        for (Row r : rows) {
            String label = r.callsign.length() > 0 ? r.callsign : r.reg.length() > 0 ? r.reg : r.hex;
            StringBuilder d = new StringBuilder(r.hex);
            if (r.type.length() > 0)
                d.append("  ").append(r.type);
            if (r.reg.length() > 0 && !r.reg.equals(label))
                d.append("  ").append(r.reg);
            if (!Double.isNaN(r.altFt))
                d.append("\nAltitude ").append(Math.round(r.altFt)).append(" ft");
            if (!Double.isNaN(r.speedKt))
                d.append("\nSpeed ").append(Math.round(r.speedKt)).append(" kt");
            if (!Double.isNaN(r.track))
                d.append("\nTrack ").append(Math.round(r.track)).append(" deg");
            if (r.squawk.length() > 0)
                d.append("\nSquawk ").append(xml(r.squawk));
            double m = Double.isNaN(r.altFt) ? 0 : r.altFt * 0.3048;
            b.append("<Placemark><name>").append(xml(label)).append("</name><description>")
                    .append(xml(d.toString())).append("</description><Point><altitudeMode>absolute</altitudeMode><coordinates>")
                    .append(String.format(Locale.US, "%.6f,%.6f,%.0f", r.lon, r.lat, m))
                    .append("</coordinates></Point></Placemark>\n");
        }
        b.append("</Document></kml>\n");
        return b.toString();
    }
}
