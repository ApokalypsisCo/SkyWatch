package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Watchlist entries, with their notes and folders, as a small file that can be sent to teammates and
 * imported on their device. Files made by older versions (no folders, no notes) still import.
 */
public final class WatchShare {
    public static final int MAX = 2000;

    private WatchShare() {
    }

    /** A parsed file: the entries and the folders they use. */
    public static final class Parsed {
        public final List<Config.Watch> entries = new ArrayList<Config.Watch>();
        public final List<Config.Folder> folders = new ArrayList<Config.Folder>();
        public int skipped;          // entries that could not be used
        public String why = "";      // the first reason, for the person importing
    }

    /** What an import did. */
    public static final class Result {
        public int added, updated, skipped;
        public String why = "";

        public String text() {
            String s = "Added " + added + (updated > 0 ? ", updated " + updated : "");
            if (skipped > 0)
                s += ", skipped " + skipped + (why.length() > 0 ? " (" + why + ")" : "");
            return s;
        }
    }

    private static void skip(Parsed p, String why) {
        p.skipped++;
        if (p.why.length() == 0)
            p.why = why;
    }

    /** Everything, no folders and no notes left out. */
    public static String export(List<Config.Watch> list, List<Config.Folder> folders) {
        return export(list, folders, null);
    }

    /**
     * Only the entries in the chosen folders when "only" is given; "" stands for entries that are not in a
     * folder. Folder names are compared without regard to case.
     */
    public static String export(List<Config.Watch> list, List<Config.Folder> folders, Set<String> only) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("skywatch", "watchlist");
        List<Object> l = new ArrayList<Object>();
        List<String> used = new ArrayList<String>();
        for (Config.Watch w : list) {
            if (only != null && !contains(only, w.folder))
                continue;
            Map<String, Object> o = new LinkedHashMap<String, Object>();
            o.put("kind", w.kind.name());
            o.put("value", w.value);
            o.put("aff", w.affiliation == 0 ? "" : String.valueOf(w.affiliation));
            o.put("detect", w.detectAlert);
            if (w.note.length() > 0)
                o.put("note", w.note);
            if (w.folder.length() > 0) {
                o.put("folder", w.folder);
                if (!contains(used, w.folder))
                    used.add(w.folder);
            }
            l.add(o);
        }
        if (folders != null && !used.isEmpty()) {
            List<Object> fl = new ArrayList<Object>();
            for (Config.Folder f : folders) {
                if (!contains(used, f.name))
                    continue;
                Map<String, Object> o = new LinkedHashMap<String, Object>();
                o.put("name", f.name);
                o.put("aff", f.affiliation == 0 ? "" : String.valueOf(f.affiliation));
                fl.add(o);       // whether its alerts are off is the receiver's own choice, so it is not sent
            }
            m.put("folders", fl);
        }
        m.put("entries", l);
        return Json.write(m);
    }

    private static boolean contains(Iterable<String> set, String name) {
        for (String s : set)
            if (s.equalsIgnoreCase(name))
                return true;
        return false;
    }

    /** Parses a file made by export(); returns null if it is not a SkyWatch watchlist. */
    public static Parsed parseAll(String text) {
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
        Parsed out = new Parsed();
        Object fs = ((Map<?, ?>) root).get("folders");
        if (fs instanceof List)
            for (Object x : (List<?>) fs) {
                if (!(x instanceof Map))
                    continue;
                Map<?, ?> o = (Map<?, ?>) x;
                String name = clip(Json.str(o, "name", ""), 40);
                if (name.length() == 0 || find(out.folders, name) != null)
                    continue;
                Config.Folder f = new Config.Folder(name);
                f.affiliation = aff(Json.str(o, "aff", ""));
                out.folders.add(f);
            }
        for (Object x : (List<?>) es) {
            if (!(x instanceof Map)) {
                skip(out, "an entry is not an object");
                continue;
            }
            if (out.entries.size() >= MAX) {
                skip(out, "more than " + MAX + " entries");
                continue;
            }
            Map<?, ?> o = (Map<?, ?>) x;
            Config.Watch w = new Config.Watch();
            boolean known = false;
            for (Config.WatchKind k : Config.WatchKind.values())
                if (k.name().equals(o.get("kind"))) {
                    w.kind = k;
                    known = true;
                }
            if (!known) {
                skip(out, "unknown kind " + o.get("kind"));
                continue;
            }
            w.value = Json.str(o, "value", "").trim().toUpperCase(java.util.Locale.US);
            if (w.value.length() == 0 || w.value.length() > 60) {
                skip(out, w.value.length() == 0 ? "empty value" : "value longer than 60 characters");
                continue;
            }
            w.affiliation = aff(Json.str(o, "aff", ""));
            w.detectAlert = Json.bool(o, "detect", true);
            w.note = clip(Json.str(o, "note", ""), 500);
            w.folder = clip(Json.str(o, "folder", ""), 40);
            if (w.folder.length() > 0 && find(out.folders, w.folder) == null)
                out.folders.add(new Config.Folder(w.folder));
            out.entries.add(w);
        }
        return out;
    }

    /** The entries only, for callers that do not care about folders. */
    public static List<Config.Watch> parse(String text) {
        Parsed p = parseAll(text);
        return p == null ? null : p.entries;
    }

    private static char aff(String a) {
        return a.length() == 1 && "fhnu".indexOf(a.charAt(0)) >= 0 ? a.charAt(0) : 0;
    }

    private static String clip(String s, int max) {
        s = s.trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static Config.Folder find(List<Config.Folder> l, String name) {
        for (Config.Folder f : l)
            if (f.name.equalsIgnoreCase(name))
                return f;
        return null;
    }

    private static Config.Watch have(Config cfg, Config.Watch w) {
        for (Config.Watch e : cfg.watches)
            if (e.kind == w.kind && e.value.equals(w.value))
                return e;
        return null;
    }

    private static void folders(Config cfg, Parsed add) {
        for (Config.Folder f : add.folders)
            if (cfg.folder(f.name) == null) {
                Config.Folder n = cfg.folderOrNew(f.name);
                if (n != null)
                    n.affiliation = f.affiliation;
            }
    }

    /**
     * Adds entries that are not already in the list; an entry that is there stays exactly as it is, except
     * that it gets the incoming note if it had none. New entries go into the folder of the same name, which
     * is made if needed; folders arrive with their colour but with alerts on.
     */
    public static Result merge(Config cfg, Parsed add) {
        return apply(cfg, add, false);
    }

    /**
     * Like merge, but an entry that is already there also takes what the incoming one says: its folder, note,
     * symbol and detection alert. Blank incoming notes, folders and symbols never erase yours.
     */
    public static Result mergeUpdate(Config cfg, Parsed add) {
        return apply(cfg, add, true);
    }

    private static Result apply(Config cfg, Parsed add, boolean update) {
        Result r = new Result();
        r.skipped = add.skipped;
        r.why = add.why;
        folders(cfg, add);
        for (Config.Watch w : add.entries) {
            Config.Watch e = have(cfg, w);
            if (e != null) {
                boolean changed = false;
                if (e.note.length() == 0 && w.note.length() > 0) {
                    e.note = w.note;
                    changed = true;
                }
                if (update) {
                    if (w.note.length() > 0 && !w.note.equals(e.note)) {
                        e.note = w.note;
                        changed = true;
                    }
                    if (w.folder.length() > 0 && !w.folder.equalsIgnoreCase(e.folder)) {
                        Config.Folder f = cfg.folderOrNew(w.folder);
                        e.folder = f == null ? "" : f.name;
                        changed = true;
                    }
                    if (w.affiliation != 0 && w.affiliation != e.affiliation) {
                        e.affiliation = w.affiliation;
                        changed = true;
                    }
                    if (w.detectAlert != e.detectAlert) {
                        e.detectAlert = w.detectAlert;
                        changed = true;
                    }
                }
                if (changed && update)
                    r.updated++;
            } else if (cfg.watches.size() < MAX) {
                if (w.folder.length() > 0) {
                    Config.Folder f = cfg.folderOrNew(w.folder);
                    w.folder = f == null ? "" : f.name;
                }
                cfg.watches.add(w);
                r.added++;
            } else {
                r.skipped++;
                if (r.why.length() == 0)
                    r.why = "list is full";
            }
        }
        return r;
    }

    /** Older entry point, without folders. */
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
