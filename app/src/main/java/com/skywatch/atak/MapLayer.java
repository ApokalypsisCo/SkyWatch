package com.skywatch.atak;

import android.os.Bundle;
import android.util.Log;

import com.atakmap.android.cot.CotMapComponent;
import com.atakmap.android.maps.MapEvent;
import com.atakmap.android.maps.MapEventDispatcher;
import com.atakmap.android.maps.MapGroup;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.android.maps.Polyline;
import com.atakmap.coremap.cot.event.CotDetail;
import com.atakmap.coremap.cot.event.CotEvent;
import com.atakmap.coremap.cot.event.CotPoint;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.atakmap.coremap.maps.time.CoordinatedTime;
import com.skywatch.atak.core.Aircraft;
import com.skywatch.atak.core.Config;
import com.skywatch.atak.core.Geo;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Aircraft markers, geofence rings, trails and projected paths. Markers are updated in place. */
final class MapLayer {
    private static final String PREFIX = "skywatch-";
    private static final double FT = 0.3048;
    private static final int RED = 0xFFFF1744, ORANGE = 0xFFFF9100, GREY = 0xFF9E9E9E;
    private final MapView mapView;
    private final MapGroup group;
    private final Map<Integer, Marker> markers = new HashMap<Integer, Marker>();
    private final Map<Integer, LinkedList<GeoPoint>> history = new HashMap<Integer, LinkedList<GeoPoint>>();
    private final Map<Integer, Polyline> trails = new HashMap<Integer, Polyline>();
    private final Map<Integer, Polyline> paths = new HashMap<Integer, Polyline>();
    private final Map<Config.Ring, Polyline> rings = new IdentityHashMap<Config.Ring, Polyline>();
    private final Map<Config.Ring, String> ringKeys = new IdentityHashMap<Config.Ring, String>();
    /** Approach lines that stay on the map after an approach alert. */
    private final Map<Integer, Held> held = new HashMap<Integer, Held>();
    int selected = -1;
    /** The aircraft picked with "Show on map": two steady rings that keep a constant size on screen. */
    private int highlighted = -1;
    private long highlightUntil;
    private Polyline halo1, halo2;       // fallback only
    private final java.util.List<Polyline> plotLines = new java.util.ArrayList<Polyline>();
    private Marker haloMarker;
    private com.atakmap.coremap.maps.assets.Icon haloIcon;
    private boolean haloFailed;
    private static final long HIGHLIGHT_MS = 60000;
    private static final int HALO1 = 0xFF00E5FF, HALO2 = 0xFFFFEB3B;
    /** The aircraft marker last tapped on the map; its trail stays until another marker or empty map is tapped. */
    int tapped = -1;
    private final Set<Integer> greyed = new HashSet<Integer>();
    private long tappedAt;

    /** ATAK sends different events for a press, a click and a confirmed click; any of them selects a marker. */
    private static final String[] TAP_EVENTS = { MapEvent.ITEM_PRESS, MapEvent.ITEM_CLICK, MapEvent.ITEM_CONFIRMED_CLICK,
            MapEvent.MAP_CLICK, MapEvent.MAP_CONFIRMED_CLICK };

    private final MapEventDispatcher.MapEventDispatchListener tapListener = new MapEventDispatcher.MapEventDispatchListener() {
        @Override
        public void onMapEvent(MapEvent event) {
            if (disposed)
                return;
            String type = event.getType();
            MapItem item = event.getItem();
            String uid = item == null ? null : item.getUID();
            if (uid != null && uid.startsWith(PREFIX) && uid.length() == PREFIX.length() + 6) {
                try {
                    tapped = Integer.parseInt(uid.substring(PREFIX.length()), 16);
                    tappedAt = System.currentTimeMillis();
                } catch (NumberFormatException e) {
                    // not an aircraft marker
                }
                return;
            }
            // empty map tapped (and no aircraft marker was tapped a moment ago, whatever order ATAK sends events in)
            if ((MapEvent.MAP_CLICK.equals(type) || MapEvent.MAP_CONFIRMED_CLICK.equals(type)) && item == null
                    && System.currentTimeMillis() - tappedAt > 1000)
            {
                tapped = -1;
                highlighted = -1;
            }
        }
    };
    private boolean disposed;

    /**
     * ATAK's Overlay Manager hides new and existing items that match a switched-off marker category.
     * SkyWatch items override that: they are made visible again as soon as ATAK hides them.
     */
    private final MapItem.OnVisibleChangedListener stayVisible = new MapItem.OnVisibleChangedListener() {
        @Override
        public void onVisibleChanged(final MapItem item) {
            if (item.getVisible())
                return;
            // posted so that ATAK finishes its own visibility pass first
            mapView.post(new Runnable() {
                @Override
                public void run() {
                    show(item);
                }
            });
        }
    };

    private static final class Held {
        Polyline line;
        List<GeoPoint> points;
        String name, label = "";
        String alerted;
        long lastActive;
        int color;
    }

    /** An approach alert has fired for this aircraft. */
    void approachAlert(int icao, String name, long now) {
        Held h = held.get(icao);
        if (h == null) {
            h = new Held();
            held.put(icao, h);
        }
        h.name = name;
        h.alerted = new SimpleDateFormat("HH:mm", Locale.US).format(new Date(now));
        h.lastActive = now;
    }

    int heldCount() {
        return held.size();
    }

    void clearApproachLines() {
        for (Held h : held.values())
            if (h.line != null)
                group.removeItem(h.line);
        held.clear();
    }

    MapLayer(MapView mapView) {
        this.mapView = mapView;
        MapGroup g = mapView.getRootGroup().findMapGroup("SkyWatch");
        group = g != null ? g : mapView.getRootGroup().addGroup("SkyWatch");
        for (String type : TAP_EVENTS)
            mapView.getMapEventDispatcher().addMapEventListener(type, tapListener);
    }

    private void show(MapItem item) {
        if (disposed || item.getGroup() == null)
            return;
        if (!group.getVisible())
            group.setVisibleIgnoreChildren(true);
        // setVisible(true) also clears a category condition that is hiding the item
        if (!item.getVisible())
            item.setVisible(true);
    }

    private void add(MapItem item) {
        item.addOnVisibleChangedListener(stayVisible);
        group.addItem(item);
        show(item);
    }

    private void showAll(java.util.Collection<? extends MapItem> items) {
        for (MapItem item : items)
            show(item);
    }

    void update(Engine engine, List<Engine.View> views, long now) {
        Set<Integer> present = new HashSet<Integer>();
        Map<Integer, Engine.View> byIcao = new HashMap<Integer, Engine.View>();
        for (Engine.View v : views) {
            if (!v.lost)
                byIcao.put(v.a.icao, v);
            if (Double.isNaN(v.lat))
                continue;
            present.add(v.a.icao);
            marker(engine, v);
            trail(engine, v);
            path(engine, v);
        }
        prune(markers, present);
        prune(trails, present);
        prune(paths, present);
        history.keySet().retainAll(present);
        greyed.retainAll(present);
        holds(engine, byIcao, now);
        rings(engine);
        haloEngine = engine;
        halo(byIcao, now);
        // catches anything hidden without a change notification
        showAll(markers.values());
        showAll(trails.values());
        showAll(paths.values());
        showAll(rings.values());
        for (Held h : held.values())
            if (h.line != null)
                show(h.line);
    }

    /** Highlights one aircraft for a minute. */
    void highlight(int icao) {
        highlighted = icao;
        highlightUntil = System.currentTimeMillis() + HIGHLIGHT_MS;
    }

    boolean isHighlighted(int icao) {
        return highlighted == icao && System.currentTimeMillis() <= highlightUntil;
    }

    void clearHighlight() {
        highlighted = -1;
    }

    private static final int[] HALO_SIZES = { 32, 48, 64, 96 };
    private int haloSizeIndex = -1;
    private Engine haloEngine;

    private void halo(Map<Integer, Engine.View> byIcao, long now) {
        if (now > highlightUntil)
            highlighted = -1;
        Engine.View v = highlighted < 0 ? null : byIcao.get(highlighted);
        if (v == null || Double.isNaN(v.lat)) {
            removeHalo();
            return;
        }
        int want = Math.max(0, Math.min(3, haloEngine.config.highlightSize));
        if (haloIcon != null && want != haloSizeIndex) {
            // the size setting changed: make a new icon and marker
            haloIcon = null;
            if (haloMarker != null) {
                group.removeItem(haloMarker);
                haloMarker = null;
            }
        }
        if (haloIcon == null && !haloFailed) {
            haloSizeIndex = want;
            haloIcon = makeHaloIcon(HALO_SIZES[want]);
        }
        if (haloIcon != null) {
            // a marker icon keeps its size in screen pixels while zooming, so it never lags behind the map
            GeoPoint p = new GeoPoint(v.lat, v.lon);
            if (haloMarker == null || haloMarker.getGroup() == null) {
                Marker m = new Marker(p, PREFIX + "halo");
                m.setIcon(haloIcon);
                m.setClickable(false);
                m.setTitle("");
                m.setMetaBoolean("archive", false);
                m.setMetaBoolean("addToObjList", false);
                m.setMetaBoolean("nevercluster", true);
                m.setMetaBoolean("movable", false);
                haloMarker = m;
                add(m);
            } else {
                haloMarker.setPoint(p);
            }
            show(haloMarker);
            return;
        }
        // fallback if the icon could not be made: plain rings sized for the current zoom
        if (halo1 == null || halo1.getGroup() == null) {
            halo1 = plain(PREFIX + "halo1", HALO1, 5);
            add(halo1);
        }
        if (halo2 == null || halo2.getGroup() == null) {
            halo2 = plain(PREFIX + "halo2", HALO2, 3);
            add(halo2);
        }
        double res = mapView.getMapResolution();
        setCircle(halo1, v.lat, v.lon, res * 30);
        setCircle(halo2, v.lat, v.lon, res * 42);
        show(halo1);
        show(halo2);
    }

    private void removeHalo() {
        if (haloMarker != null) {
            group.removeItem(haloMarker);
            haloMarker = null;
        }
        if (halo1 != null) {
            group.removeItem(halo1);
            halo1 = null;
        }
        if (halo2 != null) {
            group.removeItem(halo2);
            halo2 = null;
        }
    }

    /** Draws the two rings (cyan inside yellow) to a small PNG and returns an icon for it, or null. */
    private com.atakmap.coremap.maps.assets.Icon makeHaloIcon(int units) {
        try {
            float density = mapView.getContext().getResources().getDisplayMetrics().density;
            // the icon size is given to ATAK in its own units; the picture itself is drawn at full screen resolution
            int size = Math.round(units * density);
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(size, size,
                    android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(bmp);
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            float mid = size / 2f;
            p.setColor(HALO2);
            p.setStrokeWidth(3 * density);
            c.drawCircle(mid, mid, mid - 3 * density, p);
            p.setColor(HALO1);
            p.setStrokeWidth(5 * density);
            c.drawCircle(mid, mid, mid * 0.70f, p);
            java.io.File f = new java.io.File(mapView.getContext().getCacheDir(), "skywatch-halo-" + units + ".png");
            java.io.FileOutputStream out = new java.io.FileOutputStream(f);
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
            out.close();
            bmp.recycle();
            return new com.atakmap.coremap.maps.assets.Icon.Builder()
                    .setImageUri(0, "file://" + f.getAbsolutePath())
                    .setAnchor(units / 2, units / 2)
                    .setColor(0, -1)
                    .setSize(units, units)
                    .build();
        } catch (Exception e) {
            Log.w("SkyWatch", "highlight icon not made: " + e);
            haloFailed = true;
            return null;
        }
    }

    private static void setCircle(Polyline l, double lat, double lon, double radius) {
        GeoPoint[] pts = new GeoPoint[37];
        for (int i = 0; i <= 36; i++) {
            double[] p = Geo.destination(lat, lon, i * 10, radius);
            pts[i] = new GeoPoint(p[0], p[1]);
        }
        l.setPoints(pts);
    }

    private void prune(Map<Integer, ? extends com.atakmap.android.maps.MapItem> map, Set<Integer> keep) {
        Iterator<? extends Map.Entry<Integer, ? extends com.atakmap.android.maps.MapItem>> it = map.entrySet()
                .iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, ? extends com.atakmap.android.maps.MapItem> e = it.next();
            if (!keep.contains(e.getKey())) {
                group.removeItem(e.getValue());
                it.remove();
            }
        }
    }

    private static GeoPoint point(double lat, double lon, Aircraft a) {
        double alt = !Double.isNaN(a.geomAltFt) ? a.geomAltFt : a.altFt;
        if (Double.isNaN(alt) || a.onGround)
            return new GeoPoint(lat, lon);
        return new GeoPoint(lat, lon, alt * FT);
    }

    private static String title(Engine.View v) {
        Aircraft a = v.a;
        String s = a.label();
        if (a.typeCode.length() > 0)
            s += " " + a.typeCode;
        return v.watch != null ? "* " + s : s;
    }

    private void marker(Engine engine, Engine.View v) {
        Aircraft a = v.a;
        Marker m = markers.get(a.icao);
        GeoPoint p = point(v.lat, v.lon, a);
        boolean fresh = m == null || m.getGroup() == null;
        if (fresh) {
            m = new Marker(p, PREFIX + a.hex());
            m.setType(v.cotType);
            m.setMetaString("how", "m-g");
            m.setMetaBoolean("readiness", true);
            m.setMetaBoolean("archive", false);
            m.setMetaBoolean("movable", false);
            m.setMetaBoolean("removable", true);
            m.setMetaBoolean("addToObjList", true);
            m.setStyle(m.getStyle() | Marker.STYLE_ROTATE_HEADING_MASK);
            markers.put(a.icao, m);
        } else {
            m.setPoint(p);
            if (!v.cotType.equals(m.getType()))
                m.setType(v.cotType);
        }
        // a lost aircraft keeps its symbol but is drawn grey; it returns to its normal colour if it is received again
        if (v.lost) {
            if (m.getColor() != GREY) {
                m.setColor(GREY);
                m.setTextColor(GREY);
            }
            greyed.add(a.icao);
        } else if (greyed.remove(a.icao)) {
            m.setColor(Marker.getAffiliationColor(v.cotType));
            m.setTextColor(0xFFFFFFFF);
        }
        String title = title(v);
        if (v.lost)
            title = "LOST " + new SimpleDateFormat("HH:mm", Locale.US).format(new Date(v.lostAt)) + " " + title;
        if (held.containsKey(a.icao))
            title = "APPR " + title;
        title += info(engine, v, "APPROACHING");        // time and distance, only while predicted to approach
        if (!title.equals(m.getMetaString("callsign", ""))) {
            m.setTitle(title);
            m.setMetaString("callsign", title);
        }
        if (!Double.isNaN(a.track))
            m.setTrack(a.track, Double.isNaN(a.speedKt) ? 0 : a.speedKt * Geo.KT_TO_MS);
        String summary = (Double.isNaN(a.altFt) ? "" : Math.round(a.altFt) + " ft ")
                + (Double.isNaN(a.speedKt) ? "" : Math.round(a.speedKt) + " kt");
        m.setSummary(summary);
        m.setMetaString("remarks", engine.details(v));
        if (fresh)
            add(m);
    }

    private Polyline line(Map<Integer, Polyline> map, int icao, String kind, int color, double weight) {
        Polyline l = map.get(icao);
        if (l == null || l.getGroup() == null) {
            l = plain(PREFIX + kind + "-" + icao, color, weight);
            map.put(icao, l);
            add(l);
        }
        return l;
    }

    private static Polyline plain(String uid, int color, double weight) {
        Polyline l = new Polyline(uid);
        l.setStrokeColor(color);
        l.setStrokeWeight(weight);
        l.setClickable(false);
        l.setMetaBoolean("archive", false);
        l.setMetaBoolean("addToObjList", false);
        return l;
    }

    private void trail(Engine engine, Engine.View v) {
        int icao = v.a.icao;
        LinkedList<GeoPoint> h = history.get(icao);
        if (h == null) {
            h = new LinkedList<GeoPoint>();
            history.put(icao, h);
        }
        GeoPoint last = h.peekLast();
        if (last == null || Geo.distance(last.getLatitude(), last.getLongitude(), v.a.lat, v.a.lon) > 100) {
            h.add(point(v.a.lat, v.a.lon, v.a));
            if (h.size() > 120)
                h.removeFirst();
        }
        // the line always ends at the marker, so it appears as soon as the aircraft has moved
        List<GeoPoint> pts = new ArrayList<GeoPoint>(h);
        GeoPoint head = point(v.lat, v.lon, v.a);
        GeoPoint tail = pts.get(pts.size() - 1);
        if (Geo.distance(tail.getLatitude(), tail.getLongitude(), v.lat, v.lon) > 5)
            pts.add(head);
        boolean want = engine.config.showTrails && pts.size() > 1
                && (engine.config.trailsAll || held.containsKey(icao) || v.watch != null || v.prediction != null || icao == selected || icao == tapped);
        if (want) {
            Polyline tl = line(trails, icao, "trail", v.category.color, 3);
            tl.setPoints(pts.toArray(new GeoPoint[0]));
            tl.setStrokeColor(v.lost ? GREY : v.category.color);
        } else {
            Polyline old = trails.remove(icao);
            if (old != null)
                group.removeItem(old);
        }
    }

    private void path(Engine engine, Engine.View v) {
        int icao = v.a.icao;
        // an alerted aircraft has its own lasting line
        if (v.lost || held.containsKey(icao) || v.prediction == null || Double.isNaN(v.a.track)
                || Double.isNaN(v.a.speedKt)) {
            Polyline old = paths.remove(icao);
            if (old != null)
                group.removeItem(old);
            return;
        }
        Polyline pl = line(paths, icao, "path", RED, 3);
        pl.setPoints(projected(v).toArray(new GeoPoint[0]));
        pl.setMinLabelRenderResolution(0);
        pl.setMaxLabelRenderResolution(1.0E6);
        pl.setMetaBoolean("labels_on", true);
        String text = v.a.label() + " APPROACHING" + info(engine, v, "APPROACHING");
        if (!text.equals(pl.getLineLabel())) {
            pl.setTitle(text);
            pl.setLineLabel(text);
        }
    }

    private static List<GeoPoint> projected(Engine.View v) {
        double seconds = Math.max(v.prediction.secondsToEntry, v.prediction.secondsToClosest);
        List<GeoPoint> pts = new ArrayList<GeoPoint>();
        pts.add(new GeoPoint(v.lat, v.lon));
        double lat = v.lat, lon = v.lon;
        double heading = "autopilot heading".equals(v.prediction.basis) ? v.a.selectedHeading : v.a.track;
        double turn = "turn".equals(v.prediction.basis) ? v.a.turnRate : 0;
        for (int t = 5; t <= seconds + 4; t += 5) {
            if (t <= 45)
                heading += turn * 5;
            double[] n = Geo.destination(lat, lon, heading, v.a.speedKt * Geo.KT_TO_MS * 5);
            lat = n[0];
            lon = n[1];
            pts.add(new GeoPoint(lat, lon));
        }
        return pts;
    }

    /**
     * For alerts that came from a flight route: the line from the aircraft towards its destination, ending
     * where it passes closest to the centre point, so that it always meets the approach zone it was raised for.
     */
    private static List<GeoPoint> ahead(Engine engine, Engine.View v) {
        if (engine.center == null || Double.isNaN(v.lat) || Double.isNaN(v.a.track))
            return null;
        com.skywatch.atak.core.AlertEngine.Route r = engine.route(v.a.icao);
        List<GeoPoint> pts = new ArrayList<GeoPoint>();
        pts.add(new GeoPoint(v.lat, v.lon));
        if (r == null)
            return null;         // no route known: no line rather than a misleading one
        double brg = Geo.bearing(v.lat, v.lon, r.destLat, r.destLon);
        double len = Geo.distance(v.lat, v.lon, r.destLat, r.destLon);
        double bestD = Double.MAX_VALUE, bestAt = 0;
        for (int k = 1; k <= 60; k++) {
            double at = len * k / 60;
            double[] q = Geo.destination(v.lat, v.lon, brg, at);
            double d = Geo.distance(engine.center.lat, engine.center.lon, q[0], q[1]);
            if (d < bestD) {
                bestD = d;
                bestAt = at;
            }
        }
        double[] n = Geo.destination(v.lat, v.lon, brg, bestAt);
        pts.add(new GeoPoint(n[0], n[1]));
        return pts;
    }

    /** Zoomed in at least this far (metres per pixel) for the "zoomed in only" setting. */
    private static final double INFO_ZOOM_M_PER_PIXEL = 60;

    /** Time until the aircraft is inside the approach area and how far it is from it, for the line's label. */
    private String info(Engine engine, Engine.View v, String state) {
        int mode = engine.config.approachInfo;
        if (mode == 0 || v == null || v.prediction == null || engine.center == null || !"APPROACHING".equals(state))
            return "";
        if (mode == 1 && mapView.getMapResolution() > INFO_ZOOM_M_PER_PIXEL)
            return "";
        double edge = Math.max(0, Geo.distance(v.lat, v.lon, engine.center.lat, engine.center.lon)
                - engine.config.approachRadiusM - v.reachM);
        double eta = Math.max(0, Math.round(v.prediction.secondsToEntry / 5.0) * 5.0);
        return " | ETA " + com.skywatch.atak.core.AlertEngine.clock(eta) + ", " + engine.config.distance(edge);
    }

    private void holds(Engine engine, Map<Integer, Engine.View> views, long now) {
        Iterator<Map.Entry<Integer, Held>> it = held.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Held> e = it.next();
            Held h = e.getValue();
            Engine.View v = views.get(e.getKey());
            List<GeoPoint> pts = null;
            String state;
            int color = ORANGE;
            if (v == null) {
                state = "SIGNAL LOST, was approaching";
            } else if (v.prediction != null && !Double.isNaN(v.a.track) && !Double.isNaN(v.a.speedKt)) {
                h.name = v.a.label();
                h.lastActive = now;
                pts = projected(v);
                state = "APPROACHING";
                color = RED;
            } else if (v.routeNote != null) {
                h.lastActive = now;
                pts = ahead(engine, v);
                state = "APPROACHING (route)";
                color = RED;
            } else {
                // the last predicted line stays where it was
                if (h.points == null)
                    pts = ahead(engine, v);
                state = "Was approaching";
            }
            if (!engine.config.running || now - h.lastActive > engine.config.approachHoldMin * 60000L) {
                if (h.line != null)
                    group.removeItem(h.line);
                it.remove();
                continue;
            }
            boolean moved = pts != null;
            if (moved)
                h.points = pts;
            if (h.points == null)
                continue;
            boolean fresh = h.line == null || h.line.getGroup() == null;
            if (fresh) {
                h.line = plain(PREFIX + "approach-" + e.getKey(), color, 4);
                // ATAK draws a line's label only when zoomed in past 10 metres per pixel unless told otherwise;
                // that hides the label at any zoom where an approach can be seen
                h.line.setMinLabelRenderResolution(0);
                h.line.setMaxLabelRenderResolution(1.0E6);
                h.line.setMetaBoolean("labels_on", true);     // ATAK draws a line's label only with this set
                add(h.line);
            }
            if (fresh || moved)
                h.line.setPoints(h.points.toArray(new GeoPoint[0]));
            String label = h.name + " " + state + " " + h.alerted + info(engine, v, state);
            if (fresh || color != h.color) {
                h.color = color;
                h.line.setStrokeColor(color);
            }
            if (fresh || !label.equals(h.label)) {
                h.label = label;
                h.line.setTitle(label);
                h.line.setLineLabel(label);
            }
        }
    }

    private void rings(Engine engine) {
        Config c = engine.config;
        Set<Config.Ring> keep = new HashSet<Config.Ring>();
        if (c.showRings && c.running && engine.center != null) {
            List<Config.Ring> all = new ArrayList<Config.Ring>(c.rings);
            for (Config.Ring r : all) {
                if (!r.enabled)
                    continue;
                keep.add(r);
                draw(engine, r, r, r.radiusM, r.color, r.name);
            }
        }
        Iterator<Map.Entry<Config.Ring, Polyline>> it = rings.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Config.Ring, Polyline> e = it.next();
            if (!keep.contains(e.getKey())) {
                group.removeItem(e.getValue());
                ringKeys.remove(e.getKey());
                it.remove();
            }
        }
    }

    private void draw(Engine engine, Config.Ring key, Config.Ring r, double radius, int color, String name) {
        double lat = engine.center.lat, lon = engine.center.lon;
        String label = name + " " + engine.config.distance(radius);
        int opacity = engine.config.ringOpacity;
        color = (color & 0xFFFFFF) | (Math.round(255 * opacity / 100f) << 24);
        String id = Math.round(lat * 20000) + "," + Math.round(lon * 20000) + "," + radius + "," + color + label;
        Polyline l = rings.get(key);
        if (l != null && l.getGroup() != null && id.equals(ringKeys.get(key)))
            return;
        if (l == null || l.getGroup() == null) {
            l = plain(PREFIX + "ring-" + System.identityHashCode(r), color, 3);
            rings.put(key, l);
            add(l);
        }
        GeoPoint[] pts = new GeoPoint[121];
        for (int i = 0; i <= 120; i++) {
            double[] p = Geo.destination(lat, lon, i * 3, radius);
            pts[i] = new GeoPoint(p[0], p[1]);
        }
        l.setPoints(pts);
        l.setStrokeColor(color);
        l.setTitle(label);
        l.setLineLabel(label);
        ringKeys.put(key, id);
    }

    /** Sends one aircraft to teammates as a short-lived CoT track. */
    void share(Engine engine, Engine.View v) {
        if (Double.isNaN(v.lat))
            return;
        Aircraft a = v.a;
        CoordinatedTime now = new CoordinatedTime();
        CotEvent e = new CotEvent();
        e.setVersion("2.0");
        e.setUID(PREFIX + a.hex());
        e.setType(v.cotType);
        e.setHow("m-g");
        e.setTime(now);
        e.setStart(now);
        e.setStale(now.addMilliseconds(120000));
        e.setPoint(new CotPoint(point(v.lat, v.lon, a)));
        CotDetail detail = new CotDetail("detail");
        CotDetail contact = new CotDetail("contact");
        contact.setAttribute("callsign", title(v));
        detail.addChild(contact);
        if (!Double.isNaN(a.track)) {
            CotDetail track = new CotDetail("track");
            track.setAttribute("course", String.valueOf(Math.round(a.track)));
            track.setAttribute("speed",
                    String.valueOf(Double.isNaN(a.speedKt) ? 0 : Math.round(a.speedKt * Geo.KT_TO_MS)));
            detail.addChild(track);
        }
        CotDetail remarks = new CotDetail("remarks");
        remarks.setInnerText(engine.details(v));
        detail.addChild(remarks);
        e.setDetail(detail);
        if (e.isValid())
            CotMapComponent.getExternalDispatcher().dispatch(e);
        else
            Log.w("SkyWatch", "invalid CoT event not sent");
    }

    void dispose() {
        disposed = true;
        removeHalo();
        plotLines.clear();
        for (String type : TAP_EVENTS)
            mapView.getMapEventDispatcher().removeMapEventListener(type, tapListener);
        group.clearItems();
        mapView.getRootGroup().removeGroup(group);
    }

    // ------------------------------------------------------------ receiver range plot

    /** Draws the range plot outlines; opacity is a percentage. */
    void overlay(java.util.List<com.skywatch.atak.core.PlotShapes.Shape> shapes, int opacity) {
        if (disposed)
            return;
        while (plotLines.size() > shapes.size()) {
            Polyline old = plotLines.remove(plotLines.size() - 1);
            group.removeItem(old);
        }
        int stroke = Math.round(255 * Math.max(10, Math.min(100, opacity)) / 100f);
        int fill = Math.round(stroke * 0.55f);
        for (int i = 0; i < shapes.size(); i++) {
            com.skywatch.atak.core.PlotShapes.Shape sh = shapes.get(i);
            int color;
            boolean filled = true;
            switch (sh.kind) {
                case HEARD:
                    color = 0x4CAF50;
                    break;
                case SUSPECT:
                    color = 0xFF9800;
                    break;
                case LIMIT:
                    color = 0xFFEB3B;
                    filled = false;
                    break;
                default:
                    color = 0x9E9E9E;
                    break;
            }
            Polyline l = i < plotLines.size() ? plotLines.get(i) : null;
            boolean fresh = false;
            if (l == null || l.getGroup() == null) {
                l = plain(PREFIX + "plot-" + i, 0xFF000000 | color, 2);
                if (i < plotLines.size())
                    plotLines.set(i, l);
                else
                    plotLines.add(l);
                fresh = true;
            }
            l.setStyle(l.getStyle() | Polyline.STYLE_CLOSED_MASK | (filled ? Polyline.STYLE_FILLED_MASK : 0));
            l.setStrokeColor((stroke << 24) | color);
            l.setFillColor(filled ? (fill << 24) | color : 0);
            GeoPoint[] pts = new GeoPoint[sh.lat.length];
            for (int k = 0; k < pts.length; k++)
                pts[k] = new GeoPoint(sh.lat[k], sh.lon[k]);
            l.setPoints(pts);
            if (fresh)
                add(l);
        }
    }

    void clearOverlay() {
        for (Polyline l : plotLines)
            group.removeItem(l);
        plotLines.clear();
    }
}
