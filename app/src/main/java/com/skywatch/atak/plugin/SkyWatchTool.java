package com.skywatch.atak.plugin;

import android.content.Context;

import com.atak.plugins.impl.AbstractPluginTool;
import com.skywatch.atak.Panel;

import gov.tak.api.util.Disposable;

public class SkyWatchTool extends AbstractPluginTool implements Disposable {

    public SkyWatchTool(Context context) {
        super(context, context.getString(R.string.app_name), context.getString(R.string.app_name),
                context.getResources().getDrawable(R.drawable.ic_launcher), Panel.SHOW);
    }

    @Override
    public void dispose() {
    }
}
