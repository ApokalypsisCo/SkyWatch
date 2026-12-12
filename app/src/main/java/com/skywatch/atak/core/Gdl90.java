package com.skywatch.atak.core;

import java.util.ArrayList;
import java.util.List;

/** GDL90 traffic reports, as sent over UDP port 4000 by Stratux, Sentry and similar receivers. */
public final class Gdl90 {
    private static final int[] TABLE = new int[256];
    static {
        for (int i = 0; i < 256; i++) {
            int c = i << 8;
            for (int k = 0; k < 8; k++)
                c = (c & 0x8000) != 0 ? (c << 1) ^ 0x1021 : c << 1;
            TABLE[i] = c & 0xFFFF;
        }
    }

    private Gdl90() {
    }

    static int crc(byte[] d, int len) {
        int c = 0;
        for (int i = 0; i < len; i++)
            c = (TABLE[c >> 8] ^ (c << 8) ^ (d[i] & 0xFF)) & 0xFFFF;
        return c;
    }

    public static List<Report> parse(byte[] data, int len, String source) {
        List<Report> out = new ArrayList<Report>();
        byte[] f = new byte[512];
        int n = -1;
        boolean esc = false;
        for (int i = 0; i < len; i++) {
            byte b = data[i];
            if (b == 0x7E) {
                if (n > 2) {
                    Report r = message(f, n);
                    if (r != null) {
                        r.source = source;
                        out.add(r);
                    }
                }
                n = 0;
                esc = false;
                continue;
            }
            if (n < 0)
                continue;
            if (b == 0x7D) {
                esc = true;
                continue;
            }
            if (esc) {
                b ^= 0x20;
                esc = false;
            }
            if (n < f.length)
                f[n++] = b;
        }
        return out;
    }

    private static Report message(byte[] f, int n) {
        int fcs = (f[n - 2] & 0xFF) | ((f[n - 1] & 0xFF) << 8);
        if (crc(f, n - 2) != fcs || f[0] != 20 || n - 2 < 28)
            return null;
        int addrType = f[1] & 0x0F;
        int addr = ((f[2] & 0xFF) << 16) | ((f[3] & 0xFF) << 8) | (f[4] & 0xFF);
        if (addrType != 0 && addrType != 2)
            addr |= 0x1000000;
        Report r = new Report(addr, "");
        double lat = signed24(f, 5) * 180.0 / 8388608;
        double lon = signed24(f, 8) * 180.0 / 8388608;
        int nic = (f[13] & 0xFF) >> 4;
        if (nic != 0 || lat != 0 || lon != 0) {
            r.lat = lat;
            r.lon = lon;
        }
        int alt = ((f[11] & 0xFF) << 4) | ((f[12] & 0xFF) >> 4);
        if (alt != 0xFFF)
            r.altFt = alt * 25 - 1000;
        int misc = f[12] & 0x0F;
        r.onGround = (misc & 8) == 0;
        int h = ((f[14] & 0xFF) << 4) | ((f[15] & 0xFF) >> 4);
        if (h != 0xFFF)
            r.speedKt = h;
        int v = ((f[15] & 0x0F) << 8) | (f[16] & 0xFF);
        if (v != 0x800)
            r.vertFpm = ((v << 20) >> 20) * 64;
        if ((misc & 3) != 0)
            r.track = (f[17] & 0xFF) * 360.0 / 256;
        int e = f[18] & 0xFF;
        if (e >= 1 && e <= 7)
            r.emitter = "A" + e;
        else if (e >= 9 && e <= 15)
            r.emitter = "B" + (e - 8);
        r.callsign = new String(f, 19, 8, java.nio.charset.Charset.forName("US-ASCII")).trim();
        // GDL90 has no squawk, but carries the emergency code the squawk would have raised
        r.emergencyFeed = true;
        switch ((f[27] & 0xFF) >> 4) {
        case 1: // general emergency
        case 2: // medical
        case 3: // minimum fuel
        case 6: // downed aircraft
            r.squawk = "7700";
            break;
        case 4: // no communications
            r.squawk = "7600";
            break;
        case 5: // unlawful interference
            r.squawk = "7500";
            break;
        default:
            break;
        }
        return r;
    }

    private static int signed24(byte[] f, int o) {
        int v = ((f[o] & 0xFF) << 16) | ((f[o + 1] & 0xFF) << 8) | (f[o + 2] & 0xFF);
        return (v << 8) >> 8;
    }
}
