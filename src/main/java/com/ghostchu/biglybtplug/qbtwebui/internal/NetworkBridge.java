package com.ghostchu.biglybtplug.qbtwebui.internal;

import com.biglybt.pif.PluginConfig;
import com.biglybt.pif.PluginInterface;
import com.biglybt.pifimpl.local.PluginCoreUtils; //TODO: Internal usage
import com.google.gson.JsonObject;

/** Native connection settings outside the small PluginConfig.CORE_PARAM_* allowlist. */
public final class NetworkBridge {
    private final PluginInterface pi;
    private final PluginConfig cfg;

    public NetworkBridge(PluginInterface pi) {
        this.pi = pi;
        cfg = pi.getPluginconfig();
    }

    private PluginConfig plugin(String id) {
        var target = pi.getPluginManager().getPluginInterfaceByID(id, false);
        return target == null ? null : target.getPluginconfig();
    }

    private boolean pluginFlag(String id, String key, JsonObject patch, String field) {
        var settings = plugin(id);
        if (settings == null) return false;
        if (patch != null && patch.has(field)) settings.setPluginParameter(key, patch.get(field).getAsBoolean());
        return settings.getPluginBooleanParameter(key, true);
    }

    public void read(JsonObject out) {
        out.addProperty("upnp", pluginFlag("azbpupnp", "upnp.enable", null, "upnp")); //TODO: Internal usage
        out.addProperty("lsd", pluginFlag("azlocaltracker", "Plugin.localtracker.enable", null, "lsd")); //TODO: Internal usage
        out.addProperty("dht", pluginFlag("azbpdht", "dht.enabled", null, "dht") //TODO: Internal usage
            && flag("Peer Source Selection Default.DHT")); //TODO: Internal usage
        out.addProperty("pex", flag("Peer Source Selection Default.PeerExchange")); //TODO: Internal usage
        out.addProperty("limit_tcp_overhead", flag("Down Rate Limits Include Protocol") && flag("Up Rate Limits Include Protocol")); //TODO: Internal usage
        out.addProperty("limit_lan_peers", !flag("LAN Speed Enabled")); //TODO: Internal usage
        int checks = cfg.getUnsafeIntParameter("diskmanager.hashchecking.maxactive"); //TODO: Internal usage
        out.addProperty("max_active_checking_torrents", checks <= 0 ? -1 : checks);
        out.addProperty("ip_filter_path", text("Ip Filter Autoload File")); //TODO: Internal usage
        out.addProperty("encryption", flag("network.transport.encrypted.require") ? 1 //TODO: Internal usage
            : flag("network.transport.encrypted.allow.incoming") ? 0 : 2); //TODO: Internal usage
        boolean enabled = flag("Enable.Proxy"); //TODO: Internal usage
        String user = text("Proxy.Username"); //TODO: Internal usage
        String protocol = flag("Enable.SOCKS") //TODO: Internal usage
            ? ("V5".equals(text("Proxy.Data.SOCKS.version")) ? "SOCKS5" : "SOCKS4") : "HTTP"; //TODO: Internal usage
        out.addProperty("proxy_type", enabled ? protocol : cfg.getPluginStringParameter("inactive.proxy.type", "None"));
        out.addProperty("proxy_bittorrent", enabled);
        out.addProperty("proxy_peer_connections", flag("Proxy.Data.Enable")); //TODO: Internal usage
        out.addProperty("proxy_auth_enabled", !user.isBlank() && !user.equalsIgnoreCase("<none>"));
        out.addProperty("proxy_username", user.equalsIgnoreCase("<none>") ? "" : user);
        out.addProperty("proxy_password", ""); // Never copy the host's saved password into a WebAPI response.
        out.addProperty("proxy_hostname_lookup", flag("Proxy.SOCKS.Tracker.DNS.Disable")); //TODO: Internal usage
        out.addProperty("proxy_ip", text("Proxy.Host")); //TODO: Internal usage
        int port;
        try { port = Integer.parseInt(text("Proxy.Port")); } //TODO: Internal usage
        catch (NumberFormatException ignored) { port = 0; }
        out.addProperty("proxy_port", port);
    }

    public boolean available(String key) {
        return switch (key) {
            case "upnp" -> plugin("azbpupnp") != null; //TODO: Internal usage
            case "lsd" -> plugin("azlocaltracker") != null; //TODO: Internal usage
            case "dht" -> plugin("azbpdht") != null; //TODO: Internal usage
            default -> true;
        };
    }

    private boolean flag(String name) {
        return cfg.getUnsafeBooleanParameter(name); //TODO: Internal usage
    }

    private String text(String name) {
        return cfg.getUnsafeStringParameter(name, ""); //TODO: Internal usage
    }

    private void set(String name, boolean value) {
        cfg.setUnsafeBooleanParameter(name, value); //TODO: Internal usage
    }

    private void set(String name, String value) {
        cfg.setUnsafeStringParameter(name, value); //TODO: Internal usage
    }

    private void sources(String source, boolean enabled) {
        set("Peer Source Selection Default." + source, enabled); //TODO: Internal usage
        for (var download : pi.getDownloadManager().getDownloads(false)) {
            // PIF setListAttribute replaces the whole list and bypasses private-torrent permission checks.
            var dm = PluginCoreUtils.unwrapIfPossible(download); //TODO: Internal usage
            if (dm != null) dm.getDownloadState().setPeerSourceEnabled(source, enabled); //TODO: Internal usage
        }
    }

    public void write(JsonObject patch, JsonObject merged) {
        if (patch.has("upnp")) pluginFlag("azbpupnp", "upnp.enable", patch, "upnp"); //TODO: Internal usage
        if (patch.has("lsd")) pluginFlag("azlocaltracker", "Plugin.localtracker.enable", patch, "lsd"); //TODO: Internal usage
        if (patch.has("dht")) {
            pluginFlag("azbpdht", "dht.enabled", patch, "dht"); //TODO: Internal usage
            sources("DHT", patch.get("dht").getAsBoolean()); //TODO: Internal usage
        }
        if (patch.has("pex")) sources("PeerExchange", patch.get("pex").getAsBoolean()); //TODO: Internal usage
        if (patch.has("limit_tcp_overhead")) {
            boolean include = patch.get("limit_tcp_overhead").getAsBoolean();
            set("Down Rate Limits Include Protocol", include); //TODO: Internal usage
            set("Up Rate Limits Include Protocol", include); //TODO: Internal usage
        }
        if (patch.has("limit_lan_peers")) set("LAN Speed Enabled", !patch.get("limit_lan_peers").getAsBoolean()); //TODO: Internal usage
        if (patch.has("max_active_checking_torrents"))
            cfg.setUnsafeIntParameter("diskmanager.hashchecking.maxactive", merged.get("max_active_checking_torrents").getAsInt()); //TODO: Internal usage
        if (patch.has("ip_filter_path")) set("Ip Filter Autoload File", patch.get("ip_filter_path").getAsString()); //TODO: Internal usage
        if (patch.has("encryption")) {
            int mode = patch.get("encryption").getAsInt();
            set("network.transport.encrypted.allow.incoming", mode != 2); //TODO: Internal usage
            if (mode == 1) {
                set("network.transport.encrypted.min_level", "RC4"); //TODO: Internal usage
                set("network.transport.encrypted.fallback.incoming", false); //TODO: Internal usage
                set("network.transport.encrypted.fallback.outgoing", false); //TODO: Internal usage
            }
            set("network.transport.encrypted.require", mode == 1); //TODO: Internal usage
        }
        if (patch.keySet().stream().anyMatch(k -> k.startsWith("proxy_"))) proxy(patch, merged);
    }

    private void proxy(JsonObject patch, JsonObject values) {
        String type = values.get("proxy_type").getAsString();
        boolean active = !type.equals("None") && values.get("proxy_bittorrent").getAsBoolean();
        boolean socks = type.startsWith("SOCKS");
        if (patch.has("proxy_ip")) set("Proxy.Host", values.get("proxy_ip").getAsString()); //TODO: Internal usage
        if (patch.has("proxy_port")) set("Proxy.Port", values.get("proxy_port").getAsString()); //TODO: Internal usage
        if (patch.has("proxy_auth_enabled") || patch.has("proxy_username")) {
            boolean auth = values.get("proxy_auth_enabled").getAsBoolean();
            set("Proxy.Username", auth ? values.get("proxy_username").getAsString() : "<none>"); //TODO: Internal usage
            if (!auth) set("Proxy.Password", ""); //TODO: Internal usage
        }
        if (patch.has("proxy_password") || patch.has("proxy_ip") || patch.has("proxy_port"))
            set("Proxy.Password", values.get("proxy_password").getAsString()); //TODO: Internal usage
        if (patch.has("proxy_hostname_lookup")) set("Proxy.SOCKS.Tracker.DNS.Disable", values.get("proxy_hostname_lookup").getAsBoolean()); //TODO: Internal usage
        if (patch.has("proxy_type") || patch.has("proxy_bittorrent")) {
            cfg.setPluginParameter("inactive.proxy.type", active ? "None" : type);
            set("Enable.SOCKS", socks); //TODO: Internal usage
            if (socks) set("Proxy.Data.SOCKS.version", type.equals("SOCKS5") ? "V5" : "V4"); //TODO: Internal usage
            set("Enable.Proxy", active); //TODO: Internal usage
        }
        if (patch.has("proxy_peer_connections") || patch.has("proxy_type") || patch.has("proxy_bittorrent")) {
            boolean peers = active && socks && values.get("proxy_peer_connections").getAsBoolean();
            if (peers) set("Proxy.Data.Same", true); //TODO: Internal usage
            set("Proxy.Data.Enable", peers); //TODO: Internal usage
        }
    }
}
