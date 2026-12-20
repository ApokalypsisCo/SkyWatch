package com.skywatch.atak;

import android.util.Log;

import com.atakmap.android.importfiles.sort.ImportResolver;

import java.io.File;
import java.util.Locale;
import java.util.Set;

/**
 * Lets ATAK hand a received SkyWatch package to SkyWatch. It only recognises the SkyWatch file inside a
 * data package, copies it to SkyWatch's import folder and tells the user. It never changes the watch
 * list or pictures itself: the user is asked first. Every failure answers "not mine".
 */
final class ShareImporter extends ImportResolver {
    private static final String TAG = "SkyWatch";
    private final Engine engine;

    ShareImporter(Engine engine) {
        // the (extension, folder, display name, icon) form exists in every ATAK version; the boolean form does not
        super(".swpack", "SkyWatch", "SkyWatch package", null);
        this.engine = engine;
    }

    @Override
    public boolean match(File file) {
        try {
            return file != null && file.isFile() && file.getName().toLowerCase(Locale.US).endsWith(".swpack")
                    && com.skywatch.atak.core.SharePack.inspect(file) != null;
        } catch (Throwable t) {
            Log.w(TAG, "package check failed", t);
            return false;
        }
    }

    @Override
    public boolean beginImport(File file) {
        try {
            return engine.packageReceived(file);
        } catch (Throwable t) {
            Log.w(TAG, "package import failed", t);
            return false;
        }
    }

    @Override
    public boolean beginImport(File file, Set<ImportResolver.SortFlags> flags) {
        return beginImport(file);
    }

    @Override
    public String getDisplayableName() {
        return "SkyWatch package";
    }
}
