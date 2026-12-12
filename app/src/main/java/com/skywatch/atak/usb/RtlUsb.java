package com.skywatch.atak.usb;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.Build;

import com.atakmap.coremap.log.Log;
import com.skywatch.atak.core.Demodulator;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.HashMap;

/**
 * Reads an RTL-SDR dongle plugged into this phone, with no separate driver app: Android opens the
 * USB device and asks the user for permission, and the native driver streams its samples here.
 * Run this on its own thread; it keeps looking for a dongle and reconnects until stop().
 */
public final class RtlUsb implements Runnable {

    /** Receives each decoded-looking Mode S frame. Return true if it was a valid message. */
    public interface Frames {
        boolean frame(byte[] message);
    }

    private static final String TAG = "SkyWatchUsb";
    private static final String ACTION_PERMISSION = "com.skywatch.atak.USB_PERMISSION";
    private static final int STALL_MS = 6000;

    private final Context atak, plugin;
    private final Frames frames;
    private final int gainTenths, ppm;
    private final boolean agc;
    private volatile boolean alive = true;
    private volatile String state = "starting";
    private volatile boolean receiving;
    private volatile int permission;             // 0 waiting, 1 granted, -1 denied
    private volatile String deniedFor;
    private final Object lock = new Object();
    private long handle;                         // guarded by lock
    private volatile String detached;
    private Thread runner;
    private BroadcastReceiver receiver;

    /** @param gainDb -1 for automatic */
    public RtlUsb(Context atak, Context plugin, double gainDb, int ppm, boolean agc, Frames frames) {
        this.atak = atak;
        this.plugin = plugin;
        this.gainTenths = gainDb < 0 ? -1 : (int) Math.round(gainDb * 10);
        this.ppm = ppm;
        this.agc = agc;
        this.frames = frames;
    }

    public String state() {
        return state;
    }

    public boolean receiving() {
        return receiving;
    }

    public void stop() {
        alive = false;
        synchronized (lock) {
            if (handle != 0)
                RtlNative.stop(handle);
        }
        Thread t = runner;
        if (t != null)
            t.interrupt();
    }

    @Override
    public void run() {
        runner = Thread.currentThread();
        if (!NativeLoader.load(plugin)) {
            state = "USB driver unavailable: " + NativeLoader.problem()
                    + ". Use the RTL-SDR (driver app) receiver instead";
            return;
        }
        final UsbManager um = (UsbManager) atak.getSystemService(Context.USB_SERVICE);
        if (um == null) {
            state = "this phone has no USB host support";
            return;
        }
        listen();
        try {
            while (alive) {
                UsbDevice dev = find(um);
                if (dev == null) {
                    receiving = false;
                    deniedFor = null;
                    state = "plug in the RTL-SDR dongle";
                    nap(2000);
                    continue;
                }
                if (!um.hasPermission(dev)) {
                    if (dev.getDeviceName().equals(deniedFor)) {
                        state = "USB permission was refused; unplug and plug in the dongle to be asked again";
                        nap(2000);
                        continue;
                    }
                    ask(um, dev);
                    continue;
                }
                session(um, dev);
                if (alive)
                    nap(2000);
            }
        } catch (RuntimeException e) {
            Log.e(TAG, "USB receiver failed", e);
            state = "USB receiver stopped: " + e;
        } finally {
            receiving = false;
            unlisten();
        }
    }

    // ------------------------------------------------------------ finding and permission

    private static UsbDevice find(UsbManager um) {
        HashMap<String, UsbDevice> all = um.getDeviceList();
        if (all == null)
            return null;
        for (UsbDevice d : all.values())
            if (RtlIds.matches(d.getVendorId(), d.getProductId()))
                return d;
        return null;
    }

    @SuppressLint("UnspecifiedImmutableFlag")   // mutable is required here and set for Android 12 and later
    private void ask(UsbManager um, UsbDevice dev) {
        permission = 0;
        state = "waiting for you to allow USB access";
        Intent i = new Intent(ACTION_PERMISSION);
        i.setPackage(atak.getPackageName());
        // the system adds the answer to this intent, so it must be mutable on Android 12 and later
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? 0x02000000 : 0);
        PendingIntent pi = PendingIntent.getBroadcast(atak, 0, i, flags);
        um.requestPermission(dev, pi);
        long end = System.currentTimeMillis() + 120000;
        while (alive && permission == 0 && !um.hasPermission(dev) && System.currentTimeMillis() < end)
            nap(300);
        if (alive && permission < 0 && !um.hasPermission(dev))
            deniedFor = dev.getDeviceName();
        else if (alive && permission == 0 && !um.hasPermission(dev))
            deniedFor = dev.getDeviceName();           // no answer: do not nag again until it is replugged
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")   // the flag is passed by reflection on Android 13 and later
    private void listen() {
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                String a = i.getAction();
                UsbDevice d = (UsbDevice) i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (ACTION_PERMISSION.equals(a)) {
                    permission = i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) ? 1 : -1;
                } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(a) && d != null) {
                    detached = d.getDeviceName();
                    synchronized (lock) {
                        if (handle != 0)
                            RtlNative.stop(handle);
                    }
                }
            }
        };
        IntentFilter f = new IntentFilter(ACTION_PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                // RECEIVER_NOT_EXPORTED (4); called by reflection so this compiles against older SDKs
                Method m = Context.class.getMethod("registerReceiver", BroadcastReceiver.class,
                        IntentFilter.class, int.class);
                m.invoke(atak, receiver, f, 4);
            } else {
                atak.registerReceiver(receiver, f);
            }
        } catch (Exception e) {
            Log.w(TAG, "could not listen for USB events: " + e);
            receiver = null;
        }
    }

    private void unlisten() {
        if (receiver != null) {
            try {
                atak.unregisterReceiver(receiver);
            } catch (RuntimeException ignored) {
                receiver = null;
            }
        }
    }

    // ------------------------------------------------------------ one connection

    private volatile long lastSamples;
    private volatile boolean watching;
    private final ByteBuffer direct = ByteBuffer.allocateDirect(65536);
    private final byte[] chunk = new byte[65536];

    private void session(UsbManager um, UsbDevice dev) {
        UsbDeviceConnection conn = um.openDevice(dev);
        if (conn == null) {
            state = "Android would not open the USB device";
            return;
        }
        long h = 0;
        try {
            h = RtlNative.open(conn.getFileDescriptor(), 2000000, 1090000000L, ppm, gainTenths, agc);
            if (h == 0) {
                state = "USB: " + RtlNative.lastError();
                return;
            }
            synchronized (lock) {
                handle = h;
            }
            final String info = RtlNative.info(h);
            final Demodulator demod = new Demodulator();
            final Demodulator.Sink sink = new Demodulator.Sink() {
                @Override
                public boolean frame(byte[] message) {
                    return frames.frame(message);
                }
            };
            lastSamples = System.currentTimeMillis();
            watching = true;
            startWatchdog(h);
            state = info;
            RtlNative.Sink in = new RtlNative.Sink() {
                @Override
                public void onSamples(int n) {
                    direct.clear();
                    direct.get(chunk, 0, n);
                    lastSamples = System.currentTimeMillis();
                    receiving = true;
                    demod.process(chunk, n, sink);
                }
            };
            int r = RtlNative.readLoop(h, direct, in);
            if (alive)
                state = r == 0 && detached == null ? "USB stopped, reconnecting"
                        : "USB dongle unplugged or stopped (" + r + "), reconnecting";
        } finally {
            watching = false;
            receiving = false;
            long hh;
            synchronized (lock) {
                hh = handle;
                handle = 0;
            }
            if (hh != 0)
                RtlNative.close(hh);
            conn.close();
            detached = null;
        }
    }

    /** If the dongle stops delivering samples without an error, make the read loop end so it reconnects. */
    private void startWatchdog(final long h) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (watching && alive) {
                    nap(1000);
                    if (watching && System.currentTimeMillis() - lastSamples > STALL_MS) {
                        state = "USB dongle stopped sending samples, restarting";
                        synchronized (lock) {
                            if (handle == h)
                                RtlNative.stop(h);
                        }
                        return;
                    }
                }
            }
        }, "SkyWatch-usb-watchdog");
        t.setDaemon(true);
        t.start();
    }

    private void nap(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            if (!alive)
                Thread.currentThread().interrupt();
        }
    }
}
