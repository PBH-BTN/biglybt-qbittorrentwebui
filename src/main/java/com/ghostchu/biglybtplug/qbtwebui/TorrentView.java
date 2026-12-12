package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.PluginConfig;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.torrent.TorrentException;
import com.google.gson.*;
import com.ghostchu.biglybtplug.qbtwebui.internal.ViewInternals; //TODO: Internal usage

import java.util.*;
import static com.ghostchu.biglybtplug.qbtwebui.Helpers.*;

/** One set of category, tag and preference snapshots per request. */
final class TorrentView {
    private final Context c;
    private final Groups groups;
    private final int connectionsLimit;
    final JsonObject categories, prefs;
    final Set<String> manual;
    private final long now = System.currentTimeMillis() / 1000;

    TorrentView(Context c, Groups groups) {
        this.c = c;
        this.groups = groups;
        prefs = c.prefs();
        categories = groups.categories();
        manual = groups.allTags();
        connectionsLimit = c.pi.getPluginconfig().getCoreIntParameter(PluginConfig.CORE_PARAM_INT_MAX_CONNECTIONS_PER_TORRENT);
    }

    static boolean metadata(Download d) {
        return d.getTorrent() != null && !d.getFlag(Download.FLAG_METADATA_DOWNLOAD) && d.getTorrent().getSize() > 0;
    }

    private static String state(Download d, boolean done, boolean metadata, long down, long up) {
        if (d.getState() == Download.ST_ERROR) {
            String msg = Objects.toString(d.getErrorStateDetails(), "").toLowerCase(Locale.ROOT);
            return msg.contains("missing") || msg.contains("not found") ? "missingFiles" : "error";
        }
        if (d.isMoving()) return "moving";
        String suffix = done ? "UP" : "DL";
        if (d.isChecking()) return "checking" + suffix;
        if (d.isPaused()) return "stopped" + suffix;
        return switch (d.getState()) {
            case Download.ST_STOPPING, Download.ST_STOPPED -> "stopped" + suffix;
            case Download.ST_WAITING, Download.ST_READY, Download.ST_QUEUED -> "queued" + suffix;
            case Download.ST_PREPARING -> "checkingResumeData";
            case Download.ST_DOWNLOADING, Download.ST_SEEDING -> {
                if (!metadata) yield d.isForceStart() ? "forcedMetaDL" : "metaDL";
                if (d.isForceStart()) yield "forced" + suffix;
                if ((done ? up : down) == 0) yield "stalled" + suffix;
                yield done ? "uploading" : "downloading";
            }
            default -> "unknown";
        };
    }

    private static long since(long a, long b) { return a < 0 ? b : b < 0 ? a : Math.min(a, b); }

    JsonObject serialize(Download d, Map<String,Integer> urls) {
        var t = d.getTorrent();
        var stats = d.getStats();
        var extra = ViewInternals.stats(d); //TODO: Internal usage
        var pm = d.getPeerManager();
        var ps = pm == null ? null : pm.getStats();
        var scrape = d.getAggregatedScrapeResult();
        var announce = d.getLastAnnounceResult();
        boolean done = d.isComplete(false);
        boolean metadata = metadata(d);
        var options = TorrentOptions.read(c, d);
        String name = groups.category(d);
        JsonObject cat = categories.getAsJsonObject(name);
        long down = stats.getDownloadAverage(), up = stats.getUploadAverage();
        long size = metadata ? t.getSize() : 0;
        long wanted = !metadata ? 0 : extra == null ? size : Math.max(0, extra.wanted());
        long left = Math.max(0, Math.min(wanted, stats.getRemainingExcludingDND()));
        long completed = wanted - left;
        long added = d.getCreationTime() / 1000;
        long inactivity = since(stats.getSecondsSinceLastDownload(), stats.getSecondsSinceLastUpload());
        long active = stats.getSecondsDownloading() + stats.getSecondsOnlySeeding();
        long received = stats.getDownloaded(), sent = stats.getUploaded();
        long eta = stats.getETASecs();
        long pieces = metadata ? t.getPieceCount() : 0;
        long have = extra != null && extra.piecesDone() >= 0 ? extra.piecesDone() :
            (d.isComplete(true) ? pieces : Math.max(0, pieces * stats.getDownloadCompleted(true) / 1000));
        long completedAt = extra == null ? stats.getTimeStartedSeeding() : extra.completedAt();
        String tracker = announce == null || announce.getURL() == null ? "" : announce.getURL().toString();
        if (!urls.containsKey(tracker)) tracker = urls.keySet().stream().findFirst().orElse("");
        String magnet;
        try { magnet = Objects.toString(t.getMagnetURI(), ""); }
        catch (TorrentException e) { magnet = ""; }
        JsonObject v = new JsonObject();
        v.addProperty("hash", hash(d));
        v.addProperty("infohash_v1", hex(ViewInternals.fullHash(t, false))); //TODO: Internal usage
        v.addProperty("infohash_v2", hex(ViewInternals.fullHash(t, true))); //TODO: Internal usage
        v.addProperty("name", d.getName());
        v.addProperty("has_metadata", metadata);
        v.addProperty("created_by", Objects.toString(t.getCreatedBy(), ""));
        v.addProperty("creation_date", t.getCreationDate() > 0 ? t.getCreationDate() : -1);
        if (metadata) v.addProperty("private", t.isPrivate());
        else v.add("private", JsonNull.INSTANCE);
        v.addProperty("total_size", size);
        v.addProperty("pieces_num", pieces);
        v.addProperty("piece_size", metadata ? t.getPieceSize() : 0);
        v.addProperty("magnet_uri", magnet);
        v.addProperty("size", wanted);
        v.addProperty("progress", wanted > 0 ? (double)completed / wanted : done ? 1 : 0);
        v.addProperty("total_wasted", stats.getDiscarded() + (extra == null ? stats.getHashFails() * t.getPieceSize() : extra.failedBytes()));
        v.addProperty("pieces_have", have);
        v.addProperty("dlspeed", down);
        v.addProperty("upspeed", up);
        v.addProperty("priority", done ? 0 : d.getPosition());
        int seeds = ps == null ? 0 : ps.getConnectedSeeds();
        int leechers = ps == null ? 0 : ps.getConnectedLeechers();
        v.addProperty("num_seeds", seeds);
        v.addProperty("num_leechs", leechers);
        v.addProperty("num_complete", scrape == null ? -1 : scrape.getSeedCount());
        v.addProperty("num_incomplete", scrape == null ? -1 : scrape.getNonSeedCount());
        String currentState = state(d, done, metadata, down, up);
        v.addProperty("state", currentState);
        v.addProperty("seq_dl", d.getFlag(Download.FLAG_SEQUENTIAL_DOWNLOAD));
        v.addProperty("f_l_piece_prio", options.has("f_l_piece_prio") && options.get("f_l_piece_prio").getAsBoolean());
        v.addProperty("category", name);
        v.addProperty("tags", String.join(", ", groups.tags(d, manual)));
        v.addProperty("super_seeding", pm == null ? options.has("super_seeding") && options.get("super_seeding").getAsBoolean() : pm.isSuperSeeding());
        v.addProperty("force_start", d.isForceStart());
        v.addProperty("save_path", options.has("save_path") ? options.get("save_path").getAsString() : Objects.toString(stats.getDownloadDirectory(), ""));
        v.addProperty("download_path", options.has("download_path") ? options.get("download_path").getAsString() : "");
        v.addProperty("content_path", d.getSavePath());
        v.addProperty("root_path", t.isSimpleTorrent() ? "" : d.getSavePath());
        v.addProperty("added_on", added);
        v.addProperty("completion_on", done && completedAt > 0 ? completedAt / 1000 : -1);
        v.addProperty("tracker", tracker);
        v.addProperty("trackers_count", urls.size());
        v.addProperty("dl_limit", d.getDownloadRateLimitBytesPerSecond());
        v.addProperty("up_limit", d.getUploadRateLimitBytesPerSecond());
        v.addProperty("downloaded", received);
        v.addProperty("uploaded", sent);
        v.addProperty("downloaded_session", extra == null ? 0L : extra.downloadedSession());
        v.addProperty("uploaded_session", extra == null ? 0L : extra.uploadedSession());
        v.addProperty("amount_left", left);
        v.addProperty("completed", completed);
        v.addProperty("connections_count", seeds + leechers);
        v.addProperty("connections_limit", connectionsLimit > 0 ? connectionsLimit : -1);
        long denominator = received < completed * 0.01 ? completed : received;
        double ratio = denominator > 0 ? (double)sent / denominator : sent == 0 ? 0 : -1;
        v.addProperty("ratio", ratio);
        // std::chrono::months uses 1/12 of a Gregorian year, in seconds.
        v.addProperty("popularity", active <= 0 ? 0 : ratio < 0 ? -1 : ratio * 2629746 / active);
        for (String limit : List.of("ratio", "seeding_time", "inactive_seeding_time")) {
            String key = limit + "_limit", maxKey = "max_" + limit;
            JsonElement own = options.has(key) ? options.get(key) : new JsonPrimitive(-2);
            v.add(key, own);
            JsonElement effective = own;
            if (effective.getAsDouble() == -2 && cat != null && cat.has(key)) effective = cat.get(key);
            if (effective.getAsDouble() == -2) effective = prefs.has(maxKey) && (!prefs.has(maxKey + "_enabled")
                || prefs.get(maxKey + "_enabled").getAsBoolean()) ? prefs.get(maxKey) : new JsonPrimitive(-1);
            v.add(maxKey, effective);
        }
        for (String key : List.of("share_limits_mode", "share_limit_action"))
            v.add(key, options.has(key) ? options.get(key) : new JsonPrimitive("Default"));
        if (done) {
            String mode = v.get("share_limits_mode").getAsString();
            if (mode.equals("Default") && cat != null) mode = cat.get("share_limits_mode").getAsString();
            if (mode.equals("Default") && prefs.has("share_limits_mode")) mode = prefs.get("share_limits_mode").getAsString();
            List<Long> remaining = new ArrayList<>();
            double target = v.get("max_ratio").getAsDouble();
            if (target >= 0) {
                double bytes = target * (received > 0 ? received : wanted) - sent;
                remaining.add(bytes <= 0 ? 0L : up > 0 ? (long)(bytes / up) : 8640000L);
            }
            long seed = v.get("max_seeding_time").getAsLong();
            long idle = v.get("max_inactive_seeding_time").getAsLong();
            if (seed >= 0) remaining.add(Math.max(0, seed * 60 - stats.getSecondsOnlySeeding()));
            if (idle >= 0) remaining.add(Math.max(0, idle * 60 - Math.max(0, inactivity)));
            eta = remaining.isEmpty() ? 8640000 : "MatchAll".equals(mode) ? Collections.max(remaining) : Collections.min(remaining);
        }
        v.addProperty("eta", currentState.startsWith("stopped") || eta < 0 || (!done && down == 0) ? 8640000 : eta);
        long lastSeen = extra == null ? -1 : extra.lastSeen();
        v.addProperty("seen_complete", lastSeen > 0 ? lastSeen / 1000 : lastSeen == 0 || done ? now : -1);
        v.addProperty("auto_tmm", options.has("auto_tmm") && options.get("auto_tmm").getAsBoolean());
        v.addProperty("time_active", active);
        v.addProperty("seeding_time", stats.getSecondsOnlySeeding());
        v.addProperty("last_activity", inactivity < 0 ? added : now - inactivity);
        float availability = stats.getAvailability();
        v.addProperty("availability", Float.isFinite(availability) ? availability : -1);
        v.addProperty("reannounce", announce == null ? -1 : announce.getTimeToWait());
        v.addProperty("comment", Objects.toString(t.getComment(), ""));
        return v;
    }

    boolean matches(JsonObject row, Request r) {
        if (r.params.containsKey("category")) {
            String requested = r.get("category"), actual = row.get("category").getAsString();
            if (!actual.equals(requested) && !(prefs.has("use_subcategories") && prefs.get("use_subcategories").getAsBoolean()
                    && actual.startsWith(requested + "/"))) return false;
        }
        if (r.params.containsKey("tag")) {
            String requested = r.get("tag"), actual = row.get("tags").getAsString();
            if (requested.isEmpty() ? !actual.isEmpty() : !Arrays.asList(actual.split(", ")).contains(requested)) return false;
        }
        if (!r.get("private").isEmpty() && (row.get("private").isJsonNull() ||
                row.get("private").getAsBoolean() != r.bool("private", false))) return false;
        String state = row.get("state").getAsString();
        boolean active = row.get("upspeed").getAsLong() > 0 || row.get("dlspeed").getAsLong() > 0;
        return switch (r.get("filter")) {
            case "downloading" -> state.endsWith("DL") || state.equals("downloading");
            case "seeding" -> state.equals("uploading") || state.endsWith("UP") && !state.equals("stoppedUP");
            case "completed" -> row.get("progress").getAsDouble() >= 1;
            case "stopped", "paused" -> state.startsWith("stopped");
            case "running", "resumed" -> !state.startsWith("stopped");
            case "active" -> active;
            case "inactive" -> !active;
            case "stalled" -> state.startsWith("stalled");
            case "stalled_uploading" -> state.equals("stalledUP");
            case "stalled_downloading" -> state.equals("stalledDL");
            case "checking" -> state.startsWith("checking");
            case "moving" -> state.equals("moving");
            case "errored" -> state.equals("error") || state.equals("missingFiles");
            default -> true;
        };
    }

    static JsonObject properties(JsonObject v) {
        JsonObject result = new JsonObject();
        for (String key : ("infohash_v1 infohash_v2 name hash seeding_time eta total_wasted popularity availability reannounce "
                + "total_size pieces_num piece_size pieces_have created_by private creation_date save_path download_path comment "
                + "has_metadata progress").split(" ")) result.add(key, v.get(key));
        for (String pair : ("time_elapsed:time_active nb_connections:connections_count nb_connections_limit:connections_limit "
                + "total_downloaded:downloaded total_downloaded_session:downloaded_session total_uploaded:uploaded "
                + "total_uploaded_session:uploaded_session dl_speed:dlspeed up_speed:upspeed seeds:num_seeds "
                + "seeds_total:num_complete peers:num_leechs peers_total:num_incomplete share_ratio:ratio "
                + "addition_date:added_on last_seen:seen_complete completion_date:completion_on").split(" ")) {
            String[] names = pair.split(":");
            result.add(names[0], v.get(names[1]));
        }
        long active = v.get("time_active").getAsLong();
        long dl = active - v.get("seeding_time").getAsLong();
        result.addProperty("dl_speed_avg", dl > 0 ? v.get("downloaded").getAsLong() / dl : -1);
        result.addProperty("up_speed_avg", active > 0 ? v.get("uploaded").getAsLong() / active : -1);
        for (String key : List.of("up_limit", "dl_limit"))
            result.addProperty(key, v.get(key).getAsLong() > 0 ? v.get(key).getAsLong() : -1);
        result.addProperty("is_private", !v.get("private").isJsonNull() && v.get("private").getAsBoolean());
        return result;
    }
}
