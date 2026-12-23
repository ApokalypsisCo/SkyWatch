package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** All user settings, stored as JSON. */
public final class Config {

    public static final class Pattern {
        public int pulses, onMs, offMs;
        public boolean sound;

        public Pattern(int pulses, int onMs, int offMs, boolean sound) {
            this.pulses = pulses;
            this.onMs = onMs;
            this.offMs = offMs;
            this.sound = sound;
        }

        public long[] vibration() {
            int n = Math.max(0, Math.min(10, pulses));
            if (n == 0)
                return new long[0];
            long[] p = new long[n * 2];
            for (int i = 0; i < n; i++) {
                p[i * 2] = i == 0 ? 0 : offMs;
                p[i * 2 + 1] = onMs;
            }
            return p;
        }

        public String describe() {
            return (pulses == 0 ? "no vibration" : pulses + " x " + onMs + " ms") + (sound ? " + tone" : "");
        }

        Map<String, Object> json() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("pulses", pulses);
            m.put("on", onMs);
            m.put("off", offMs);
            m.put("sound", sound);
            return m;
        }

        static Pattern from(Object o, Pattern d) {
            if (!(o instanceof Map))
                return d;
            Map<?, ?> m = (Map<?, ?>) o;
            return new Pattern(clamp((int) Json.num(m, "pulses", d.pulses), 0, 10),
                    clamp((int) Json.num(m, "on", d.onMs), 50, 3000),
                    clamp((int) Json.num(m, "off", d.offMs), 50, 3000), Json.bool(m, "sound", d.sound));
        }
    }

    public static final class Ring {
        public String name = "Ring";
        public double radiusM = 5 * Geo.NM;
        public int maxAltFt;                 // 0 = any altitude
        public boolean enabled = true;
        public boolean watchOnly;
        public boolean exitAlert;
        public List<Category> only = new ArrayList<Category>();      // empty = by category settings
        public Pattern pattern = new Pattern(1, 400, 200, false);
        public int color = 0xFFFFC107;
        public int cooldownSec;              // quiet time after leaving before the same aircraft can alert again; 0 = 60 s

        public Ring() {
        }

        public Ring(String name, double nm, int color, Pattern p) {
            this.name = name;
            this.radiusM = nm * Geo.NM;
            this.color = color;
            this.pattern = p;
        }
    }

    public static final class Rule {
        public boolean show = true;
        public char affiliation = 'u';
        public boolean ringAlert = true;
        public boolean detectAlert;
        public boolean approachAlert = true;
    }

    public enum WatchKind {
        TAIL("Tail number"), HEX("ICAO hex address"), TYPE("Type code (e.g. H60)"),
        CALLSIGN("Callsign starts with"), OPERATOR("Operator or tag contains");
        public final String title;

        WatchKind(String t) {
            title = t;
        }
    }

    public static final class Watch {
        public WatchKind kind = WatchKind.TAIL;
        public String value = "";
        public char affiliation = 0;         // 0 = keep the category's choice
        public boolean detectAlert = true;
        public boolean enabled = true;
        public String note = "";             // details, shown with the entry and shared with the list
        public String folder = "";           // "" = not in a folder
        public String snap = "";             // what the offline database says about it, for searching; "-" = not found

        public Watch() {
        }

        public Watch(WatchKind k, String v) {
            kind = k;
            value = v.trim().toUpperCase(Locale.US);
        }

        public boolean matches(Aircraft a) {
            if (!enabled || value.length() == 0)
                return false;
            switch (kind) {
                case TAIL:
                    String v = value.replace("-", "");
                    return a.reg.toUpperCase(Locale.US).replace("-", "").equals(v)
                            || a.callsign.replace("-", "").equals(v);
                case HEX:
                    return a.hex().equals(value);
                case TYPE:
                    return a.typeCode.equalsIgnoreCase(value);
                case CALLSIGN:
                    return a.callsign.startsWith(value);
                default:
                    return (a.operator + " | " + a.listCategory + " | " + a.tags).toUpperCase(Locale.US)
                            .contains(value);
            }
        }
    }

    /** A named group of watch list entries. Entries in a folder stay on the watch list. */
    public static final class Folder {
        public String name = "";
        public char affiliation = 0;         // 0 = no colour of its own: entries keep the category's choice
        public boolean alertsOff;            // no detection, ring or approach alerts for entries in this folder

        public Folder() {
        }

        public Folder(String n) {
            name = n.trim();
        }
    }

    public final List<Folder> folders = new ArrayList<Folder>();
    public long snapStamp;      // database file time the snapshots in the watch list were taken from

    public Folder folder(String name) {
        if (name == null || name.length() == 0)
            return null;
        for (Folder f : folders)
            if (f.name.equalsIgnoreCase(name))
                return f;
        return null;
    }

    /** The folder with this name, made if it is not there yet. Null for "". */
    public Folder folderOrNew(String name) {
        name = name == null ? "" : name.trim();
        if (name.length() == 0)
            return null;
        if (name.length() > 40)
            name = name.substring(0, 40);
        Folder f = folder(name);
        if (f == null) {
            f = new Folder(name);
            folders.add(f);
        }
        return f;
    }

    /** The symbol colour an entry gets: its own, else its folder's, else 0 (the category's). */
    public char watchAffiliation(Watch w) {
        if (w == null)
            return 0;
        if (w.affiliation != 0)
            return w.affiliation;
        Folder f = folder(w.folder);
        return f == null ? 0 : f.affiliation;
    }

    /** True when the entry is in a folder whose alerts are switched off. */
    public boolean muted(Watch w) {
        Folder f = w == null ? null : folder(w.folder);
        return f != null && f.alertsOff;
    }

    // sources
    public boolean running = true;
    public boolean online;                    // off until the user agrees to the warning
    public boolean onlineAccepted, onlineNoWarn;
    public boolean routeAccepted, routeNoWarn;
    public boolean dbNoWarn, updateNoWarn;    // "do not show again" for the database download and update check warnings
    public String provider = "AUTO";          // AUTO, FI, LOL
    public int pollSec = 5;
    public int queryNm = 50;
    public String local = "OFF";              // OFF, USB, RTLTCP, BEAST, AVR, SBS, JSON, GDL90
    public String host = "127.0.0.1";
    public int port = 1234;
    public String jsonUrl = "";
    public int ppm;                           // frequency correction for the USB dongle, parts per million
    public boolean rtlAgc;                    // the RTL2832 digital AGC; off is better for ADS-B
    public boolean keepAwake = true;          // hold a CPU wake lock while tracking
    public boolean backgroundAsked;           // the background-running advice has been shown once
    public boolean keepPromptOff;             // "do not show again" for the background-running advice
    public double gainDb = -1;                // -1 = tuner automatic
    public boolean routeLookup = false;
    // centre
    public String centerMode = "SELF";        // SELF, MAP, FIXED
    public double fixedLat = Double.NaN, fixedLon = Double.NaN;
    // display
    public String units = "NM";               // NM, MI, KM
    public boolean showRings = true;
    public boolean trailsAll = true;          // false: only watched, approaching and selected aircraft
    public boolean followAuto = true;         // follow aircraft that raised an approach alert beyond the range
    public boolean followToDestination;       // stop following at the destination, not at the distance limit
    public int followMaxNm = 100;             // how far beyond the detection range to keep following
    public int sortBy = 0;                    // Aircraft list order: 0 nearest, 1 highest, 2 lowest, 3 fastest
    public int highlightSize = 1;             // Show on map ring size: 0 small, 1 medium, 2 large, 3 extra large
    public int lostMode = 3;                  // lost aircraft stay on the map: 0 off, 1 watched, 2 approach alerts, 3 both, 4 all
    public int lostMinutes = 30;              // how long they stay (minutes); 0 until cleared
    public int standoffBasis = 0;             // 0 alerts use the aircraft itself, 1 its stand-off distance (needs an add-on)
    public boolean respectDnd = true;         // alert vibration and tones follow the phone's do-not-disturb mode
    public int ringOpacity = 100;             // ring line opacity in percent (10..100)
    public int approachInfo = 2;              // ETA and distance on approach lines: 0 off, 1 zoomed in only, 2 always
    public int approachHoldMin = 10;          // how long an alerted approach line stays; 0: only while predicted
    public boolean showTrails = true;
    public boolean groundAircraft = false;
    public int altMinFt;                      // show only aircraft at or above this altitude; 0 = no limit
    public int altMaxFt;                      // show only aircraft at or below this altitude; 0 = no limit
    // quiet hours: alerts are still listed but make no sound or vibration
    public boolean quietEnabled;
    public int quietStartMin = 22 * 60, quietEndMin = 7 * 60;
    public boolean quietEmergency = true;     // emergency squawks still sound during quiet hours
    // receiver health and range plot
    public String rxMode = "PHONE";           // PHONE: the receiver is where the phone is; FIXED: rxLat/rxLon
    public double rxLat = Double.NaN, rxLon = Double.NaN;
    public int antennaM = 3;                  // antenna height above the ground, metres
    public boolean plotShow;
    public int plotBand = -1;                 // -1 all altitudes, else an altitude band of RangePlot
    public boolean plotBandOnly;              // only that band instead of everything up to it
    public boolean plotTerrain = true;        // compare with what the terrain allows
    public int plotOpacity = 40;              // fill opacity in percent (10..100)
    public int plotFadeDays;                  // forget records older than this; 0 = keep
    public boolean recording;                 // save positions to a file for replay
    // alerts
    public boolean muted;
    public boolean notifications = true;
    public boolean approachEnabled = true;
    public double approachRadiusM = 3 * Geo.NM;
    public int approachHorizonSec = 300;
    public Pattern approachPattern = new Pattern(3, 150, 150, false);
    public boolean emergencyEnabled = true;
    public Pattern emergencyPattern = new Pattern(6, 600, 200, true);
    public Pattern detectPattern = new Pattern(2, 300, 200, true);

    public final Map<Category, Rule> rules = new EnumMap<Category, Rule>(Category.class);
    public final List<Ring> rings = new ArrayList<Ring>();
    public final List<Watch> watches = new ArrayList<Watch>();

    public static Config defaults() {
        Config c = new Config();
        c.defaultRules();
        c.rings.add(new Ring("Inner", 2, 0xFFF44336, new Pattern(4, 500, 150, true)));
        c.rings.add(new Ring("Middle", 5, 0xFFFF9800, new Pattern(2, 500, 250, false)));
        c.rings.add(new Ring("Outer", 10, 0xFFFFEB3B, new Pattern(1, 300, 200, false)));
        return c;
    }

    private void defaultRules() {
        for (Category k : Category.values()) {
            Rule r = new Rule();
            r.affiliation = k.defaultAffiliation;
            r.ringAlert = k.defaultRingAlert;
            r.approachAlert = k.defaultRingAlert;
            rules.put(k, r);
        }
    }

    public Rule rule(Category c) {
        return rules.get(c);
    }

    public Watch match(Aircraft a) {
        if (watches.isEmpty())
            return null;
        // worked out once per aircraft, not once per entry: the list can hold thousands
        String reg = a.reg.toUpperCase(Locale.US).replace("-", "");
        String call = a.callsign.replace("-", "");
        String hex = a.hex();
        String ops = null;
        for (Watch w : watches) {
            if (!w.enabled || w.value.length() == 0)
                continue;
            boolean hit;
            switch (w.kind) {
                case TAIL:
                    String v = w.value.replace("-", "");
                    hit = reg.equals(v) || call.equals(v);
                    break;
                case HEX:
                    hit = hex.equals(w.value);
                    break;
                case TYPE:
                    hit = a.typeCode.equalsIgnoreCase(w.value);
                    break;
                case CALLSIGN:
                    hit = a.callsign.startsWith(w.value);
                    break;
                default:
                    if (ops == null)
                        ops = (a.operator + " | " + a.listCategory + " | " + a.tags).toUpperCase(Locale.US);
                    hit = ops.contains(w.value);
            }
            if (hit)
                return w;
        }
        return null;
    }

    public void sortRings() {
        Collections.sort(rings, new Comparator<Ring>() {
            @Override
            public int compare(Ring a, Ring b) {
                return Double.compare(a.radiusM, b.radiusM);
            }
        });
    }

    public double unitMeters() {
        return "KM".equals(units) ? 1000 : "MI".equals(units) ? 1609.344 : Geo.NM;
    }

    public String distance(double m) {
        return String.format(Locale.US, "%.1f %s", m / unitMeters(), units.toLowerCase(Locale.US));
    }

    public String toJson() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("running", running);
        m.put("online", online);
        m.put("onlineAccepted", onlineAccepted);
        m.put("onlineNoWarn", onlineNoWarn);
        m.put("routeAccepted", routeAccepted);
        m.put("routeNoWarn", routeNoWarn);
        m.put("dbNoWarn", dbNoWarn);
        m.put("updateNoWarn", updateNoWarn);
        m.put("provider", provider);
        m.put("pollSec", pollSec);
        m.put("queryNm", queryNm);
        m.put("local", local);
        m.put("host", host);
        m.put("port", port);
        m.put("jsonUrl", jsonUrl);
        m.put("gainDb", gainDb);
        m.put("ppm", ppm);
        m.put("rtlAgc", rtlAgc);
        m.put("keepAwake", keepAwake);
        m.put("keepPromptOff", keepPromptOff);
        m.put("backgroundAsked", backgroundAsked);
        m.put("routeLookup", routeLookup);
        m.put("centerMode", centerMode);
        if (!Double.isNaN(fixedLat) && !Double.isNaN(fixedLon)) {
            m.put("fixedLat", fixedLat);
            m.put("fixedLon", fixedLon);
        }
        m.put("units", units);
        m.put("showRings", showRings);
        m.put("showTrails", showTrails);
        m.put("approachHoldMin", approachHoldMin);
        m.put("approachInfo", approachInfo);
        m.put("respectDnd", respectDnd);
        m.put("standoffBasis", standoffBasis);
        m.put("highlightSize", highlightSize);
        m.put("sortBy", sortBy);
        m.put("lostMode", lostMode);
        m.put("lostMinutes", lostMinutes);
        m.put("ringOpacity", ringOpacity);
        m.put("followAuto", followAuto);
        m.put("followToDestination", followToDestination);
        m.put("followMaxNm", followMaxNm);
        m.put("trailsAll", trailsAll);
        m.put("groundAircraft", groundAircraft);
        m.put("altMinFt", altMinFt);
        m.put("altMaxFt", altMaxFt);
        m.put("quietEnabled", quietEnabled);
        m.put("quietStartMin", quietStartMin);
        m.put("quietEndMin", quietEndMin);
        m.put("quietEmergency", quietEmergency);
        m.put("rxMode", rxMode);
        if (!Double.isNaN(rxLat) && !Double.isNaN(rxLon)) {
            m.put("rxLat", rxLat);
            m.put("rxLon", rxLon);
        }
        m.put("antennaM", antennaM);
        m.put("plotShow", plotShow);
        m.put("plotBand", plotBand);
        m.put("plotBandOnly", plotBandOnly);
        m.put("plotTerrain", plotTerrain);
        m.put("plotOpacity", plotOpacity);
        m.put("plotFadeDays", plotFadeDays);
        m.put("recording", recording);
        m.put("muted", muted);
        m.put("notifications", notifications);
        m.put("approachEnabled", approachEnabled);
        m.put("approachRadiusM", approachRadiusM);
        m.put("approachHorizonSec", approachHorizonSec);
        m.put("approachPattern", approachPattern.json());
        m.put("emergencyEnabled", emergencyEnabled);
        m.put("emergencyPattern", emergencyPattern.json());
        m.put("detectPattern", detectPattern.json());
        Map<String, Object> rs = new LinkedHashMap<String, Object>();
        for (Map.Entry<Category, Rule> e : rules.entrySet()) {
            Rule r = e.getValue();
            Map<String, Object> o = new LinkedHashMap<String, Object>();
            o.put("show", r.show);
            o.put("aff", String.valueOf(r.affiliation));
            o.put("ring", r.ringAlert);
            o.put("detect", r.detectAlert);
            o.put("approach", r.approachAlert);
            rs.put(e.getKey().name(), o);
        }
        m.put("rules", rs);
        List<Object> gl = new ArrayList<Object>();
        for (Ring r : rings) {
            Map<String, Object> o = new LinkedHashMap<String, Object>();
            o.put("name", r.name);
            o.put("radiusM", r.radiusM);
            o.put("maxAltFt", r.maxAltFt);
            o.put("enabled", r.enabled);
            o.put("watchOnly", r.watchOnly);
            o.put("exit", r.exitAlert);
            List<Object> only = new ArrayList<Object>();
            for (Category c : r.only)
                only.add(c.name());
            o.put("only", only);
            o.put("pattern", r.pattern.json());
            o.put("color", r.color);
            o.put("cooldown", r.cooldownSec);
            gl.add(o);
        }
        m.put("rings", gl);
        List<Object> wl = new ArrayList<Object>();
        for (Watch w : watches) {
            Map<String, Object> o = new LinkedHashMap<String, Object>();
            o.put("kind", w.kind.name());
            o.put("value", w.value);
            o.put("aff", w.affiliation == 0 ? "" : String.valueOf(w.affiliation));
            o.put("detect", w.detectAlert);
            o.put("enabled", w.enabled);
            if (w.note.length() > 0)
                o.put("note", w.note);
            if (w.folder.length() > 0)
                o.put("folder", w.folder);
            if (w.snap.length() > 0)
                o.put("snap", w.snap);
            wl.add(o);
        }
        m.put("watches", wl);
        List<Object> fl = new ArrayList<Object>();
        for (Folder f : folders) {
            Map<String, Object> o = new LinkedHashMap<String, Object>();
            o.put("name", f.name);
            o.put("aff", f.affiliation == 0 ? "" : String.valueOf(f.affiliation));
            o.put("alertsOff", f.alertsOff);
            fl.add(o);
        }
        m.put("folders", fl);
        m.put("snapStamp", snapStamp);
        return Json.write(m);
    }

    public static Config fromJson(String text) {
        Config c = new Config();
        c.defaultRules();
        Map<?, ?> m = (Map<?, ?>) Json.parse(text);
        c.running = Json.bool(m, "running", c.running);
        c.onlineAccepted = Json.bool(m, "onlineAccepted", false);
        c.onlineNoWarn = Json.bool(m, "onlineNoWarn", false);
        c.routeAccepted = Json.bool(m, "routeAccepted", false);
        c.routeNoWarn = Json.bool(m, "routeNoWarn", false);
        c.dbNoWarn = Json.bool(m, "dbNoWarn", false);
        c.updateNoWarn = Json.bool(m, "updateNoWarn", false);
        // nothing is sent out without a recorded agreement, including settings saved by older versions
        c.online = c.onlineAccepted && Json.bool(m, "online", false);
        c.provider = Json.str(m, "provider", c.provider);
        c.pollSec = clamp((int) Json.num(m, "pollSec", c.pollSec), 2, 300);
        c.queryNm = clamp((int) Json.num(m, "queryNm", c.queryNm), 1, 250);
        c.local = Json.str(m, "local", c.local);
        c.host = Json.str(m, "host", c.host);
        c.port = clamp((int) Json.num(m, "port", c.port), 1, 65535);
        c.jsonUrl = Json.str(m, "jsonUrl", c.jsonUrl);
        c.gainDb = Json.num(m, "gainDb", c.gainDb);
        c.ppm = clamp((int) Json.num(m, "ppm", c.ppm), -300, 300);
        c.rtlAgc = Json.bool(m, "rtlAgc", c.rtlAgc);
        c.keepAwake = Json.bool(m, "keepAwake", c.keepAwake);
        c.keepPromptOff = Json.bool(m, "keepPromptOff", c.keepPromptOff);
        c.backgroundAsked = Json.bool(m, "backgroundAsked", c.backgroundAsked);
        c.routeLookup = c.routeAccepted && Json.bool(m, "routeLookup", false);
        c.centerMode = Json.str(m, "centerMode", c.centerMode);
        c.fixedLat = Json.num(m, "fixedLat", Double.NaN);
        c.fixedLon = Json.num(m, "fixedLon", Double.NaN);
        c.units = Json.str(m, "units", c.units);
        c.showRings = Json.bool(m, "showRings", c.showRings);
        c.showTrails = Json.bool(m, "showTrails", c.showTrails);
        c.followAuto = Json.bool(m, "followAuto", c.followAuto);
        c.followToDestination = Json.bool(m, "followToDestination", c.followToDestination);
        c.followMaxNm = clamp((int) Json.num(m, "followMaxNm", c.followMaxNm), 10, 500);
        c.respectDnd = Json.bool(m, "respectDnd", c.respectDnd);
        c.highlightSize = clamp((int) Json.num(m, "highlightSize", 1), 0, 3);
        c.sortBy = clamp((int) Json.num(m, "sortBy", 0), 0, 3);
        c.lostMode = clamp((int) Json.num(m, "lostMode", c.lostMode), 0, 4);
        c.lostMinutes = clamp((int) Json.num(m, "lostMinutes", c.lostMinutes), 0, 1440);
        c.standoffBasis = clamp((int) Json.num(m, "standoffBasis", 0), 0, 1);
        c.ringOpacity = clamp((int) Json.num(m, "ringOpacity", c.ringOpacity), 10, 100);
        c.approachInfo = clamp((int) Json.num(m, "approachInfo", c.approachInfo), 0, 2);
        c.approachHoldMin = clamp((int) Json.num(m, "approachHoldMin", c.approachHoldMin), 0, 240);
        c.trailsAll = Json.bool(m, "trailsAll", c.trailsAll);
        c.groundAircraft = Json.bool(m, "groundAircraft", c.groundAircraft);
        c.altMinFt = clamp((int) Json.num(m, "altMinFt", 0), 0, 100000);
        c.altMaxFt = clamp((int) Json.num(m, "altMaxFt", 0), 0, 100000);
        c.quietEnabled = Json.bool(m, "quietEnabled", false);
        c.quietStartMin = clamp((int) Json.num(m, "quietStartMin", c.quietStartMin), 0, 1439);
        c.quietEndMin = clamp((int) Json.num(m, "quietEndMin", c.quietEndMin), 0, 1439);
        c.quietEmergency = Json.bool(m, "quietEmergency", true);
        c.rxMode = "FIXED".equals(Json.str(m, "rxMode", "PHONE")) ? "FIXED" : "PHONE";
        c.rxLat = Json.num(m, "rxLat", Double.NaN);
        c.rxLon = Json.num(m, "rxLon", Double.NaN);
        c.antennaM = clamp((int) Json.num(m, "antennaM", c.antennaM), 0, 500);
        c.plotShow = Json.bool(m, "plotShow", false);
        c.plotBand = clamp((int) Json.num(m, "plotBand", -1), -1, RangePlot.BANDS - 1);
        c.plotBandOnly = Json.bool(m, "plotBandOnly", false);
        c.plotTerrain = Json.bool(m, "plotTerrain", true);
        c.plotOpacity = clamp((int) Json.num(m, "plotOpacity", c.plotOpacity), 10, 100);
        c.plotFadeDays = clamp((int) Json.num(m, "plotFadeDays", 0), 0, 365);
        c.recording = Json.bool(m, "recording", false);
        c.muted = Json.bool(m, "muted", c.muted);
        c.notifications = Json.bool(m, "notifications", c.notifications);
        c.approachEnabled = Json.bool(m, "approachEnabled", c.approachEnabled);
        c.approachRadiusM = Json.num(m, "approachRadiusM", c.approachRadiusM);
        c.approachHorizonSec = clamp((int) Json.num(m, "approachHorizonSec", c.approachHorizonSec), 30, 1800);
        c.approachPattern = Pattern.from(m.get("approachPattern"), c.approachPattern);
        c.emergencyEnabled = Json.bool(m, "emergencyEnabled", c.emergencyEnabled);
        c.emergencyPattern = Pattern.from(m.get("emergencyPattern"), c.emergencyPattern);
        c.detectPattern = Pattern.from(m.get("detectPattern"), c.detectPattern);
        Object rs = m.get("rules");
        if (rs instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) rs).entrySet()) {
                Category k = Category.byName(String.valueOf(e.getKey()), null);
                if (k == null || !(e.getValue() instanceof Map))
                    continue;
                Map<?, ?> o = (Map<?, ?>) e.getValue();
                Rule r = c.rules.get(k);
                r.show = Json.bool(o, "show", r.show);
                String a = Json.str(o, "aff", "");
                if (a.length() == 1)
                    r.affiliation = a.charAt(0);
                r.ringAlert = Json.bool(o, "ring", r.ringAlert);
                r.detectAlert = Json.bool(o, "detect", r.detectAlert);
                r.approachAlert = Json.bool(o, "approach", r.approachAlert);
            }
        }
        if (m.get("rings") instanceof List) {
            for (Object x : (List<?>) m.get("rings")) {
                Map<?, ?> o = (Map<?, ?>) x;
                Ring r = new Ring();
                r.name = Json.str(o, "name", r.name);
                r.radiusM = Json.num(o, "radiusM", r.radiusM);
                r.maxAltFt = (int) Json.num(o, "maxAltFt", 0);
                r.enabled = Json.bool(o, "enabled", true);
                r.watchOnly = Json.bool(o, "watchOnly", false);
                r.exitAlert = Json.bool(o, "exit", false);
                if (o.get("only") instanceof List)
                    for (Object n : (List<?>) o.get("only")) {
                        Category k = Category.byName(String.valueOf(n), null);
                        if (k != null)
                            r.only.add(k);
                    }
                r.pattern = Pattern.from(o.get("pattern"), r.pattern);
                r.color = (int) Json.num(o, "color", r.color);
                r.cooldownSec = clamp((int) Json.num(o, "cooldown", 0), 0, 3600);
                c.rings.add(r);
            }
        }
        if (m.get("watches") instanceof List) {
            for (Object x : (List<?>) m.get("watches")) {
                Map<?, ?> o = (Map<?, ?>) x;
                Watch w = new Watch();
                for (WatchKind k : WatchKind.values())
                    if (k.name().equals(o.get("kind")))
                        w.kind = k;
                w.value = Json.str(o, "value", "");
                String a = Json.str(o, "aff", "");
                w.affiliation = a.length() == 1 ? a.charAt(0) : 0;
                w.detectAlert = Json.bool(o, "detect", true);
                w.enabled = Json.bool(o, "enabled", true);
                w.note = Json.str(o, "note", "");
                w.folder = Json.str(o, "folder", "").trim();
                w.snap = Json.str(o, "snap", "");
                c.watches.add(w);
            }
        }
        Object ss = m.get("snapStamp");
        c.snapStamp = ss instanceof Number ? ((Number) ss).longValue() : 0;
        if (m.get("folders") instanceof List) {
            for (Object x : (List<?>) m.get("folders")) {
                if (!(x instanceof Map))
                    continue;
                Map<?, ?> o = (Map<?, ?>) x;
                String name = Json.str(o, "name", "").trim();
                if (name.length() == 0 || c.folder(name) != null)
                    continue;
                Folder f = new Folder(name);
                String a = Json.str(o, "aff", "");
                f.affiliation = a.length() == 1 && "fhnu".indexOf(a.charAt(0)) >= 0 ? a.charAt(0) : 0;
                f.alertsOff = Json.bool(o, "alertsOff", false);
                c.folders.add(f);
            }
        }
        for (Watch w : c.watches)
            if (w.folder.length() > 0)
                c.folderOrNew(w.folder);
        c.sortRings();
        return c;
    }

    static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
