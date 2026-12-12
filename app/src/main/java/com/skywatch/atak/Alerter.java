package com.skywatch.atak;

import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.Looper;
import android.os.Vibrator;
import android.util.Log;
import android.widget.Toast;

import com.atakmap.android.util.NotificationUtil;

import com.skywatch.atak.core.AlertEngine;
import com.skywatch.atak.core.Config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Vibration, tone and on-screen message for alerts. Called on the UI thread. */
final class Alerter {
    private static final String TAG = "SkyWatch";
    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long busyUntil;
    private int busyPriority;
    private ToneGenerator tone;
    private boolean respectDnd = true;
    private boolean toneRespectsDnd = true;
    private static final int MAX_NOTIFICATIONS = 20;
    /** Notification id by aircraft and alert kind, oldest first. */
    private final Map<String, Integer> posted = new LinkedHashMap<String, Integer>();

    Alerter(Context atakContext) {
        context = atakContext;
    }

    /** True: vibration and tones are ordinary notification sounds that do-not-disturb silences. */
    void setRespectDnd(boolean on) {
        respectDnd = on;
    }

    void fire(List<AlertEngine.Event> events, boolean muted, boolean notify) {
        if (events.isEmpty())
            return;
        AlertEngine.Event top = events.get(0);
        String text = top.title + "\n" + top.text;
        if (events.size() > 1)
            text += "\n(+" + (events.size() - 1) + " more in SkyWatch)";
        Toast.makeText(context, text, Toast.LENGTH_LONG).show();
        if (!muted)
            play(top.pattern, top.priority);
        if (notify) {
            // lowest priority first, so that the most important ends up newest in the shade
            for (int i = Math.min(events.size(), 5) - 1; i >= 0; i--)
                post(events.get(i));
        }
    }

    /**
     * Posts the alert text to Android's notification shade through ATAK's notification service.
     * It is silent: vibration and tone come from play().
     */
    private void post(AlertEngine.Event e) {
        try {
            NotificationUtil util = NotificationUtil.getInstance();
            String key = e.icao + ":" + e.kind;
            Integer id = posted.remove(key);
            if (id == null)
                id = util.reserveNotifyId();
            posted.put(key, id);
            while (posted.size() > MAX_NOTIFICATIONS) {
                String oldest = posted.keySet().iterator().next();
                util.clearNotification(posted.remove(oldest));
            }
            NotificationUtil.NotificationColor color = e.kind == AlertEngine.Kind.EMERGENCY ? NotificationUtil.RED
                    : e.kind == AlertEngine.Kind.RING || e.kind == AlertEngine.Kind.APPROACH
                            ? NotificationUtil.YELLOW : NotificationUtil.BLUE;
            String title = "SkyWatch: " + e.title;
            // the icon has to be one of ATAK's own resources; tapping opens the SkyWatch panel
            util.postNotification(id, com.atakmap.app.R.drawable.ic_atak_launcher, color, title,
                    title, e.text, new Intent(Panel.SHOW), false, false, false, true);
        } catch (RuntimeException x) {
            Log.w(TAG, "notification failed", x);
        }
    }

    void clearNotifications() {
        try {
            for (int id : posted.values())
                NotificationUtil.getInstance().clearNotification(id);
        } catch (RuntimeException x) {
            Log.w(TAG, "could not clear notifications", x);
        }
        posted.clear();
    }

    /** A more important pattern interrupts a lesser one; lesser ones do not cut off a pattern in progress. */
    void play(Config.Pattern p, int priority) {
        long now = System.currentTimeMillis();
        if (now < busyUntil && priority < busyPriority)
            return;
        long[] pattern = p.vibration();
        long total = 0;
        for (long v : pattern)
            total += v;
        busyUntil = now + total + 300;
        busyPriority = priority;
        try {
            Vibrator v = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && pattern.length > 0) {
                v.cancel();
                // alarm usage gets through do-not-disturb and works while ATAK is in the background;
                // notification usage is silenced by do-not-disturb like any other app's alert
                v.vibrate(pattern, -1, new AudioAttributes.Builder().setUsage(respectDnd
                        ? AudioAttributes.USAGE_NOTIFICATION : AudioAttributes.USAGE_ALARM).build());
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "vibrate failed", e);
        }
        if (p.sound)
            beep(Math.max(1, p.pulses), p.onMs, p.offMs);
    }

    private void beep(int count, final int onMs, int offMs) {
        try {
            if (tone != null && toneRespectsDnd != respectDnd) {
                tone.release();
                tone = null;
            }
            if (tone == null) {
                tone = new ToneGenerator(respectDnd ? AudioManager.STREAM_NOTIFICATION : AudioManager.STREAM_ALARM, 85);
                toneRespectsDnd = respectDnd;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "tone unavailable", e);
            return;
        }
        for (int i = 0; i < count; i++) {
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (tone != null)
                        tone.startTone(ToneGenerator.TONE_CDMA_PIP, onMs);
                }
            }, (long) i * (onMs + offMs));
        }
    }

    void dispose() {
        handler.removeCallbacksAndMessages(null);
        clearNotifications();
        if (tone != null) {
            tone.release();
            tone = null;
        }
    }
}
