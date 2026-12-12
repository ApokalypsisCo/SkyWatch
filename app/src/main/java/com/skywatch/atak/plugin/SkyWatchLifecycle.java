package com.skywatch.atak.plugin;

import com.atak.plugins.impl.AbstractPlugin;
import com.atak.plugins.impl.PluginContextProvider;
import com.skywatch.atak.SkyWatchComponent;

import gov.tak.api.plugin.IServiceController;

public class SkyWatchLifecycle extends AbstractPlugin {

    public SkyWatchLifecycle(IServiceController serviceController) {
        super(serviceController,
                new SkyWatchTool(serviceController.getService(PluginContextProvider.class).getPluginContext()),
                new SkyWatchComponent());
    }
}
