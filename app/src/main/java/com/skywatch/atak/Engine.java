package com.skywatch.atak;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.coremap.filesystem.FileSystemUtils;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.skywatch.atak.core.Aircraft;
import com.skywatch.atak.core.AircraftDb;
import com.skywatch.atak.core.AlertEngine;
import com.skywatch.atak.core.Category;
import com.skywatch.atak.core.Classifier;
import com.skywatch.atak.core.Config;
import com.skywatch.atak.core.Geo;
import com.skywatch.atak.core.Json;
import com.skywatch.atak.core.Predictor;
import com.skywatch.atak.core.Store;
import com.skywatch.atak.core.TypeTable;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/** Owns settings, data sources, the database and the once-a-second update cycle. */
public final class Engine {
    private static final String TAG = "SkyWatch";
    private static final String DB_URL = "https://raw.githubusercontent.com/wiedehopf/tar1090-db/csv/aircraft.csv.gz";
    private static final String LIST_URL = "https://raw.githubusercontent.com/sdr-enthusiasts/plane-alert-db/main/plane-alert-db.csv";
    private static final String BUNDLED_STAMP = "bundled-2026-12-04";

    /** One row of the aircraft list. */
    static final class View {
        Aircraft a;
        Category category;
        Config.Watch watch;
        char affiliation;
        String cotType;
        double lat = Double.NaN, lon = Double.NaN;
        double distance = Double.NaN, bearing = Double.NaN;
        Predictor.Result prediction;
        String routeNote;
        double reachM;      // stand-off distance reported by an add-on and used for alerts, else 0
        boolean lost;       // no longer received: shown at its last known position
        long lostAt;
    }

    interface Listener {
        void onTick();

        /** A SkyWatch package arrived through ATAK and has been copied to the import folder. */
        void onPackage(File f);
    }

    final MapView mapView;
    final Context pluginContext;
    final Config config;
    final TypeTable types = new TypeTable();
    final Store store = new Store();
    final com.skywatch.atak.core.LostTracker lostTracker = new com.skywatch.atak.core.LostTracker();
    final LinkedList<AlertEngine.Event> log = new LinkedList<AlertEngine.Event>();
    List<View> views = new ArrayList<View>();
    AlertEngine.Center center;
    volatile String dbStatus = "loading database";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AlertEngine alerts = new AlertEngine();

    // ---- add-on interface (see README): other plugins report extra reach per aircraft by broadcast
    static final String ACTION_STANDOFF = "com.skywatch.atak.STANDOFF";
    static final String ACTION_AIRCRAFT = "com.skywatch.atak.AIRCRAFT";
    final com.skywatch.atak.core.Extensions extensions = new com.skywatch.atak.core.Extensions();
    private volatile long addonSeen;
    private volatile int addonCount;
    final Alerter alerter;
    private final MapLayer layer;
    final Receiver receiver;
    private final File dir;
    final TypePhotos photos;
    final KeepAlive keepAlive;
    private AircraftDb db;
    private Sources.Online online;
    private Sources.Worker local;
    private Sources.Routes routes;
    private volatile double[] query;
    private volatile boolean disposed;
    private volatile boolean dbBusy;
    private Listener listener;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (disposed)
                return;
            try {
                update();
            } catch (Throwable e) {
                // never let a mistake in one cycle end ATAK; the next cycle starts fresh
                Log.e(TAG, "update failed", e);
            }
            handler.postDelayed(this, 1000);
        }
    };

    Engine(MapView mapView, Context pluginContext) {
        this.mapView = mapView;
        this.pluginContext = pluginContext;
        dir = FileSystemUtils.getItem("tools/skywatch");
        if (!dir.exists() && !dir.mkdirs())
            Log.w(TAG, "cannot create " + dir);
        config = loadConfig();
        loadTypes();
        File pictures = new File(dir, "photos");
        if (!pictures.exists() && !pictures.mkdirs())
            Log.w(TAG, "cannot create " + pictures);
        photos = new TypePhotos(pluginContext, pictures);
        keepAlive = new KeepAlive(mapView.getContext(), dir, Sources.VERSION);
        alerter = new Alerter(mapView.getContext());
        layer = new MapLayer(mapView);
        receiver = new Receiver(this, layer, config, dir);
    }

    void start() {
        openDatabase();
        restartSources();
        handler.post(tick);
    }

    void dispose() {
        disposed = true;
        handler.removeCallbacksAndMessages(null);
        stopSources();
        alerter.dispose();
        keepAlive.close();
        receiver.close();
        layer.dispose();
        closeDb();
    }

    void setListener(Listener l) {
        listener = l;
    }

    // ------------------------------------------------------------ settings

    private Config loadConfig() {
        File f = new File(dir, "config.json");
        if (f.exists()) {
            try {
                return Config.fromJson(read(f));
            } catch (Exception e) {
                Log.e(TAG, "settings unreadable, using defaults", e);
                if (!f.renameTo(new File(dir, "config.bad.json")))
                    Log.w(TAG, "could not set the bad settings file aside");
            }
        }
        return Config.defaults();
    }

    private static String read(File f) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            copy(in, o);
            return o.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[65536];
        int n;
        while ((n = in.read(b)) > 0)
            out.write(b, 0, n);
    }

    void save() {
        config.sortRings();
        File tmp = new File(dir, "config.tmp");
        try {
            OutputStream o = new FileOutputStream(tmp);
            try {
                o.write(config.toJson().getBytes("UTF-8"));
            } finally {
                o.close();
            }
            File f = new File(dir, "config.json");
            if (!tmp.renameTo(f))
                Log.w(TAG, "could not save settings");
        } catch (IOException e) {
            Log.e(TAG, "could not save settings", e);
        }
    }

    // ------------------------------------------------------------ backup

    /** Called by ATAK's importer when a SkyWatch package arrives. Keeps a copy and tells the user; imports nothing. */
    private String lastPackage = "";
    private long lastPackageAt;

    boolean packageReceived(File f) {
        try {
            // ATAK can hand over the same package more than once; only the first one in a short while counts
            String id = f.getName() + ":" + f.length();
            long t = System.currentTimeMillis();
            if (id.equals(lastPackage) && t - lastPackageAt < 60000)
                return true;
            lastPackage = id;
            lastPackageAt = t;
            File in = new File(dir, "import");
            if (!in.isDirectory() && !in.mkdirs())
                return false;
            final File keep = new File(in, f.getName().replaceAll("[^A-Za-z0-9._-]", "_"));
            if (!keep.equals(f)) {
                java.io.InputStream i = new FileInputStream(f);
                OutputStream o = new FileOutputStream(keep);
                try {
                    copy(i, o);
                } finally {
                    o.close();
                    i.close();
                }
            }
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (disposed)
                        return;
                    if (listener != null)
                        listener.onPackage(keep);
                }
            });
            return true;
        } catch (Exception e) {
            Log.w(TAG, "could not keep a received package", e);
            return false;
        }
    }

    /** A package for other people: the watch list and/or the user's own pictures, nothing else. */
    File createShare(boolean watch, boolean pictures, java.util.Set<String> folders) throws IOException {
        File out = new File(new File(dir, "export"), "SkyWatch-share-"
                + new java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(new java.util.Date())
                + ".zip");
        com.skywatch.atak.core.SharePack.create(out, dir,
                watch ? com.skywatch.atak.core.WatchShare.export(config.watches, config.folders, folders) : null, pictures, Sources.VERSION,
                out.getName().replace(".zip", ""));
        return out;
    }

    private boolean snapBusy;

    /**
     * Fills in, in the background, what the offline database says about each tail, hex and type entry on the
     * watch list, so the list can be searched by it. Does nothing when everything is already filled in.
     */
    void snapshotsAsync() {
        final AircraftDb db = database();
        if (db == null)
            return;
        boolean need = config.snapStamp != db.stamp();
        for (Config.Watch w : config.watches)
            if (w.snap.length() == 0 && (w.kind == Config.WatchKind.TAIL || w.kind == Config.WatchKind.HEX
                    || (w.kind == Config.WatchKind.TYPE && types.all().get(w.value) != null))) {
                need = true;
                break;
            }
        if (!need)
            return;
        synchronized (this) {
            if (snapBusy)
                return;
            snapBusy = true;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    long stamp = db.stamp();
                    boolean all = config.snapStamp != stamp;
                    java.util.List<Config.Watch> todo = new java.util.ArrayList<Config.Watch>();
                    java.util.Set<String> regs = new java.util.HashSet<String>();
                    for (Config.Watch w : new java.util.ArrayList<Config.Watch>(config.watches)) {
                        if (w.kind == Config.WatchKind.TYPE) {
                            TypeTable.Info t = types.all().get(w.value);
                            w.snap = t == null ? "" : t.name + " " + t.role;
                        } else if (w.kind == Config.WatchKind.HEX) {
                            if (all || w.snap.length() == 0)
                                todo.add(w);
                        } else if (w.kind == Config.WatchKind.TAIL) {
                            if (all || w.snap.length() == 0) {
                                todo.add(w);
                                regs.add(com.skywatch.atak.core.Words.compact(w.value));
                            }
                        }
                    }
                    java.util.Map<String, AircraftDb.Record> found = regs.isEmpty()
                            ? new java.util.HashMap<String, AircraftDb.Record>() : db.byRegistration(regs);
                    for (Config.Watch w : todo) {
                        AircraftDb.Record r = null;
                        if (w.kind == Config.WatchKind.HEX) {
                            try {
                                r = db.lookup(Integer.parseInt(w.value.replace("~", ""), 16));
                            } catch (NumberFormatException ex) {
                                r = null;
                            }
                        } else
                            r = found.get(com.skywatch.atak.core.Words.compact(w.value));
                        w.snap = r == null ? "-" : snapshot(r);
                    }
                    config.snapStamp = stamp;
                    save();
                } catch (Exception ex) {
                    Log.w(TAG, "watch list snapshots failed: " + ex);
                } finally {
                    synchronized (Engine.this) {
                        snapBusy = false;
                    }
                }
            }
        }, "SkyWatch-snap").start();
    }

    private static String snapshot(AircraftDb.Record r) {
        StringBuilder b = new StringBuilder();
        String[] parts = { r.reg, new com.skywatch.atak.core.Aircraft(r.icao).hex(), r.type, r.desc, r.operator };
        for (String p : parts)
            if (p != null && p.length() > 0) {
                if (b.length() > 0)
                    b.append(" - ");
                b.append(p);
            }
        return b.toString();
    }

    int ownPhotoCount() {
        return com.skywatch.atak.core.SharePack.ownPhotos(new File(dir, "photos").getParentFile());
    }

    /** Adds a package's pictures to this phone. Slow, so not on the main thread. Returns the number added or -1. */
    int importSharePhotos(File zip) {
        return com.skywatch.atak.core.SharePack.importPhotos(zip, dir);
    }

    /** Writes settings, notes and the user's pictures into one zip in the export folder. */
    File createBackup() throws IOException {
        save();
        File out = new File(new File(dir, "export"), "SkyWatch-backup-"
                + new java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(new java.util.Date())
                + ".zip");
        com.skywatch.atak.core.Backup.create(out, dir, Sources.VERSION);
        return out;
    }

    /** Unpacks a backup's files. Slow work, so not on the main thread. Returns null or the reason it failed. */
    String restoreBackupFiles(File zip) {
        return com.skywatch.atak.core.Backup.restore(zip, dir);
    }

    /** Makes the restored settings and notes the live ones. Call on the main thread after restoreBackupFiles. */
    void applyRestored() {
        try {
            Config fresh = Config.fromJson(read(new File(dir, "config.json")));
            for (java.lang.reflect.Field f : Config.class.getFields()) {
                int m = f.getModifiers();
                if (java.lang.reflect.Modifier.isStatic(m) || java.lang.reflect.Modifier.isFinal(m))
                    continue;                   // the three collections are copied below
                try {
                    f.set(config, f.get(fresh));
                } catch (IllegalAccessException ex) {
                    Log.w(TAG, "could not restore " + f.getName());
                }
            }
            config.rules.clear();
            config.rules.putAll(fresh.rules);
            config.rings.clear();
            config.rings.addAll(fresh.rings);
            config.watches.clear();
            config.watches.addAll(fresh.watches);
            config.folders.clear();
            config.folders.addAll(fresh.folders);
        } catch (Exception ex) {
            Log.e(TAG, "restored settings unreadable", ex);
        }
        receiver.reloadNotes();
        save();
        centerChanged();
        restartSources();
    }

    private void loadTypes() {
        try {
            types.load(pluginContext.getAssets().open("types.psv"));
            File user = new File(dir, "types.psv");
            if (user.exists())
                types.load(new FileInputStream(user));
        } catch (IOException e) {
            Log.e(TAG, "type table", e);
        }
    }

    // ------------------------------------------------------------ database

    private synchronized void closeDb() {
        store.setEnricher(null);
        if (db != null) {
            try {
                db.close();
            } catch (IOException e) {
                Log.w(TAG, "close database", e);
            }
            db = null;
        }
    }

    synchronized AircraftDb database() {
        return db;
    }

    private synchronized void use(File f) throws IOException {
        AircraftDb next = new AircraftDb(f);
        closeDb();
        db = next;
        store.setEnricher(next);
        dbStatus = next.size() + " aircraft in the offline database";
        snapshotsAsync();
    }

    private interface Job {
        void run() throws Exception;
    }

    private void databaseJob(final String what, final Job job) {
        if (dbBusy) {
            dbStatus = "database is busy, try again shortly";
            return;
        }
        dbBusy = true;
        dbStatus = what;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    job.run();
                } catch (Exception e) {
                    Log.e(TAG, what, e);
                    AircraftDb d = database();
                    dbStatus = what + " failed: " + Sources.brief(e)
                            + (d == null ? "" : " (still using " + d.size() + " aircraft)");
                } finally {
                    dbBusy = false;
                }
            }
        }, "SkyWatch-db");
        t.setDaemon(true);
        t.start();
    }

    private void openDatabase() {
        databaseJob("preparing the offline database", new Job() {
            @Override
            public void run() throws Exception {
                File f = new File(dir, "aircraft.bin");
                File stampFile = new File(dir, "aircraft.stamp");
                String stamp = stampFile.exists() ? read(stampFile) : "";
                boolean keep = f.exists() && (stamp.equals(BUNDLED_STAMP) || stamp.equals("user"));
                if (!keep) {
                    File tmp = new File(dir, "aircraft.new");
                    InputStream in = new GZIPInputStream(
                            new BufferedInputStream(pluginContext.getAssets().open("aircraft.dat")));
                    try {
                        OutputStream o = new FileOutputStream(tmp);
                        try {
                            copy(in, o);
                        } finally {
                            o.close();
                        }
                    } finally {
                        in.close();
                    }
                    if (!tmp.renameTo(f))
                        throw new IOException("cannot write " + f);
                    write(stampFile, BUNDLED_STAMP);
                }
                try {
                    use(f);
                } catch (IOException e) {
                    // unpack again next time
                    if (!stampFile.delete())
                        Log.w(TAG, "cannot reset the database stamp");
                    throw e;
                }
            }
        });
    }

    private static void write(File f, String s) throws IOException {
        OutputStream o = new FileOutputStream(f);
        try {
            o.write(s.getBytes("UTF-8"));
        } finally {
            o.close();
        }
    }

    private void rebuild(File aircraft, File list) throws IOException {
        InputStream a = new BufferedInputStream(new FileInputStream(aircraft));
        InputStream l = null;
        try {
            if (aircraft.getName().endsWith(".gz"))
                a = new GZIPInputStream(a);
            if (list != null)
                l = new FileInputStream(list);
            File built = new File(dir, "aircraft.built");
            int n = AircraftDb.build(a, l, built);
            if (n < 1000)
                throw new IOException("only " + n + " records, keeping the old database");
            File f = new File(dir, "aircraft.bin");
            if (!built.renameTo(f))
                throw new IOException("cannot replace the database");
            write(new File(dir, "aircraft.stamp"), "user");
            use(f);
        } finally {
            a.close();
            if (l != null)
                l.close();
        }
    }

    private static void download(String address, File to) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            if (c.getResponseCode() != 200)
                throw new IOException("HTTP " + c.getResponseCode());
            InputStream in = c.getInputStream();
            try {
                OutputStream o = new FileOutputStream(to);
                try {
                    copy(in, o);
                } finally {
                    o.close();
                }
            } finally {
                in.close();
            }
        } finally {
            c.disconnect();
        }
    }

    void updateDatabaseOnline() {
        databaseJob("downloading the latest database (about 10 MB)", new Job() {
            @Override
            public void run() throws Exception {
                File a = new File(dir, "download.csv.gz"), l = new File(dir, "download-list.csv");
                download(DB_URL, a);
                download(LIST_URL, l);
                dbStatus = "building the database";
                rebuild(a, l);
                if (!a.delete() || !l.delete())
                    Log.w(TAG, "download files left behind");
            }
        });
    }

    static final String UPDATE_URL = "https://raw.githubusercontent.com/ApokalypsisCo/SkyWatch/main/version.json";
    static final String PROJECT_URL = "https://github.com/ApokalypsisCo/SkyWatch";
    volatile String updateStatus = "";
    volatile String updateLink = "";
    private volatile boolean updateBusy;

    /** Asks the project page which version is newest. Only runs when the user taps the button. */
    void checkForUpdate(final String installed) {
        if (updateBusy)
            return;
        updateBusy = true;
        updateStatus = "checking...";
        updateLink = "";
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(UPDATE_URL).openConnection();
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(15000);
                    c.setRequestProperty("User-Agent", "SkyWatch/" + installed);
                    if (c.getResponseCode() != 200)
                        throw new IOException("HTTP " + c.getResponseCode());
                    InputStream in = c.getInputStream();
                    java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[2048];
                    int n;
                    while ((n = in.read(buf)) > 0 && b.size() < 20000)
                        b.write(buf, 0, n);
                    in.close();
                    Object o = Json.parse(b.toString("UTF-8"));
                    if (!(o instanceof java.util.Map))
                        throw new IOException("unexpected reply");
                    java.util.Map<?, ?> m = (java.util.Map<?, ?>) o;
                    String latest = Json.str(m, "version", "");
                    if (latest.length() == 0)
                        throw new IOException("no version in reply");
                    String notes = Json.str(m, "notes", "");
                    String link = Json.str(m, "url", PROJECT_URL);
                    if (!link.startsWith("https://"))
                        link = PROJECT_URL;
                    updateLink = link;
                    if (com.skywatch.atak.core.Versions.compare(latest, installed) > 0)
                        updateStatus = "Version " + latest + " is available (you have " + installed + ")."
                                + (notes.length() == 0 ? "" : "\n" + notes);
                    else
                        updateStatus = "You have the latest version (" + installed + ").";
                } catch (Exception e) {
                    updateStatus = "Could not check: " + Sources.brief(e);
                } finally {
                    if (c != null)
                        c.disconnect();
                    updateBusy = false;
                }
            }
        }, "SkyWatch-update");
        t.setDaemon(true);
        t.start();
    }

    private volatile String manualText;

    /** The offline manual from the plugin's assets. */
    String manual() {
        String m = manualText;
        if (m == null) {
            try {
                InputStream in = pluginContext.getAssets().open("manual.txt");
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                copy(in, b);
                in.close();
                m = b.toString("UTF-8");
            } catch (IOException e) {
                m = "# Manual\nThe manual could not be loaded: " + e.getMessage();
            }
            manualText = m;
        }
        return m;
    }

    void importDatabase() {
        databaseJob("importing from tools/skywatch/import", new Job() {
            @Override
            public void run() throws Exception {
                File in = new File(dir, "import");
                if (!in.exists() && !in.mkdirs())
                    throw new IOException("cannot create " + in);
                File a = new File(in, "aircraft.csv.gz");
                if (!a.exists())
                    a = new File(in, "aircraft.csv");
                if (!a.exists())
                    throw new IOException("put aircraft.csv.gz in atak/tools/skywatch/import");
                File l = new File(in, "plane-alert-db.csv");
                rebuild(a, l.exists() ? l : null);
            }
        });
    }

    // ------------------------------------------------------------ sources

    private void stopSources() {
        if (online != null)
            online.stop();
        if (local != null)
            local.stop();
        if (routes != null)
            routes.stop();
        online = null;
        local = null;
        routes = null;
    }

    /** An aircraft that is kept on the map beyond the detection range. */
    private static final class Follow {
        final Aircraft ref;
        final boolean auto, startedOnGround;
        final long since;

        Follow(Aircraft ref, boolean auto, long since) {
            this.ref = ref;
            this.auto = auto;
            this.startedOnGround = ref.onGround;
            this.since = since;
        }
    }

    private final Map<Integer, Follow> following = new ConcurrentHashMap<Integer, Follow>();

    void follow(int icao, boolean auto) {
        Aircraft a = store.get(icao);
        if (a != null && !following.containsKey(icao))
            following.put(icao, new Follow(a, auto, System.currentTimeMillis()));
    }

    void unfollow(int icao) {
        following.remove(icao);
    }

    boolean isFollowing(int icao) {
        return following.containsKey(icao);
    }

    private int[] followed() {
        List<Integer> l = new ArrayList<Integer>(following.keySet());
        int[] r = new int[l.size()];
        for (int i = 0; i < r.length; i++)
            r[i] = l.get(i);
        return r;
    }

    /** Ends following when the limit, the destination or the ground is reached, and says so when the signal is lost. */
    private void followCheck(List<Aircraft> list, long now) {
        if (following.isEmpty() || center == null)
            return;
        Set<Integer> present = new HashSet<Integer>();
        for (Aircraft a : list)
            present.add(a.icao);
        List<AlertEngine.Event> out = new ArrayList<AlertEngine.Event>();
        double range = queryRadiusNm() * Geo.NM;
        for (Map.Entry<Integer, Follow> e : following.entrySet()) {
            Follow f = e.getValue();
            Aircraft a = f.ref;
            Category cat = Classifier.classify(a, types);
            if (!present.contains(e.getKey())) {
                following.remove(e.getKey());
                out.add(AlertEngine.follow(a, cat, "Signal lost: " + a.label(), center, config, now));
                continue;
            }
            String why = null;
            double[] p = a.positionAt(now);
            AlertEngine.Route r = route(a.icao);
            boolean toDestination = config.followToDestination && r != null;
            if (a.onGround && !f.startedOnGround)
                why = "on the ground";
            else if (p != null) {
                double d = Geo.distance(center.lat, center.lon, p[0], p[1]);
                if (toDestination && Geo.distance(p[0], p[1], r.destLat, r.destLon) < 3 * Geo.NM)
                    why = "reached its destination";
                else if (!toDestination && d > range + config.followMaxNm * Geo.NM)
                    why = "beyond the follow limit of " + config.followMaxNm + " NM";
            }
            if (why != null) {
                following.remove(e.getKey());
                out.add(AlertEngine.follow(a, cat, "Stopped following " + a.label() + ": " + why, center, config, now));
            }
        }
        if (out.isEmpty())
            return;
        for (int i = out.size() - 1; i >= 0; i--)
            log.addFirst(out.get(i));
        while (log.size() > 100)
            log.removeLast();
        alerter.setRespectDnd(config.respectDnd);
        alerter.fire(out, config.muted, config.notifications);
    }

    /** Ends every live source and clears what they delivered, for a replay of recorded positions. */
    void stopLive() {
        stopSources();
        following.clear();
        store.clear();
        lostTracker.resetTracking();
        alerts.reset();
        keepAlive.hold(false, false);
    }

    void restartSources() {
        if (receiver != null && receiver.replaying())
            return;         // a replay is running: live sources come back when it ends
        stopSources();
        following.clear();
        store.clear();
        lostTracker.resetTracking();
        alerts.reset();
        if (!config.running)
            return;
        if (config.online) {
            online = new Sources.Online(store, config, new Sources.Where() {
                @Override
                public double[] query() {
                    return query;
                }

                @Override
                public int[] follow() {
                    return followed();
                }
            });
            online.start("online");
        }
        if ("JSON".equals(config.local))
            local = new Sources.JsonUrl(store, config.jsonUrl);
        else if ("GDL90".equals(config.local))
            local = new Sources.Gdl(store, config.port);
        else if ("USB".equals(config.local))
            local = new Sources.Usb(store, config, mapView.getContext(), pluginContext);
        else if (!"OFF".equals(config.local))
            local = new Sources.Tcp(store, config);
        if (local != null)
            local.start("local");
        if (config.routeLookup) {
            routes = new Sources.Routes(store);
            routes.start("routes");
        }
        applyLocks();
    }

    /** Keeps the CPU (and Wi-Fi, for network feeds) awake only while something is being received. */
    void applyLocks() {
        boolean receiving = config.running && (config.online || !"OFF".equals(config.local));
        boolean network = config.running && (config.online
                || (!"OFF".equals(config.local) && !"USB".equals(config.local)));
        keepAlive.hold(receiving && config.keepAwake, network && config.keepAwake);
    }

    /** Starts the separate RTL-SDR driver app, which serves the dongle's samples on this phone. */
    String launchSdrDriver() {
        String args = "-a 127.0.0.1 -p " + config.port + " -s 2000000 -f 1090000000";
        if (config.gainDb >= 0)
            args += " -g " + (int) Math.round(config.gainDb * 10);
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("iqsrc://" + args));
        try {
            Context c = mapView.getContext();
            if (c instanceof android.app.Activity)
                ((android.app.Activity) c).startActivityForResult(i, 0x5C11);
            else
                c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return "Driver started. Accept the USB prompt if one appears.";
        } catch (ActivityNotFoundException e) {
            return "No SDR driver found. Install \"Rtl-sdr driver\" (marto.rtl_tcp_andro) from Play or F-Droid.";
        } catch (RuntimeException e) {
            Log.e(TAG, "driver launch", e);
            return "Could not start the driver: " + Sources.brief(e);
        }
    }

    String sourceStatus() {
        if (!config.running)
            return "Tracking is off";
        StringBuilder b = new StringBuilder();
        if (online != null)
            b.append("Online: ").append(online.status);
        if (local != null)
            b.append(b.length() > 0 ? "\n" : "").append("Local: ").append(local.describe());
        if (routes != null && !"starting".equals(routes.status))
            b.append('\n').append(routes.status);
        if (b.length() == 0)
            b.append("No data source enabled (see Setup)");
        return b.toString();
    }

    // ------------------------------------------------------------ cycle

    private AlertEngine.Center currentCenter() {
        if ("FIXED".equals(config.centerMode)) {
            if (Double.isNaN(config.fixedLat) || Double.isNaN(config.fixedLon))
                return null;
            return new AlertEngine.Center(config.fixedLat, config.fixedLon, 0, Double.NaN);
        }
        if ("MAP".equals(config.centerMode)) {
            GeoPoint p = mapView.getCenterPoint().get();
            return p == null || !p.isValid() ? null
                    : new AlertEngine.Center(p.getLatitude(), p.getLongitude(), 0, Double.NaN);
        }
        Marker self = mapView.getSelfMarker();
        if (self == null)
            return null;
        GeoPoint p = self.getPoint();
        if (p == null || !p.isValid() || (p.getLatitude() == 0 && p.getLongitude() == 0))
            return null;
        double speed = self.getTrackSpeed(), heading = self.getTrackHeading();
        if (Double.isNaN(speed) || speed < 1 || speed > 400)
            speed = 0;
        return new AlertEngine.Center(p.getLatitude(), p.getLongitude(), speed, heading);
    }

    double queryRadiusNm() {
        double nm = config.queryNm;
        for (Config.Ring r : config.rings)
            if (r.enabled)
                nm = Math.max(nm, r.radiusM / Geo.NM * 1.2);
        return Math.min(250, nm);
    }

    private void update() {
        long now = System.currentTimeMillis();
        keepAlive.heartbeat();
        receiver.feed(now);
        center = currentCenter();
        query = center == null ? null : new double[] { center.lat, center.lon, queryRadiusNm() };
        if (local instanceof Sources.Tcp && center != null)
            ((Sources.Tcp) local).reference(center.lat, center.lon);
        else if (local instanceof Sources.Usb && center != null)
            ((Sources.Usb) local).reference(center.lat, center.lon);
        // with slow online polling, aircraft must survive from one answer to the next
        long keep = online == null ? 60000 : Math.max(60000, online.intervalMs * 2 + 15000);
        List<Aircraft> list = store.snapshot(now, keep);
        receiver.tick(list, now);
        if (config.running) {
            List<AlertEngine.Event> events = alerts.evaluate(list, center, config, types,
                    routes == null ? null : routes.known,
                    config.standoffBasis == 1 ? extensions.reach(now) : null, now);
            for (int i = events.size() - 1; i >= 0; i--)
                log.addFirst(events.get(i));
            while (log.size() > 100)
                log.removeLast();
            receiver.log(events);
            alerter.setRespectDnd(config.respectDnd);
            if (quietNow() && !events.isEmpty()) {
                // quiet hours: still listed and posted, but no sound or vibration (emergencies may be allowed)
                List<AlertEngine.Event> loud = new ArrayList<AlertEngine.Event>();
                List<AlertEngine.Event> soft = new ArrayList<AlertEngine.Event>();
                for (AlertEngine.Event e : events)
                    if (e.kind == AlertEngine.Kind.EMERGENCY && config.quietEmergency)
                        loud.add(e);
                    else
                        soft.add(e);
                alerter.fire(soft, true, config.notifications);
                alerter.fire(loud, config.muted, config.notifications);
            } else {
                alerter.fire(events, config.muted, config.notifications);
            }
            for (AlertEngine.Event e : events)
                if (e.kind == AlertEngine.Kind.APPROACH)
                    lostTracker.approachAlerted(e.icao);
            if (config.approachHoldMin > 0)
                for (AlertEngine.Event e : events)
                    if (e.kind == AlertEngine.Kind.APPROACH) {
                        Aircraft a = store.get(e.icao);
                        if (a != null)
                            layer.approachAlert(e.icao, a.label(), now);
                    }
            if (config.followAuto)
                for (AlertEngine.Event e : events)
                    if (e.kind == AlertEngine.Kind.APPROACH)
                        follow(e.icao, true);
        }
        if (config.running) {
            followCheck(list, now);
        }
        List<View> next = new ArrayList<View>(list.size());
        for (Aircraft a : list) {
            View v = view(a, now);
            if (routes != null && a.hasPosition())
                routes.want(a.icao, a.callsign);
            Config.Rule rule = config.rule(v.category);
            boolean emergency = AlertEngine.emergency(a.squawk) != null;
            if (!rule.show && v.watch == null && !emergency)
                continue;
            if (a.onGround && !config.groundAircraft && v.watch == null)
                continue;
            if (v.watch == null && !emergency && !altitudeShown(a))
                continue;
            next.add(v);
        }
        Collections.sort(next, new Comparator<View>() {
            @Override
            public int compare(View x, View y) {
                int p = rank(x) - rank(y);
                if (p != 0)
                    return p;
                int by = config.sortBy;
                if (by == 1 || by == 2) {
                    // missing altitude always goes last, whichever way the list runs
                    boolean nx = Double.isNaN(x.a.altFt), ny = Double.isNaN(y.a.altFt);
                    if (nx != ny)
                        return nx ? 1 : -1;
                    if (!nx && x.a.altFt != y.a.altFt)
                        return by == 1 ? Double.compare(y.a.altFt, x.a.altFt) : Double.compare(x.a.altFt, y.a.altFt);
                } else if (by == 3) {
                    boolean nx = Double.isNaN(x.a.speedKt), ny = Double.isNaN(y.a.speedKt);
                    if (nx != ny)
                        return nx ? 1 : -1;
                    if (!nx && x.a.speedKt != y.a.speedKt)
                        return Double.compare(y.a.speedKt, x.a.speedKt);
                }
                double a = Double.isNaN(x.distance) ? 1e12 : x.distance;
                double b = Double.isNaN(y.distance) ? 1e12 : y.distance;
                return Double.compare(a, b);
            }
        });
        List<Aircraft> shown = new ArrayList<Aircraft>(next.size());
        java.util.Set<Integer> watched = new java.util.HashSet<Integer>();
        for (View v : next) {
            shown.add(v.a);
            if (v.watch != null)
                watched.add(v.a.icao);
        }
        if (config.running)
            lostTracker.update(shown, watched, config.lostMode, config.lostMinutes, now);
        else
            lostTracker.clear();
        List<View> all = new ArrayList<View>(next);
        for (com.skywatch.atak.core.LostTracker.Lost l : lostTracker.list())
            all.add(lostView(l, now));
        views = all;
        layer.update(this, all, now);
        publishAircraft(next, now);
        if (listener != null)
            listener.onTick();
    }

    /** True while quiet hours are on and the local time is inside them. */
    boolean quietNow() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        return com.skywatch.atak.core.Quiet.active(config.quietEnabled, config.quietStartMin, config.quietEndMin,
                c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE));
    }

    /** The altitude filter; aircraft that do not report an altitude are always shown. */
    private boolean altitudeShown(Aircraft a) {
        if (Double.isNaN(a.altFt))
            return true;
        if (config.altMinFt > 0 && a.altFt < config.altMinFt)
            return false;
        return config.altMaxFt <= 0 || a.altFt <= config.altMaxFt;
    }

    /** The view of an aircraft that is no longer received, at its last known position. */
    View lostView(com.skywatch.atak.core.LostTracker.Lost l, long now) {
        View v = view(l.a, now);
        v.lost = true;
        v.lostAt = l.lostAt;
        v.prediction = null;
        v.routeNote = null;
        v.reachM = 0;
        v.lat = l.a.lat;
        v.lon = l.a.lon;
        if (center != null) {
            v.distance = Geo.distance(center.lat, center.lon, v.lat, v.lon);
            v.bearing = Geo.bearing(center.lat, center.lon, v.lat, v.lon);
        }
        return v;
    }

    /** A lost aircraft by address, or null. */
    View lostView(int icao) {
        com.skywatch.atak.core.LostTracker.Lost l = lostTracker.get(icao);
        return l == null ? null : lostView(l, System.currentTimeMillis());
    }

    int lostCount() {
        return lostTracker.size();
    }

    void forgetLost(int icao) {
        lostTracker.forget(icao);
    }

    void clearLost() {
        lostTracker.clear();
    }

    /** True while an add-on has been heard from recently. */
    boolean addonActive() {
        return System.currentTimeMillis() - addonSeen < 60000;
    }

    int addonCount() {
        return addonCount;
    }

    /**
     * Handles a STANDOFF broadcast from an add-on. Extras (all optional): String[] "icao" (hex), double[] "radius_m"
     * and String[] "label", same length. A radius of 0 removes the entry. A broadcast without arrays just says hello.
     */
    void onAddon(android.content.Intent intent) {
        if (intent == null || !ACTION_STANDOFF.equals(intent.getAction()))
            return;
        long now = System.currentTimeMillis();
        addonSeen = now;
        try {
            String[] hex = intent.getStringArrayExtra("icao");
            double[] radius = intent.getDoubleArrayExtra("radius_m");
            String[] label = intent.getStringArrayExtra("label");
            if (hex == null || radius == null)
                return;
            int n = Math.min(hex.length, radius.length);
            for (int i = 0; i < n; i++) {
                if (hex[i] == null || hex[i].length() != 6)
                    continue;
                int icao = Integer.parseInt(hex[i].trim(), 16);
                extensions.set(icao, radius[i], label != null && i < label.length ? label[i] : "", now);
            }
        } catch (RuntimeException e) {
            Log.w("SkyWatch", "bad STANDOFF broadcast ignored: " + e);
        }
    }

    private long lastPublish;

    /** Sends the aircraft list to add-ons that have said hello, at most once a second. */
    private void publishAircraft(List<View> list, long now) {
        if (!addonActive() || now - lastPublish < 900)
            return;
        lastPublish = now;
        int n = Math.min(list.size(), 400);
        String[] hex = new String[n], type = new String[n], cat = new String[n], call = new String[n];
        double[] lat = new double[n], lon = new double[n], alt = new double[n], trk = new double[n], spd = new double[n];
        int k = 0;
        for (View v : list) {
            if (k >= n)
                break;
            if (Double.isNaN(v.lat))
                continue;
            hex[k] = v.a.hex();
            type[k] = v.a.typeCode;
            cat[k] = v.category.name();
            call[k] = v.a.callsign;
            lat[k] = v.lat;
            lon[k] = v.lon;
            alt[k] = v.a.altFt;
            trk[k] = v.a.track;
            spd[k] = v.a.speedKt;
            k++;
        }
        android.content.Intent i = new android.content.Intent(ACTION_AIRCRAFT);
        i.putExtra("count", k);
        i.putExtra("hex", java.util.Arrays.copyOf(hex, k));
        i.putExtra("type", java.util.Arrays.copyOf(type, k));
        i.putExtra("category", java.util.Arrays.copyOf(cat, k));
        i.putExtra("callsign", java.util.Arrays.copyOf(call, k));
        i.putExtra("lat", java.util.Arrays.copyOf(lat, k));
        i.putExtra("lon", java.util.Arrays.copyOf(lon, k));
        i.putExtra("alt_ft", java.util.Arrays.copyOf(alt, k));
        i.putExtra("track", java.util.Arrays.copyOf(trk, k));
        i.putExtra("speed_kt", java.util.Arrays.copyOf(spd, k));
        com.atakmap.android.ipc.AtakBroadcast.getInstance().sendBroadcast(i);
        addonCount = extensions.reach(now).size();
    }

    private static int rank(View v) {
        if (AlertEngine.emergency(v.a.squawk) != null)
            return 0;
        if (v.watch != null)
            return 1;
        return v.prediction != null || v.routeNote != null ? 2 : 3;
    }

    View view(Aircraft a, long now) {
        View v = new View();
        v.a = a;
        v.category = Classifier.classify(a, types);
        v.watch = config.match(a);
        char wa = config.watchAffiliation(v.watch);
        v.affiliation = wa != 0 ? wa : config.rule(v.category).affiliation;
        v.cotType = Classifier.cotType(a, v.category, v.affiliation, types);
        double[] p = a.positionAt(now);
        if (p != null) {
            v.lat = p[0];
            v.lon = p[1];
            if (center != null) {
                v.distance = Geo.distance(center.lat, center.lon, p[0], p[1]);
                v.bearing = Geo.bearing(center.lat, center.lon, p[0], p[1]);
            }
        }
        v.prediction = alerts.prediction(a.icao);
        v.routeNote = alerts.routeNote(a.icao);
        if (config.standoffBasis == 1) {
            com.skywatch.atak.core.Extensions.Entry x = extensions.get(a.icao, now);
            if (x != null)
                v.reachM = x.meters;
        }
        return v;
    }

    AlertEngine.Route route(int icao) {
        return routes == null ? null : routes.known.get(icao);
    }

    String routeLabel(int icao) {
        if (routes == null)
            return null;
        AlertEngine.Route r = routes.known.get(icao);
        return r == null ? null : r.label;
    }

    void centerChanged() {
        alerts.reset();
        save();
    }

    int approachLines() {
        return layer.heldCount();
    }

    void clearApproachLines() {
        layer.clearApproachLines();
    }

    void highlight(int icao) {
        layer.highlight(icao);
    }

    boolean isHighlighted(int icao) {
        return layer.isHighlighted(icao);
    }

    void clearHighlight() {
        layer.clearHighlight();
    }

    void select(int icao) {
        layer.selected = icao;
    }

    void share(View v) {
        layer.share(this, v);
    }

    String details(View v) {
        Aircraft a = v.a;
        StringBuilder b = new StringBuilder();
        if (v.lost)
            b.append("SIGNAL LOST at ").append(new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(new java.util.Date(v.lostAt)))
                    .append(" (").append(ago(System.currentTimeMillis() - v.lostAt))
                    .append(" ago). Showing the last known position and details.\n");
        b.append(v.category.title);
        if (v.watch != null)
            b.append("  (watchlist)");
        line(b, "Tail number", a.reg);
        line(b, "Callsign", a.callsign);
        line(b, "ICAO hex", a.hex());
        line(b, "Your note", receiver.notes.get(a.hex().replace("~", "")));
        line(b, "Type", (a.typeCode + " " + a.desc).trim());
        line(b, "Operator", a.operator);
        line(b, "Listed as", join(a.listCategory, a.tags));
        line(b, "Squawk", a.squawk + (AlertEngine.emergency(a.squawk) != null ? " " + AlertEngine.emergency(a.squawk) : ""));
        if (!Double.isNaN(a.altFt))
            line(b, "Altitude", a.onGround ? "on ground" : Math.round(a.altFt) + " ft");
        if (!Double.isNaN(a.speedKt))
            line(b, "Ground speed", Math.round(a.speedKt) + " kt");
        if (!Double.isNaN(a.track))
            line(b, "Track", Math.round(a.track) + " deg " + Geo.compass(a.track));
        if (!Double.isNaN(a.vertFpm))
            line(b, "Vertical rate", Math.round(a.vertFpm) + " ft/min");
        if (!Double.isNaN(a.selectedHeading))
            line(b, "Autopilot heading", Math.round(a.selectedHeading) + " deg");
        if (!Double.isNaN(v.distance))
            line(b, "From centre", config.distance(v.distance) + " " + Geo.compass(v.bearing));
        com.skywatch.atak.core.Extensions.Entry sx = extensions.get(a.icao, System.currentTimeMillis());
        if (sx != null)
            line(b, "Stand-off (add-on)", config.distance(sx.meters) + (sx.label.length() > 0 ? ", " + sx.label : "")
                    + (config.standoffBasis == 1 ? " (used for alerts)" : " (not used for alerts)"));
        if (v.prediction != null)
            line(b, "Approach", "inside " + config.distance(config.approachRadiusM + v.reachM) + " in "
                    + AlertEngine.clock(v.prediction.secondsToEntry) + ", closest "
                    + config.distance(v.prediction.closestMeters));
        if (following.containsKey(a.icao))
            line(b, "Following", "beyond the detection range (" + (following.get(a.icao).auto ? "after an approach alert"
                    : "by you") + ")");
        String route = routeLabel(a.icao);
        if (route != null)
            line(b, "Scheduled route", route);
        if ((a.dbFlags & 4) != 0)
            line(b, "Privacy", "uses a rotating (PIA) address");
        if ((a.dbFlags & 8) != 0)
            line(b, "Privacy", "on the FAA LADD list");
        line(b, "Source", a.source + ", " + Math.max(0, (System.currentTimeMillis() - a.posTime) / 1000) + " s ago");
        TypeTable.Info t = types.get(a.typeCode);
        b.append("\n\n--- Type reference (approximate, varies by variant) ---\n");
        b.append(t == null ? "No reference figures for " + (a.typeCode.length() == 0 ? "an unknown type" : a.typeCode)
                : t.summary());
        return b.toString();
    }

    static String ago(long ms) {
        long s = Math.max(0, ms / 1000);
        if (s < 90)
            return s + " s";
        long m = s / 60;
        return m < 120 ? m + " min" : (m / 60) + " h " + (m % 60) + " min";
    }

    private static String join(String a, String b) {
        if (a.length() == 0)
            return b;
        return b.length() == 0 ? a : a + ": " + b;
    }

    private static void line(StringBuilder b, String k, String v) {
        if (v != null && v.trim().length() > 0)
            b.append('\n').append(k).append(": ").append(v.trim());
    }
}
