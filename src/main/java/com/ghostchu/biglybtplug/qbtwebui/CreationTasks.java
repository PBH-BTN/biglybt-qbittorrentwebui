package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.torrent.*;
import com.ghostchu.biglybtplug.qbtwebui.internal.CreationBackend; //TODO: Internal usage

import java.io.*;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

final class CreationTasks {
    private final Context c;
    private final Map<String, Task> tasks = new LinkedHashMap<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "qBittorrent torrent creator");
        t.setDaemon(true);
        return t;
    });

    CreationTasks(Context c) { this.c = c; }

    private static List<String> urls(String encoded) {
        if (encoded.isEmpty()) return List.of();
        return Arrays.stream(encoded.split("\\|", -1))
            .map(s -> URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8).trim()).toList();
    }

    private static long now() { return Instant.now().getEpochSecond(); }

    synchronized Reply handle(String action, Request r) throws Exception {
        String id = r.get("taskID");
        if (action.equals("addTask")) {
            if (tasks.size() >= 256) {
                var done = tasks.values().stream().filter(t -> t.finished != 0).findFirst()
                    .orElseThrow(() -> new ApiError(409, "Too many active tasks"));
                tasks.remove(done.id);
                done.cancel();
            }
            var task = new Task(r);
            tasks.put(task.id, task);
            task.future = worker.submit(task);
            return Reply.json(Map.of("taskID", task.id));
        }
        if (action.equals("status") && id.isEmpty())
            return Reply.json(tasks.values().stream().map(Task::info).toList());
        r.require("taskID");
        Task task = tasks.get(id);
        if (task == null) throw new ApiError(404, "Task not found");
        return switch (action) {
            case "status" -> Reply.json(List.of(task.info()));
            case "deleteTask" -> {
                tasks.remove(id);
                task.cancel();
                yield Reply.ok();
            }
            case "torrentFile" -> {
                if (task.finished == 0) throw new ApiError(409, "Torrent creation is still unfinished.");
                if (task.error != null) throw new ApiError(409, "Torrent creation failed.");
                yield Reply.bytes(Files.readAllBytes(task.result()), "application/x-bittorrent", task.source.getFileName() + ".torrent");
            }
            default -> throw new ApiError(404, "Endpoint does not exist");
        };
    }

    synchronized void close() {
        tasks.values().forEach(Task::cancel);
        tasks.clear();
        worker.shutdownNow();
    }

    private final class Task implements Runnable {
        final String id = UUID.randomUUID().toString();
        final long added = now();
        final Path source;
        final String destination, format, comment, origin;
        final boolean ignoreDotfiles, privateTorrent, seed;
        final List<String> trackers, webSeeds;
        volatile long started, finished;
        volatile int progress, pieceSize;
        volatile String error;
        volatile boolean cancelled;
        volatile Runnable cancelHash;
        Future<?> future;

        Task(Request r) {
            if (r.require("sourcePath").isBlank()) throw new ApiError(400, "Source path required");
            source = Path.of(r.get("sourcePath")).toAbsolutePath().normalize();
            destination = r.get("torrentFilePath");
            comment = r.get("comment");
            origin = r.get("source");
            format = switch (r.get("format").toLowerCase(Locale.ROOT)) {
                case "v1" -> "v1";
                case "v2" -> "v2";
                default -> "hybrid";
            };
            pieceSize = r.integer("pieceSize", 0);
            ignoreDotfiles = r.bool("ignoreDotfiles", true);
            privateTorrent = r.bool("private", false);
            seed = r.bool("startSeeding", destination.isEmpty());
            trackers = urls(r.get("trackers"));
            webSeeds = urls(r.get("urlSeeds")).stream().filter(s -> !s.isEmpty()).toList();
        }

        Path result() { return c.dir.resolve("creator-" + id + ".torrent"); }

        Map<String, Object> info() {
            var data = new LinkedHashMap<String, Object>();
            data.put("taskID", id);
            data.put("sourcePath", source.toString());
            data.put("pieceSize", pieceSize);
            data.put("ignoreDotfiles", ignoreDotfiles);
            data.put("private", privateTorrent);
            data.put("format", format);
            data.put("timeAdded", added);
            if (!destination.isEmpty()) data.put("torrentFilePath", destination);
            if (!comment.isEmpty()) data.put("comment", comment);
            if (!origin.isEmpty()) data.put("source", origin);
            if (!trackers.isEmpty()) data.put("trackers", trackers);
            if (!webSeeds.isEmpty()) data.put("urlSeeds", webSeeds);
            if (started > 0) data.put("timeStarted", started);
            if (finished > 0) {
                data.put("timeFinished", finished);
                data.put("status", error == null ? "Finished" : "Failed");
                if (error != null) data.put("errorMessage", error);
            } else {
                data.put("status", started == 0 ? "Queued" : "Running");
                if (started > 0) data.put("progress", progress);
            }
            return data;
        }

        void cancel() {
            cancelled = true;
            if (future != null) future.cancel(true);
            Runnable cancel = cancelHash;
            if (cancel != null) cancel.run();
            cleanup(result());
        }

        private void cleanup(Path file) {
            if (file == null) return;
            try { Files.deleteIfExists(file); }
            catch (IOException e) { c.log("Failed to remove creator temporary file: " + e.getMessage()); }
        }

        private void setCancel(Runnable callback) {
            cancelHash = callback;
            if (cancelled) {
                callback.run();
                throw new CancellationException();
            }
        }

        private Map<?, ?> pifHash(URL tracker) throws Exception {
            var completion = new CompletableFuture<Torrent>();
            TorrentCreator creator = c.pi.getTorrentManager().createFromDataFileEx(source.toFile(), tracker, false);
            creator.addListener(new TorrentCreatorListener() {
                public void reportPercentageDone(int percent) { progress = percent; }
                public void reportActivity(String text) {}
                public void complete(Torrent t) { completion.complete(t); }
                public void failed(TorrentException e) { completion.completeExceptionally(e); }
            });
            setCancel(creator::cancel);
            creator.start();
            return completion.get().writeToMap();
        }

        /** Use a virtual layout only when filtering is required. Avoid following symlinks. */
        private Path layout() throws IOException {
            if (Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) return null;
            List<Map<String, Object>> files = new ArrayList<>();
            boolean[] filtered = {false};
            Files.walkFileTree(source, new SimpleFileVisitor<>() {
                private boolean omit(Path p) {
                    if (cancelled) throw new CancellationException();
                    boolean hidden = ignoreDotfiles && !source.equals(p) && p.getFileName().toString().startsWith(".");
                    filtered[0] |= hidden;
                    return hidden;
                }

                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    return omit(dir) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (!attrs.isRegularFile() || omit(file)) filtered[0] = true;
                    else {
                        List<String> path = new ArrayList<>();
                        source.getParent().relativize(file).forEach(p -> path.add(p.toString()));
                        files.add(Map.of("logical_path", path, "target", file.toString()));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
            if (files.isEmpty()) throw new IOException("No files to include");
            if (!filtered[0]) return null;
            var data = c.pi.getUtilities().getFormatters().bEncode(Map.of("file_map", files));
            Path file = Files.createTempFile(c.dir, "creator-layout-", ".dat");
            try { return Files.write(file, data); }
            catch (IOException e) { cleanup(file); throw e; }
        }

        @SuppressWarnings("unchecked")
        private byte[] build(Path layout) throws Exception {
            String first = trackers.stream().filter(s -> !s.isEmpty()).findFirst().orElse("dht://");
            URL tracker = new URL(first);
            Map<?, ?> raw;
            if (format.equals("v1") && pieceSize == 0 && layout == null) raw = pifHash(tracker);
            else raw = CreationBackend.hash((layout == null ? source : layout).toFile(), tracker, format, //TODO: Internal usage
                pieceSize, layout != null, n -> progress = n, this::setCancel);

            var data = new HashMap<String, Object>();
            for (String k : List.of("info", "creation date", "created by", "encoding", "piece layers"))
                if (raw.containsKey(k)) data.put(k, raw.get(k));
            var info = (Map<String, Object>) data.get("info");
            pieceSize = ((Number) info.get("piece length")).intValue();
            if (privateTorrent) info.put("private", 1L);
            if (!origin.isEmpty()) info.put("source", origin);
            if (!comment.isEmpty()) data.put("comment", comment);
            if (!webSeeds.isEmpty()) data.put("url-list", webSeeds);
            var tiers = new ArrayList<List<String>>();
            var tier = new ArrayList<String>();
            for (String url : trackers) {
                if (!url.isEmpty()) tier.add(url);
                else if (!tier.isEmpty()) { tiers.add(tier); tier = new ArrayList<>(); }
            }
            if (!tier.isEmpty()) tiers.add(tier);
            if (!tiers.isEmpty()) {
                data.put("announce", first);
                if (tiers.size() > 1 || tiers.get(0).size() > 1) data.put("announce-list", tiers);
            }
            return c.pi.getUtilities().getFormatters().bEncode(data);
        }

        @Override public void run() {
            started = now();
            Path descriptor = null;
            try {
                if (source.getParent() == null || !Files.isReadable(source)) throw new IOException("Invalid source path");
                if (pieceSize != 0 && (pieceSize < 16384 || pieceSize > 128 * 1024 * 1024 || Integer.bitCount(pieceSize) != 1))
                    throw new IOException("Invalid piece size");
                Files.createDirectories(c.dir);
                descriptor = layout();
                byte[] bytes = build(descriptor);
                cancelHash = null;
                if (cancelled) return;
                Files.write(result(), bytes, StandardOpenOption.CREATE_NEW);
                if (!destination.isEmpty()) {
                    Path output = Path.of(destination);
                    if (Files.isDirectory(output)) output = output.resolve(source.getFileName() + ".torrent");
                    if (!output.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".torrent"))
                        throw new IOException("Output filename must end in .torrent");
                    Files.copy(result(), output);
                }
                if (seed && !cancelled) {
                    var args = Map.of("savepath", source.getParent().toString(), "skip_checking", "true", "stopped", "false",
                        "contentLayout", "Original", "autoTMM", "false", "useDownloadPath", "false");
                    Reply reply = c.torrents.handle("torrents/add", new Request("torrentcreator", args,
                        Map.of(source.getFileName() + ".torrent", bytes)));
                    if (reply.code >= 400) throw new IOException("Failed to start seeding.");
                }
            } catch (Exception e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                error = Objects.toString(cause.getMessage(), cause.getClass().getSimpleName());
            } finally {
                cleanup(descriptor);
                if (cancelled || error != null) cleanup(result());
                cancelHash = null;
                finished = now();
            }
        }
    }
}
