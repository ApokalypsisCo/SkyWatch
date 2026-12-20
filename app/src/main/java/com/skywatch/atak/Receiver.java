package com.skywatch.atak;

import android.util.Log;

import com.atakmap.android.importexport.send.SendDialog;
import com.atakmap.android.maps.Marker;
import com.atakmap.map.elevation.ElevationManager;
import com.skywatch.atak.core.Aircraft;
import com.skywatch.atak.core.AlertEngine;
import com.skywatch.atak.core.Config;
import com.skywatch.atak.core.Geo;
import com.skywatch.atak.core.History;
import com.skywatch.atak.core.Notes;
import com.skywatch.atak.core.PlotShapes;
import com.skywatch.atak.core.Radio;
import com.skywatch.atak.core.RangePlot;
import com.skywatch.atak.core.Recording;
import com.skywatch.atak.core.Report;
import com.skywatch.atak.core.WatchShare;

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Everything about the receiver itself: reception health, the range plot and its terrain check, the saved alert
 * history, aircraft notes, recording and replay, and the export and sharing of files.
 */
final class Receiver {
    private static final String TAG = "SkyWatch";
    private static final long MAX_REC_BYTES = 25L << 20;

    private final Engine engine;
    private final MapLayer layer;
    private final Config config;
    private final File dir, exportDir, importDir, recDir;
    private final File historyFile, plotFile, notesFile;

    final RangePlot plot = new RangePlot();
    final Notes notes = new Notes();

    // ---- own receivers: "SDR" (dongle or rtl_tcp), "receiver" (network feeds) and "GDL90"
    private static boolean own(String s) {
        return "SDR".equals(s) || "receiver".equals(s) || "GDL90".equals(s);
    }

    // ---- health
    private final long[] rateTime = new long[12];
    private final long[] rateCount = new long[12];
    private int rateAt;
    private volatile double ownRate, onlineRate;
    private long lastOwnCount = -1, lastOwnChange;
    private volatile int ownAircraft, positioned;
    private final Map<Integer, Long> observed = new HashMap<Integer, Long>();
    private long savedTotal, lastSave, lastFade, lastOverlay;

    // ---- terrain
    private volatile Radio.Profile[] profiles;
    private volatile String terrainStatus = "Terrain not calculated yet";
    private volatile boolean computing;
    private long terrainKey = Long.MIN_VALUE, lastTerrainTry;

    // ---- recording and replay
    private BufferedWriter rec;
    private File recFile;
    private long recBytes;
    private final Map<Integer, Long> recorded = new HashMap<Integer, Long>();
    private volatile List<Recording.Row> rows;
    private int rowAt;
    private long rowStart, clock, lastReal;
    private volatile boolean paused;
    private volatile int speed = 1;
    private volatile String replayName = "";
    private volatile boolean loading;
    volatile String recordStatus = "";

    Receiver(Engine engine, MapLayer layer, Config config, File dir) {
        this.engine = engine;
        this.layer = layer;
        this.config = config;
        this.dir = dir;
        exportDir = new File(dir, "export");
        importDir = new File(dir, "import");
        recDir = new File(dir, "recordings");
        for (File d : new File[] { exportDir, importDir, recDir })
            if (!d.exists() && !d.mkdirs())
                Log.w(TAG, "cannot create " + d);
        historyFile = new File(dir, "history.csv");
        plotFile = new File(dir, "rangeplot.txt");
        notesFile = new File(dir, "notes.json");
        try {
            if (plotFile.exists())
                plot.load(read(plotFile));
            if (notesFile.exists())
                notes.fromJson(read(notesFile));
            trimHistory();
        } catch (IOException e) {
            Log.w(TAG, "could not read saved receiver data: " + e);
        }
        savedTotal = plot.total();
        if (config.plotFadeDays > 0)
            plot.forgetOlderThan(config.plotFadeDays * 86400000L, System.currentTimeMillis());
    }

    // ------------------------------------------------------------ files

    private static String read(File f) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0)
                o.write(b, 0, n);
            return o.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    private static void write(File f, String s) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        FileOutputStream o = new FileOutputStream(tmp);
        try {
            o.write(s.getBytes("UTF-8"));
        } finally {
            o.close();
        }
        if (!tmp.renameTo(f))
            throw new IOException("cannot replace " + f);
    }

    /** Reads the notes file again, after a restore from backup. */
    void reloadNotes() {
        try {
            if (notesFile.exists())
                notes.fromJson(read(notesFile));
        } catch (IOException e) {
            Log.w(TAG, "could not read restored notes: " + e);
        }
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
    }

    // ------------------------------------------------------------ position

    /** Where the receiver is, or null when that is not known yet. */
    double[] position() {
        if ("FIXED".equals(config.rxMode)) {
            if (Double.isNaN(config.rxLat) || Double.isNaN(config.rxLon))
                return null;
            return new double[] { config.rxLat, config.rxLon };
        }
        return phone();
    }

    /** Where the phone is, from ATAK's own position. */
    double[] phone() {
        Marker self = engine.mapView.getSelfMarker();
        if (self == null || self.getPoint() == null || !self.getPoint().isValid())
            return null;
        double la = self.getPoint().getLatitude(), lo = self.getPoint().getLongitude();
        if (la == 0 && lo == 0)
            return null;
        return new double[] { la, lo };
    }

    /** Redraws the range plot at once, after a setting changed. */
    void refresh() {
        overlay(position(), System.currentTimeMillis(), true);
    }

    // ------------------------------------------------------------ cycle

    /** Called once a second with the aircraft that are currently known. */
    void tick(List<Aircraft> list, long now) {
        double[] rx = position();
        int own = 0, pos = 0;
        for (Aircraft a : list) {
            if (!a.hasPosition())
                continue;
            pos++;
            if (!own(a.source) || now - a.posTime > 15000)
                continue;
            own++;
            if (rx == null || a.onGround)
                continue;
            Long last = observed.get(a.icao);
            if (last != null && last == a.posTime)
                continue;
            observed.put(a.icao, a.posTime);
            plot.observe(Geo.bearing(rx[0], rx[1], a.lat, a.lon), Geo.distance(rx[0], rx[1], a.lat, a.lon), a.altFt,
                    now);
        }
        if (observed.size() > 4000)
            observed.clear();
        ownAircraft = own;
        positioned = pos;
        rates(now);
        recordTick(list, now);
        if (now - lastSave > 60000 && plot.total() != savedTotal) {
            lastSave = now;
            savePlot();
        }
        if (config.plotFadeDays > 0 && now - lastFade > 3600000) {
            lastFade = now;
            plot.forgetOlderThan(config.plotFadeDays * 86400000L, now);
        }
        if (config.plotShow && config.plotTerrain && rx != null)
            ensureTerrain(rx, now);
        overlay(rx, now, false);
    }

    private void rates(long now) {
        Map<String, Long> c = engine.store.counts();
        long own = 0, online = 0;
        for (Map.Entry<String, Long> e : c.entrySet()) {
            if (own(e.getKey()))
                own += e.getValue();
            else if (!"replay".equals(e.getKey()))
                online += e.getValue();
        }
        rateTime[rateAt] = now;
        rateCount[rateAt] = own + (online << 32);
        rateAt = (rateAt + 1) % rateTime.length;
        int old = rateAt;       // the oldest sample
        if (rateTime[old] > 0 && now - rateTime[old] >= 3000) {
            double dt = (now - rateTime[old]) / 1000.0;
            long oldOwn = rateCount[old] & 0xFFFFFFFFL, oldOnline = rateCount[old] >>> 32;
            ownRate = Math.max(0, own - oldOwn) / dt;
            onlineRate = Math.max(0, online - oldOnline) / dt;
        }
        if (own != lastOwnCount) {
            lastOwnCount = own;
            lastOwnChange = now;
        }
    }

    // ------------------------------------------------------------ health

    String health(long now) {
        StringBuilder b = new StringBuilder();
        boolean wantsOwn = !"OFF".equals(engine.config.local);
        if (wantsOwn) {
            b.append(String.format(Locale.US, "Receiver messages: %.1f per second", ownRate));
            if (lastOwnChange > 0 && now - lastOwnChange > 30000)
                b.append("\nNothing received for ").append(Engine.ago(now - lastOwnChange))
                        .append(". Check the receiver, its antenna and the connection.");
            b.append("\nAircraft heard by the receiver now: ").append(ownAircraft);
        } else {
            b.append("No receiver is selected (Setup, Receiver).");
        }
        if (engine.config.online)
            b.append(String.format(Locale.US, "\nOnline reports: %.1f per second", onlineRate));
        b.append("\nAircraft with a position: ").append(positioned);
        RangePlot.Result all = plot.query(-1, false);
        if (all.farthest > 0) {
            int best = 0;
            for (int s = 1; s < RangePlot.SECTORS; s++)
                if (all.distance[s] > all.distance[best])
                    best = s;
            b.append("\nFarthest contact: ").append(config.distance(all.farthest)).append(" towards ")
                    .append(Geo.compass(best * 10 + 5)).append(" (").append(best * 10).append(" to ")
                    .append(best * 10 + 10).append(" degrees)");
            b.append("\nDirections heard: ").append(all.sectorsHeard).append(" of ").append(RangePlot.SECTORS)
                    .append(", from ").append(plot.total()).append(" position reports");
        } else {
            b.append("\nNo range records yet. They build up as your own receiver hears aircraft.");
        }
        return b.toString();
    }

    // ------------------------------------------------------------ range plot overlay

    void savePlot() {
        try {
            write(plotFile, plot.save());
            savedTotal = plot.total();
        } catch (IOException e) {
            Log.w(TAG, "could not save range plot: " + e);
        }
    }

    void resetPlot() {
        plot.clear();
        savePlot();
        overlay(position(), System.currentTimeMillis(), true);
    }

    /** The altitude, in feet, that the terrain comparison assumes for the chosen altitude band. */
    double planAltFt() {
        if (config.plotBand < 0 || config.plotBand >= RangePlot.BANDS)
            return 40000;
        int e = RangePlot.EDGES[config.plotBand];
        return e == Integer.MAX_VALUE ? 40000 : e;
    }

    void overlay(double[] rx, long now, boolean force) {
        if (!config.plotShow || rx == null) {
            layer.clearOverlay();
            return;
        }
        if (!force && now - lastOverlay < 5000)
            return;
        lastOverlay = now;
        RangePlot.Result shown = plot.query(config.plotBand, config.plotBandOnly);
        RangePlot.Result every = plot.query(-1, false);
        double[] expected = null;
        Radio.Profile[] p = profiles;
        if (config.plotTerrain && p != null) {
            expected = new double[RangePlot.SECTORS];
            double m = planAltFt() * 0.3048;
            for (int s = 0; s < expected.length; s++)
                expected[s] = Radio.expectedRange(p[s], m);
        }
        layer.overlay(PlotShapes.build(rx[0], rx[1], shown, expected, every.contacts), config.plotOpacity);
    }

    private void ensureTerrain(double[] rx, long now) {
        long key = Math.round(rx[0] * 200) * 1000003L + Math.round(rx[1] * 200) * 1009L + config.antennaM;
        if (key == terrainKey || computing || now - lastTerrainTry < 30000)
            return;
        computeTerrain(rx, key);
    }

    /** Works out what the terrain hides in every direction; runs in the background. */
    void computeTerrain(final double[] rx, final long key) {
        if (rx == null || computing)
            return;
        computing = true;
        terrainKey = key;
        lastTerrainTry = System.currentTimeMillis();
        terrainStatus = "Calculating what the terrain allows...";
        final int antenna = config.antennaM;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final int[] known = new int[2];
                    Radio.Profile[] p = Radio.build(new Radio.Terrain() {
                        @Override
                        public double elevation(double lat, double lon) {
                            double e = ElevationManager.getElevation(lat, lon, null);
                            known[0]++;
                            if (!Double.isNaN(e))
                                known[1]++;
                            return e;
                        }
                    }, rx[0], rx[1], antenna, RangePlot.SECTORS);
                    profiles = p;
                    terrainStatus = known[1] == 0
                            ? "No terrain data is loaded in ATAK here, so only the radio horizon is used."
                            : "Terrain: " + Math.round(100.0 * known[1] / Math.max(1, known[0]))
                                    + "% of the points had elevation data.";
                    if (known[1] > 0 && known[1] < known[0] / 2)
                        terrainStatus += " Elevation data is patchy; unknown ground counts as sea level.";
                } catch (Throwable e) {
                    Log.w(TAG, "terrain calculation failed", e);
                    terrainStatus = "Terrain calculation failed: " + e;
                } finally {
                    computing = false;
                }
            }
        }, "skywatch-terrain");
        t.setDaemon(true);
        t.start();
    }

    void recomputeTerrainNow() {
        double[] rx = position();
        if (rx == null) {
            terrainStatus = "The receiver position is not known yet.";
            return;
        }
        terrainKey = Long.MIN_VALUE;
        computeTerrain(rx, Math.round(rx[0] * 200) * 1000003L + Math.round(rx[1] * 200) * 1009L + config.antennaM);
    }

    String terrainStatus() {
        return terrainStatus;
    }

    // ------------------------------------------------------------ alert history

    private void trimHistory() throws IOException {
        if (!historyFile.exists() || historyFile.length() < 400000)
            return;
        List<History.Entry> keep = History.parseAll(read(historyFile), History.MAX);
        StringBuilder b = new StringBuilder();
        for (int i = keep.size() - 1; i >= 0; i--) {
            History.Entry e = keep.get(i);
            b.append(e.time).append(',').append(e.kind).append(',').append(e.hex).append(',').append(e.title)
                    .append(',').append(e.text).append('\n');
        }
        write(historyFile, b.toString());
    }

    void log(List<AlertEngine.Event> events) {
        if (events.isEmpty())
            return;
        BufferedWriter w = null;
        try {
            w = new BufferedWriter(new FileWriter(historyFile, true));
            for (AlertEngine.Event e : events) {
                Aircraft a = engine.store.get(e.icao);
                w.write(History.line(e, a == null ? Integer.toHexString(e.icao).toUpperCase(Locale.US) : a.hex()));
                w.write('\n');
            }
        } catch (IOException e) {
            Log.w(TAG, "could not save alert history: " + e);
        } finally {
            if (w != null)
                try {
                    w.close();
                } catch (IOException e) {
                    // nothing more to do
                }
        }
    }

    List<History.Entry> history(int max) {
        try {
            return historyFile.exists() ? History.parseAll(read(historyFile), max) : new ArrayList<History.Entry>();
        } catch (IOException e) {
            return new ArrayList<History.Entry>();
        }
    }

    void clearHistory() {
        if (historyFile.exists() && !historyFile.delete())
            Log.w(TAG, "cannot delete history");
    }

    File exportHistory() throws IOException {
        File f = new File(exportDir, "skywatch-alerts-" + stamp() + ".csv");
        StringBuilder b = new StringBuilder(History.HEADER).append('\n');
        List<History.Entry> l = history(History.MAX);
        for (int i = l.size() - 1; i >= 0; i--) {
            History.Entry e = l.get(i);
            b.append(e.time).append(',').append(e.kind).append(',').append(e.hex).append(',').append(e.title)
                    .append(',').append(e.text).append('\n');
        }
        write(f, b.toString());
        return f;
    }

    // ------------------------------------------------------------ notes

    void setNote(String hex, String text) {
        notes.set(hex, text);
        try {
            write(notesFile, notes.toJson());
        } catch (IOException e) {
            Log.w(TAG, "could not save notes: " + e);
        }
    }

    // ------------------------------------------------------------ recording

    private void recordTick(List<Aircraft> list, long now) {
        if (replaying() || !config.recording || !config.running) {
            closeRecording();
            return;
        }
        try {
            if (rec == null) {
                recFile = new File(recDir, "rec-" + stamp() + ".csv");
                rec = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(recFile), "UTF-8"));
                rec.write(Recording.HEADER);
                rec.write('\n');
                recBytes = 0;
                recorded.clear();
            }
            for (Aircraft a : list) {
                if (!a.hasPosition() || a.icao > 0xFFFFFF)
                    continue;
                Long last = recorded.get(a.icao);
                if (last != null && (a.posTime == last || a.posTime - last < 3000))
                    continue;
                recorded.put(a.icao, a.posTime);
                String l = Recording.line(a.posTime, a, a.lat, a.lon) + "\n";
                rec.write(l);
                recBytes += l.length();
            }
            rec.flush();
            recordStatus = "Recording " + recFile.getName() + " (" + (recBytes / 1024) + " KB)";
            if (recBytes > MAX_REC_BYTES) {
                config.recording = false;
                engine.save();
                recordStatus = "Recording stopped: the file reached " + (MAX_REC_BYTES >> 20) + " MB.";
                closeRecording();
            }
        } catch (IOException e) {
            Log.w(TAG, "recording failed: " + e);
            config.recording = false;
            engine.save();
            recordStatus = "Recording stopped: " + e.getMessage();
            closeRecording();
        }
    }

    private void closeRecording() {
        if (rec == null)
            return;
        try {
            rec.close();
        } catch (IOException e) {
            // already reported
        }
        rec = null;
        recorded.clear();
        if (!config.recording && recordStatus.startsWith("Recording "))
            recordStatus = "Saved " + (recFile == null ? "" : recFile.getName());
    }

    List<File> recordings() {
        File[] f = recDir.listFiles();
        List<File> out = new ArrayList<File>();
        if (f != null) {
            Arrays.sort(f);
            for (int i = f.length - 1; i >= 0; i--)
                if (f[i].getName().endsWith(".csv"))
                    out.add(f[i]);
        }
        return out;
    }

    boolean deleteRecording(File f) {
        return f.getParentFile().equals(recDir) && f.delete();
    }

    // ------------------------------------------------------------ replay

    boolean replaying() {
        return rows != null || loading;
    }

    boolean replayPaused() {
        return paused;
    }

    int replaySpeed() {
        return speed;
    }

    void setSpeed(int s) {
        speed = s;
    }

    void pauseReplay(boolean p) {
        paused = p;
        lastReal = System.currentTimeMillis();
    }

    String replayStatus() {
        if (loading)
            return "Loading " + replayName + "...";
        List<Recording.Row> r = rows;
        if (r == null || r.isEmpty())
            return "";
        long total = r.get(r.size() - 1).time - rowStart;
        return (paused ? "Paused " : "Replaying ") + replayName + " at " + speed + "x: " + Engine.ago(clock) + " of "
                + Engine.ago(total);
    }

    void startReplay(final File f) {
        if (replaying())
            return;
        loading = true;
        replayName = f.getName();
        engine.stopLive();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                boolean failed = false;
                try {
                    List<Recording.Row> l = Recording.parseAll(read(f), Recording.MAX_ROWS);
                    if (l.isEmpty()) {
                        recordStatus = f.getName() + " has no usable positions.";
                        failed = true;
                    } else {
                        rowStart = l.get(0).time;
                        rowAt = 0;
                        clock = 0;
                        paused = false;
                        lastReal = System.currentTimeMillis();
                        rows = l;
                    }
                } catch (IOException e) {
                    recordStatus = "Could not read " + f.getName() + ": " + e.getMessage();
                    failed = true;
                } finally {
                    loading = false;
                }
                if (failed)
                    engine.restartSources();
            }
        }, "skywatch-replay");
        t.setDaemon(true);
        t.start();
    }

    void stopReplay() {
        if (rows == null && !loading)
            return;
        rows = null;
        loading = false;
        recordStatus = "Replay ended.";
        engine.restartSources();
    }

    /** Feeds recorded positions into the store; called at the start of every cycle. */
    void feed(long now) {
        List<Recording.Row> r = rows;
        if (r == null)
            return;
        if (!paused)
            clock += (now - lastReal) * speed;
        lastReal = now;
        while (rowAt < r.size() && r.get(rowAt).time - rowStart <= clock) {
            Recording.Row w = r.get(rowAt++);
            Report p = new Report(w.icao, "replay");
            p.callsign = w.callsign;
            p.reg = w.reg;
            p.typeCode = w.type;
            p.squawk = w.squawk;
            p.lat = w.lat;
            p.lon = w.lon;
            p.altFt = w.altFt;
            p.speedKt = w.speedKt;
            p.track = w.track;
            p.vertFpm = w.vertFpm;
            p.onGround = w.ground;
            engine.store.apply(p, now);
        }
        if (rowAt >= r.size() && clock > r.get(r.size() - 1).time - rowStart + 3000)
            stopReplay();
    }

    // ------------------------------------------------------------ export and sharing

    File exportAircraftNow(List<Engine.View> views, boolean kml) throws IOException {
        long now = System.currentTimeMillis();
        List<Recording.Row> rows = new ArrayList<Recording.Row>();
        StringBuilder csv = new StringBuilder(Recording.HEADER).append('\n');
        for (Engine.View v : views) {
            if (Double.isNaN(v.lat) || v.a.icao > 0xFFFFFF)
                continue;
            String l = Recording.line(now, v.a, v.lat, v.lon);
            csv.append(l).append('\n');
            Recording.Row r = Recording.parse(l);
            if (r != null)
                rows.add(r);
        }
        if (rows.isEmpty())
            throw new IOException("No aircraft with a position to export.");
        File f = new File(exportDir, "skywatch-aircraft-" + stamp() + (kml ? ".kml" : ".csv"));
        write(f, kml ? Recording.kmlSnapshot(rows, "SkyWatch aircraft " + stamp()) : csv.toString());
        return f;
    }

    File exportRecordingKml(File csv) throws IOException {
        List<Recording.Row> l = Recording.parseAll(read(csv), Recording.MAX_ROWS);
        if (l.isEmpty())
            throw new IOException("No usable positions in " + csv.getName());
        File f = new File(exportDir, csv.getName().replace(".csv", "") + ".kml");
        write(f, Recording.kml(l, csv.getName()));
        return f;
    }

    File exportWatchlist() throws IOException {
        File f = new File(exportDir, "skywatch-watchlist.json");
        write(f, WatchShare.export(engine.config.watches));
        return f;
    }

    /** Watchlist files and share packages waiting to be imported (put in the import folder, or received through ATAK). */
    List<File> importCandidates() {
        List<File> out = new ArrayList<File>();
        // Packages count only when they are in the import folder, i.e. received or put there on purpose.
        // Whatever this phone just made in the export folder is not "waiting", even if the send was cancelled.
        for (File d : new File[] { importDir, exportDir }) {
            File[] f = d.listFiles();
            if (f == null)
                continue;
            Arrays.sort(f);
            for (File x : f)
                if (x.getName().endsWith(".json") && x.length() < 1000000)
                    out.add(x);
                else if (d == importDir && (x.getName().endsWith(".zip") || x.getName().endsWith(".swpack"))
                        && com.skywatch.atak.core.SharePack.inspect(x) != null)
                    out.add(x);
        }
        return out;
    }

    /** Returns how many entries were added or replaced, or -1 when the file is not a SkyWatch watchlist. */
    int importWatchlist(File f, boolean replace) {
        try {
            List<Config.Watch> l = WatchShare.parse(read(f));
            if (l == null)
                return -1;
            if (replace) {
                engine.config.watches.clear();
                engine.config.watches.addAll(l);
                return l.size();
            }
            return WatchShare.merge(engine.config.watches, l);
        } catch (IOException e) {
            return -1;
        }
    }

    String exportFolder() {
        return exportDir.getPath();
    }

    String importFolder() {
        return importDir.getPath();
    }

    /** Opens ATAK's own send dialog for a file; returns an error text or null. */
    String send(File f) {
        try {
            new SendDialog.Builder(engine.mapView).setName(f.getName()).addFile(f).build().show();
            return null;
        } catch (Throwable e) {
            Log.w(TAG, "send failed", e);
            return "Could not open ATAK's send dialog: " + e;
        }
    }

    void close() {
        closeRecording();
        savePlot();
    }
}
