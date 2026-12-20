package com.skywatch.atak.core;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * A zip for handing a watch list and/or the user's own aircraft pictures to other people. It never
 * holds settings, zones, the centre point or notes, and importing it only adds to what the other
 * device already has (the watch list can be replaced if the user chooses).
 */
public final class SharePack {
    public static final String MARK = "skywatch-share.txt";
    private static final long FILE_MAX = 20L * 1024 * 1024;
    private static final long TOTAL_MAX = 300L * 1024 * 1024;

    private SharePack() {
    }

    public static final class Info {
        public String watchJson;          // null when the package has no watch list
        public int photos;                // pictures, not counting credits
    }

    private static boolean allowed(String name) {
        return name.equals(MARK) || name.equals("watchlist.json")
                || (name.startsWith("photos/") && Backup.allowed(name));
    }

    private static boolean isPicture(String name) {
        String n = name.toLowerCase(java.util.Locale.US);
        return name.startsWith("photos/") && (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png"));
    }

    /** How many of the user's own pictures there are to share. */
    public static int ownPhotos(File dir) {
        int n = 0;
        for (File d : new File[] { new File(dir, "photos"), new File(dir, "photos/aircraft") }) {
            File[] f = d.listFiles();
            if (f != null)
                for (File x : f)
                    if (x.isFile() && isPicture("photos/" + x.getName()))
                        n++;
        }
        return n;
    }

    /** Name of the SkyWatch file inside the ATAK data package. */
    public static final String INNER = "SkyWatch/skywatch-share.swpack";

    /**
     * Writes a package as an ATAK data package (a zip with a manifest), so a teammate's ATAK unpacks it on
     * arrival and hands the SkyWatch file inside to SkyWatch. watchJson may be null; photos says whether to
     * include the user's own pictures.
     */
    public static void create(File zip, File dir, String watchJson, boolean photos, String version, String name)
            throws IOException {
        File parent = zip.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs())
            throw new IOException("cannot create " + parent);
        File inner = new File(parent, "skywatch-share.tmp");
        createBare(inner, dir, watchJson, photos, version);
        ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip));
        try {
            String uid = java.util.UUID.randomUUID().toString();
            String safe = name.replaceAll("[^A-Za-z0-9._ -]", "");
            String xml = "<MissionPackageManifest version=\"2\"><Configuration>"
                    + "<Parameter name=\"uid\" value=\"" + uid + "\"/>"
                    + "<Parameter name=\"name\" value=\"" + safe + "\"/>"
                    + "<Parameter name=\"onReceiveImport\" value=\"true\"/>"
                    + "<Parameter name=\"onReceiveDelete\" value=\"true\"/>"
                    + "</Configuration><Contents><Content ignore=\"false\" zipEntry=\"" + INNER + "\"/></Contents>"
                    + "</MissionPackageManifest>";
            put(out, "MANIFEST/manifest.xml", xml.getBytes("UTF-8"));
            put(out, INNER, bytes(inner));
        } finally {
            out.close();
            inner.delete();
        }
    }

    /** The SkyWatch zip on its own, without the data package wrapper. */
    public static void createBare(File zip, File dir, String watchJson, boolean photos, String version)
            throws IOException {
        ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip));
        try {
            put(out, MARK, ("SkyWatch share package made by version " + version + "\n").getBytes("UTF-8"));
            if (watchJson != null)
                put(out, "watchlist.json", watchJson.getBytes("UTF-8"));
            if (photos) {
                File credits = new File(dir, "photos/credits.tsv");
                for (File d : new File[] { new File(dir, "photos"), new File(dir, "photos/aircraft") }) {
                    boolean air = d.getName().equals("aircraft");
                    File[] f = d.listFiles();
                    if (f != null)
                        for (File x : f) {
                            String name = "photos/" + (air ? "aircraft/" : "") + x.getName();
                            if (x.isFile() && isPicture(name) && allowed(name))
                                put(out, name, bytes(x));
                        }
                }
                if (credits.isFile())
                    put(out, "photos/credits.tsv", bytes(credits));
            }
        } finally {
            out.close();
        }
    }

    private static void put(ZipOutputStream out, String name, byte[] data) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(data);
        out.closeEntry();
    }

    private static byte[] bytes(File f) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0)
                o.write(b, 0, n);
            return o.toByteArray();
        } finally {
            in.close();
        }
    }

    private interface Sink {
        void entry(String name, InputStream in) throws IOException;
    }

    private static final class Keep extends java.io.FilterInputStream {
        Keep(InputStream in) {
            super(in);
        }

        @Override
        public void close() {
            // the zip around this one is still being read
        }
    }

    /** Streams the entries of a SkyWatch zip, looking inside a data package wrapper if there is one. */
    private static void walk(InputStream raw, Sink sink, boolean[] unwrapped) throws IOException {
        ZipInputStream z = new ZipInputStream(raw);
        ZipEntry e;
        while ((e = z.getNextEntry()) != null) {
            String name = e.getName();
            if (name.equals(INNER) && !unwrapped[0]) {
                unwrapped[0] = true;
                walk(new Keep(z), sink, unwrapped);
            } else if (!e.isDirectory())
                sink.entry(name, new Keep(z));
        }
    }

    private static byte[] limited(InputStream in, long max) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) {
            if (o.size() + n > max)
                throw new IOException("too large");
            o.write(b, 0, n);
        }
        return o.toByteArray();
    }

    /** Reads what a package holds, or returns null when the file is not a SkyWatch share package. */
    public static Info inspect(File zip) {
        if (zip.length() > TOTAL_MAX)
            return null;
        final Info info = new Info();
        final boolean[] marked = new boolean[1];
        InputStream in = null;
        try {
            in = new FileInputStream(zip);
            walk(in, new Sink() {
                @Override
                public void entry(String name, InputStream s) throws IOException {
                    if (name.equals(MARK)) {
                        marked[0] = true;
                    } else if (!marked[0]) {
                        return;
                    } else if (name.equals("watchlist.json")) {
                        info.watchJson = new String(limited(s, 2000000), "UTF-8");
                    } else if (allowed(name) && isPicture(name)) {
                        info.photos++;
                    }
                }
            }, new boolean[1]);
        } catch (IOException e) {
            return null;
        } finally {
            if (in != null)
                try {
                    in.close();
                } catch (IOException e) {
                    // nothing to do
                }
        }
        return marked[0] ? info : null;
    }

    /** Adds the package's pictures and credits to the SkyWatch folder. Returns pictures added, or -1 on failure. */
    public static int importPhotos(File zip, final File dir) {
        final int[] added = new int[1];
        final boolean[] marked = new boolean[1];
        final long[] total = new long[1];
        final Map<String, String>[] credits = new Map[1];
        InputStream in = null;
        try {
            in = new FileInputStream(zip);
            walk(in, new Sink() {
                @Override
                public void entry(String name, InputStream s) throws IOException {
                    if (name.equals(MARK)) {
                        marked[0] = true;
                        return;
                    }
                    if (!marked[0] || !name.startsWith("photos/") || !allowed(name))
                        return;
                    if (name.equals("photos/credits.tsv")) {
                        credits[0] = lines(new java.io.ByteArrayInputStream(limited(s, 2000000)));
                        return;
                    }
                    if (!isPicture(name))
                        return;
                    File target = new File(dir, name);
                    File parent = target.getParentFile();
                    if (!parent.isDirectory() && !parent.mkdirs())
                        throw new IOException("cannot create " + parent);
                    File tmp = new File(parent, target.getName() + ".part");
                    OutputStream o = new FileOutputStream(tmp);
                    long n = 0;
                    try {
                        byte[] b = new byte[16384];
                        int r;
                        while ((r = s.read(b)) > 0) {
                            n += r;
                            total[0] += r;
                            if (n > FILE_MAX || total[0] > TOTAL_MAX)
                                throw new IOException("too large");
                            o.write(b, 0, r);
                        }
                    } catch (IOException e) {
                        o.close();
                        tmp.delete();
                        throw e;
                    }
                    o.close();
                    String key = target.getName().replaceFirst("\\.[A-Za-z]+$", "");
                    for (String ext : new String[] { ".jpg", ".jpeg", ".png" })
                        new File(parent, key + ext).delete();
                    if (!tmp.renameTo(target))
                        throw new IOException("cannot write " + target);
                    added[0]++;
                }
            }, new boolean[1]);
            if (!marked[0])
                return -1;
            if (credits[0] != null && !credits[0].isEmpty())
                mergeCredits(new File(dir, "photos/credits.tsv"), credits[0]);
            return added[0];
        } catch (IOException e) {
            return -1;
        } finally {
            if (in != null)
                try {
                    in.close();
                } catch (IOException e) {
                    // nothing to do
                }
        }
    }

    /** Credit lines by their first column (the picture's name). */
    private static Map<String, String> lines(InputStream in) throws IOException {
        Map<String, String> m = new LinkedHashMap<String, String>();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        try {
            String s;
            while ((s = r.readLine()) != null) {
                int t = s.indexOf('\t');
                if (t > 0 && s.length() < 2000)
                    m.put(s.substring(0, t).toUpperCase(java.util.Locale.US), s);
            }
        } finally {
            r.close();
        }
        return m;
    }

    private static void mergeCredits(File f, Map<String, String> incoming) throws IOException {
        Map<String, String> all = f.isFile() ? lines(new FileInputStream(f)) : new LinkedHashMap<String, String>();
        all.putAll(incoming);
        StringBuilder b = new StringBuilder();
        for (String s : all.values())
            b.append(s).append('\n');
        OutputStream o = new FileOutputStream(f);
        try {
            o.write(b.toString().getBytes("UTF-8"));
        } finally {
            o.close();
        }
    }
}
