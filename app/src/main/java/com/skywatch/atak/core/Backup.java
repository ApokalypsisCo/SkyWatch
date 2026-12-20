package com.skywatch.atak.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * One-file backup of the user's own data: settings (which include the watch list), notes on aircraft and
 * the pictures they added. The database, recordings and alert history are left out on purpose.
 */
public final class Backup {
    public static final String MARK = "skywatch-backup.txt";
    private static final long FILE_MAX = 20L * 1024 * 1024;
    private static final long TOTAL_MAX = 300L * 1024 * 1024;

    private Backup() {
    }

    /** True for the only names a backup may hold or restore. */
    static boolean allowed(String name) {
        if (name.equals(MARK) || name.equals("config.json") || name.equals("notes.json"))
            return true;
        if (!name.startsWith("photos/") || name.endsWith("/") || name.contains("..") || name.contains("\\")
                || name.contains("//"))
            return false;
        return name.matches("photos/(aircraft/)?[A-Za-z0-9._ -]{1,80}");
    }

    public static void create(File zip, File dir, String version) throws IOException {
        File parent = zip.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs())
            throw new IOException("cannot create " + parent);
        ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip));
        try {
            byte[] note = ("SkyWatch backup made by version " + version + "\n").getBytes("UTF-8");
            out.putNextEntry(new ZipEntry(MARK));
            out.write(note);
            out.closeEntry();
            add(out, new File(dir, "config.json"), "config.json");
            add(out, new File(dir, "notes.json"), "notes.json");
            File photos = new File(dir, "photos");
            File[] top = photos.listFiles();
            if (top != null)
                for (File f : top) {
                    if (f.isFile())
                        add(out, f, "photos/" + f.getName());
                    else if (f.isDirectory() && f.getName().equals("aircraft")) {
                        File[] own = f.listFiles();
                        if (own != null)
                            for (File g : own)
                                if (g.isFile())
                                    add(out, g, "photos/aircraft/" + g.getName());
                    }
                }
        } finally {
            out.close();
        }
    }

    private static void add(ZipOutputStream out, File f, String name) throws IOException {
        if (!f.isFile() || !allowed(name))
            return;
        out.putNextEntry(new ZipEntry(name));
        InputStream in = new FileInputStream(f);
        try {
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0)
                out.write(b, 0, n);
        } finally {
            in.close();
        }
        out.closeEntry();
    }

    /** Checks that a zip is a SkyWatch backup. Returns null when it is, otherwise the reason. */
    public static String check(File zip) {
        ZipFile z = null;
        try {
            z = new ZipFile(zip);
            if (z.getEntry(MARK) == null || z.getEntry("config.json") == null)
                return "That is not a SkyWatch backup";
            return null;
        } catch (IOException e) {
            return "That is not a zip file SkyWatch can read";
        } finally {
            close(z);
        }
    }

    /**
     * Unpacks a backup into the SkyWatch folder. Only the settings, notes and pictures it should hold are
     * written; anything else in the zip is ignored. Returns null when it worked, otherwise the reason.
     */
    public static String restore(File zip, File dir) {
        String bad = check(zip);
        if (bad != null)
            return bad;
        ZipFile z = null;
        try {
            z = new ZipFile(zip);
            long total = 0;
            for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements();) {
                ZipEntry e = en.nextElement();
                if (!allowed(e.getName()) || e.getName().equals(MARK))
                    continue;
                if (e.getSize() > FILE_MAX || (total += Math.max(0, e.getSize())) > TOTAL_MAX)
                    return "That backup is larger than SkyWatch expects";
            }
            for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements();) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (e.isDirectory() || !allowed(name) || name.equals(MARK))
                    continue;
                File target = new File(dir, name);
                File parent = target.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs())
                    return "Cannot create " + parent;
                File tmp = new File(parent, target.getName() + ".part");
                InputStream in = z.getInputStream(e);
                OutputStream o = new FileOutputStream(tmp);
                try {
                    byte[] b = new byte[16384];
                    long n = 0;
                    int r;
                    while ((r = in.read(b)) > 0) {
                        n += r;
                        if (n > FILE_MAX) {
                            tmp.delete();
                            return "That backup is larger than SkyWatch expects";
                        }
                        o.write(b, 0, r);
                    }
                } finally {
                    o.close();
                    in.close();
                }
                if (target.exists() && !target.delete()) {
                    tmp.delete();
                    return "Cannot replace " + target.getName();
                }
                if (!tmp.renameTo(target))
                    return "Cannot write " + target.getName();
            }
            return null;
        } catch (IOException e) {
            return "Restore failed: " + e.getMessage();
        } finally {
            close(z);
        }
    }

    private static void close(ZipFile z) {
        if (z != null)
            try {
                z.close();
            } catch (IOException e) {
                // nothing to do
            }
    }
}
