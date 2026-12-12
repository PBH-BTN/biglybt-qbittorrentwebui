package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.disk.DiskManagerFileInfo;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.peers.Peer;

import java.lang.ref.WeakReference;
import java.util.*;

/** Resolve only items the WebUI would expose. Never translate an empty selection to "all". */
record HostMenuSelection(String scope, String hashes, String indexes, String peers,
                         List<Download> downloads, List<DiskManagerFileInfo> files, List<Peer> connections) {
    private static List<String> split(String value) {
        if (value.isEmpty()) return List.of();
        if (value.length() > 65536) throw new ApiError(413, "Selection is too large");
        String[] items = value.split("\\|", -1);
        if (items.length > 1024 || Arrays.asList(items).contains("") ||
                new HashSet<>(Arrays.asList(items)).size() != items.length)
            throw new ApiError(400, "Invalid selection");
        return List.of(items);
    }

    static HostMenuSelection resolve(Context c, Request r) {
        String scope = r.require("scope");
        String hashes = r.get("hashes").toLowerCase(Locale.ROOT);
        String indexes = r.get("indexes"), peers = r.get("peers");
        List<String> ids = split(hashes);
        if (!Set.of("main", "download", "file", "peer").contains(scope)
                || scope.equals("main") != ids.isEmpty()
                || scope.equals("file") != !indexes.isEmpty()
                || scope.equals("peer") != !peers.isEmpty()
                || (!scope.equals("download") && ids.size() > 1))
            throw new ApiError(400, "Invalid menu selection");

        List<Download> downloads = new ArrayList<>();
        for (String hash : ids) {
            if (!hash.matches("[0-9a-f]{40}")) throw new ApiError(400, "Invalid torrent hash");
            downloads.add(Helpers.find(c, hash));
        }
        List<DiskManagerFileInfo> files = new ArrayList<>();
        if (scope.equals("file")) {
            var d = downloads.get(0);
            if (!TorrentView.metadata(d)) throw new ApiError(409, "Torrent metadata unavailable");
            var all = d.getDiskManagerFileInfo();
            for (String value : split(indexes)) {
                if (!value.matches("0|[1-9][0-9]{0,8}")) throw new ApiError(400, "Invalid file index");
                int i = Integer.parseInt(value);
                if (i >= all.length || all[i].getIndex() != i) throw new ApiError(404, "File not found");
                files.add(all[i]);
            }
        }
        List<Peer> connections = new ArrayList<>();
        if (scope.equals("peer")) {
            var manager = downloads.get(0).getPeerManager();
            if (manager == null) throw new ApiError(409, "Peer manager unavailable");
            Map<String, Peer> byId = new HashMap<>();
            Set<String> ambiguous = new HashSet<>();
            for (Peer peer : manager.getPeers()) {
                String ip = peer.getIp();
                if (peer.isMyPeer() || ip == null || ip.isEmpty()) continue;
                // Match PeerView.snapshot exactly, including I2P destinations and IPv6 brackets.
                String key = ip.endsWith(".i2p") ? ip : (ip.contains(":") ? "[" + ip + "]" : ip) + ":" + peer.getPort();
                if (byId.put(key, peer) != null) ambiguous.add(key);
            }
            for (String key : split(peers)) {
                if (!byId.containsKey(key)) throw new ApiError(404, "Peer not found");
                if (ambiguous.contains(key)) throw new ApiError(409, "Ambiguous peer selection");
                connections.add(byId.get(key));
            }
        }
        return new HostMenuSelection(scope, hashes, indexes, peers, downloads, files, connections);
    }

    /**
     * PIF caches peer and download wrappers but may rebuild file wrappers. A file is
     * identified by the same live download, its index and its current linked path.
     */
    static final class Stamp {
        private final List<String> args;
        private final List<WeakReference<Object>> live = new ArrayList<>();
        private final List<String> fileNames;

        Stamp(HostMenuSelection s) {
            args = List.of(s.scope, s.hashes, s.indexes, s.peers);
            s.downloads.forEach(d -> live.add(new WeakReference<>(d)));
            s.connections.forEach(p -> live.add(new WeakReference<>(p)));
            fileNames = s.files.stream().map(f -> f.getFile(true).getAbsolutePath()).toList();
        }

        boolean matches(Request r) {
            return args.equals(List.of(r.get("scope"), r.get("hashes").toLowerCase(Locale.ROOT),
                    r.get("indexes"), r.get("peers")));
        }

        boolean current(HostMenuSelection s) {
            int index = 0;
            for (Download d : s.downloads)
                if (d.isRemoved() || d != live.get(index++).get()) return false;
            for (Peer p : s.connections) if (p != live.get(index++).get()) return false;
            for (int i = 0; i < s.files.size(); i++)
                if (!fileNames.get(i).equals(s.files.get(i).getFile(true).getAbsolutePath())) return false;
            return true;
        }
    }
}
