package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.download.Download;
import com.google.gson.*;
import java.util.*;
import static com.ghostchu.biglybtplug.qbtwebui.Helpers.*;

final class Views {
    private final Context c;
    private final Groups groups;
    private final Transfer transfer;
    private final PeerView peerView;
    private final Map<String, SyncCursor> cursors = new LinkedHashMap<>(32, .75f, true);

    Views(Context c) {
        this.c = c;
        groups = new Groups(c);
        transfer = new Transfer(c);
        peerView = new PeerView(c);
    }

    void populateLimits(JsonObject prefs) { transfer.populate(prefs); }
    void applyLimits(JsonObject prefs) { transfer.apply(prefs); }
    void organize(Download d, String name, String labels) throws Exception { groups.organize(d, name, labels); }
    String categoryPath(String name) { return groups.path(name); }
    JsonObject categoryOptions(String name) { return groups.categoryOptions(name); }
    JsonObject categories() { return groups.categories(); }

    synchronized void close() {
        transfer.close();
        cursors.clear();
    }
    synchronized void dropSession(String session) { cursors.keySet().removeIf(k -> k.startsWith(session + "/")); }

    private synchronized SyncCursor cursor(String key) {
        var cursor = cursors.computeIfAbsent(key, k -> new SyncCursor());
        if (cursors.size() > 64) cursors.remove(cursors.keySet().iterator().next());
        return cursor;
    }

    Reply handle(String path, Request r) throws Exception {
        String action = path.substring(path.indexOf('/') + 1);
        if (path.startsWith("transfer/")) return transfer.handle(action, r);
        return switch (action) {
            case "count" -> Reply.text(Integer.toString(select(c, "all").size()));
            case "info" -> Reply.json(list(r));
            case "maindata" -> Reply.json(cursor(r.session + "/main").sync(r.integer("rid", 0), this::mainData));
            case "torrentPeers" -> {
                Download d = find(c, r.require("hash"));
                yield Reply.json(cursor(r.session + "/" + hash(d)).sync(r.integer("rid", 0), () -> peerView.snapshot(d)));
            }
            case "properties" -> {
                Download d = find(c, r.require("hash"));
                var view = new TorrentView(c, groups);
                yield Reply.json(TorrentView.properties(view.serialize(d, TorrentDetails.urls(d))));
            }
            case "trackers" -> Reply.json(TorrentDetails.trackers(c, find(c, r.require("hash")), true));
            case "files" -> Reply.json(TorrentDetails.files(find(c, r.require("hash")), r.params.get("indexes"), true));
            case "webseeds" -> Reply.json(TorrentDetails.webseeds(find(c, r.require("hash"))));
            case "pieceHashes", "pieceStates", "pieceAvailability" ->
                Reply.json(TorrentDetails.pieces(find(c, r.require("hash")), action));
            case "uploadLimit", "downloadLimit" -> {
                JsonObject limits = new JsonObject();
                for (String id : r.require("hashes").split("\\|", -1)) {
                    int limit;
                    try {
                        Download d = find(c, id);
                        limit = action.equals("uploadLimit") ? d.getUploadRateLimitBytesPerSecond() : d.getDownloadRateLimitBytesPerSecond();
                    } catch (ApiError ignored) { limit = -1; }
                    limits.addProperty(id, limit);
                }
                yield Reply.json(limits);
            }
            default -> groups.handle(action, r);
        };
    }

    private List<JsonObject> list(Request r) {
        var view = new TorrentView(c, groups);
        List<JsonObject> result = new ArrayList<>();
        String filter = r.get("hashes");
        for (Download d : select(c, filter.isEmpty() ? "all" : filter)) {
            if (d.getTorrent() == null) continue;
            var row = view.serialize(d, TorrentDetails.urls(d));
            if (!view.matches(row, r)) continue;
            if (r.bool("includeFiles", false) && row.get("has_metadata").getAsBoolean())
                row.add("files", TorrentDetails.files(d, null, false));
            if (r.bool("includeTrackers", false)) row.add("trackers", TorrentDetails.trackers(c, d, false));
            result.add(row);
        }
        String sort = r.get("sort");
        if (!result.isEmpty() && !sort.isEmpty()) {
            if (!result.get(0).has(sort)) throw new ApiError(400, "'sort' parameter is invalid");
            Comparator<JsonObject> byKey = (a,b) -> compare(a.get(sort), b.get(sort));
            result.sort(r.bool("reverse", false) ? byKey.reversed() : byKey);
        }
        int limit = r.integer("limit", 0), offset = r.integer("offset", 0);
        int start = offset < 0 ? Math.max(0, result.size() + offset) : Math.min(offset, result.size());
        return result.subList(start, limit <= 0 ? result.size() : start + Math.min(limit, result.size() - start));
    }

    private static int compare(JsonElement a, JsonElement b) {
        if (a == null || a.isJsonNull()) return b == null || b.isJsonNull() ? 0 : -1;
        if (b == null || b.isJsonNull()) return 1;
        if (!a.isJsonPrimitive() || !b.isJsonPrimitive()) return 0;
        if (a.getAsJsonPrimitive().isNumber()) return Double.compare(a.getAsDouble(), b.getAsDouble());
        return a.getAsString().compareTo(b.getAsString());
    }

    private JsonObject mainData() {
        var view = new TorrentView(c, groups);
        JsonObject result = new JsonObject(), torrents = new JsonObject(), trackers = new JsonObject();
        int peers = 0;
        long wasted = 0;
        for (Download d : select(c, "all")) {
            if (d.getTorrent() == null) continue;
            var urls = TorrentDetails.urls(d);
            JsonObject row = view.serialize(d, urls);
            String id = row.remove("hash").getAsString();
            var announce = d.getLastAnnounceResult();
            boolean failure = announce != null && announce.getURL() != null
                && announce.getResponseType() == com.biglybt.pif.download.DownloadAnnounceResult.RT_ERROR;
            row.addProperty("has_tracker_warning", false);
            row.addProperty("has_tracker_error", failure);
            row.addProperty("has_other_announce_error", false);
            torrents.add(id, row);
            for (String url : urls.keySet()) {
                if (!trackers.has(url)) trackers.add(url, new JsonArray());
                trackers.getAsJsonArray(url).add(id);
            }
            peers += row.get("connections_count").getAsInt();
            var pm = d.getPeerManager();
            if (pm != null) wasted += pm.getStats().getDiscarded() + pm.getStats().getHashFailBytes();
        }
        result.add("torrents", torrents);
        result.add("trackers", trackers);
        result.add("categories", view.categories);
        result.add("tags", GSON.toJsonTree(view.manual));
        result.add("server_state", transfer.state(view.prefs, peers, wasted));
        return result;
    }
}
