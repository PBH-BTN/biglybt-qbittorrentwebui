package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.*;

public final class WebPlugin implements UnloadablePlugin, PluginListener {
    private Context context;
    private PluginInterface pi;

    @Override public void initialize(PluginInterface pi) {
        this.pi = pi;
        pi.addListener(this);
    }

    @Override public synchronized void initializationComplete() {
        if (context != null || pi == null) return;
        try {
            context = new Context(pi);
            context.start();
        } catch (Exception | LinkageError e) {
            pi.getLogger().getChannel("qBittorrent WebUI").logAlert("WebUI initialization failed", e);
        }
    }

    @Override public synchronized void unload() {
        if (pi != null) pi.removeListener(this);
        pi = null;
        if (context != null) context.close();
        context = null;
    }
    @Override public void closedownInitiated() { unload(); }
    @Override public void closedownComplete() {}
}
