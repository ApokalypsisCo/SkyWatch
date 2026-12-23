package com.skywatch.atak.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.Map;

/**
 * Offline aircraft database: sorted address index in memory, records on disk.
 * File: "SWD1", count, count addresses, count offsets, records (u16 length + UTF-8, tab separated:
 * registration, type, flags, description, operator, list class, list category, tags).
 */
public final class AircraftDb implements Closeable, Store.Enricher {

    public static final class Record {
        public int icao;
        public String reg, type, desc, operator, listClass, listCategory, tags;
        public int flags;
    }

    private static final int MAGIC = 0x53574431;
    private final RandomAccessFile file;
    private final File path;
    private final int[] keys, offs;
    private final long base;

    public AircraftDb(File f) throws IOException {
        path = f;
        DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 65536));
        int n;
        try {
            if (in.readInt() != MAGIC)
                throw new IOException("not an aircraft database");
            n = in.readInt();
            if (n < 0 || n > 3000000 || n * 8L > f.length())
                throw new IOException("corrupt aircraft database");
            keys = new int[n];
            offs = new int[n];
            for (int i = 0; i < n; i++)
                keys[i] = in.readInt();
            for (int i = 0; i < n; i++)
                offs[i] = in.readInt();
        } finally {
            in.close();
        }
        base = 8 + n * 8L;
        file = new RandomAccessFile(f, "r");
    }

    public int size() {
        return keys.length;
    }

    public synchronized Record lookup(int icao) {
        int i = Arrays.binarySearch(keys, icao);
        if (i < 0)
            return null;
        try {
            file.seek(base + offs[i]);
            byte[] b = new byte[file.readUnsignedShort()];
            file.readFully(b);
            return record(icao, new String(b, "UTF-8"));
        } catch (IOException e) {
            return null;
        }
    }

    private static Record record(int icao, String s) {
        String[] f = s.split("\t", -1);
        if (f.length < 8)
            return null;
        Record r = new Record();
        r.icao = icao;
        r.reg = f[0];
        r.type = f[1];
        r.flags = f[2].length() == 0 ? 0 : Integer.parseInt(f[2]);
        r.desc = f[3];
        r.operator = f[4];
        r.listClass = f[5];
        r.listCategory = f[6];
        r.tags = f[7];
        return r;
    }

    @Override
    public void enrich(Aircraft a) {
        Record r = lookup(a.icao);
        if (r == null)
            return;
        if (r.reg.length() > 0)
            a.reg = r.reg;
        if (r.type.length() > 0)
            a.typeCode = r.type;
        if (r.desc.length() > 0)
            a.desc = r.desc;
        if (r.operator.length() > 0)
            a.operator = r.operator;
        a.listClass = r.listClass;
        a.listCategory = r.listCategory;
        a.tags = r.tags;
        a.dbFlags |= r.flags;
    }

    /** The file's last-changed time; changes when the database is replaced. */
    public long stamp() {
        return path.lastModified();
    }

    /**
     * Searches registration, address, type, description and operator. Every word typed must be found, in
     * any order; a phrase in quotes must match as written. Slow (reads the whole file): call off the UI thread.
     */
    public List<Record> search(String query, int limit) throws IOException {
        List<Record> out = new ArrayList<Record>();
        String q = query.trim().toUpperCase(Locale.US);
        if (q.length() < 2)
            return out;
        String qReg = Words.compact(q);
        Words.Query words = Words.parse(query);
        int[] byOffset = new int[keys.length];
        long[] order = new long[keys.length];
        for (int i = 0; i < keys.length; i++)
            order[i] = ((long) offs[i] << 32) | i;
        Arrays.sort(order);
        for (int i = 0; i < keys.length; i++)
            byOffset[i] = (int) order[i];
        List<Record> loose = new ArrayList<Record>();
        FileInputStream fis = new FileInputStream(path);
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(fis, 65536));
            long skip = base;
            while (skip > 0)
                skip -= in.skip(skip);
            long pos = 0;
            for (int k = 0; k < keys.length && out.size() < limit; k++) {
                int idx = byOffset[k];
                while (pos < offs[idx])
                    pos += in.skip(offs[idx] - pos);
                byte[] b = new byte[in.readUnsignedShort()];
                in.readFully(b);
                pos += 2 + b.length;
                Record r = record(keys[idx], new String(b, "UTF-8"));
                if (r == null)
                    continue;
                String reg = Words.compact(r.reg);
                Aircraft a = new Aircraft(r.icao);
                if (reg.equals(qReg) || a.hex().equals(q) || (qReg.length() >= 3 && reg.equals("N" + qReg)))
                    out.add(0, r);
                else if (loose.size() < limit && ((qReg.length() >= 2 && reg.startsWith(qReg)) || r.type.equalsIgnoreCase(q)
                        || Words.matches(words, r.reg + " " + r.type + " " + r.desc + " " + r.operator)))
                    loose.add(r);
            }
        } finally {
            fis.close();
        }
        for (Record r : loose)
            if (out.size() < limit)
                out.add(r);
        return out;
    }

    /** The records for these registrations (letters and digits only, upper case), found in one pass over the file. */
    public Map<String, Record> byRegistration(Set<String> regs) throws IOException {
        Map<String, Record> out = new HashMap<String, Record>();
        if (regs.isEmpty())
            return out;
        int[] byOffset = new int[keys.length];
        long[] order = new long[keys.length];
        for (int i = 0; i < keys.length; i++)
            order[i] = ((long) offs[i] << 32) | i;
        Arrays.sort(order);
        for (int i = 0; i < keys.length; i++)
            byOffset[i] = (int) order[i];
        FileInputStream fis = new FileInputStream(path);
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(fis, 65536));
            long skip = base;
            while (skip > 0)
                skip -= in.skip(skip);
            long pos = 0;
            for (int k = 0; k < keys.length && out.size() < regs.size(); k++) {
                int idx = byOffset[k];
                while (pos < offs[idx])
                    pos += in.skip(offs[idx] - pos);
                byte[] b = new byte[in.readUnsignedShort()];
                in.readFully(b);
                pos += 2 + b.length;
                Record r = record(keys[idx], new String(b, "UTF-8"));
                if (r == null || r.reg.length() == 0)
                    continue;
                String reg = Words.compact(r.reg);
                if (regs.contains(reg))
                    out.put(reg, r);
            }
        } finally {
            fis.close();
        }
        return out;
    }

    @Override
    public synchronized void close() throws IOException {
        file.close();
    }

    // ---------------------------------------------------------------- builder

    /**
     * Builds a database file.
     * @param aircraftCsv tar1090-db aircraft.csv (already un-gzipped): hex;reg;type;flags;description;year;owner
     * @param alertCsv optional plane-alert-db.csv, or null
     */
    public static int build(InputStream aircraftCsv, InputStream alertCsv, File out) throws IOException {
        Map<Integer, String[]> alerts = new HashMap<Integer, String[]>();
        if (alertCsv != null)
            readAlerts(alertCsv, alerts);
        File blob = new File(out.getPath() + ".blob");
        File tmp = new File(out.getPath() + ".tmp");
        int[] hex = new int[1 << 16], off = new int[1 << 16];
        int n = 0;
        try {
            DataOutputStream b = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(blob), 65536));
            try {
                BufferedReader r = new BufferedReader(new InputStreamReader(aircraftCsv, "UTF-8"));
                String line;
                while ((line = r.readLine()) != null) {
                    String[] f = line.split(";", -1);
                    if (f.length < 5)
                        continue;
                    int icao = FeedParser.parseHex(f[0]);
                    if (icao < 0)
                        continue;
                    String[] al = alerts.remove(icao);
                    String reg = f[1].trim(), type = f[2].trim(), desc = f[4].trim();
                    String op = f.length > 6 ? f[6].trim() : "";
                    int flags = flags(f[3].trim());
                    if (al == null && reg.length() == 0 && type.length() == 0 && op.length() == 0 && flags == 0)
                        continue;
                    if (n == hex.length) {
                        hex = Arrays.copyOf(hex, n * 2);
                        off = Arrays.copyOf(off, n * 2);
                    }
                    hex[n] = icao;
                    off[n] = b.size();
                    write(b, reg, type, flags, desc, op, al);
                    n++;
                }
                // aircraft present only in the interesting-aircraft list
                for (Map.Entry<Integer, String[]> e : alerts.entrySet()) {
                    if (n == hex.length) {
                        hex = Arrays.copyOf(hex, n * 2);
                        off = Arrays.copyOf(off, n * 2);
                    }
                    hex[n] = e.getKey();
                    off[n] = b.size();
                    write(b, "", "", 0, "", "", e.getValue());
                    n++;
                }
            } finally {
                b.close();
            }
            if (n < 1)
                throw new IOException("no aircraft records found in the input");
            long[] order = new long[n];
            for (int i = 0; i < n; i++)
                order[i] = ((long) hex[i] << 32) | i;
            Arrays.sort(order);
            int unique = 0;
            for (int i = 0; i < n; i++)
                if (i == 0 || (order[i] >>> 32) != (order[i - 1] >>> 32))
                    order[unique++] = order[i];
            DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 65536));
            InputStream bin = new FileInputStream(blob);
            try {
                o.writeInt(MAGIC);
                o.writeInt(unique);
                for (int i = 0; i < unique; i++)
                    o.writeInt((int) (order[i] >>> 32));
                for (int i = 0; i < unique; i++)
                    o.writeInt(off[(int) order[i]]);
                byte[] chunk = new byte[65536];
                int k;
                while ((k = bin.read(chunk)) > 0)
                    o.write(chunk, 0, k);
            } finally {
                bin.close();
                o.close();
            }
            if (out.exists() && !out.delete())
                throw new IOException("cannot replace " + out);
            if (!tmp.renameTo(out))
                throw new IOException("cannot write " + out);
            return unique;
        } finally {
            if (blob.exists() && !blob.delete())
                blob.deleteOnExit();
            if (tmp.exists() && !tmp.delete())
                tmp.deleteOnExit();
        }
    }

    private static int flags(String f) {
        int v = 0;
        for (int i = 0; i < f.length() && i < 4; i++)
            if (f.charAt(i) == '1')
                v |= 1 << i;
        return v;
    }

    private static void write(DataOutputStream b, String reg, String type, int flags, String desc, String op,
            String[] al) throws IOException {
        // al: reg, operator, description, type, class, tags, category
        String cls = "", cat = "", tags = "";
        if (al != null) {
            if (reg.length() == 0)
                reg = al[0];
            if (al[1].length() > 0)
                op = al[1];
            if (desc.length() == 0)
                desc = al[2];
            if (type.length() == 0)
                type = al[3];
            cls = al[4];
            tags = al[5];
            cat = al[6];
        }
        String s = clean(reg) + '\t' + clean(type) + '\t' + flags + '\t' + clean(desc) + '\t' + clean(op) + '\t'
                + clean(cls) + '\t' + clean(cat) + '\t' + clean(tags);
        byte[] bytes = s.getBytes("UTF-8");
        if (bytes.length > 2000)
            bytes = (clean(reg) + '\t' + clean(type) + '\t' + flags + "\t\t\t" + clean(cls) + "\t\t").getBytes("UTF-8");
        b.writeShort(bytes.length);
        b.write(bytes);
    }

    private static String clean(String s) {
        return s.replace('\t', ' ').replace('\n', ' ');
    }

    private static void readAlerts(InputStream in, Map<Integer, String[]> out) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        String header = r.readLine();
        if (header == null)
            return;
        List<String> h = splitCsv(header);
        for (int i = 0; i < h.size(); i++)
            h.set(i, h.get(i).replace("$", "").replace("#", "").trim().toUpperCase(Locale.US));
        int hex = h.indexOf("ICAO"), reg = h.indexOf("REGISTRATION"), op = h.indexOf("OPERATOR"),
                desc = h.indexOf("TYPE"), type = h.indexOf("ICAO TYPE"), cls = h.indexOf("CMPG"),
                t1 = h.indexOf("TAG 1"), t2 = h.indexOf("TAG 2"), t3 = h.indexOf("TAG 3"),
                cat = h.indexOf("CATEGORY");
        if (hex < 0)
            throw new IOException("interesting-aircraft list has no ICAO column");
        String line;
        while ((line = r.readLine()) != null) {
            List<String> f = splitCsv(line);
            int icao = FeedParser.parseHex(get(f, hex));
            if (icao < 0)
                continue;
            StringBuilder tags = new StringBuilder();
            for (int c : new int[] { t1, t2, t3 }) {
                String v = get(f, c);
                if (v.length() > 0)
                    tags.append(tags.length() > 0 ? ", " : "").append(v);
            }
            out.put(icao, new String[] { get(f, reg), get(f, op), get(f, desc), get(f, type), get(f, cls),
                    tags.toString(), get(f, cat) });
        }
    }

    private static String get(List<String> f, int i) {
        return i >= 0 && i < f.size() ? f.get(i).trim() : "";
    }

    static List<String> splitCsv(String line) {
        List<String> out = new ArrayList<String>();
        StringBuilder b = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (q) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        b.append('"');
                        i++;
                    } else
                        q = false;
                } else
                    b.append(c);
            } else if (c == '"')
                q = true;
            else if (c == ',') {
                out.add(b.toString());
                b.setLength(0);
            } else
                b.append(c);
        }
        out.add(b.toString());
        return out;
    }
}
