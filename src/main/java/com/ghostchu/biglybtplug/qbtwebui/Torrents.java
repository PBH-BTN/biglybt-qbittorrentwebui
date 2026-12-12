package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.disk.DiskManagerFileInfo;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.download.DownloadException;
import com.biglybt.pif.download.DownloadRemovalVetoException;
import com.biglybt.pif.torrent.TorrentAttribute;
import com.biglybt.pif.torrent.TorrentException;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

import static com.ghostchu.biglybtplug.qbtwebui.Helpers.*;

/** Mutations use PIF downloads. All single and bulk operations use the same IDs as sync. */
final class Torrents implements AutoCloseable {
    private final Context c;
    private final Metadata metadata;
    private final TorrentOptions options;
    private final TorrentConnections connections;

    Torrents(Context c) {
        this.c = c;
        options = new TorrentOptions(c);
        metadata = new Metadata(c, options);
        connections = new TorrentConnections(c);
    }

    @Override public void close() {
        metadata.close();
        options.close();
    }

    void onCategoryChanged(Download d) throws Exception {
        options.updateManagedPath(d, false);
    }

    void onSavePathChanged() {
        c.executor.execute(() -> {
            for (Download d : select(c, "all")) {
                try { options.updateManagedPath(d, true); }
                catch (Exception e) { c.log("Automatic save path update: " + e.getMessage()); }
            }
        });
    }

    Reply handle(String path, Request r) throws Exception {
        String action = path.substring("torrents/".length());
        try {
            return switch (action) {
                case "parseMetadata", "fetchMetadata", "saveMetadata", "add", "export" -> metadata.handle(action, r);
                case "rename" -> {
                    rename(c, find(c, r.require("hash")), r.require("name"));
                    yield Reply.ok();
                }
                case "filePrio" -> {
                    Download d = find(c, r.require("hash"));
                    int priority = priority(r.require("priority"));
                    int[] ids = Stream.of(r.require("id").split("\\|", -1)).mapToInt(Torrents::fileIndex).toArray();
                    DiskManagerFileInfo[] files = d.getDiskManagerFileInfo();
                    for (int id : ids) {
                        if (id < 0 || id >= files.length) throw new ApiError(409, "File ID is not valid");
                    }
                    for (int id : ids) setPriority(files[id], priority);
                    yield Reply.ok();
                }
                case "increasePrio", "decreasePrio", "topPrio", "bottomPrio" -> {
                    queue(action, select(c, r.require("hashes")));
                    yield Reply.ok();
                }
                case "addTrackers", "editTracker", "removeTrackers", "addWebSeeds", "editWebSeed",
                     "removeWebSeeds", "addPeers" -> connections.handle(action, r);
                case "downloadFile", "renameFile", "renameFolder" ->
                    TorrentFiles.handle(action, r, find(c, r.require("hash")));
                case "setLocation", "setSavePath", "setDownloadPath", "setAutoManagement",
                     "setShareLimits", "toggleFirstLastPiecePrio", "toggleSequentialDownload", "setSuperSeeding" ->
                    options.handle(action, r);
                case "SSLParameters", "setSSLParameters" -> throw new ApiError(501, "SSL torrents unavailable");
                case "start", "stop", "delete", "setForceStart", "recheck", "reannounce", "setComment",
                     "setDownloadLimit", "setUploadLimit" -> mutate(action, r);
                default -> throw new ApiError(404, "Endpoint does not exist");
            };
        } catch (DownloadException | DownloadRemovalVetoException | TorrentException | IOException e) {
            throw new ApiError(409, Objects.toString(e.getMessage(), "Torrent operation failed"));
        }
    }

    private Reply mutate(String action, Request r) throws Exception {
        List<Download> downloads = select(c, r.require("hashes"));
        switch (action) {
            case "delete" -> r.require("deleteFiles");
            case "setForceStart" -> r.require("value");
            case "setComment" -> r.require("comment");
            case "setUploadLimit", "setDownloadLimit" -> r.require("limit");
        }
        for (Download d : downloads) {
            if (Set.of("start", "stop", "delete", "setForceStart").contains(action)) options.cancelResume(d);
            switch (action) {
                case "start" -> start(d, d.isForceStart());
                case "stop" -> stop(d);
                case "setForceStart" -> start(d, r.bool("value", false));
                case "delete" -> d.stopAndRemove(true, r.bool("deleteFiles", false));
                case "recheck" -> recheck(d);
                case "reannounce" -> connections.announce(d, r.get("urls"));
                case "setComment" -> {
                    d.getTorrent().setComment(r.get("comment").trim());
                    d.getTorrent().save();
                }
                case "setUploadLimit" -> d.setUploadRateLimitBytesPerSecond(limit(r.number("limit", 0)));
                case "setDownloadLimit" -> d.setDownloadRateLimitBytesPerSecond(limit(r.number("limit", 0)));
            }
        }
        return action.equals("setComment") ? Reply.ok().status(204) : Reply.ok();
    }

    static int limit(long value) {
        // BiglyBT uses 0 for unlimited and -1 for disabled, unlike WebAPI.
        return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, value));
    }

    static void start(Download d, boolean force) {
        if (d.isPaused()) d.resume();
        if (d.getState() == Download.ST_ERROR) d.stopDownload();
        d.startDownload(force);
    }

    private static void stop(Download d) {
        d.stopDownload();
        // The last piece can trigger the transition to seeding while stopDownload
        // tears down the peer manager. Retry only that inconsistent state, in the
        // same request, so a later native Start cannot be undone by a timer.
        int state = d.getState();
        if ((state == Download.ST_SEEDING || state == Download.ST_DOWNLOADING)
                && !d.isRemoved() && d.getPeerManager() == null)
            d.stopDownload();
    }

    private void recheck(Download d) throws DownloadException {
        if (d.isChecking()) return;
        boolean shouldRestart = d.getState() != Download.ST_STOPPED && d.getState() != Download.ST_ERROR;
        boolean forced = d.isForceStart();
        if (shouldRestart) stop(d);
        try {
            d.recheckData();
        } catch (DownloadException e) {
            if (shouldRestart) start(d, forced);
            throw e;
        }
        if (shouldRestart) options.resumeAfterCheck(d, forced);
    }

    static void rename(Context c, Download d, String value) {
        String name = value.trim().replaceAll("\\R", " ");
        if (name.isEmpty()) throw new ApiError(409, "Incorrect torrent name");
        // qBittorrent's rename only changes the display name. renameDownload moves data.
        d.setAttribute(c.pi.getTorrentManager().getAttribute(TorrentAttribute.TA_DISPLAY_NAME), name);
    }

    static int priority(String raw) {
        int value;
        try { value = Integer.parseInt(raw.trim()); }
        catch (NumberFormatException e) { throw new ApiError(400, "Priority must be an integer"); }
        if (value != 0 && value != 1 && value != 6 && value != 7)
            throw new ApiError(400, "Priority is not valid");
        return value;
    }

    private static int fileIndex(String raw) {
        try { return Integer.parseInt(raw.trim()); }
        catch (NumberFormatException e) { throw new ApiError(400, "File IDs must be integers"); }
    }

    static void setPriority(DiskManagerFileInfo file, int value) {
        if (value != 0) {
            if (file.isDeleted()) file.setDeleted(false);
            file.setNumericPriority(value == 7 ? 2 : value == 6 ? 1 : 0);
        }
        file.setSkipped(value == 0);
    }

    private void queue(String action, List<Download> downloads) {
        JsonObject prefs = c.prefs();
        if (prefs.has("queueing_enabled") && !prefs.get("queueing_enabled").getAsBoolean())
            throw new ApiError(409, "Torrent queueing must be enabled");
        // Repeated moves to first or last position must preserve selected rows' relative order.
        boolean descending = action.equals("decreasePrio") || action.equals("topPrio");
        List<Download> ordered = new ArrayList<>(new LinkedHashSet<>(downloads));
        Comparator<Download> positions = Comparator.comparingInt(Download::getPosition);
        ordered.sort(descending ? positions.reversed() : positions);
        for (Download d : ordered) {
            switch (action) {
                case "increasePrio" -> d.moveUp();
                case "decreasePrio" -> d.moveDown();
                case "topPrio" -> d.moveTo(1);
                case "bottomPrio" -> d.moveTo((int) Arrays.stream(c.pi.getDownloadManager().getDownloads())
                    .filter(other -> other.isComplete() == d.isComplete()).count());
            }
        }
    }

    static Path directory(String value) {
        if (value.isBlank()) throw new ApiError(400, "Save path cannot be empty");
        try {
            Path dir = Files.createDirectories(Path.of(value.trim()).toAbsolutePath().normalize());
            if (!Files.isWritable(dir)) throw new ApiError(403, "Cannot write to directory");
            return dir;
        } catch (IOException | IllegalArgumentException e) {
            throw new ApiError(409, "Cannot create target directory");
        }
    }
}
