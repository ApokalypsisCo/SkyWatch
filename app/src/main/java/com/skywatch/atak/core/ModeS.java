package com.skywatch.atak.core;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Mode S / ADS-B (1090 MHz extended squitter) message decoder.
 * Handles identification, airborne and surface position (CPR), velocity, altitude, squawk
 * and the selected heading in target state messages.
 */
public final class ModeS {
    private static final int POLY = 0xFFF409;
    private static final int[] CRC = new int[256];
    static {
        for (int i = 0; i < 256; i++) {
            int c = i << 16;
            for (int k = 0; k < 8; k++)
                c = (c & 0x800000) != 0 ? (c << 1) ^ POLY : c << 1;
            CRC[i] = c & 0xFFFFFF;
        }
    }

    private static final class State {
        int evenLat, evenLon, oddLat, oddLon;
        long evenTime, oddTime;
        boolean evenSurface, oddSurface;
        double lat = Double.NaN, lon = Double.NaN;
        long posTime;
        long seen;          // last time this address passed a clean CRC
        int sightings;
    }

    private final Map<Integer, State> states = new HashMap<Integer, State>();
    private double refLat = Double.NaN, refLon = Double.NaN;
    private long lastPurge;

    /** Receiver location, used for surface positions and to reject impossible decodes. */
    public void setReference(double lat, double lon) {
        refLat = lat;
        refLon = lon;
    }

    public static int crc(byte[] m, int len) {
        int c = 0;
        for (int i = 0; i < len - 3; i++)
            c = ((c << 8) ^ CRC[((c >> 16) ^ m[i]) & 0xFF]) & 0xFFFFFF;
        return c ^ (((m[len - 3] & 0xFF) << 16) | ((m[len - 2] & 0xFF) << 8) | (m[len - 1] & 0xFF));
    }

    private static int bits(byte[] m, int first, int count) {
        // first is 1-based, as in the Mode S specification
        int v = 0;
        for (int i = first - 1; i < first - 1 + count; i++)
            v = (v << 1) | ((m[i >> 3] >> (7 - (i & 7))) & 1);
        return v;
    }

    /** @return a report, or null if the frame is invalid or carries nothing usable. */
    public Report decode(byte[] m, long now, String source) {
        if (m == null || (m.length != 7 && m.length != 14))
            return null;
        int df = (m[0] & 0xFF) >> 3;
        int expected = df >= 16 ? 14 : 7;
        if (m.length != expected)
            return null;
        purge(now);
        int syndrome = crc(m, m.length);
        if (df == 17 || df == 18) {
            if (syndrome != 0)
                return null;
            if (df == 18) {
                int cf = m[0] & 7;
                if (cf != 0 && cf != 1 && cf != 6)
                    return null;
            }
            int icao = bits(m, 9, 24);
            if (df == 18 && (m[0] & 7) == 1)
                icao |= 0x1000000;
            State s = state(icao, now);
            s.seen = now;
            s.sightings += 2;
            Report r = new Report(icao, source);
            extended(m, r, s, now);
            return r;
        }
        if (df == 11) {
            // interrogator code may be overlaid on the low 7 bits
            if ((syndrome & 0xFFFF80) != 0)
                return null;
            int icao = bits(m, 9, 24);
            State s = state(icao, now);
            if (syndrome == 0) {
                s.seen = now;
                s.sightings++;
            }
            return s.sightings >= 2 ? new Report(icao, source) : null;
        }
        if (df == 0 || df == 4 || df == 5 || df == 16 || df == 20 || df == 21) {
            // address is overlaid on the parity: only accept aircraft already confirmed
            State s = states.get(syndrome);
            if (s == null || s.sightings < 2 || now - s.seen > 60000)
                return null;
            Report r = new Report(syndrome, source);
            if (df == 5 || df == 21) {
                r.squawk = squawk(bits(m, 20, 13));
            } else {
                r.altFt = altitude13(bits(m, 20, 13));
            }
            if (df == 4 || df == 5 || df == 20 || df == 21) {
                int fs = m[0] & 7;
                if (fs == 1 || fs == 3)
                    r.onGround = true;
                else if (fs == 0 || fs == 2)
                    r.onGround = false;
            }
            return r;
        }
        return null;
    }

    private State state(int icao, long now) {
        State s = states.get(icao);
        if (s == null) {
            s = new State();
            s.seen = now;
            states.put(icao, s);
        }
        return s;
    }

    private void purge(long now) {
        if (now - lastPurge < 30000)
            return;
        lastPurge = now;
        Iterator<State> it = states.values().iterator();
        while (it.hasNext())
            if (now - it.next().seen > 120000)
                it.remove();
    }

    private void extended(byte[] m, Report r, State s, long now) {
        int tc = bits(m, 33, 5);
        if (tc >= 1 && tc <= 4) {
            int ca = bits(m, 38, 3);
            if (ca != 0)
                r.emitter = "" + "DCBA".charAt(tc - 1) + ca;
            String chars = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ##### ###############0123456789######";
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 8; i++)
                b.append(chars.charAt(bits(m, 41 + i * 6, 6)));
            r.callsign = b.toString().replace("#", "").trim();
        } else if (tc >= 5 && tc <= 8) {
            r.onGround = true;
            r.speedKt = movement(bits(m, 38, 7));
            if (bits(m, 45, 1) == 1)
                r.track = bits(m, 46, 7) * 360.0 / 128;
            position(m, r, s, now, true);
        } else if ((tc >= 9 && tc <= 18) || (tc >= 20 && tc <= 22)) {
            r.onGround = false;
            int a = bits(m, 41, 12);
            if (tc <= 18) {
                // 12-bit field is the 13-bit AC code without the M bit
                r.altFt = altitude13(((a & 0xFC0) << 1) | (a & 0x3F));
            } else if (a != 0) {
                r.geomAltFt = a * 3.28084;
            }
            position(m, r, s, now, false);
        } else if (tc == 19) {
            velocity(m, r);
        } else if (tc == 28 && bits(m, 38, 3) == 1) {
            r.squawk = squawk(bits(m, 44, 13));
        } else if (tc == 29 && bits(m, 38, 2) == 1) {
            // target state and status, version 2: selected heading
            if (bits(m, 62, 1) == 1) {
                int raw = bits(m, 63, 9);
                double h = raw * 180.0 / 256;
                if (h >= 0 && h < 360)
                    r.selectedHeading = h;
            }
        }
    }

    private static void velocity(byte[] m, Report r) {
        int sub = bits(m, 38, 3);
        if (sub == 1 || sub == 2) {
            int ve = bits(m, 47, 10), vn = bits(m, 58, 10);
            if (ve != 0 && vn != 0) {
                double mult = sub == 2 ? 4 : 1;
                double x = (ve - 1) * mult * (bits(m, 46, 1) == 1 ? -1 : 1);
                double y = (vn - 1) * mult * (bits(m, 57, 1) == 1 ? -1 : 1);
                r.speedKt = Math.hypot(x, y);
                r.track = (Math.toDegrees(Math.atan2(x, y)) + 360) % 360;
            }
        } else if (sub == 3 || sub == 4) {
            if (bits(m, 46, 1) == 1)
                r.track = bits(m, 47, 10) * 360.0 / 1024;
            int as = bits(m, 58, 10);
            if (as != 0)
                r.speedKt = (as - 1) * (sub == 4 ? 4 : 1);
        }
        int vr = bits(m, 70, 9);
        if (vr != 0)
            r.vertFpm = (vr - 1) * 64 * (bits(m, 69, 1) == 1 ? -1 : 1);
    }

    private static double movement(int v) {
        if (v == 0 || v > 124)
            return Double.NaN;
        if (v == 1)
            return 0;
        if (v <= 8)
            return 0.125 + (v - 2) * 0.125;
        if (v <= 12)
            return 1 + (v - 9) * 0.25;
        if (v <= 38)
            return 2 + (v - 13) * 0.5;
        if (v <= 93)
            return 15 + (v - 39);
        if (v <= 108)
            return 70 + (v - 94) * 2;
        if (v <= 123)
            return 100 + (v - 109) * 5;
        return 175;
    }

    /** 13-bit altitude code (C1 A1 C2 A2 C4 A4 M B1 Q B2 D2 B4 D4) to feet. */
    static double altitude13(int f) {
        if (f == 0 || (f & 0x40) != 0)
            return Double.NaN;      // absent, or metric
        if ((f & 0x10) != 0) {
            int n = ((f & 0x1F80) >> 2) | ((f & 0x20) >> 1) | (f & 0x0F);
            return n * 25 - 1000;
        }
        // Gillham (100 ft) coding
        int c1 = (f >> 12) & 1, a1 = (f >> 11) & 1, c2 = (f >> 10) & 1, a2 = (f >> 9) & 1;
        int c4 = (f >> 8) & 1, a4 = (f >> 7) & 1, b1 = (f >> 5) & 1;
        int b2 = (f >> 3) & 1, d2 = (f >> 2) & 1, b4 = (f >> 1) & 1, d4 = f & 1;
        int gray500 = (d2 << 7) | (d4 << 6) | (a1 << 5) | (a2 << 4) | (a4 << 3) | (b1 << 2) | (b2 << 1) | b4;
        int gray100 = (c1 << 2) | (c2 << 1) | c4;
        int n500 = fromGray(gray500);
        int n100 = fromGray(gray100);
        if (n100 == 0 || n100 == 5 || n100 == 6)
            return Double.NaN;
        if (n100 == 7)
            n100 = 5;
        if ((n500 & 1) != 0)
            n100 = 6 - n100;
        return n500 * 500 + n100 * 100 - 1300;
    }

    private static int fromGray(int g) {
        for (int s = g >> 1; s != 0; s >>= 1)
            g ^= s;
        return g;
    }

    /** 13-bit identity code to the four octal squawk digits. */
    static String squawk(int f) {
        int a = ((f >> 11) & 1) | (((f >> 9) & 1) << 1) | (((f >> 7) & 1) << 2);
        int b = ((f >> 5) & 1) | (((f >> 3) & 1) << 1) | (((f >> 1) & 1) << 2);
        int c = ((f >> 12) & 1) | (((f >> 10) & 1) << 1) | (((f >> 8) & 1) << 2);
        int d = ((f >> 4) & 1) | (((f >> 2) & 1) << 1) | ((f & 1) << 2);
        return "" + a + b + c + d;
    }

    private static double mod(double a, double b) {
        double r = a % b;
        return r < 0 ? r + b : r;
    }

    static int nl(double lat) {
        double a = Math.abs(lat);
        if (a < 1e-8)
            return 59;
        if (a > 87)
            return 1;
        if (a == 87)
            return 2;
        double x = 1 - (1 - Math.cos(Math.PI / 30)) / Math.pow(Math.cos(Math.toRadians(a)), 2);
        return (int) Math.floor(2 * Math.PI / Math.acos(x));
    }

    private void position(byte[] m, Report r, State s, long now, boolean surface) {
        boolean odd = bits(m, 54, 1) == 1;
        int lat = bits(m, 55, 17), lon = bits(m, 72, 17);
        if (odd) {
            s.oddLat = lat;
            s.oddLon = lon;
            s.oddTime = now;
            s.oddSurface = surface;
        } else {
            s.evenLat = lat;
            s.evenLon = lon;
            s.evenTime = now;
            s.evenSurface = surface;
        }
        double[] p = null;
        // local decode against the last known position of this aircraft
        if (!Double.isNaN(s.lat) && now - s.posTime < 60000)
            p = local(lat, lon, odd, surface, s.lat, s.lon);
        if (p != null && Geo.distance(s.lat, s.lon, p[0], p[1]) > 1000 + (now - s.posTime) * 0.7)
            p = null;       // faster than 700 m/s: not credible
        if (p == null && s.evenTime > 0 && s.oddTime > 0 && s.evenSurface == s.oddSurface
                && Math.abs(s.evenTime - s.oddTime) <= (surface ? 25000 : 10000)) {
            p = global(s, odd, surface);
            if (p != null && !Double.isNaN(refLat)
                    && Geo.distance(refLat, refLon, p[0], p[1]) > 600 * Geo.NM)
                p = null;   // beyond radio range of the receiver
        }
        if (p != null) {
            s.lat = r.lat = p[0];
            s.lon = r.lon = p[1];
            s.posTime = now;
        }
    }

    private double[] local(int latCpr, int lonCpr, boolean odd, boolean surface, double rLat, double rLon) {
        double span = surface ? 90 : 360;
        double dLat = span / (odd ? 59 : 60);
        double yz = latCpr / 131072.0;
        double j = Math.floor(rLat / dLat) + Math.floor(0.5 + mod(rLat, dLat) / dLat - yz);
        double lat = dLat * (j + yz);
        if (Math.abs(lat) > 90)
            return null;
        double dLon = span / Math.max(nl(lat) - (odd ? 1 : 0), 1);
        double xz = lonCpr / 131072.0;
        double k = Math.floor(rLon / dLon) + Math.floor(0.5 + mod(rLon, dLon) / dLon - xz);
        double lon = dLon * (k + xz);
        return new double[] { lat, mod(lon + 180, 360) - 180 };
    }

    private double[] global(State s, boolean odd, boolean surface) {
        if (surface && Double.isNaN(refLat))
            return null;
        double span = surface ? 90 : 360;
        double y0 = s.evenLat / 131072.0, y1 = s.oddLat / 131072.0;
        double j = Math.floor(59 * y0 - 60 * y1 + 0.5);
        double lat0 = span / 60 * (mod(j, 60) + y0);
        double lat1 = span / 59 * (mod(j, 59) + y1);
        if (surface) {
            if (Math.abs(lat0 - 90 - refLat) < Math.abs(lat0 - refLat))
                lat0 -= 90;
            if (Math.abs(lat1 - 90 - refLat) < Math.abs(lat1 - refLat))
                lat1 -= 90;
        } else {
            if (lat0 >= 270)
                lat0 -= 360;
            if (lat1 >= 270)
                lat1 -= 360;
        }
        if (Math.abs(lat0) > 90 || Math.abs(lat1) > 90 || nl(lat0) != nl(lat1))
            return null;
        double lat = odd ? lat1 : lat0;
        int n = nl(lat);
        int ni = Math.max(n - (odd ? 1 : 0), 1);
        double x0 = s.evenLon / 131072.0, x1 = s.oddLon / 131072.0;
        double mm = Math.floor(x0 * (n - 1) - x1 * n + 0.5);
        double lon = span / ni * (mod(mm, ni) + (odd ? x1 : x0));
        if (surface) {
            double best = lon;
            for (int q = 0; q < 4; q++) {
                double c = mod(lon + q * 90 + 180, 360) - 180;
                if (Math.abs(Geo.angleDiff(c, refLon)) < Math.abs(Geo.angleDiff(best, refLon)))
                    best = c;
            }
            lon = best;
        }
        return new double[] { lat, mod(lon + 180, 360) - 180 };
    }
}
