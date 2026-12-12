package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.disk.DiskManagerFileInfo;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.download.DownloadManager;
import com.biglybt.pif.torrent.*;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.ghostchu.biglybtplug.qbtwebui.Helpers.*;

/** The confirmation dialog submits the hash from parseMetadata, not the uploaded bytes. */
final class Metadata implements AutoCloseable {
    private static final String MIME = "application/x-bittorrent";
    private static final Pattern MAGNET_HASH = Pattern.compile(
        "(?i)(?:[?&])xt=urn:(?:btih:([a-f0-9]{40}|[a-z2-7]{32})|btmh:1220([a-f0-9]{64}))(?=&|$)");
    private static final long TTL = TimeUnit.MINUTES.toNanos(30);
    private static final int MAX_FILE = 32 * 1024 * 1024;
    private final Context c;
    private final TorrentOptions options;
    private final ExecutorService workers = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(128), job -> {
            Thread t = new Thread(job, "qBittorrent metadata");
            t.setDaemon(true);
            return t;
        });
    private record Key(String session, String source) {}
    private record Item(byte[] bytes, String id, String v1, String v2, long created) {}
    private final Map<Key, Item> cache = new LinkedHashMap<>();
    private final Map<Key, CompletableFuture<Torrent>> requests = new HashMap<>();
    private final ScheduledFuture<?> expiry;

    Metadata(Context c, TorrentOptions options) {
        this.c = c;
        this.options = options;
        expiry = c.executor.scheduleWithFixedDelay(this::prune, 1, 1, TimeUnit.MINUTES);
    }

    @Override public synchronized void close() {
        workers.shutdownNow();
        expiry.cancel(false);
        requests.clear();
        cache.clear();
    }

    Reply handle(String action, Request r) throws Exception {
        if (action.equals("export")) {
            Download d = find(c, r.require("hash"));
            String name = d.getName().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
            return Reply.bytes(encode(d.getTorrent()), MIME, (name.isEmpty() ? hash(d) : name) + ".torrent");
        }
        if (action.equals("add")) return add(r);
        if (action.equals("parseMetadata")) {
            if (r.files.isEmpty()) throw new ApiError(400, "Must specify torrent file(s)");
            List<Object> out = new ArrayList<>();
            for (var entry : r.files.entrySet()) {
                Torrent t = parse(entry.getKey(), entry.getValue());
                remember(r.session, hex(t.getHash()), t);
                out.add(describe(t));
            }
            return Reply.json(out);
        }

        String source = r.require("source").trim();
        if (source.isEmpty()) throw new ApiError(400, "Must specify URI or hash");
        Item item = lookup(r.session, source);
        if (action.equals("saveMetadata")) {
            if (item == null) {
                if (info(source).isEmpty()) throw new ApiError(404, "Unknown source");
                throw new ApiError(409, "Metadata is not yet available");
            }
            return Reply.bytes(item.bytes, MIME, item.id + ".torrent");
        }
        if (item != null) return Reply.json(describe(parse(item.id, item.bytes)));
        Map<String, String> hashes = info(source);
        if (!hashes.isEmpty()) {
            for (Download d : select(c, hashes.get("hash"))) {
                if (!d.getFlag(Download.FLAG_METADATA_DOWNLOAD) && d.getTorrent() != null) {
                    remember(r.session, source, d.getTorrent());
                    return Reply.json(describe(d.getTorrent()));
                }
            }
        }
        fetch(r.session, source, r.get("downloader"));
        return Reply.json(hashes).status(202);
    }

    private Torrent parse(String name, byte[] bytes) {
        if (bytes.length > MAX_FILE) throw new ApiError(413, "Torrent file too large");
        try {
            return c.pi.getTorrentManager().createFromBEncodedData(bytes, TorrentManager.PRESERVE_ALL);
        } catch (TorrentException | RuntimeException e) {
            throw new ApiError(415, "'" + name + "' is not a valid torrent file.");
        }
    }

    // Never export or import host-specific resume data, private plugin fields or local file paths.
    private byte[] encode(Torrent torrent) throws TorrentException, IOException {
        Map<?, ?> map = torrent.writeToMap();
        Set<String> fields = Set.of("info", "announce", "announce-list", "comment", "comment.utf-8",
            "creation date", "created by", "encoding", "nodes", "url-list", "httpseeds", "piece layers");
        Map<String, Object> clean = new HashMap<>();
        for (String field : fields) if (map.containsKey(field)) clean.put(field, map.get(field));
        return c.pi.getUtilities().getFormatters().bEncode(clean);
    }

    private static String digest(Torrent torrent, int type) {
        byte[] bytes = torrent.getFullHash(type);
        return bytes == null ? "" : hex(bytes);
    }

    private void remember(String session, String source, Torrent torrent) throws Exception {
        Item item = new Item(encode(torrent), hex(torrent.getHash()), digest(torrent, 1), digest(torrent, 3), System.nanoTime());
        synchronized (this) {
            if (workers.isShutdown()) return;
            cache.put(new Key(session, source), item);
            prune();
        }
    }

    private synchronized void prune() {
        long now = System.nanoTime();
        cache.values().removeIf(item -> now - item.created > TTL);
        long size = cache.values().stream().mapToLong(item -> item.bytes.length).sum();
        var it = cache.values().iterator();
        while (it.hasNext() && (size > 64L * 1024 * 1024 || cache.size() > 512)) {
            size -= it.next().bytes.length;
            it.remove();
        }
    }

    private synchronized Item lookup(String session, String source) {
        Item found = cache.get(new Key(session, source));
        if (found != null) return found;
        String id = info(source).get("hash");
        if (id == null) return null;
        for (var entry : cache.entrySet()) {
            if (!session.equals(entry.getKey().session)) continue;
            Item item = entry.getValue();
            if (id.equals(item.id) || id.equals(item.v1) || item.v2.startsWith(id)) return item;
        }
        return null;
    }

    private Map<String, String> info(String source) {
        String key = source.toLowerCase(Locale.ROOT);
        String v1 = "", v2 = "";
        if (key.matches("[a-f0-9]{40}|[a-z2-7]{32}")) v1 = key;
        else if (key.matches("[a-f0-9]{64}")) v2 = key;
        else if (key.startsWith("magnet:?")) {
            Matcher matcher = MAGNET_HASH.matcher(URLDecoder.decode(key, StandardCharsets.UTF_8));
            while (matcher.find()) {
                if (matcher.group(1) != null) v1 = matcher.group(1);
                if (matcher.group(2) != null) v2 = matcher.group(2);
            }
        }
        if (v1.length() == 32)
            v1 = hex(c.pi.getUtilities().getFormatters().base32Decode(v1.toUpperCase(Locale.ROOT)));
        if (v1.isEmpty() && v2.isEmpty()) return Map.of();
        return Map.of("hash", v1.isEmpty() ? v2.substring(0, 40) : v1, "infohash_v1", v1, "infohash_v2", v2);
    }

    private CompletableFuture<Torrent> fetch(String session, String source, String downloader) {
        String referer = downloader.isBlank() ? "" : c.extras.referer(downloader);
        return request(session, source, referer);
    }

    private synchronized CompletableFuture<Torrent> request(String session, String source, String referer) {
        Key key = new Key(session, source);
        CompletableFuture<Torrent> current = requests.get(key);
        if (current != null) {
            if (current.isCompletedExceptionally()) {
                requests.remove(key);
                throw new ApiError(415, "Unable to fetch torrent metadata");
            }
            return current;
        }
        String uri = source;
        if (!source.matches("(?i)^(?:https?|ftp)://.+$")) {
            Map<String, String> ids = info(source);
            if (ids.isEmpty()) throw new ApiError(400, "Unable to parse URI or hash");
            if (!source.regionMatches(true, 0, "magnet:", 0, 7)) {
                uri = "magnet:?xt=urn:" + (ids.get("infohash_v1").isEmpty()
                    ? "btmh:1220" + ids.get("infohash_v2") : "btih:" + ids.get("infohash_v1"));
            }
        }
        CompletableFuture<Torrent> future = new CompletableFuture<>();
        requests.put(key, future);
        String url = uri;
        try {
            workers.execute(() -> {
                try {
                    TorrentDownloader dl = c.pi.getTorrentManager().getURLDownloader(new URL(url));
                    if (url.matches("(?i)https?://.*")) {
                        if (!referer.isBlank()) dl.setRequestProperty("URL_Referer", referer);
                        String cookie = c.cookiesFor(url);
                        if (!cookie.isBlank()) dl.setRequestProperty("URL_Cookie", cookie);
                    }
                    dl.setRequestProperty("URL_Connect_Timeout", 15_000);
                    dl.setRequestProperty("URL_Read_Timeout", 120_000);
                    Torrent t = dl.download();
                    remember(session, source, t);
                    synchronized (this) { requests.remove(key, future); }
                    if (!workers.isShutdown()) future.complete(t);
                } catch (Exception e) {
                    future.completeExceptionally(e);
                    if (!workers.isShutdown()) c.executor.schedule(() -> {
                        synchronized (this) { requests.remove(key, future); }
                    }, 30, TimeUnit.SECONDS);
                }
            });
        } catch (RejectedExecutionException e) {
            requests.remove(key);
            throw new ApiError(503, "Metadata download queue is full");
        }
        return future;
    }

    private Reply add(Request r) throws Exception {
        List<String> sources = r.get("urls").lines().map(String::trim).filter(s -> !s.isEmpty()).toList();
        int[] priorities = Arrays.stream(r.get("filePriorities").split(",")).filter(s -> !s.isBlank())
            .mapToInt(Torrents::priority).toArray();
        if (priorities.length > 0 && (sources.size() != 1 || !r.files.isEmpty()))
            throw new ApiError(400, "filePriorities requires a single torrent with cached metadata");
        if (!r.get("ssl_certificate").isBlank() || !r.get("ssl_private_key").isBlank() || !r.get("ssl_dh_params").isBlank())
            throw new ApiError(501, "SSL torrents unavailable");
        List<String> added = new ArrayList<>();
        int pending = 0, failed = 0;
        for (String source : sources) {
            Item item = lookup(r.session, source);
            if (item != null) {
                if (install(parse(item.id, item.bytes), r, priorities)) added.add(item.id);
                else failed++;
            } else {
                if (priorities.length > 0) throw new ApiError(400, "Metadata has not been fetched");
                Request p = new Request(r.session, Map.copyOf(r.params), Map.of());
                try {
                    fetch(r.session, source, r.get("downloader")).thenAccept(t -> {
                        try {
                            if (!workers.isShutdown()) install(parse("torrent", encode(t)), p, priorities);
                        } catch (Exception e) { throw new CompletionException(e); }
                    }).exceptionally(e -> {
                        c.log("Asynchronous torrent addition failed: " + e.getClass().getSimpleName());
                        return null;
                    });
                    pending++;
                } catch (ApiError e) {
                    if (!r.get("downloader").isBlank()) throw e;
                    failed++;
                }
            }
        }
        for (var file : r.files.entrySet()) {
            Torrent t = parse(file.getKey(), file.getValue());
            if (install(t, r, priorities)) added.add(hex(t.getHash()));
            else failed++;
        }
        if (added.isEmpty() && pending == 0) throw new ApiError(409, "Conflict");
        return Reply.json(Map.of("success_count", added.size(), "pending_count", pending, "failure_count", failed,
            "added_torrent_ids", added)).status(pending > 0 ? 202 : 200);
    }

    private final Object installLock = new Object();

    private boolean install(Torrent torrent, Request r, int[] priorities) throws Exception {
        if (priorities.length != 0 && priorities.length != torrent.getFiles().length)
            throw new ApiError(400, "Length of filePriorities must equal number of files in torrent");
        DownloadManager dm = c.pi.getDownloadManager();
        JsonObject prefs = c.prefs();
        TorrentOptions.Location location = options.location(r, prefs);
        Path dir = Torrents.directory(location.current());
        String layout = r.get("contentLayout", TorrentOptions.string(prefs, "torrent_content_layout", "Original"));
        if (!r.params.containsKey("contentLayout") && r.params.containsKey("root_folder"))
            layout = r.bool("root_folder", true) ? "Subfolder" : "NoSubfolder";
        if (priorities.length == 0) priorities = priorities(torrent, prefs);
        if (layout.equals("Subfolder") && torrent.isSimpleTorrent()) {
            Path child = dir.resolve(torrent.getName()).normalize();
            if (!dir.equals(child.getParent())) throw new ApiError(400, "Invalid torrent name");
            dir = Files.createDirectories(child);
        }
        Download d;
        synchronized (installLock) {
            if (workers.isShutdown()) return false;
            Download existing = dm.getDownload(torrent);
            if (existing != null) {
                if (torrent.isPrivate() || existing.getTorrent().isPrivate()
                        || !TorrentOptions.bool(prefs, "merge_trackers", false)) return false;
                String urls = TorrentConnections.groups(torrent).stream()
                    .map(group -> String.join("\n", group)).collect(Collectors.joining("\n\n"));
                return TorrentConnections.merge(existing, urls);
            }
            // Use an explicit private torrent file so PIF never overwrites another torrent with the same name.
            Path file = Files.createTempFile(Files.createDirectories(c.dir.resolve("torrents")), hex(torrent.getHash()), ".torrent");
            boolean retained = false;
            try {
                Files.write(file, encode(torrent));
                if (r.bool("seedMode", r.bool("skip_checking", false))) torrent.setComplete(dir.toFile());
                d = dm.addDownloadStopped(torrent, file.toFile(), dir.toFile());
                retained = file.equals(Path.of(d.getTorrentFileName()).toAbsolutePath().normalize());
            } finally {
                if (!retained) Files.deleteIfExists(file);
            }
        }

        if (!torrent.isPrivate() && TorrentOptions.bool(prefs, "add_trackers_enabled", false)) {
            try { TorrentConnections.merge(d, TorrentOptions.string(prefs, "add_trackers", "")); }
            catch (Exception e) { c.log("Additional trackers could not be applied: " + e.getMessage()); }
        }
        String rename = r.get("rename").trim();
        if (!rename.isEmpty()) Torrents.rename(c, d, rename);
        if (r.params.containsKey("upLimit")) d.setUploadRateLimitBytesPerSecond(Torrents.limit(r.number("upLimit", 0)));
        if (r.params.containsKey("dlLimit")) d.setDownloadRateLimitBytesPerSecond(Torrents.limit(r.number("dlLimit", 0)));
        c.views.organize(d, r.params.get("category"), r.params.get("tags"));
        if (priorities.length != 0) {
            DiskManagerFileInfo[] files = d.getDiskManagerFileInfo();
            for (int i = 0; i < priorities.length; i++) Torrents.setPriority(files[i], priorities[i]);
        }
        if (layout.equals("NoSubfolder") && !torrent.isSimpleTorrent()) TorrentFiles.flatten(d);
        options.initialize(d, r, location);
        if (r.bool("addToTopOfQueue", TorrentOptions.bool(prefs, "add_to_top_of_queue", false))) d.moveTo(1);
        String condition = r.get("stopCondition", TorrentOptions.string(prefs, "torrent_stop_condition", "None"));
        boolean stopped = r.bool("stopped", r.bool("paused", TorrentOptions.bool(prefs, "add_stopped_enabled", false)));
        if (!stopped && !"MetadataReceived".equals(condition)) {
            if (condition.equals("FilesChecked")) d.recheckData();
            else Torrents.start(d, r.bool("forced", false));
        }
        return true;
    }

    private static String name(Torrent t, TorrentFile file) {
        return (t.isSimpleTorrent() ? "" : t.getName() + "/") + file.getName().replace('\\', '/');
    }

    private static int[] priorities(Torrent t, JsonObject prefs) {
        if (!TorrentOptions.bool(prefs, "excluded_file_names_enabled", false)) return new int[0];
        List<PathMatcher> patterns = new ArrayList<>();
        for (String glob : TorrentOptions.string(prefs, "excluded_file_names", "").lines().toList()) {
            if (glob.isBlank()) continue;
            try { patterns.add(FileSystems.getDefault().getPathMatcher("glob:" + glob.strip())); }
            catch (IllegalArgumentException ignored) { /* ignore malformed patterns */ }
        }
        if (patterns.isEmpty()) return new int[0];
        TorrentFile[] files = t.getFiles();
        int[] values = new int[files.length];
        Arrays.fill(values, 1);
        for (int i = 0; i < files.length; i++) {
            for (Path part : Path.of(name(t, files[i]))) {
                if (patterns.stream().anyMatch(p -> p.matches(part))) {
                    values[i] = 0;
                    break;
                }
            }
        }
        return values;
    }

    private Map<String, Object> describe(Torrent t) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hash", hex(t.getHash()));
        out.put("infohash_v1", digest(t, 1));
        out.put("infohash_v2", digest(t, 3));
        List<Object> files = new ArrayList<>();
        int[] values = priorities(t, c.prefs());
        for (TorrentFile f : t.getFiles()) {
            String path = name(t, f);
            files.add(values.length == 0 ? Map.of("length", f.getSize(), "path", path)
                : Map.of("length", f.getSize(), "path", path, "priority", values[files.size()]));
        }
        out.put("info", Map.of("name", t.getName(), "files", files, "length", t.getSize(),
            "piece_length", t.getPieceSize(), "pieces_num", t.getPieceCount(), "private", t.isPrivate()));
        List<Object> trackers = new ArrayList<>();
        int tier = 0;
        for (List<String> group : TorrentConnections.groups(t)) {
            for (String url : group) trackers.add(Map.of("url", url, "tier", tier));
            tier++;
        }
        out.put("trackers", trackers);
        out.put("webseeds", TorrentConnections.seeds(t));
        out.put("created_by", Objects.toString(t.getCreatedBy(), ""));
        out.put("creation_date", t.getCreationDate());
        out.put("comment", Objects.toString(t.getComment(), ""));
        return out;
    }
}
