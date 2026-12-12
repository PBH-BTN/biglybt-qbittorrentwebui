package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.download.*;
import com.google.gson.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

import static com.ghostchu.biglybtplug.qbtwebui.Extras.*;
import static com.ghostchu.biglybtplug.qbtwebui.Helpers.*;

/**
 * Global PIF events include tasks added from BiglyBT itself. Serialize file operations on
 * one private worker so tracker updates, watch scans and backup moves never block PIF callbacks.
 */
final class DownloadPrefs implements DownloadManagerListener, DownloadCompletionListener, AutoCloseable {
    private static final String REGISTRY = "download-files.json";
    private static final String TRACKERS = "tracker-list.json";
    private static final int SIZE_LIMIT = 32 * 1024 * 1024;
    private static final Set<String> OPTIONS = Set.of(
        "scan_dirs", "auto_delete_mode", "torrent_files_backup_enabled", "torrent_files_backup_dir",
        "torrent_files_finished_backup_dir_enabled", "torrent_files_finished_backup_dir",
        "remove_torrent_file_backup", "add_trackers_from_url_enabled", "add_trackers_url");

    private record Stamp(long size, long modified, String key) {}
    private record Backup(String path, Stamp stamp, String checksum) {}
    private record Trackers(String url, String list, long nextCheck) {}
    private final Context c;
    private final DownloadManager manager;
    private final Map<String, Backup> backups = new HashMap<>();
    private final Map<String, Stamp> imported = new HashMap<>();
    private final Map<String, Stamp> observed = new HashMap<>();
    private final Map<String, Long> retry = new HashMap<>();
    private final Map<String, Long> watchedSince = new HashMap<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "qBittorrent watched folders");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean closed;
    private volatile long watchConfigured = System.currentTimeMillis();
    private volatile Trackers trackers;
    private volatile Future<?> fetch;

    DownloadPrefs(Context c) {
        this.c = c;
        manager = c.pi.getDownloadManager();
        JsonObject saved = read(c, REGISTRY);
        if (saved.has("backups")) saved.getAsJsonObject("backups").entrySet().forEach(e ->
            backups.put(e.getKey(), GSON.fromJson(e.getValue(), Backup.class)));
        if (saved.has("imported")) saved.getAsJsonObject("imported").entrySet().forEach(e ->
            imported.put(e.getKey(), GSON.fromJson(e.getValue(), Stamp.class)));
        var list = read(c, TRACKERS);
        trackers = list.has("url") ? GSON.fromJson(list, Trackers.class) : new Trackers("", "", 0);
        manager.addListener(this, false);
        manager.getGlobalDownloadEventNotifier().addCompletionListener(this);
        worker.scheduleWithFixedDelay(this::tick, 1, 2, TimeUnit.SECONDS);
    }

    static Set<String> keys() { return OPTIONS; }

    String trackerList() {
        Trackers current = trackers;
        return c.settings.flag("add_trackers_from_url_enabled")
            && current.url.equals(c.settings.string("add_trackers_url").strip()) ? current.list : "";
    }

    private static Path absolute(String path) {
        try {
            if (Path.of(path).isAbsolute()) return Path.of(path).normalize();
        } catch (InvalidPathException ignored) {}
        throw new ApiError(400, "Expected an absolute directory path");
    }

    private static Map<Path, String> folders(JsonObject prefs) {
        if (!prefs.has("scan_dirs")) return Map.of();
        if (!prefs.get("scan_dirs").isJsonObject()) throw new ApiError(400, "scan_dirs must be an object");
        Map<Path, String> out = new LinkedHashMap<>();
        for (var entry : prefs.getAsJsonObject("scan_dirs").entrySet()) {
            Path watch = absolute(entry.getKey());
            if (!entry.getValue().isJsonPrimitive()) throw new ApiError(400, "Invalid watch folder destination");
            String value = entry.getValue().getAsString();
            String destination = switch (value) {
                case "0" -> watch.toString();
                case "1" -> "";
                default -> absolute(value).toString();
            };
            out.put(watch, destination);
        }
        return out;
    }

    void apply(JsonObject next, JsonObject changed) throws Exception {
        if (changed.keySet().stream().noneMatch(OPTIONS::contains)) return;
        double mode = next.get("auto_delete_mode").getAsDouble();
        if (mode != 0 && mode != 1 && mode != 2) throw new ApiError(400, "Invalid auto_delete_mode");
        var dirs = folders(next);
        for (Path folder : dirs.keySet()) {
            if (folder.startsWith(c.dir) || (Files.exists(folder) && !Files.isDirectory(folder)))
                throw new ApiError(400, "Invalid watched folder");
        }
        for (String key : List.of("torrent_files_backup_dir", "torrent_files_finished_backup_dir")) {
            String path = value(next, key, "");
            boolean enabled = flag(next, key.equals("torrent_files_backup_dir")
                ? "torrent_files_backup_enabled" : "torrent_files_finished_backup_dir_enabled", false);
            if (path.isBlank() && !enabled) continue;
            Path folder = absolute(path);
            if (enabled && (dirs.containsKey(folder) || folder.startsWith(c.dir)))
                throw new ApiError(409, "Use a separate torrent backup directory");
            if (enabled && Files.exists(folder) && !Files.isDirectory(folder))
                throw new ApiError(400, "Invalid backup directory");
        }
        String trackerSource = trackerUrl(next);
        if (!trackerSource.isEmpty()) http(trackerSource);
        if (changed.has("scan_dirs")) watchConfigured = System.currentTimeMillis();
        // Settings commits the new snapshot after validation. The periodic worker observes the commit.
    }

    private void persist() {
        try { save(c, REGISTRY, Map.of("backups", backups, "imported", imported)); }
        catch (IOException e) { c.log("Cannot save torrent backup registry: " + e.getMessage()); }
    }

    private void tick() {
        if (closed) return;
        try {
            JsonObject prefs = c.prefs();
            refreshTrackers(prefs);
            scan(prefs);
        } catch (Exception e) { c.log("Watch folder update failed: " + e.getMessage()); }
    }

    private static String trackerUrl(JsonObject prefs) {
        return flag(prefs, "add_trackers_from_url_enabled", false) ? value(prefs, "add_trackers_url", "").strip() : "";
    }

    private void refreshTrackers(JsonObject prefs) throws IOException {
        String url = trackerUrl(prefs);
        if (!url.equals(trackers.url)) {
            if (fetch != null) fetch.cancel(true);
            trackers = new Trackers(url, "", 0);
            save(c, TRACKERS, trackers);
        }
        if (url.isEmpty() || System.currentTimeMillis() < trackers.nextCheck || (fetch != null && !fetch.isDone())) return;
        fetch = c.executor.submit(() -> {
            try {
                var conn = (HttpURLConnection) http(url).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                String text;
                try (InputStream in = conn.getInputStream()) {
                    byte[] data = in.readNBytes(2 * 1024 * 1024 + 1);
                    if (data.length > 2 * 1024 * 1024) throw new IOException("Tracker list too large");
                    text = new String(data, StandardCharsets.UTF_8).replace("\uFEFF", "");
                } finally { conn.disconnect(); }
                enqueue(() -> {
                    if (closed || !trackers.url.equals(url)) return;
                    trackers = new Trackers(url, text, System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1));
                    try { save(c, TRACKERS, trackers); }
                    catch (IOException e) { c.log("Cannot cache tracker list"); }
                });
            } catch (Exception e) {
                enqueue(() -> {
                    if (!trackers.url.equals(url)) return;
                    trackers = new Trackers(url, trackers.list, System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10));
                    c.log("Cannot download tracker list: " + e.getClass().getSimpleName());
                });
            }
        });
    }

    private void enqueue(Runnable work) {
        if (closed) return;
        try { worker.execute(work); }
        catch (RejectedExecutionException e) { if (!closed) throw e; }
    }

    @Override public void downloadAdded(Download download) {
        if (closed || download.getFlag(Download.FLAG_METADATA_DOWNLOAD)) return;
        // Let initialization and local tracker additions finish before reading metadata.
        try { worker.schedule(() -> process(download, true), 350, TimeUnit.MILLISECONDS); }
        catch (RejectedExecutionException e) { if (!closed) throw e; }
    }

    @Override public void onCompletion(Download download) {
        enqueue(() -> process(download, false));
    }

    private void process(Download d, boolean added) {
        if (closed || d.isRemoved() || !d.isPersistent() || d.getTorrent() == null ||
                d.getFlag(Download.FLAG_METADATA_DOWNLOAD)) return;
        JsonObject prefs = c.prefs();
        if (added && !d.getTorrent().isPrivate() && !trackerUrl(prefs).isEmpty()) {
            try {
                Trackers cache = trackers;
                if (cache.url.equals(trackerUrl(prefs))) {
                    StringJoiner valid = new StringJoiner("\n");
                    for (String line : cache.list.lines().toList()) {
                        String s = line.strip();
                        if (s.isEmpty()) valid.add("");
                        else if (s.matches("(?i)(?:https?|udp|wss?)://\\S+")) {
                            try { if (new URI(s).getHost() != null) valid.add(s); }
                            catch (URISyntaxException ignored) {}
                        }
                    }
                    if (!valid.toString().isBlank()) TorrentConnections.merge(d, valid.toString());
                }
            } catch (Exception e) { c.log("Could not apply URL trackers: " + e.getClass().getSimpleName()); }
        }
        boolean finished = !added || d.isComplete();
        String directory;
        if (finished && flag(prefs, "torrent_files_finished_backup_dir_enabled", false))
            directory = value(prefs, "torrent_files_finished_backup_dir", "");
        else if (added && flag(prefs, "torrent_files_backup_enabled", false))
            directory = value(prefs, "torrent_files_backup_dir", "");
        else return;
        if (directory.isBlank()) return;
        try { backup(d, absolute(directory)); }
        catch (Exception e) { c.log("Could not back up torrent: " + e.getMessage()); }
    }

    private static Stamp stat(Path file) throws IOException {
        var attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile()) throw new IOException("Expected regular file");
        return new Stamp(attrs.size(), attrs.lastModifiedTime().toMillis(), Objects.toString(attrs.fileKey(), ""));
    }

    private static String digest(byte[] data) throws NoSuchAlgorithmException {
        return hex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static byte[] readInput(Path file) throws IOException {
        try (InputStream stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(SIZE_LIMIT + 1);
            if (bytes.length > SIZE_LIMIT) throw new IOException("Input too large");
            return bytes;
        }
    }

    private static boolean ours(Backup saved) throws Exception {
        Path file = Path.of(saved.path);
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && file.toRealPath().equals(file)
            && file.getFileName().toString().endsWith(".torrent") && stat(file).equals(saved.stamp)
            && digest(readInput(file)).equals(saved.checksum);
    }

    private void backup(Download d, Path destination) throws Exception {
        String id = hash(d);
        Backup previous = backups.get(id);
        Path dir = Files.createDirectories(destination).toRealPath();
        if (dir.startsWith(c.dir.toRealPath())) throw new IOException("Invalid backup directory");
        boolean move = previous != null && ours(previous);
        if (move && Path.of(previous.path).getParent().equals(dir)) return;
        byte[] bytes = move ? readInput(Path.of(previous.path))
            : c.torrents.handle("torrents/export", new Request("backup", Map.of("hash", id), Map.of())).data;
        String base = d.getName().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").strip();
        if (base.isBlank()) base = id;
        if (base.length() > 150) base = base.substring(0, 150);
        for (int n = 0; n < 1000; n++) {
            if (closed || d.isRemoved()) return;
            Path path = dir.resolve(base + (n > 0 ? " (" + n + ")" : "") + ".torrent");
            try { Files.write(path, bytes, StandardOpenOption.CREATE_NEW); }
            catch (FileAlreadyExistsException e) { continue; }
            backups.put(id, new Backup(path.toString(), stat(path), digest(bytes)));
            persist();
            if (move && ours(previous)) Files.delete(Path.of(previous.path));
            return;
        }
        throw new IOException("No free backup file name");
    }

    @Override public void downloadRemoved(Download download) {
        if (closed || download.getFlag(Download.FLAG_METADATA_DOWNLOAD)) return;
        String id = hash(download);
        enqueue(() -> {
            Backup backup = backups.remove(id);
            if (backup == null) return;
            try {
                if (flag(c.prefs(), "remove_torrent_file_backup", false) && ours(backup))
                    Files.delete(Path.of(backup.path));
            } catch (Exception e) { c.log("Cannot remove backup: " + e.getMessage()); }
            persist();
        });
    }

    /** Observe a stable size and modification time on two scans before reading a file. */
    private void scan(JsonObject prefs) {
        Map<Path, String> watches = folders(prefs);
        long now = System.currentTimeMillis();
        Set<String> active = new HashSet<>();
        Set<String> seen = new HashSet<>();
        boolean allRead = true;
        boolean changed = false;
        for (var entry : watches.entrySet()) {
            if (closed) return;
            Path directory = entry.getKey();
            active.add(directory.toString());
            long since = watchedSince.computeIfAbsent(directory.toString(), ignored -> watchConfigured);
            try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
                Path real = directory.toRealPath();
                if (real.startsWith(c.dir.toRealPath())) continue;
                for (Path file : files) {
                    if (closed) return;
                    String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!name.endsWith(".torrent") && !name.endsWith(".magnet")) continue;
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                    String path = file.toString();
                    seen.add(path);
                    if (now < retry.getOrDefault(path, 0L)) continue;
                    try {
                        Stamp stamp = stat(file);
                        Stamp prior = observed.put(path, stamp);
                        if (stamp.size == 0 || stamp.size > SIZE_LIMIT || !stamp.equals(prior) || stamp.equals(imported.get(path))) continue;
                        if (backups.values().stream().anyMatch(b -> b.path.equals(path))) continue;
                        byte[] data = readInput(file);
                        if (closed || !stat(file).equals(stamp)) continue;
                        boolean accepted = submit(file, data, entry.getValue());
                        imported.put(path, stamp);
                        changed = true;
                        retry.remove(path);
                        int mode = number(prefs, "auto_delete_mode", 0);
                        // Only consume newly written inputs in explicitly enabled watched directories.
                        // Existing files, invalid input, replaced files and pending magnets are never deleted.
                        if (stamp.modified >= since && (mode == 2 || (mode == 1 && accepted))
                                && name.endsWith(".torrent") && !closed && file.toRealPath().getParent().equals(real)
                                && stat(file).equals(stamp) && Arrays.equals(data, readInput(file))) {
                            JsonObject current = c.prefs();
                            if (number(current, "auto_delete_mode", 0) == mode && folders(current).containsKey(directory)) {
                                Files.delete(file);
                                c.log("Consumed imported .torrent from watched folder: " + file.getFileName());
                            }
                        }
                    } catch (Exception e) {
                        if (retry.put(path, now + 60000) == null)
                            c.log("Watched input not imported: " + file.getFileName() + " (" + e.getMessage() + ")");
                    }
                }
            } catch (IOException | DirectoryIteratorException e) {
                allRead = false;
                if (now >= retry.getOrDefault(directory.toString(), 0L)) {
                    retry.put(directory.toString(), now + 60000);
                    c.log("Unable to read watched folder: " + directory);
                }
            }
        }
        watchedSince.keySet().retainAll(active);
        if (allRead) {
            observed.keySet().retainAll(seen);
            retry.keySet().retainAll(seen);
            changed |= imported.keySet().retainAll(seen);
        }
        if (changed) persist();
    }

    private boolean submit(Path file, byte[] data, String destination) throws Exception {
        Map<String, String> params = new HashMap<>();
        if (!destination.isEmpty()) {
            params.put("savepath", destination);
            params.put("autoTMM", "false");
        }
        boolean magnet = file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".magnet");
        if (magnet) {
            List<String> urls = new String(data, StandardCharsets.UTF_8).replace("\uFEFF", "").lines().map(String::strip)
                .filter(line -> !line.isEmpty()).toList();
            if (urls.isEmpty() || urls.stream().anyMatch(u -> !u.regionMatches(true, 0, "magnet:?", 0, 8)))
                throw new IOException("Invalid magnet file");
            params.put("urls", String.join("\n", urls));
        }
        try {
            c.torrents.handle("torrents/add", new Request("watched", params,
                magnet ? Map.of() : Map.of(file.getFileName().toString(), data)));
            return true;
        } catch (ApiError e) {
            if (e.status == 409 && !magnet) {
                var torrent = c.pi.getTorrentManager().createFromBEncodedData(data);
                if (manager.getDownload(torrent) != null) return false;
            }
            throw e;
        }
    }

    @Override public void close() {
        closed = true;
        manager.removeListener(this, false);
        manager.getGlobalDownloadEventNotifier().removeCompletionListener(this);
        worker.shutdownNow();
        if (fetch != null) fetch.cancel(true);
    }
}
