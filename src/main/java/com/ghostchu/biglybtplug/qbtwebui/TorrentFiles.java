package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.disk.DiskManagerFileInfo;
import com.biglybt.pif.download.Download;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

final class TorrentFiles {
    private TorrentFiles() {}

    static Reply handle(String action, Request r, Download d) throws Exception {
        if (action.equals("downloadFile")) return download(d, r.require("file"));
        String from = relative(r.require("oldPath"));
        String to = relative(r.require("newPath"));
        if (from.equals(to)) return Reply.ok();
        boolean folder = action.equals("renameFolder");
        Path root = root(d);
        if (folder && !d.getTorrent().isSimpleTorrent() && !to.contains("/")
                && from.equals(Path.of(d.getSavePath()).getFileName().toString())) {
            checkDestination(root, root.resolve(from), root.resolve(to));
            d.moveDataFiles(root.toFile(), to);
        } else {
            relink(d, from, to, folder);
        }
        return Reply.ok();
    }

    static void flatten(Download d) throws Exception {
        relink(d, Path.of(d.getSavePath()).getFileName().toString(), "", true);
    }

    private static Path root(Download d) {
        return Path.of(d.getSavePath()).toAbsolutePath().normalize().getParent();
    }

    private static String relative(String input) {
        String path = input.replace('\\', '/').replaceFirst("/+$", "");
        for (String part : path.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..") || part.matches(".*[:*?\"<>|\\p{Cntrl}].*"))
                throw new ApiError(409, "Invalid torrent path");
        }
        return path;
    }

    private static Path path(DiskManagerFileInfo file) {
        return file.getFile(true).toPath().toAbsolutePath().normalize();
    }

    private static Reply download(Download d, String param) throws IOException {
        DiskManagerFileInfo[] files = d.getDiskManagerFileInfo();
        DiskManagerFileInfo file = null;
        Path root = root(d);
        try {
            int index = Integer.parseInt(param);
            if (index < 0 || index >= files.length) throw new ApiError(409, "File index is out of bounds");
            file = files[index];
        } catch (NumberFormatException e) {
            String name = relative(param);
            for (DiskManagerFileInfo candidate : files) {
                if (root.resolve(name).equals(path(candidate))) {
                    file = candidate;
                    break;
                }
            }
        }
        if (file == null) throw new ApiError(409, "Invalid file path");
        Path target = path(file);
        if (file.getDownloaded() < file.getLength() || !Files.isRegularFile(target) || Files.size(target) != file.getLength())
            throw new ApiError(409, "File not fully downloaded");
        Path real = target.toRealPath();
        if (!real.startsWith(root.toRealPath())) throw new ApiError(403, "File outside download directory");
        return Reply.file(real, "application/octet-stream", target.getFileName().toString());
    }

    private record Move(int index, Path source, Path target) {}

    private static void checkDestination(Path root, Path source, Path target) throws IOException {
        if (!source.startsWith(root) || !target.startsWith(root))
            throw new ApiError(403, "Path outside download directory");
        for (Path path : List.of(source, target)) {
            Path parent = path;
            while (!parent.equals(root)) {
                if (Files.isSymbolicLink(parent))
                    throw new ApiError(403, "Symbolic links are not supported");
                parent = parent.getParent();
            }
        }
        if (!source.equals(target) && Files.exists(target, LinkOption.NOFOLLOW_LINKS))
            throw new ApiError(409, "Destination already exists");
    }

    private static void relink(Download d, String from, String to, boolean folder) throws Exception {
        Path root = root(d);
        Path old = root.resolve(from);
        Path next = root.resolve(to);
        List<Move> changes = new ArrayList<>();
        Set<Path> current = new HashSet<>();
        for (var file : d.getDiskManagerFileInfo()) {
            Path source = path(file);
            current.add(source);
            if (folder ? source.equals(old) || !source.startsWith(old) : !source.equals(old)) continue;
            Path target = folder ? next.resolve(old.relativize(source)) : next;
            checkDestination(root, source, target);
            changes.add(new Move(file.getIndex(), source, target));
        }
        if (changes.isEmpty()) throw new ApiError(409, "Path does not exist in torrent");
        for (Move move : changes) {
            if (!move.source.equals(move.target) && current.contains(move.target))
                throw new ApiError(409, "Destination belongs to another file");
        }

        // PIF setLink is only supported by the stopped download's file manager.
        boolean restart = !d.isPaused() && d.getState() != Download.ST_STOPPED && d.getState() != Download.ST_ERROR;
        boolean force = d.isForceStart();
        if (restart) d.stopDownload();
        List<Move> applied = new ArrayList<>();
        try {
            for (Move move : changes) {
                Files.createDirectories(move.target.getParent());
                d.getDiskManagerFileInfo(move.index).setLink(move.target.toFile(), true);
                if (!path(d.getDiskManagerFileInfo(move.index)).equals(move.target))
                    throw new ApiError(409, "BiglyBT could not change the file location");
                applied.add(move);
            }
        } catch (Exception e) {
            Collections.reverse(applied);
            for (Move move : applied) {
                d.getDiskManagerFileInfo(move.index).setLink(move.source.toFile(), true);
            }
            throw e;
        } finally {
            if (restart) Torrents.start(d, force);
        }
    }
}
