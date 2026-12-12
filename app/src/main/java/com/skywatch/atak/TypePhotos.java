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
 * Offline pictures by ICAO type code. A file in tools/skywatch/photos on the device wins over one
 * built into the plugin. credits.tsv beside the pictures holds code, author, license and source page.
 */
final class TypePhotos {
    private static final String[] EXT = {".jpg", ".png"};

    private final Context plugin;
    private final File dir;

    TypePhotos(Context plugin, File dir) {
        this.plugin = plugin;
        this.dir = dir;
    }

    /** Adds the picture and its credit, or nothing. Returns whether a picture was added. */
    boolean addTo(Ui ui, LinearLayout parent, String typeCode) {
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
            ImageView v = new ImageView(ui.c);
            v.setImageBitmap(b);
            v.setAdjustViewBounds(true);
            v.setMaxHeight(ui.dp(220));
            parent.addView(v, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            String credit = credit(own, code);
            ui.note(parent, "Representative " + code + " picture, not necessarily this aircraft."
                    + (credit.length() > 0 ? "\n" + credit : ""));
            return true;
        }
        return false;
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
                        return "Photo: " + p[1].replaceFirst("^(?i)(photo|photographer):\\s*", "") + ", " + p[2] + "\n" + p[3];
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
