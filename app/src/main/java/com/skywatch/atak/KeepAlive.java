package com.skywatch.atak;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import com.atakmap.coremap.log.Log;
import com.skywatch.atak.core.Json;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Helps ATAK keep running and receiving with the screen off, and records why it stopped when it
 * does not: a CPU wake lock while tracking, the battery-optimisation exemption, Android's own
 * record of how ATAK's last processes ended, and a small session record so an unclean end shows.
 */
final class KeepAlive {
    private static final String TAG = "SkyWatchKeepAlive";

    private final Context atak;
    private final File sessionFile;
    private final String version;
    private PowerManager.WakeLock cpu;
    private WifiManager.WifiLock wifi;
    private String lockProblem = "";
    private volatile String previous = "";
    private String exits;                               // looked up once; it only changes when ATAK restarts
    private long started;
    private long lastWrite;

    KeepAlive(Context atak, File dir, String version) {
        this.atak = atak;
        this.version = version;
        sessionFile = new File(dir, "session.json");
        previous = readPrevious();
        started = System.currentTimeMillis();
        write(false);
    }

    // ------------------------------------------------------------ wake locks

    /** Hold or release the locks that keep the CPU (and, for network feeds, Wi-Fi) running. */
    synchronized void hold(boolean cpuOn, boolean wifiOn) {
        try {
            if (cpuOn && cpu == null) {
                PowerManager pm = (PowerManager) atak.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    cpu = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SkyWatch:receiver");
                    cpu.setReferenceCounted(false);
                    cpu.acquire();
                }
            } else if (!cpuOn && cpu != null) {
                if (cpu.isHeld())
                    cpu.release();
                cpu = null;
            }
            if (wifiOn && wifi == null) {
                WifiManager wm = (WifiManager) atak.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL, "SkyWatch:wifi");
                    wifi.setReferenceCounted(false);
                    wifi.acquire();
                }
            } else if (!wifiOn && wifi != null) {
                if (wifi.isHeld())
                    wifi.release();
                wifi = null;
            }
            lockProblem = "";
        } catch (RuntimeException e) {                     // usually a SecurityException: ATAK lacks WAKE_LOCK
            lockProblem = String.valueOf(e.getMessage());
            Log.w(TAG, "wake lock refused: " + e);
            cpu = null;
            wifi = null;
        }
    }

    synchronized boolean cpuHeld() {
        return cpu != null && cpu.isHeld();
    }

    // ------------------------------------------------------------ battery optimisation

    boolean batteryExempt() {
        try {
            PowerManager pm = (PowerManager) atak.getSystemService(Context.POWER_SERVICE);
            return pm != null && Build.VERSION.SDK_INT >= 23 && pm.isIgnoringBatteryOptimizations(atak.getPackageName());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Opens ATAK's own page in Android's app settings, where Battery can be set to Unrestricted. The system's
     * one-tap "allow background use" dialog only works for an app that holds that permission itself, and
     * SkyWatch runs inside ATAK, so it cannot ask for ATAK. Falls back to the list of optimised apps.
     */
    String requestExemption() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + atak.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            atak.startActivity(i);
            return "Tap Battery, then choose Unrestricted (or Don't optimise)";
        } catch (RuntimeException e) {
            return openBatterySettings();
        }
    }

    String openBatterySettings() {
        if (Build.VERSION.SDK_INT < 23)
            return "Open Android Settings, Apps, ATAK, Battery and allow background use";
        try {
            Intent i = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            atak.startActivity(i);
            return "Find ATAK in the list and set it to Not optimised";
        } catch (RuntimeException e) {
            return "Open Android Settings, Apps, ATAK, Battery and allow background use";
        }
    }

    // ------------------------------------------------------------ session record

    /** Called about every 30 s while running. */
    void heartbeat() {
        long now = System.currentTimeMillis();
        if (now - lastWrite >= 30000)
            write(false);
    }

    /** Called when SkyWatch closes normally. */
    void close() {
        hold(false, false);
        write(true);
    }

    private void write(boolean clean) {
        lastWrite = System.currentTimeMillis();
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("version", version);
        m.put("start", started);
        m.put("alive", lastWrite);
        m.put("clean", clean);
        m.put("battery", batteryPercent());
        m.put("freeMb", freeMemoryMb());
        m.put("thermal", thermal());
        try {
            FileOutputStream o = new FileOutputStream(sessionFile);
            try {
                o.write(Json.write(m).getBytes("UTF-8"));
            } finally {
                o.close();
            }
        } catch (IOException e) {
            Log.w(TAG, "could not write the session record: " + e);
        }
    }

    private String readPrevious() {
        if (!sessionFile.exists())
            return "";
        try {
            FileInputStream in = new FileInputStream(sessionFile);
            byte[] b = new byte[(int) Math.min(4096, sessionFile.length())];
            int n = in.read(b);
            in.close();
            Object parsed = Json.parse(new String(b, 0, Math.max(0, n), "UTF-8"));
            if (!(parsed instanceof Map))
                return "";
            Map<?, ?> m = (Map<?, ?>) parsed;
            if (Json.bool(m, "clean", true))
                return "";
            long start = (long) Json.num(m, "start", 0), alive = (long) Json.num(m, "alive", 0);
            return String.format(Locale.US, "The last SkyWatch session did not close normally. It ran %d min and was last "
                    + "seen %s. Then: battery %d%%, %d MB free memory, heat level %s.",
                    Math.max(0, (alive - start) / 60000), new java.text.SimpleDateFormat("EEE HH:mm", Locale.US)
                            .format(new java.util.Date(alive)),
                    (int) Json.num(m, "battery", -1), (int) Json.num(m, "freeMb", -1), Json.str(m, "thermal", "?"));
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------ report

    String report() {
        StringBuilder b = new StringBuilder();
        b.append("Background running: ").append(batteryExempt() ? "ATAK is exempt from battery optimisation"
                : "ATAK is NOT exempt from battery optimisation (Android may stop it)").append('\n');
        b.append("CPU wake lock: ").append(cpuHeld() ? "held" : lockProblem.length() > 0
                ? "refused (" + lockProblem + ")" : "not held").append('\n');
        b.append("Battery ").append(batteryPercent()).append("%, free memory ").append(freeMemoryMb())
                .append(" MB, heat level ").append(thermal()).append('\n');
        if (previous.length() > 0)
            b.append('\n').append(previous).append('\n');
        if (exits == null)
            exits = exitReasons();
        String exits2 = exits;
        if (exits2.length() > 0)
            b.append("\nHow Android last ended ATAK:\n").append(exits2);
        return b.toString().trim();
    }

    private int batteryPercent() {
        try {
            Intent i = atak.registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null)
                return -1;
            int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            return level < 0 ? -1 : level * 100 / scale;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private long freeMemoryMb() {
        try {
            ActivityManager am = (ActivityManager) atak.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.availMem / (1024 * 1024);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** NONE, LIGHT, MODERATE, SEVERE, CRITICAL, EMERGENCY or SHUTDOWN (Android 10 and later). */
    private String thermal() {
        if (Build.VERSION.SDK_INT < 29)
            return "n/a";
        try {
            PowerManager pm = (PowerManager) atak.getSystemService(Context.POWER_SERVICE);
            int t = (Integer) PowerManager.class.getMethod("getCurrentThermalStatus").invoke(pm);
            String[] names = { "none", "light", "moderate", "severe", "critical", "emergency", "shutdown" };
            return t >= 0 && t < names.length ? names[t] : String.valueOf(t);
        } catch (Exception e) {
            return "n/a";
        }
    }

    /** Android 11 and later keeps a record of why each process of an app ended. Called by reflection. */
    private String exitReasons() {
        if (Build.VERSION.SDK_INT < 30)
            return "";
        try {
            ActivityManager am = (ActivityManager) atak.getSystemService(Context.ACTIVITY_SERVICE);
            Method get = ActivityManager.class.getMethod("getHistoricalProcessExitReasons", String.class, int.class,
                    int.class);
            List<?> list = (List<?>) get.invoke(am, null, 0, 4);
            StringBuilder b = new StringBuilder();
            for (Object o : list) {
                Class<?> c = o.getClass();
                int reason = (Integer) c.getMethod("getReason").invoke(o);
                long when = (Long) c.getMethod("getTimestamp").invoke(o);
                int status = (Integer) c.getMethod("getStatus").invoke(o);
                b.append(new java.text.SimpleDateFormat("EEE HH:mm", Locale.US).format(new java.util.Date(when)))
                        .append(": ").append(explain(reason, status)).append('\n');
            }
            return b.toString();
        } catch (Exception e) {
            return "";
        }
    }

    static String explain(int reason, int status) {
        switch (reason) {
            case 1: return "ATAK closed itself";
            case 2: return "killed by a signal (" + status + "); " + (status == 9
                    ? "often a phone-maker's battery manager or Android's background limit" : "see ATAK logs");
            case 3: return "Android ran out of memory and ended ATAK";
            case 4: return "ATAK crashed (Java); the ATAK log has the cause";
            case 5: return "ATAK crashed (native code)";
            case 6: return "ATAK stopped responding (ANR)";
            case 7: return "ATAK failed to start";
            case 8: return "ended after a permission change";
            case 9: return "ended for using too many resources";
            case 10: return "you or another app closed it";
            case 11: return "stopped from Settings";
            case 12: return "ended because a dependency ended";
            case 13: return "ended for another reason";
            case 14: return "frozen by the system";
            case 15: return "ended by a package change";
            case 16: return "ended by an app update";
            default: return "unknown reason " + reason;
        }
    }
}
