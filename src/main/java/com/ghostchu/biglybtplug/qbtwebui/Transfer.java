package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.PluginConfig;
import com.biglybt.pif.network.ConnectionManager;
import com.google.gson.JsonObject;
import com.ghostchu.biglybtplug.qbtwebui.internal.ViewInternals; //TODO: Internal usage

import java.io.File;
import java.net.*;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

final class Transfer {
    private static final Map<String,String> LIMITS = Map.of(
        "up_limit", PluginConfig.CORE_PARAM_LONG_MAX_UPLOAD_SPEED_KBYTES_PER_SEC,
        "dl_limit", PluginConfig.CORE_PARAM_LONG_MAX_DOWNLOAD_SPEED_KBYTES_PER_SEC);
    private final Context c;
    private final PluginConfig config;
    private volatile boolean paused;
    private final ScheduledFuture<?> networkProbe;
    private record Network(long contacts, String ipv4, String ipv6) {}
    private volatile Network network = new Network(0, "", "");

    Transfer(Context c) {
        this.c = c;
        config = c.pi.getPluginconfig();
        // DDBaseImpl can block for tens of seconds while the DHT initializes.
        // Fixed delay guarantees at most one outstanding probe, even on a slow or disabled DHT.
        networkProbe = c.executor.scheduleWithFixedDelay(this::refreshNetwork, 1, 30, TimeUnit.SECONDS);
    }

    void close() {
        networkProbe.cancel(true);
    }

    private void refreshNetwork() {
        Network previous = network;
        long count = 0;
        String v4 = previous.ipv4(), v6 = previous.ipv6();
        try {
            var db = c.pi.getDistributedDatabase();
            if (db != null && db.isInitialized() && db.isAvailable()) {
                count = ViewInternals.dhtContacts(c.pi); //TODO: Internal usage
                var local = db.getLocalContact();
                var addr = local == null ? null : local.getAddress().getAddress();
                if (addr != null && !addr.isAnyLocalAddress()) {
                    if (addr instanceof Inet6Address) v6 = addr.getHostAddress();
                    else v4 = addr.getHostAddress();
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // The optional DHT plugin may be disabled during a probe.
        }
        network = new Network(count, v4, v6);
    }

    private boolean alternative() {
        return config.getPluginBooleanParameter("limits.alternative", false);
    }

    private long current(String key) {
        return config.getCoreLongParameter(LIMITS.get(key)) * 1024;
    }

    private static long normalize(long bytes) {
        return bytes <= 0 ? 0 : Math.max(1, Math.min(bytes, Integer.MAX_VALUE) / 1024) * 1024;
    }

    private void activate(String key, long bytes) {
        config.setCoreLongParameter(LIMITS.get(key), normalize(bytes) / 1024);
    }

    // Keep the active pair in the host so edits from BiglyBT's native controls are retained.
    synchronized void populate(JsonObject out) {
        boolean alt = alternative();
        for (String key : LIMITS.keySet()) {
            out.addProperty(alt ? "alt_" + key : key, current(key));
            String inactive = alt ? key : "alt_" + key;
            out.addProperty(inactive, config.getPluginLongParameter("limits." + inactive, alt ? 0 : 10240));
        }
    }

    synchronized void apply(JsonObject in) {
        boolean alt = alternative();
        for (String key : LIMITS.keySet()) {
            String active = alt ? "alt_" + key : key;
            String inactive = alt ? key : "alt_" + key;
            if (in.has(active)) activate(key, in.get(active).getAsLong());
            if (in.has(inactive)) config.setPluginParameter("limits." + inactive, normalize(in.get(inactive).getAsLong()));
        }
    }

    private synchronized void switchTo(boolean alt) {
        if (alternative() == alt) return;
        JsonObject limits = new JsonObject();
        populate(limits);
        config.setPluginParameter("limits.alternative", alt);
        apply(limits);
    }

    private JsonObject info() {
        var stats = c.pi.getDownloadManager().getStats();
        JsonObject result = new JsonObject();
        result.addProperty("dl_info_speed", stats.getDataReceiveRate());
        result.addProperty("up_info_speed", stats.getDataSendRate());
        result.addProperty("dl_info_data", stats.getDataBytesReceived());
        result.addProperty("up_info_data", stats.getDataBytesSent());
        result.addProperty("dl_rate_limit", current("dl_limit"));
        result.addProperty("up_rate_limit", current("up_limit"));
        Network cached = network;
        result.addProperty("last_external_address_v4", cached.ipv4());
        result.addProperty("last_external_address_v6", cached.ipv6());
        result.addProperty("dht_nodes", cached.contacts());
        int nat = c.pi.getConnectionManager().getNATStatus();
        result.addProperty("connection_status", switch (nat) {
            case ConnectionManager.NAT_OK, ConnectionManager.NAT_PROBABLY_OK -> "connected";
            case ConnectionManager.NAT_BAD -> "firewalled";
            default -> "disconnected";
        });
        return result;
    }

    JsonObject state(JsonObject prefs, int peerCount, long wasted) {
        JsonObject s = info();
        var manager = c.pi.getDownloadManager();
        var stats = manager.getStats();
        long dl = stats.getOverallDataBytesReceived(), ul = stats.getOverallDataBytesSent();
        s.addProperty("alltime_dl", dl);
        s.addProperty("alltime_ul", ul);
        s.addProperty("global_ratio", dl > 0 && ul > 0 ? String.format(Locale.ROOT, "%.2f", (double)ul / dl) : "-");
        s.addProperty("total_wasted_session", wasted);
        s.addProperty("total_peer_connections", peerCount);
        s.addProperty("free_space_on_disk", new File(c.savePath()).getUsableSpace());
        s.addProperty("queueing", !prefs.has("queueing_enabled") || prefs.get("queueing_enabled").getAsBoolean());
        s.addProperty("refresh_interval", prefs.has("refresh_interval") ? prefs.get("refresh_interval").getAsInt() : 1500);
        s.addProperty("session_state", paused || (manager.canResumeDownloads() && !manager.canPauseDownloads()));
        s.addProperty("use_alt_speed_limits", alternative());
        var queues = ViewInternals.queues(); //TODO: Internal usage
        s.addProperty("read_cache_hits", percentage(queues.hitRate()));
        s.addProperty("read_cache_overload", percentage(peerCount == 0 ? 0 : 100.0 * queues.reads() / peerCount));
        s.addProperty("write_cache_overload", percentage(peerCount == 0 ? 0 : 100.0 * queues.writes() / peerCount));
        s.addProperty("total_buffers_size", queues.bufferBytes());
        s.addProperty("queued_io_jobs", queues.reads() + queues.writes());
        s.addProperty("total_queued_size", queues.queuedBytes());
        s.addProperty("queued_tracker_announces", queues.announces());
        s.addProperty("average_time_queue", 0);
        s.addProperty("request_latency", 0);
        return s;
    }

    private static String percentage(double n) {
        return n > 0 ? String.format(Locale.ROOT, "%.2f", n) : "0";
    }

    Reply handle(String action, Request r) {
        switch (action) {
            case "info" -> { return Reply.json(info()); }
            case "uploadLimit", "downloadLimit" -> {
                return Reply.text(Long.toString(current(action.startsWith("up") ? "up_limit" : "dl_limit")));
            }
            case "setUploadLimit", "setDownloadLimit" -> {
                r.require("limit");
                activate(action.contains("Upload") ? "up_limit" : "dl_limit", r.number("limit", 0));
            }
            case "getSpeedLimits" -> {
                var out = new JsonObject();
                populate(out);
                return Reply.json(out);
            }
            case "setSpeedLimits" -> {
                var in = new JsonObject();
                for (String k : new String[]{"up_limit", "dl_limit", "alt_up_limit", "alt_dl_limit"}) {
                    r.require(k);
                    in.addProperty(k, r.number(k, 0));
                }
                apply(in);
                return Reply.ok().status(204);
            }
            case "speedLimitsMode" -> { return Reply.text(alternative() ? "1" : "0"); }
            case "toggleSpeedLimitsMode" -> { synchronized (this) { switchTo(!alternative()); } }
            case "setSpeedLimitsMode" -> {
                try { switchTo(Integer.parseInt(r.require("mode")) != 0); }
                catch (NumberFormatException e) { throw new ApiError(400, "'mode': invalid argument"); }
            }
            case "pauseSession", "resumeSession" -> {
                boolean pause = action.equals("pauseSession");
                if (pause) c.pi.getDownloadManager().pauseDownloads();
                else c.pi.getDownloadManager().resumeDownloads();
                paused = pause;
                return Reply.ok().status(204);
            }
            case "banPeers" -> {
                for (String peer : r.require("peers").split("\\|")) {
                    String value = peer.trim();
                    int sep = value.lastIndexOf(':');
                    if (sep < 1) continue;
                    try {
                        int port = Integer.parseInt(value.substring(sep + 1));
                        String host = value.substring(0, sep);
                        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
                        if (port < 0 || port > 65535 || !host.matches("[a-fA-F0-9:.]+")
                                || (!host.contains(":") && !host.matches("\\d+(\\.\\d+){3}"))) continue;
                        InetAddress.getByName(host);
                        c.pi.getIPFilter().ban(host, "qBittorrent WebUI");
                    } catch (NumberFormatException | UnknownHostException ignored) {}
                }
            }
            default -> throw new ApiError(404, "Endpoint does not exist");
        }
        return Reply.ok();
    }
}
