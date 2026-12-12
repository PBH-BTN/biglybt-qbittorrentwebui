package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.PluginInterface;
import com.biglybt.pif.logging.LoggerChannel;
import com.google.gson.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class Context implements AutoCloseable {
    public final PluginInterface pi;
    public final Path dir;
    public final ScheduledExecutorService executor = Executors.newScheduledThreadPool(4, r -> {
        Thread t = new Thread(r, "qbtwebui-worker");
        t.setDaemon(true);
        return t;
    });
    final LoggerChannel logger;
    final Deque<Map<String,Object>> messages = new ArrayDeque<>();
    private int nextMessage;
    public final Views views;
    public final Torrents torrents;
    public final Extras extras;
    final Settings settings;
    final Access access;
    final Application app;
    final WebUI ui;
    final Schedule schedule;
    final NetworkPrefs network;
    final DownloadPrefs downloadPrefs;
    final HostSettings hostSettings;
    final HostMenus hostMenus;
    final Desktop desktop;
    final HostNavigation navigation;
    private Gui gui;
    private Listener listener;
    private boolean closed;

    Context(PluginInterface pi) throws Exception {
        this.pi = pi;
        logger = pi.getLogger().getTimeStampedChannel("qBittorrent WebUI");
        dir = pi.getPluginconfig().getPluginUserFile("state").toPath();
        Files.createDirectories(dir);
        settings = new Settings(this);
        network = new NetworkPrefs(this);
        access = new Access(this);
        views = new Views(this);
        torrents = new Torrents(this);
        extras = new Extras(this);
        app = new Application(this);
        ui = new WebUI(this);
        schedule = new Schedule(this);
        downloadPrefs = new DownloadPrefs(this);
        hostSettings = new HostSettings(this);
        hostMenus = new HostMenus(this);
        desktop = new Desktop(this);
        navigation = new HostNavigation(this);
    }

    void start() throws Exception {
        gui = new Gui(this);
        try { rebind(prefs()); }
        catch (Exception e) { logger.logAlert("Cannot start WebUI. Check the listener in plugin settings.", e); }
        executor.scheduleWithFixedDelay(() -> {
            try { access.expire(); hostSettings.expire(); gui.refresh(); desktop.refresh(); }
            catch (Exception e) { log("Settings refresh failed: " + e.getClass().getSimpleName()); }
        }, 3, 3, TimeUnit.SECONDS);
    }

    synchronized void rebind(JsonObject nextConfig) throws Exception {
        if (closed) return;
        int port = nextConfig.get("web_ui_port").getAsInt();
        boolean restart = listener != null && port == settings.integer("web_ui_port");
        if (restart) listener.retire();
        Listener next;
        try {
            next = new Listener(this,nextConfig);
        } catch (Exception e) {
            if (restart) listener = new Listener(this,prefs());
            throw new ApiError(409,"Unable to listen on this address");
        }
        if (listener != null && !restart) listener.retire();
        listener = next;
        log("Listening on " + listener.address);
    }

    public JsonObject prefs() { return settings.snapshot(); }
    public String savePath() { return settings.savePath(); }
    public String cookiesFor(String url) { return app == null ? "" : app.cookiesFor(url); }
    public void log(String msg) {
        synchronized (messages) {
            if (messages.size() >= 500) messages.removeFirst();
            messages.add(Map.of("id",++nextMessage,"timestamp",System.currentTimeMillis()/1000,
                    "type",2,"message",msg));
        }
        logger.log(msg);
        if (settings != null && settings.flag("file_log_enabled")) EventLog.append(this, msg);
    }

    JsonObject load(String file) throws IOException {
        Path path = dir.resolve(file);
        return Files.exists(path) ? JsonParser.parseString(Files.readString(path)).getAsJsonObject() : new JsonObject();
    }
    synchronized void store(String file, JsonObject data) {
        try {
            Path tmp = Files.createTempFile(dir, "write", ".tmp");
            try {
                Files.writeString(tmp, Helpers.GSON.toJson(data), UTF_8);
                try {
                    Files.move(tmp,dir.resolve(file),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp,dir.resolve(file),StandardCopyOption.REPLACE_EXISTING);
                }
            } finally { Files.deleteIfExists(tmp); }
        } catch (IOException e) { throw new ApiError(409, "Cannot save " + file); }
    }

    @Override public void close() {
        Listener current;
        synchronized (this) {
            if (closed) return;
            closed = true;
            current = listener;
            listener = null;
        }
        if (current != null) current.close();
        schedule.close();
        downloadPrefs.close();
        network.close();
        executor.shutdownNow();
        navigation.close();
        desktop.close();
        hostSettings.close();
        hostMenus.close();
        if (gui != null) gui.close();
        app.close();
        extras.close();
        torrents.close();
        views.close();
    }
}
