package com.skywatch.atak.usb;

import android.content.Context;

import com.atakmap.coremap.log.Log;

import java.io.File;

/**
 * Loads SkyWatch's native library from the plugin's own library directory, using an absolute
 * path as the ATAK SDK's hellojni sample and its security guidance require.
 */
final class NativeLoader {
    private static final String TAG = "SkyWatchNative";
    private static boolean tried, loaded;
    private static String problem = "";

    private NativeLoader() {
    }

    /** @return true if the library is loaded; otherwise problem() says why. */
    static synchronized boolean load(Context pluginContext) {
        if (tried)
            return loaded;
        tried = true;
        try {
            String dir = pluginContext.getPackageManager()
                    .getApplicationInfo(pluginContext.getPackageName(), 0).nativeLibraryDir;
            File lib = new File(dir, System.mapLibraryName("skywatch_rtl"));
            if (!lib.exists()) {
                problem = "this build has no USB driver library for this phone";
            } else {
                System.load(lib.getAbsolutePath());
                loaded = true;
            }
        } catch (Throwable t) {          // UnsatisfiedLinkError is an Error, not an Exception
            problem = "USB driver could not be loaded: " + t.getMessage();
            Log.w(TAG, problem);
        }
        return loaded;
    }

    static synchronized String problem() {
        return problem;
    }
}
