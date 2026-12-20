package com.skywatch.atak;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.widget.ImageView;
import android.widget.LinearLayout;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Locale;

/**
 * Offline pictures by ICAO type code, and the user's own pictures of single aircraft. A file in
 * tools/skywatch/photos on the device wins over one built into the plugin. Pictures of one aircraft
 * live in tools/skywatch/photos/aircraft, named by registration (or HEX-ADDRESS) in capitals.
 * credits.tsv beside the pictures holds code or key, author, license and source page.
 */
final class TypePhotos {
    private static final String[] EXT = {".jpg", ".png"};

    private final Context plugin;
    private final File dir;

    TypePhotos(Context plugin, File dir) {
        this.plugin = plugin;
        this.dir = dir;
    }

    /** Key used for a single aircraft's picture: its registration, or HEX- and its address. */
    static String aircraftKey(String reg, String hex) {
        String r = reg == null ? "" : reg.toUpperCase(Locale.US).replaceAll("[^A-Z0-9]", "");
        if (r.length() > 0)
            return r.length() > 12 ? r.substring(0, 12) : r;
        String h = hex == null ? "" : hex.toUpperCase(Locale.US).replaceAll("[^A-F0-9]", "");
        return h.length() == 0 ? null : "HEX-" + h;
    }

    private File own(boolean aircraft, String key) {
        if (key == null)
            return null;
        File d = aircraft ? new File(dir, "aircraft") : dir;
        for (String ext : EXT) {
            File f = new File(d, key + ext);
            if (f.isFile())
                return f;
        }
        return null;
    }

    /** Whether the user has put a picture of their own in for this type code or aircraft key. */
    boolean has(boolean aircraft, String key) {
        return own(aircraft, key) != null;
    }

    boolean hasAircraft(String reg, String hex) {
        return has(true, aircraftKey(reg, hex)) || (reg != null && reg.length() > 0 && has(true, aircraftKey("", hex)));
    }

    /** Adds the picture and its credit, or nothing. Returns whether a picture was added. */
    boolean addTo(Ui ui, LinearLayout parent, String typeCode) {
        return addTo(ui, parent, typeCode, null, null);
    }

    /** As above, but a picture the user added of this very aircraft comes before the type picture. */
    boolean addTo(Ui ui, LinearLayout parent, String typeCode, String reg, String hex) {
        String[] keys = { aircraftKey(reg, hex), aircraftKey("", hex) };
        for (String key : keys) {
            File f = own(true, key);
            if (f == null)
                continue;
            Bitmap b = decode(f, null);
            if (b == null)
                continue;
            show(ui, parent, b);
            String credit = credit(true, key);
            ui.note(parent, "Your picture of this aircraft." + (credit.length() > 0 ? "\n" + credit : ""));
            return true;
        }
        if (typeCode == null)
            return false;
        String code = typeCode.trim().toUpperCase(Locale.US);
        if (!code.matches("[A-Z0-9]{2,4}"))
            return false;
        for (String ext : EXT) {
            File f = new File(dir, code + ext);
            boolean own = f.isFile();
            Bitmap b = decode(own ? f : null, "photos/" + code + ext);
            if (b == null)
                continue;
            show(ui, parent, b);
            String credit = credit(own, code);
            ui.note(parent, "Representative " + code + " picture, not necessarily this aircraft."
                    + (credit.length() > 0 ? "\n" + credit : ""));
            return true;
        }
        return false;
    }

    private void show(Ui ui, LinearLayout parent, Bitmap b) {
        ImageView v = new ImageView(ui.c);
        v.setImageBitmap(b);
        v.setAdjustViewBounds(true);
        v.setMaxHeight(ui.dp(220));
        parent.addView(v, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    /**
     * Copies a picture the user chose into the photos folder, shrunk to at most 1280 pixels and saved
     * as a JPEG, which also drops any location data in the original. Returns null when it worked,
     * otherwise a reason. Runs on the calling thread.
     */
    String save(File source, boolean aircraft, String key, String credit) {
        if (key == null)
            return "No registration or address to name the picture";
        if (!aircraft && !key.matches("[A-Z0-9]{2,4}"))
            return "A type code has 2 to 4 letters or digits";
        try {
            Bitmap b = decode(source, null);
            if (b == null)
                return "That file is not a picture SkyWatch can read";
            b = upright(b, source);
            File d = aircraft ? new File(dir, "aircraft") : dir;
            if (!d.isDirectory() && !d.mkdirs())
                return "Cannot create " + d;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, 88, out);
            for (String ext : EXT)
                new File(d, key + ext).delete();
            java.io.FileOutputStream w = new java.io.FileOutputStream(new File(d, key + ".jpg"));
            try {
                w.write(out.toByteArray());
            } finally {
                w.close();
            }
            setCredit(key, credit);
            return null;
        } catch (IOException e) {
            return "Could not save the picture: " + e.getMessage();
        } catch (OutOfMemoryError e) {
            return "That picture is too large";
        }
    }

    /** Turns a phone-camera picture the right way up, using the orientation recorded in the file. */
    private static Bitmap upright(Bitmap b, File source) {
        int degrees = 0;
        try {
            int o = new android.media.ExifInterface(source.getPath())
                    .getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
            if (o == android.media.ExifInterface.ORIENTATION_ROTATE_90)
                degrees = 90;
            else if (o == android.media.ExifInterface.ORIENTATION_ROTATE_180)
                degrees = 180;
            else if (o == android.media.ExifInterface.ORIENTATION_ROTATE_270)
                degrees = 270;
        } catch (IOException e) {
            return b;
        }
        if (degrees == 0)
            return b;
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.postRotate(degrees);
        return Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
    }

    /** Deletes the user's own picture, bringing back the bundled one for a type. */
    void remove(boolean aircraft, String key) {
        File d = aircraft ? new File(dir, "aircraft") : dir;
        if (key == null)
            return;
        for (String ext : EXT)
            new File(d, key + ext).delete();
        try {
            setCredit(key, null);
        } catch (IOException e) {
            // the credit line is harmless if it stays
        }
    }

    private void setCredit(String key, String credit) throws IOException {
        File f = new File(dir, "credits.tsv");
        StringBuilder keep = new StringBuilder();
        if (f.isFile()) {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            try {
                String s;
                while ((s = r.readLine()) != null)
                    if (!s.startsWith(key + "\t") && s.length() > 0)
                        keep.append(s).append('\n');
            } finally {
                r.close();
            }
        }
        if (credit != null && credit.trim().length() > 0)
            keep.append(key).append('\t').append(credit.trim().replaceAll("[\\t\\r\\n]+", " ")).append("\t\t\n");
        if (keep.length() == 0) {
            f.delete();
            return;
        }
        java.io.FileOutputStream w = new java.io.FileOutputStream(f);
        try {
            w.write(keep.toString().getBytes("UTF-8"));
        } finally {
            w.close();
        }
    }

    private InputStream open(File f, String asset) throws IOException {
        return f != null ? new FileInputStream(f) : plugin.getAssets().open(asset);
    }

    private Bitmap decode(File f, String asset) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            InputStream in = open(f, asset);
            try {
                BitmapFactory.decodeStream(in, null, o);
            } finally {
                in.close();
            }
            if (o.outWidth <= 0)
                return null;
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / sample > 1280)
                sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            in = open(f, asset);
            try {
                return BitmapFactory.decodeStream(in, null, o);
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return null; // no picture for this type
        }
    }

    private String credit(boolean own, String code) {
        File f = new File(dir, "credits.tsv");
        if (own && !f.isFile())
            return "";
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    open(own ? f : null, "photos/credits.tsv"), "UTF-8"));
            try {
                String s;
                while ((s = r.readLine()) != null) {
                    String[] p = s.split("\t", -1);
                    if (p.length >= 4 && p[0].equalsIgnoreCase(code))
                        return "Photo: " + p[1].replaceFirst("^(?i)(photo|photographer):\\s*", "")
                                + (p[2].length() > 0 ? ", " + p[2] : "") + (p[3].length() > 0 ? "\n" + p[3] : "");
                }
            } finally {
                r.close();
            }
        } catch (IOException e) {
            return "";
        }
        return "";
    }
}
