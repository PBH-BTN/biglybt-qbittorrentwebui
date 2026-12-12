package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ipfilter.IPBanned;
import com.biglybt.pif.ipfilter.IPFilter;
import com.google.gson.JsonObject;
import com.ghostchu.biglybtplug.qbtwebui.internal.NetworkBridge; //TODO: Internal usage

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

final class NetworkPrefs {
    private static final Set<String> SUPPORTED = Set.of(
        "upnp", "dht", "pex", "lsd", "encryption", "max_active_checking_torrents",
        "limit_tcp_overhead", "limit_lan_peers", "ip_filter_path", "banned_IPs",
        "proxy_type", "proxy_ip", "proxy_port", "proxy_username", "proxy_password",
        "proxy_auth_enabled", "proxy_hostname_lookup", "proxy_bittorrent", "proxy_peer_connections");
    private final NetworkBridge host; //TODO: Internal usage
    private final IPFilter filter;

    NetworkPrefs(Context c) {
        host = new NetworkBridge(c.pi); //TODO: Internal usage
        filter = c.pi.getIPFilter();
    }

    static Set<String> keys() { return SUPPORTED; }

    private Set<String> bans() {
        Set<String> result = new TreeSet<>();
        for (IPBanned entry : filter.getBannedIPs()) {
            String address = entry.getBannedIP();
            if (address != null && numeric(address)) result.add(address);
        }
        return result;
    }

    private static boolean numeric(String s) {
        return s.indexOf(':') >= 0 ? s.matches("[\\da-fA-F:.]+") : s.matches("\\d{1,3}(?:\\.\\d{1,3}){3}");
    }

    void populate(JsonObject out) {
        host.read(out); //TODO: Internal usage
        out.addProperty("banned_IPs", String.join("\n", bans()));
    }

    private static Set<String> addresses(String data) {
        var result = new TreeSet<String>();
        for (String raw : data.split("\\R")) {
            String address = raw.strip();
            if (address.isEmpty()) continue;
            if (!numeric(address)) throw new ApiError(400, "Invalid banned IP");
            try { InetAddress.getByName(address); }
            catch (UnknownHostException ex) { throw new ApiError(400, "Invalid banned IP"); }
            result.add(address);
        }
        return result;
    }

    void apply(JsonObject changes) throws Exception {
        if (Collections.disjoint(changes.keySet(), SUPPORTED)) return;
        JsonObject before = new JsonObject();
        host.read(before); //TODO: Internal usage
        JsonObject values = before.deepCopy();
        for (String key : changes.keySet()) {
            if (!SUPPORTED.contains(key)) continue;
            if (!host.available(key)) throw new ApiError(409, "Host plugin unavailable: " + key); //TODO: Internal usage
            values.add(key, changes.get(key));
        }

        int mode = values.get("encryption").getAsInt();
        if (mode < 0 || mode > 2) throw new ApiError(400, "Invalid encryption mode");
        if (changes.has("max_active_checking_torrents")) {
            int limit = values.get("max_active_checking_torrents").getAsInt();
            if (limit < -1) throw new ApiError(400, "Invalid concurrent check limit");
            if (limit == -1) values.addProperty("max_active_checking_torrents", 0);
        }
        if (changes.keySet().stream().anyMatch(k -> k.startsWith("proxy_"))) {
            String type = values.get("proxy_type").getAsString();
            if (!Set.of("None", "HTTP", "SOCKS4", "SOCKS5").contains(type))
                throw new ApiError(400, "Invalid proxy type");
            boolean active = !type.equals("None") && values.get("proxy_bittorrent").getAsBoolean();
            int port = values.get("proxy_port").getAsInt();
            if (port < 0 || port > 65535 || (active && (port == 0 || values.get("proxy_ip").getAsString().isBlank())))
                throw new ApiError(400, "Invalid proxy address or port");
            if (active && !type.startsWith("SOCKS") && values.get("proxy_peer_connections").getAsBoolean())
                throw new ApiError(409, "Peer proxy connections require SOCKS");
        }
        Set<String> nextBans = changes.has("banned_IPs") ? addresses(changes.get("banned_IPs").getAsString()) : null;
        if (changes.has("ip_filter_path")) {
            String file = values.get("ip_filter_path").getAsString();
            if (!file.isEmpty() && (!Files.isRegularFile(Path.of(file)) || !Files.isReadable(Path.of(file))))
                throw new ApiError(400, "Expected a readable IP filter file");
        }
        host.write(changes, values); //TODO: Internal usage
        if (changes.has("ip_filter_path")) {
            try { filter.reload(); }
            catch (Exception ex) {
                JsonObject rollback = new JsonObject();
                rollback.add("ip_filter_path", before.get("ip_filter_path"));
                host.write(rollback, before); //TODO: Internal usage
                filter.reload();
                throw ex;
            }
        }
        if (nextBans != null) {
            Set<String> current = bans();
            for (String address : nextBans) if (!current.contains(address)) filter.ban(address, "qBittorrent WebUI");
            for (String address : current) if (!nextBans.contains(address)) filter.unban(address);
        }
    }

    void close() {}
}
