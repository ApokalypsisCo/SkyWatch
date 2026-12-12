package com.skywatch.atak;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.atakmap.android.dropdown.DropDownMapComponent;
import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.android.maps.MapView;

public class SkyWatchComponent extends DropDownMapComponent {
    private Engine engine;
    private BroadcastReceiver addonReceiver;

    @Override
    public void onCreate(Context context, Intent intent, MapView view) {
        super.onCreate(context, intent, view);
        engine = new Engine(view, context);
        Panel panel = new Panel(view, engine);
        AtakBroadcast.DocumentedIntentFilter filter = new AtakBroadcast.DocumentedIntentFilter();
        filter.addAction(Panel.SHOW);
        registerDropDownReceiver(panel, filter);
        addonReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                Engine e = engine;
                if (e != null)
                    e.onAddon(i);
            }
        };
        AtakBroadcast.DocumentedIntentFilter addons = new AtakBroadcast.DocumentedIntentFilter();
        addons.addAction(Engine.ACTION_STANDOFF);
        AtakBroadcast.getInstance().registerReceiver(addonReceiver, addons);
        engine.start();
    }

    @Override
    protected void onDestroyImpl(Context context, MapView view) {
        if (addonReceiver != null)
            AtakBroadcast.getInstance().unregisterReceiver(addonReceiver);
        addonReceiver = null;
        if (engine != null)
            engine.dispose();
        engine = null;
        super.onDestroyImpl(context, view);
    }
}
