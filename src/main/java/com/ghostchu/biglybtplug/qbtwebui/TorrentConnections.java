package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.download.Download;
import com.biglybt.pif.peers.PeerManager;
import com.biglybt.pif.torrent.Torrent;
import com.biglybt.pif.torrent.TorrentAnnounceURLList;
import com.biglybt.pif.torrent.TorrentAnnounceURLListSet;
import com.ghostchu.biglybtplug.qbtwebui.internal.TransferInternals; //TODO: Internal usage

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static com.ghostchu.biglybtplug.qbtwebui.Helpers.*;

final class TorrentConnections {
    private final Context c;

    TorrentConnections(Context c) {
        this.c = c;
    }

    Reply handle(String action, Request r) throws Exception {
        if (action.equals("addPeers")) return addPeers(r);
        String target = r.require("hash");
        if (action.endsWith("WebSeeds") || action.equals("editWebSeed")) {
            updateWebSeeds(find(c, target), action, r);
            return Reply.ok();
        }
        if (action.equals("editTracker")) edit(find(c, target), r);
        else {
            String urls = r.require("urls");
            if (action.equals("removeTrackers") && target.equals("*")) target = "all";
            for (Download d : select(c, target)) {
                List<List<String>> groups = groups(d.getTorrent());
                if (action.equals("addTrackers")) {
                    append(groups, urls);
                } else {
                    Set<String> remove = decodedUrls(urls);
                    groups.forEach(group -> group.removeAll(remove));
                }
                replace(d, groups);
            }
        }
        return Reply.ok().status(204);
    }

    private static Set<String> decodedUrls(String urls) {
        Set<String> requested = new LinkedHashSet<>();
        for (String url : urls.split("\\|")) {
            if (url.isBlank()) continue;
            requested.add(url);
            try { requested.add(URLDecoder.decode(url.replace("+", "%2B"), StandardCharsets.UTF_8)); }
            catch (IllegalArgumentException ignored) { /* URL may already be decoded */ }
        }
        return requested;
    }

    void announce(Download d, String param) {
        // BiglyBT turns a stopped torrent's announce into a synchronous network scrape.
        // Leave stopped jobs untouched, and let running jobs announce with their peer manager.
        if (d.getPeerManager() == null) return;
        Set<String> urls = decodedUrls(param);
        if (urls.isEmpty()) d.requestTrackerAnnounce(true);
        TransferInternals.updateSources(d, urls); //TODO: Internal usage
    }

    static List<List<String>> groups(Torrent t) {
        List<List<String>> tiers = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (var set : t.getAnnounceURLList().getSets()) {
            List<String> tier = new ArrayList<>();
            for (URL url : set.getURLs()) {
                if (!"dht".equalsIgnoreCase(url.getProtocol()) && seen.add(url.toExternalForm()))
                    tier.add(url.toExternalForm());
            }
            if (!tier.isEmpty()) tiers.add(tier);
        }
        URL primary = t.getAnnounceURL();
        if (primary != null && !t.isDecentralised() && seen.add(primary.toExternalForm()))
            tiers.add(0, new ArrayList<>(List.of(primary.toExternalForm())));
        return tiers;
    }

    private static void append(List<List<String>> groups, String urls) {
        Set<String> known = new HashSet<>();
        groups.forEach(known::addAll);
        List<String> tier = new ArrayList<>();
        for (String line : urls.lines().map(String::strip).toList()) {
            if (line.isEmpty()) {
                tier = new ArrayList<>();
            } else if (known.add(line)) {
                if (tier.isEmpty()) groups.add(tier);
                tier.add(line);
            }
        }
    }

    static boolean merge(Download d, String urls) throws Exception {
        List<List<String>> groups = groups(d.getTorrent());
        int count = groups.size();
        append(groups, urls);
        if (groups.size() == count) return false;
        replace(d, groups);
        return true;
    }

    private static void edit(Download d, Request r) throws Exception {
        if (!r.params.containsKey("newUrl") && !r.params.containsKey("tier"))
            throw new ApiError(400, "Must specify at least one of [newUrl, tier]");
        String old = r.require("url"), replacement = r.get("newUrl", old);
        List<List<String>> groups = groups(d.getTorrent());
        int from = -1;
        for (int i = 0; i < groups.size(); i++) {
            List<String> tier = groups.get(i);
            if (!old.equals(replacement) && tier.contains(replacement)) throw new ApiError(409, "New tracker URL already exists");
            if (tier.contains(old)) from = i;
        }
        if (from < 0) throw new ApiError(409, "Tracker not found");
        int to = r.params.containsKey("tier") ? r.integer("tier", -1) : from;
        if (to < 0 || to > 255) throw new ApiError(400, "tier must be between 0 and 255");
        List<String> tier = groups.get(from);
        if (to == from) tier.set(tier.indexOf(old), replacement);
        else {
            tier.remove(old);
            if (to >= groups.size()) groups.add(new ArrayList<>(List.of(replacement)));
            else groups.get(to).add(replacement);
        }
        replace(d, groups);
    }

    private static void replace(Download d, List<List<String>> groups) throws Exception {
        Torrent t = d.getTorrent();
        TorrentAnnounceURLList target = t.getAnnounceURLList();
        List<TorrentAnnounceURLListSet> replacement = new ArrayList<>();
        URL primary = null;
        for (var tier : groups) {
            if (tier.isEmpty()) continue;
            URL[] urls = new URL[tier.size()];
            for (int i = 0; i < urls.length; i++) {
                String url = tier.get(i);
                validate(url, Set.of("http", "https", "udp", "ws", "wss"));
                try { urls[i] = new URL(url); }
                catch (MalformedURLException e) { throw new ApiError(400, "Unsupported tracker URL"); }
            }
            if (primary == null) primary = urls[0];
            replacement.add(target.create(urls));
        }
        t.setAnnounceURL(primary == null ? new URL("dht://" + hash(d) + ".dht/announce") : primary);
        target.setSets(replacement.toArray(TorrentAnnounceURLListSet[]::new));
        t.save();
        if (d.getPeerManager() != null) d.requestTrackerAnnounce(true);
    }

    private static void validate(String raw, Set<String> schemes) {
        try {
            URI uri = URI.create(raw);
            if (uri.getHost() == null || !schemes.contains(uri.getScheme().toLowerCase(Locale.ROOT)))
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ApiError(400, "Invalid URL");
        }
    }

    static Set<String> seeds(Torrent t) {
        Object list = t.getAdditionalProperty("url-list");
        Set<String> urls = new LinkedHashSet<>();
        if (list == null) return urls;
        for (Object entry : list instanceof List<?> entries ? entries : List.of(list))
            urls.add(entry instanceof byte[] raw ? new String(raw, StandardCharsets.UTF_8) : entry.toString());
        return urls;
    }

    private void updateWebSeeds(Download d, String action, Request r) throws Exception {
        Set<String> urls = seeds(d.getTorrent());
        Set<String> schemes = Set.of("https", "http", "ftp");
        if (action.equals("editWebSeed")) {
            String old = r.require("origUrl"), replacement = r.require("newUrl");
            validate(old, schemes);
            validate(replacement, schemes);
            if (old.equals(replacement)) return;
            if (!urls.remove(old)) throw new ApiError(409, "Not an existing URL");
            urls.add(replacement);
        } else {
            for (String url : r.require("urls").split("\\|")) {
                if (url.isEmpty()) continue;
                validate(url, schemes);
                if (action.equals("addWebSeeds")) urls.add(url);
                else urls.remove(url);
            }
        }
        TransferInternals.updateWebSeeds(c.pi, d, urls); //TODO: Internal usage
    }

    private record Address(String ip, int port) {}

    private Reply addPeers(Request r) {
        String[] raw = r.require("peers").split("\\|", -1);
        List<Address> peers = new ArrayList<>();
        for (String value : raw) {
            try {
                String addr = value.trim();
                int sep = addr.lastIndexOf(':');
                if (sep <= 0) continue;
                int port = Integer.parseInt(addr.substring(sep + 1));
                if (port < 1 || port > 65535) continue;
                String ip = addr.substring(0, sep);
                if (ip.startsWith("[") && ip.endsWith("]")) ip = ip.substring(1, ip.length() - 1);
                // Peer addresses are numeric, never DNS names.
                if (!ip.matches("\\d{1,3}(?:\\.\\d{1,3}){3}") && !(ip.contains(":") && ip.matches("[\\da-fA-F:.]+"))) continue;
                peers.add(new Address(InetAddress.getByName(ip).getHostAddress(), port));
            } catch (NumberFormatException | UnknownHostException ignored) { /* counted as a failed entry */ }
        }
        if (peers.isEmpty()) throw new ApiError(400, "No valid peers were specified");
        Map<String, Object> result = new LinkedHashMap<>();
        for (Download d : select(c, r.require("hashes"))) {
            PeerManager manager = d.getPeerManager();
            int count = 0;
            if (manager != null && !d.getTorrent().isPrivate()) {
                for (Address addr : peers) {
                    manager.addPeer(addr.ip, addr.port);
                    count++;
                }
            }
            result.put(hash(d), Map.of("added", count, "failed", raw.length - count));
        }
        return Reply.json(result);
    }
}
