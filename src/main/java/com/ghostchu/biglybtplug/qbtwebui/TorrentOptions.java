package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.download.Download;
import com.biglybt.pif.download.DownloadException;
import com.biglybt.pif.download.DownloadStats;
import com.biglybt.pif.torrent.TorrentAttribute;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ghostchu.biglybtplug.qbtwebui.internal.TransferInternals; //TODO: Internal usage

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

import static com.ghostchu.biglybtplug.qbtwebui.Helpers.select;
import static com.ghostchu.biglybtplug.qbtwebui.Torrents.directory;

/** Options with no direct PIF equivalent live on the download, including through a restart. */
final class TorrentOptions implements AutoCloseable {
    private final Context c;
    private final TransferInternals internals = new TransferInternals(); //TODO: Internal usage
    private final ScheduledFuture<?> monitor;
    private final Map<Download, Boolean> resume = new ConcurrentHashMap<>();
    private final Set<Download> inProgress = ConcurrentHashMap.newKeySet();
    private static final String[] ACTIONS = {"Stop", "Remove", "EnableSuperSeeding", "RemoveWithContent"};

    TorrentOptions(Context c) {
        this.c = c;
        monitor = c.executor.scheduleWithFixedDelay(this::tick, 3, 3, TimeUnit.SECONDS);
    }

    @Override public void close() {
        monitor.cancel(false);
        resume.clear();
        internals.close(); //TODO: Internal usage
    }

    void resumeAfterCheck(Download d, boolean force) {
        resume.put(d, force);
    }

    void cancelResume(Download d) {
        resume.remove(d);
    }

    static JsonObject read(Context c, Download d) {
        String value = d.getAttribute(c.pi.getTorrentManager().getPluginAttribute("torrentOptions"));
        return value == null || value.isBlank() ? new JsonObject() : JsonParser.parseString(value).getAsJsonObject();
    }

    private void store(Download d, JsonObject obj) {
        d.setAttribute(c.pi.getTorrentManager().getPluginAttribute("torrentOptions"), obj.toString());
    }

    static String string(JsonObject obj, String name, String fallback) {
        JsonElement el = obj == null ? null : obj.get(name);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : fallback;
    }

    static boolean bool(JsonObject obj, String name, boolean fallback) {
        return Boolean.parseBoolean(string(obj, name, String.valueOf(fallback)));
    }

    record Location(String save, String temp, boolean automatic) {
        String current() { return temp.isEmpty() ? save : temp; }
    }

    Location location(Request r, JsonObject prefs) {
        limits(r, new JsonObject());
        boolean automatic = r.bool("autoTMM", bool(prefs, "auto_tmm_enabled", false));
        String category = r.get("category");
        String save = r.get("savepath").strip();
        if (automatic || save.isEmpty()) {
            if (!category.isEmpty() && (automatic || bool(prefs, "use_category_paths_in_manual_mode", false)))
                save = c.views.categoryPath(category);
            else save = c.savePath();
        }
        String temp = r.get("downloadPath").strip();
        boolean enabled = r.bool("useDownloadPath", bool(prefs, "temp_path_enabled", false));
        if (temp.isEmpty()) temp = string(prefs, "temp_path", "");
        if (automatic && !category.isEmpty()) {
            JsonObject cat = c.views.categoryOptions(category);
            if (cat != null && cat.has("download_path") && cat.get("download_path").isJsonPrimitive()) {
                var path = cat.getAsJsonPrimitive("download_path");
                enabled = !path.isBoolean() || path.getAsBoolean();
                if (!path.isBoolean() && !path.getAsString().isEmpty()) temp = path.getAsString();
            }
        }
        return new Location(directory(save).toString(), enabled && !temp.isBlank() ? directory(temp).toString() : "", automatic);
    }

    void initialize(Download d, Request r, Location location) {
        JsonObject data = new JsonObject();
        data.addProperty("auto_tmm", location.automatic);
        data.addProperty("managed_category", category(d));
        if (!location.temp.isEmpty()) {
            data.addProperty("save_path", location.save);
            data.addProperty("download_path", location.temp);
        }
        if (r.bool("sequentialDownload", false)) d.setFlag(Download.FLAG_SEQUENTIAL_DOWNLOAD, true);
        if (r.bool("firstLastPiecePrio", false)) data.addProperty("f_l_piece_prio", true);
        limits(r, data);
        store(d, data);
    }

    private static void limits(Request r, JsonObject data) {
        if (!r.get("ratioLimit").isEmpty()) {
            double value;
            try { value = Double.parseDouble(r.get("ratioLimit")); }
            catch (NumberFormatException e) { throw new ApiError(400, "Invalid ratio limit"); }
            if (!Double.isFinite(value) || (value < 0 && value != -1 && value != -2))
                throw new ApiError(400, "Invalid ratio limit");
            data.addProperty("ratio_limit", value);
        }
        for (String name : List.of("seedingTimeLimit", "inactiveSeedingTimeLimit")) {
            if (r.get(name).isBlank()) continue;
            int value = r.integer(name, Integer.MIN_VALUE);
            if (value < -2) throw new ApiError(400, "Invalid " + name);
            data.addProperty(name.equals("seedingTimeLimit") ? "seeding_time_limit" : "inactive_seeding_time_limit", value);
        }
        if (!r.get("shareLimitAction").isBlank()) {
            String value = r.get("shareLimitAction");
            if (!value.equals("Default") && !Arrays.asList(ACTIONS).contains(value))
                throw new ApiError(400, "Invalid share limit action");
            data.addProperty("share_limit_action", value);
        }
        if (!r.get("shareLimitsMode").isBlank()) {
            String value = r.get("shareLimitsMode");
            if (!Set.of("Default", "MatchAny", "MatchAll").contains(value))
                throw new ApiError(400, "Invalid share limits mode");
            data.addProperty("share_limits_mode", value);
        }
    }

    void updateManagedPath(Download d, boolean defaultChanged) throws DownloadException {
        JsonObject opts = read(c, d);
        if (!bool(opts, "auto_tmm", false)) return;
        String category = category(d);
        boolean assigned = !category.equals(string(opts, "managed_category", ""));
        String setting = defaultChanged ? "save_path_changed_tmm_enabled" :
            assigned ? "torrent_changed_tmm_enabled" : "category_changed_tmm_enabled";
        String target = c.views.categoryPath(category);
        if (defaultChanged && target.equals(string(opts, "save_path", current(d).toString()))) return;
        if (!bool(c.prefs(), setting, true)) opts.addProperty("auto_tmm", false);
        else setSave(d, opts, target);
        opts.addProperty("managed_category", category);
        store(d, opts);
    }

    private String category(Download d) {
        return Objects.toString(d.getAttribute(c.pi.getTorrentManager().getAttribute(TorrentAttribute.TA_CATEGORY)), "");
    }

    Reply handle(String action, Request r) throws DownloadException {
        String ids = r.require(switch (action) {
            case "setDownloadPath", "setSavePath" -> "id";
            default -> "hashes";
        });
        String path = switch (action) {
            case "setLocation" -> directory(r.require("location")).toString();
            case "setSavePath" -> directory(r.require("path")).toString();
            case "setDownloadPath" -> r.require("path").isEmpty() ? "" : directory(r.get("path")).toString();
            default -> "";
        };
        if (action.equals("setShareLimits")) {
            for (String key : List.of("ratioLimit", "seedingTimeLimit", "inactiveSeedingTimeLimit", "shareLimitAction", "shareLimitsMode"))
                r.require(key);
        } else if (action.equals("setSuperSeeding")) r.require("value");
        else if (action.equals("setAutoManagement")) r.require("enable");
        for (Download d : select(c, ids)) {
            if (!inProgress.add(d)) throw new ApiError(409, "Torrent operation in progress");
            try {
                JsonObject opts = read(c, d);
                boolean automatic = bool(opts, "auto_tmm", false);
                switch (action) {
                    case "setLocation" -> {
                        setSave(d, opts, path);
                        opts.addProperty("auto_tmm", false);
                    }
                    case "setSavePath" -> {
                        if (!automatic) setSave(d, opts, path);
                    }
                    case "setDownloadPath" -> {
                        if (!automatic) setTemp(d, opts, path);
                    }
                    case "setAutoManagement" -> {
                        boolean enable = r.bool("enable", false);
                        if (enable) setSave(d, opts, c.views.categoryPath(category(d)));
                        opts.addProperty("auto_tmm", enable);
                        opts.addProperty("managed_category", category(d));
                    }
                    case "setShareLimits" -> limits(r, opts);
                    case "toggleSequentialDownload" ->
                        d.setFlag(Download.FLAG_SEQUENTIAL_DOWNLOAD, !d.getFlag(Download.FLAG_SEQUENTIAL_DOWNLOAD));
                    case "toggleFirstLastPiecePrio" -> {
                        boolean enable = !bool(opts, "f_l_piece_prio", false);
                        internals.firstLast(d, enable); //TODO: Internal usage
                        opts.addProperty("f_l_piece_prio", enable);
                    }
                    case "setSuperSeeding" -> {
                        boolean enable = r.bool("value", false);
                        TransferInternals.superSeed(d, enable); //TODO: Internal usage
                        opts.addProperty("super_seeding", enable);
                    }
                    default -> throw new ApiError(404, "Endpoint does not exist");
                }
                store(d, opts);
            } finally {
                inProgress.remove(d);
            }
        }
        return Reply.ok();
    }

    private static Path current(Download d) {
        return Path.of(d.getSavePath()).toAbsolutePath().normalize().getParent();
    }

    private static void move(Download d, String path) throws DownloadException {
        Path destination = directory(path);
        if (!current(d).equals(destination)) d.moveDataFiles(destination.toFile());
    }

    private void setSave(Download d, JsonObject opts, String path) throws DownloadException {
        if (!d.isComplete() && !string(opts, "download_path", "").isEmpty()) opts.addProperty("save_path", path);
        else {
            move(d, path);
            opts.remove("save_path");
        }
    }

    private void setTemp(Download d, JsonObject opts, String path) throws DownloadException {
        String save = string(opts, "save_path", current(d).toString());
        if (!d.isComplete()) move(d, path.isEmpty() ? save : path);
        if (path.isEmpty()) opts.remove("save_path");
        else opts.addProperty("save_path", save);
        opts.addProperty("download_path", path);
    }

    private void tick() {
        if (c.views == null) return;
        internals.removeInactive(); //TODO: Internal usage
        resume.forEach((d, forced) -> {
            if (d.isRemoved() || d.getState() == Download.ST_ERROR) resume.remove(d);
            else if (!d.isChecking() && d.getState() == Download.ST_STOPPED && resume.remove(d, forced))
                Torrents.start(d, forced);
        });
        JsonObject prefs = c.prefs();
        for (Download d : select(c, "all")) {
            if (d.isMoving() || d.isChecking() || !inProgress.add(d)) continue;
            try {
                JsonObject data = read(c, d);
                if (bool(data, "auto_tmm", false) && !category(d).equals(string(data, "managed_category", ""))) {
                    updateManagedPath(d, false);
                    data = read(c, d);
                }
                if (bool(data, "f_l_piece_prio", false)) internals.firstLast(d, true); //TODO: Internal usage
                if (data.has("super_seeding"))
                    TransferInternals.superSeed(d, bool(data, "super_seeding", false)); //TODO: Internal usage
                if (d.isComplete() && data.has("save_path")) {
                    // Only move an item that still resides in the configured temporary directory.
                    if (current(d).equals(Path.of(string(data, "download_path", "")))) move(d, data.get("save_path").getAsString());
                    data.remove("save_path");
                    store(d, data);
                }
                if (d.getState() == Download.ST_SEEDING && !d.isForceStart()) applyLimits(d, data, prefs);
            } catch (Exception e) {
                c.log("Torrent options: " + e.getMessage());
            } finally {
                inProgress.remove(d);
            }
        }
    }

    private static double limit(JsonObject opts, JsonObject cat, JsonObject prefs, String local, String global) {
        double value = Double.parseDouble(string(opts, local, "-2"));
        if (value == -2) value = Double.parseDouble(string(cat, local, "-2"));
        if (value == -2) value = bool(prefs, global + "_enabled", false)
            ? Double.parseDouble(string(prefs, global, "-1")) : -1;
        return value;
    }

    private void applyLimits(Download d, JsonObject data, JsonObject prefs) throws Exception {
        String category = category(d);
        JsonObject cat = category.isEmpty() ? null : c.views.categoryOptions(category);
        double ratio = limit(data, cat, prefs, "ratio_limit", "max_ratio");
        double time = limit(data, cat, prefs, "seeding_time_limit", "max_seeding_time");
        double inactive = limit(data, cat, prefs, "inactive_seeding_time_limit", "max_inactive_seeding_time");
        if (ratio < 0 && time < 0 && inactive < 0) return;
        DownloadStats stats = d.getStats();
        List<Boolean> checks = new ArrayList<>(3);
        if (ratio >= 0) checks.add(stats.getShareRatio() >= ratio * 1000);
        if (time >= 0) checks.add(stats.getSecondsOnlySeeding() >= time * 60);
        if (inactive >= 0) {
            long last = stats.getSecondsSinceLastUpload();
            checks.add((last < 0 ? stats.getSecondsOnlySeeding() : last) >= inactive * 60);
        }
        String mode = string(data, "share_limits_mode", "Default");
        if ("Default".equals(mode)) mode = string(cat, "share_limits_mode", "Default");
        if ("Default".equals(mode)) mode = string(prefs, "share_limits_mode", "MatchAny");
        if ("MatchAll".equals(mode) ? checks.contains(false) : !checks.contains(true)) return;
        String action = string(data, "share_limit_action", "Default");
        if ("Default".equals(action)) action = string(cat, "share_limit_action", "Default");
        if ("Default".equals(action)) {
            int index = Integer.parseInt(string(prefs, "max_ratio_act", "0"));
            action = index < 0 || index >= ACTIONS.length ? "Stop" : ACTIONS[index];
        }
        switch (action) {
            case "Stop" -> d.stopDownload();
            case "Remove" -> d.stopAndRemove(true, false);
            case "RemoveWithContent" -> d.stopAndRemove(true, true);
            case "EnableSuperSeeding" -> {
                TransferInternals.superSeed(d, true); //TODO: Internal usage
                if (!bool(data, "super_seeding", false)) {
                    data.addProperty("super_seeding", true);
                    store(d, data);
                }
            }
        }
    }
}
