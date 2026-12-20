package com.skywatch.atak;

import android.content.Context;

import com.atakmap.coremap.log.Log;
import com.skywatch.atak.core.AlertEngine;
import com.skywatch.atak.core.Config;
import com.skywatch.atak.core.Demodulator;
import com.skywatch.atak.core.FeedParser;
import com.skywatch.atak.core.Gdl90;
import com.skywatch.atak.core.Limits;
import com.skywatch.atak.core.ModeS;
import com.skywatch.atak.core.RawFrames;
import com.skywatch.atak.core.Report;
import com.skywatch.atak.core.RouteParser;
import com.skywatch.atak.core.SbsParser;
import com.skywatch.atak.core.Store;
import com.skywatch.atak.usb.RtlUsb;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Background threads that feed the store. */
final class Sources {
    static final String VERSION = "1.39";

    /** One stoppable worker thread. */
    abstract static class Worker implements Runnable {
        volatile boolean alive = true;
        volatile String status = "starting";
        volatile long lastData;
        final Store store;
        private Thread thread;

        Worker(Store store) {
            this.store = store;
        }

        void start(String name) {
            // an uncaught error on any thread would take ATAK down with it, so nothing escapes here
            thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Worker.this.run();
                    } catch (Throwable t) {
                        Log.e("SkyWatch", "receiver thread failed", t);
                        status = "stopped: " + t;
                    }
                }
            }, "SkyWatch-" + name);
            thread.setDaemon(true);
            thread.start();
        }

        void stop() {
            alive = false;
            if (thread != null)
                thread.interrupt();
            close();
        }

        void close() {
        }

        /** What to show as this source's status. */
        String describe() {
            return status;
        }

        void pause(long ms) {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException ignored) {
                alive = false;
            }
        }

        void apply(List<Report> reports) {
            if (!alive)
                return;
            long now = System.currentTimeMillis();
            for (Report r : reports)
                store.apply(r, now);
        }

        void apply(Report r) {
            if (r != null && alive) {
                long now = System.currentTimeMillis();
                store.apply(r, now);
                lastData = now;
            }
        }
    }

    static String get(String address, int maxBytes) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", "SkyWatch-ATAK/" + VERSION + " (personal, non-commercial)");
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
            if (code != 200)
                throw new HttpError(code, c.getHeaderFieldInt("Retry-After", 0));
            InputStream in = c.getInputStream();
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] b = new byte[16384];
                int n;
                while ((n = in.read(b)) > 0) {
                    out.write(b, 0, n);
                    if (out.size() > maxBytes)
                        throw new IOException("response too large");
                }
                return out.toString("UTF-8");
            } finally {
                in.close();
            }
        } finally {
            c.disconnect();
        }
    }

    static final class HttpError extends IOException {
        final int code;
        final int retryAfterSec;

        HttpError(int code, int retryAfterSec) {
            super("HTTP " + code);
            this.code = code;
            this.retryAfterSec = retryAfterSec;
        }
    }

    interface Where {
        /** @return latitude, longitude, radius in nautical miles, or null when there is no centre. */
        double[] query();

        /** ICAO addresses of aircraft to keep following even beyond the search radius. */
        int[] follow();
    }

    /** Free community feeds that need no key and do not filter military or government aircraft. */
    static final class Online extends Worker {
        private static final String[] NAMES = { "adsb.fi", "adsb.lol" };
        private static final String[] URLS = {
                "https://opendata.adsb.fi/api/v3/lat/%.2f/lon/%.2f/dist/%d",
                "https://api.adsb.lol/v2/lat/%.2f/lon/%.2f/dist/%d" };
        private final Config cfg;
        private final Where where;
        private static final String[] FOLLOW_URLS = {
                "https://opendata.adsb.fi/api/v2/icao/%s",
                "https://api.adsb.lol/v2/hex/%s" };
        private final long[] blockedUntil = new long[2];
        /** Current time between requests, so that the engine keeps aircraft at least that long. */
        volatile long intervalMs;

        Online(Store s, Config cfg, Where where) {
            super(s);
            this.cfg = cfg;
            this.where = where;
        }

        /**
         * Asks the feed directly, in one request, for followed aircraft that the area search did not return
         * (they have left the search radius). The public feeds allow one request per second.
         */
        private void following(int pick, List<Report> area) {
            int[] want = where.follow();
            if (want == null || want.length == 0)
                return;
            java.util.Set<Integer> got = new java.util.HashSet<Integer>();
            for (Report x : area)
                got.add(x.icao);
            StringBuilder ids = new StringBuilder();
            int n = 0;
            for (int ic : want) {
                if (got.contains(ic) || ic < 0 || ic > 0xFFFFFF || n >= 20)
                    continue;
                if (n++ > 0)
                    ids.append(',');
                ids.append(String.format(Locale.US, "%06x", ic));
            }
            if (n == 0)
                return;
            pause(1100);
            try {
                List<Report> more = FeedParser.parse(get(String.format(Locale.US, FOLLOW_URLS[pick], ids), 1 << 20),
                        NAMES[pick]);
                apply(more);
                status += ", following " + more.size() + " beyond range";
            } catch (HttpError e) {
                if (e.code == 429)
                    blockedUntil[pick] = System.currentTimeMillis() + 30000;
                status += ", following failed: " + e.getMessage();
            } catch (Exception e) {
                status += ", following failed: " + brief(e);
            }
        }

        @Override
        public void run() {
            while (alive) {
                double[] q = where.query();
                long wait = cfg.pollSec * 1000L;
                if (q == null) {
                    status = "waiting for a centre point";
                    pause(2000);
                    continue;
                }
                long now = System.currentTimeMillis();
                int first = "LOL".equals(cfg.provider) ? 1 : 0;
                boolean auto = "AUTO".equals(cfg.provider);
                int pick = first;
                if (auto && blockedUntil[pick] > now)
                    pick = 1 - pick;
                if (blockedUntil[pick] > now) {
                    pause(2000);
                    continue;
                }
                try {
                    // the position is rounded to about 1 km before it leaves the phone
                    String url = String.format(Locale.US, URLS[pick], q[0], q[1],
                            (int) Math.min(250, Math.ceil(q[2]) + 1));
                    List<Report> r = FeedParser.parse(get(url, 8 << 20), NAMES[pick]);
                    apply(r);
                    lastData = System.currentTimeMillis();
                    status = NAMES[pick] + ": " + r.size() + " aircraft";
                    following(pick, r);
                    // adsb.lol allows only a small number of anonymous requests per day
                    if (pick == 1)
                        wait = Math.max(wait, Limits.LOL_FLOOR_SEC * 1000L);
                    intervalMs = wait;
                } catch (HttpError e) {
                    long block = e.code == 429 ? 30000 : 120000;
                    if (e.code == 429 && e.retryAfterSec > 0)
                        block = Math.max(block, Math.min(3600, e.retryAfterSec) * 1000L);
                    blockedUntil[pick] = now + block;
                    status = NAMES[pick] + (e.code == 429 ? ": request limit reached, pausing " + block / 1000 + " s"
                            : ": " + e.getMessage());
                } catch (Exception e) {
                    blockedUntil[pick] = now + 15000;
                    status = NAMES[pick] + ": " + brief(e);
                }
                pause(wait);
            }
        }
    }

    static String brief(Exception e) {
        String m = e.getMessage();
        return m == null ? e.getClass().getSimpleName() : m;
    }

    /** A readsb or dump1090 aircraft.json on the local network. */
    static final class JsonUrl extends Worker {
        private final String url;

        JsonUrl(Store s, String url) {
            super(s);
            this.url = url.trim();
        }

        @Override
        public void run() {
            while (alive) {
                try {
                    if (!url.startsWith("http://") && !url.startsWith("https://"))
                        throw new IOException("enter an http:// address in Setup");
                    List<Report> r = FeedParser.parse(get(url, 8 << 20), "receiver");
                    apply(r);
                    lastData = System.currentTimeMillis();
                    status = "receiver JSON: " + r.size() + " aircraft";
                    pause(1500);
                } catch (Exception e) {
                    status = "receiver JSON: " + brief(e);
                    pause(5000);
                }
            }
        }
    }

    /** TCP receivers: RTL-SDR I/Q through an rtl_tcp server, or Beast, AVR and SBS decoder outputs. */
    static final class Tcp extends Worker {
        private final String mode, host;
        private final int port;
        private final double gainDb;
        private final ModeS decoder = new ModeS();
        private volatile Socket socket;
        private int frames;
        private long rateStart;

        Tcp(Store s, Config c) {
            super(s);
            mode = c.local;
            host = c.host.trim();
            port = c.port;
            gainDb = c.gainDb;
        }

        void reference(double lat, double lon) {
            synchronized (decoder) {
                decoder.setReference(lat, lon);
            }
        }

        @Override
        void close() {
            Socket s = socket;
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                    status = "closed";
                }
            }
        }

        private boolean frame(byte[] f) {
            long now = System.currentTimeMillis();
            Report r;
            synchronized (decoder) {
                r = decoder.decode(f, now, "RTLTCP".equals(mode) ? "SDR" : "receiver");
            }
            if (r == null)
                return false;
            frames++;
            apply(r);
            return true;
        }

        private void rate() {
            long now = System.currentTimeMillis();
            if (now - rateStart >= 3000) {
                status = mode + " connected: " + (frames * 1000L / Math.max(1, now - rateStart)) + " messages/s";
                frames = 0;
                rateStart = now;
            }
        }

        @Override
        public void run() {
            while (alive) {
                try {
                    status = mode + ": connecting to " + host + ":" + port;
                    Socket s = new Socket();
                    socket = s;
                    s.connect(new InetSocketAddress(host, port), 5000);
                    s.setSoTimeout("RTLTCP".equals(mode) ? 5000 : 60000);
                    status = mode + " connected";
                    rateStart = System.currentTimeMillis();
                    frames = 0;
                    if ("RTLTCP".equals(mode))
                        iq(s);
                    else if ("BEAST".equals(mode))
                        beast(s);
                    else
                        lines(s);
                    if (alive)
                        status = mode + ": connection closed";
                } catch (Exception e) {
                    if (alive)
                        status = mode + ": " + brief(e);
                } finally {
                    close();
                }
                if (alive)
                    pause(3000);
            }
        }

        private static void command(OutputStream o, int cmd, int value) throws IOException {
            o.write(new byte[] { (byte) cmd, (byte) (value >> 24), (byte) (value >> 16), (byte) (value >> 8),
                    (byte) value });
        }

        private void iq(Socket s) throws IOException {
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 1 << 18));
            byte[] header = new byte[12];
            in.readFully(header);
            if (header[0] != 'R' || header[1] != 'T' || header[2] != 'L' || header[3] != '0')
                throw new IOException("not an rtl_tcp server");
            OutputStream o = s.getOutputStream();
            command(o, 0x02, 2000000);
            command(o, 0x01, 1090000000);
            command(o, 0x08, 0);
            if (gainDb < 0) {
                command(o, 0x03, 0);
            } else {
                command(o, 0x03, 1);
                command(o, 0x04, (int) Math.round(gainDb * 10));
            }
            o.flush();
            Demodulator d = new Demodulator();
            Demodulator.Sink sink = new Demodulator.Sink() {
                @Override
                public boolean frame(byte[] message) {
                    return Tcp.this.frame(message);
                }
            };
            byte[] block = new byte[1 << 15];
            while (alive) {
                in.readFully(block);
                d.process(block, block.length, sink);
                rate();
            }
        }

        private void beast(Socket s) throws IOException {
            InputStream in = s.getInputStream();
            RawFrames.Beast b = new RawFrames.Beast();
            byte[] block = new byte[4096];
            int n;
            while (alive && (n = in.read(block)) > 0) {
                for (int i = 0; i < n; i++) {
                    byte[] m = b.push(block[i]);
                    if (m != null)
                        frame(m);
                }
                rate();
            }
        }

        private void lines(Socket s) throws IOException {
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "US-ASCII"));
            StringBuilder line = new StringBuilder();
            int ch;
            while (alive && (ch = in.read()) >= 0) {
                if (ch != '\n') {
                    if (line.length() < 512)
                        line.append((char) ch);
                    continue;
                }
                if ("AVR".equals(mode)) {
                    byte[] m = RawFrames.avr(line.toString());
                    if (m != null)
                        frame(m);
                } else {
                    Report r = SbsParser.parse(line.toString().trim(), "receiver");
                    if (r != null) {
                        frames++;
                        apply(r);
                    }
                }
                line.setLength(0);
                rate();
            }
        }
    }

    /** An RTL-SDR dongle on this phone, read directly over USB by the built-in driver. */
    static final class Usb extends Worker {
        private final RtlUsb usb;
        private final ModeS decoder = new ModeS();
        private int frames;
        private long rateStart = System.currentTimeMillis();
        private volatile int perSecond;

        Usb(Store s, Config c, Context atak, Context plugin) {
            super(s);
            usb = new RtlUsb(atak, plugin, c.gainDb, c.ppm, c.rtlAgc, new RtlUsb.Frames() {
                @Override
                public boolean frame(byte[] message) {
                    return Usb.this.frame(message);
                }
            });
        }

        void reference(double lat, double lon) {
            synchronized (decoder) {
                decoder.setReference(lat, lon);
            }
        }

        private boolean frame(byte[] f) {
            long now = System.currentTimeMillis();
            Report r;
            synchronized (decoder) {
                r = decoder.decode(f, now, "SDR");
            }
            if (r == null)
                return false;
            frames++;
            apply(r);
            if (now - rateStart >= 3000) {
                perSecond = (int) (frames * 1000L / Math.max(1, now - rateStart));
                frames = 0;
                rateStart = now;
            }
            return true;
        }

        @Override
        String describe() {
            String s = "USB: " + usb.state();
            return usb.receiving() ? s + ", " + perSecond + " messages/s" : s;
        }

        @Override
        void close() {
            usb.stop();
        }

        @Override
        public void run() {
            usb.run();
        }
    }

    /** GDL90 over UDP (Stratux, Sentry and other portable ADS-B receivers). */
    static final class Gdl extends Worker {
        private final int port;
        private volatile DatagramSocket socket;

        Gdl(Store s, int port) {
            super(s);
            this.port = port;
        }

        @Override
        void close() {
            if (socket != null)
                socket.close();
        }

        @Override
        public void run() {
            byte[] b = new byte[4096];
            while (alive) {
                try {
                    DatagramSocket d = new DatagramSocket(null);
                    socket = d;
                    d.setReuseAddress(true);
                    d.bind(new InetSocketAddress(port));
                    d.setSoTimeout(5000);
                    status = "GDL90: listening on UDP " + port;
                    while (alive) {
                        DatagramPacket p = new DatagramPacket(b, b.length);
                        try {
                            d.receive(p);
                        } catch (SocketTimeoutException e) {
                            status = "GDL90: nothing received on UDP " + port;
                            continue;
                        }
                        List<Report> r = Gdl90.parse(p.getData(), p.getLength(), "GDL90");
                        apply(r);
                        lastData = System.currentTimeMillis();
                        status = "GDL90: receiving";
                    }
                } catch (Exception e) {
                    if (alive) {
                        status = "GDL90: " + brief(e);
                        pause(5000);
                    }
                } finally {
                    close();
                }
            }
        }
    }

    /** Looks up scheduled routes by callsign, one request every two seconds. */
    static final class Routes extends Worker {
        final Map<Integer, AlertEngine.Route> known = new ConcurrentHashMap<Integer, AlertEngine.Route>();
        private final Map<String, Object> cache = new ConcurrentHashMap<String, Object>();
        private final Map<Integer, String> wanted = new ConcurrentHashMap<Integer, String>();

        Routes(Store s) {
            super(s);
        }

        void want(int icao, String callsign) {
            if (!callsign.matches("[A-Z]{3}[0-9][0-9A-Z]{0,4}"))
                return;
            Object c = cache.get(callsign);
            if (c instanceof AlertEngine.Route)
                known.put(icao, (AlertEngine.Route) c);
            else if (c == null && wanted.size() < 100)
                wanted.put(icao, callsign);
        }

        @Override
        public void run() {
            while (alive) {
                Map.Entry<Integer, String> next = null;
                for (Map.Entry<Integer, String> e : wanted.entrySet()) {
                    next = e;
                    break;
                }
                if (next != null) {
                    String cs = next.getValue();
                    int icao = next.getKey();
                    wanted.remove(icao);
                    if (cache.size() > 2000)
                        cache.clear();
                    try {
                        AlertEngine.Route r = RouteParser.parse(
                                get("https://api.adsbdb.com/v0/callsign/" + URLEncoder.encode(cs, "UTF-8"), 65536));
                        cache.put(cs, r == null ? "" : r);
                        if (r != null)
                            known.put(icao, r);
                        status = "route lookup working";
                    } catch (HttpError e) {
                        if (e.code == 404)
                            cache.put(cs, "");
                        status = "route lookup: " + e.getMessage();
                    } catch (Exception e) {
                        status = "route lookup: " + brief(e);
                    }
                }
                pause(2000);
            }
        }
    }
}
