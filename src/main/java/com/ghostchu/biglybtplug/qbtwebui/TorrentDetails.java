package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.disk.DiskManagerFileInfo;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.download.DownloadAnnounceResult;
import com.biglybt.pif.peers.Peer;
import com.biglybt.pif.peers.Piece;
import com.biglybt.pif.torrent.Torrent;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.ghostchu.biglybtplug.qbtwebui.internal.ViewInternals; //TODO: Internal usage

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.IntStream;

final class TorrentDetails {
    private TorrentDetails() {}

    static Map<String,Integer> urls(Download d) {
        Torrent t = d.getTorrent();
        Map<String,Integer> urls = new LinkedHashMap<>();
        int tier = 0;
        for (var set : t.getAnnounceURLList().getSets()) {
            for (URL url : set.getURLs()) if (url != null && !"dht".equals(url.getProtocol())) urls.putIfAbsent(url.toString(), tier);
            tier++;
        }
        if (urls.isEmpty() && !t.isDecentralised() && t.getAnnounceURL() != null) urls.put(t.getAnnounceURL().toString(), 0);
        return urls;
    }

    private static JsonObject tracker(String url, int tier, int status, int peers, int seeds, int leechs, String msg) {
        JsonObject row = new JsonObject();
        row.addProperty("url", url);
        row.addProperty("tier", tier);
        row.addProperty("msg", msg);
        row.addProperty("status", status);
        row.addProperty("num_peers", peers);
        row.addProperty("num_downloaded", tier < 0 ? 0 : -1);
        row.addProperty("num_seeds", seeds);
        row.addProperty("num_leeches", leechs);
        return row;
    }

    static JsonArray trackers(Context c, Download d, boolean sticky) {
        JsonArray out = new JsonArray();
        if (sticky) {
            var pm = d.getPeerManager();
            Peer[] peers = pm == null ? new Peer[0] : pm.getPeers();
            String[] sources = d.getListAttribute(c.pi.getTorrentManager().getAttribute(com.biglybt.pif.torrent.TorrentAttribute.TA_PEER_SOURCES));
            boolean priv = d.getTorrent().isPrivate();
            for (String type : List.of("DHT", "PeX", "LSD")) {
                int seeds = 0, leechers = 0;
                String source = switch (type) {
                    case "LSD" -> "Plugin";
                    case "PeX" -> "PeerExchange";
                    default -> type;
                };
                for (Peer peer : peers) {
                    if (peer.getDescriptor() == null || !source.equalsIgnoreCase(peer.getDescriptor().getPeerSource())) continue;
                    if (peer.isSeed()) seeds++;
                    else leechers++;
                }
                boolean enabled = !priv && (sources == null || Arrays.stream(sources).anyMatch(source::equalsIgnoreCase));
                out.add(tracker("** [" + type + "] **", -1, enabled ? 2 : 0, 0, seeds, leechers, priv ? "This torrent is private" : ""));
            }
        }
        var announce = d.getLastAnnounceResult();
        var scrape = d.getLastScrapeResult();
        String current = announce == null ? "" : Objects.toString(announce.getURL(), "");
        for (var entry : urls(d).entrySet()) {
            String url = entry.getKey();
            boolean active = current.equals(url);
            boolean scraped = scrape != null && url.equals(Objects.toString(scrape.getURL(), ""));
            boolean ok = active && announce.getResponseType() == DownloadAnnounceResult.RT_SUCCESS;
            int seeds = scraped ? scrape.getSeedCount() : active ? announce.getSeedCount() : -1;
            int leeches = scraped ? scrape.getNonSeedCount() : active ? announce.getNonSeedCount() : -1;
            JsonObject row = tracker(url, entry.getValue(), !active ? 1 : ok ? 2 : 4,
                active ? announce.getReportedPeerCount() : -1, seeds, leeches,
                active ? Objects.toString(announce.getAdditionalInfo(), "") : "");
            row.addProperty("updating", false);
            row.addProperty("next_announce", ok ? System.currentTimeMillis() / 1000 + announce.getTimeToWait() : -1);
            row.addProperty("min_announce", -1);
            row.add("endpoints", new JsonArray());
            out.add(row);
        }
        return out;
    }

    static JsonArray webseeds(Download d) {
        JsonArray result = new JsonArray();
        Object value = d.getTorrent().getAdditionalProperty("url-list");
        if (value == null) return result;
        for (Object seed : value instanceof List<?> list ? list : List.of(value)) {
            String url = seed instanceof byte[] bytes ? new String(bytes, StandardCharsets.UTF_8) : Objects.toString(seed, "");
            if (url.isEmpty()) continue;
            JsonObject item = new JsonObject();
            item.addProperty("url", url);
            result.add(item);
        }
        return result;
    }

    private static int[] availability(Download d) {
        var pm = d.getPeerManager();
        if (d.isComplete(true)) return new int[0];
        int[] result = new int[Math.toIntExact(d.getTorrent().getPieceCount())];
        if (pm == null) return result;
        for (Peer peer : pm.getPeers()) {
            boolean[] available = peer.getAvailable();
            if (available == null) continue;
            for (int i = 0; i < Math.min(result.length, available.length); i++) if (available[i]) result[i]++;
        }
        return result;
    }

    static String relative(Download d, DiskManagerFileInfo file) {
        Path parent = Path.of(d.getSavePath()).getParent();
        Path path = file.getFile(true).toPath();
        if (parent == null || !path.startsWith(parent)) path = file.getFile(false).toPath();
        return (parent != null && path.startsWith(parent) ? parent.relativize(path) : path.getFileName())
            .toString().replace('\\', '/');
    }

    static JsonArray files(Download d, String indexes, boolean seedFlag) {
        JsonArray result = new JsonArray();
        if (!TorrentView.metadata(d)) return result;
        DiskManagerFileInfo[] files = d.getDiskManagerFileInfo();
        int[] selected;
        try {
            selected = indexes == null ? IntStream.range(0, files.length).toArray()
                : Arrays.stream(indexes.split("\\|", -1)).mapToInt(Integer::parseInt).toArray();
        } catch (NumberFormatException ex) {
            throw new ApiError(409, "Invalid file index");
        }
        int[] availability = availability(d);
        for (int index : selected) {
            if (index < 0 || index >= files.length) throw new ApiError(409, "Index " + index + " is out of bounds.");
            var file = files[index];
            JsonObject row = new JsonObject();
            row.addProperty("index", index);
            row.addProperty("name", relative(d, file));
            row.addProperty("size", file.getLength());
            double progress = file.getLength() == 0 ? 1 : Math.min(1, (double)file.getDownloaded() / file.getLength());
            row.addProperty("progress", progress);
            int priority = file.getNumericPriority();
            row.addProperty("priority", file.isSkipped() || file.isDeleted() ? 0 : priority >= 2 ? 7 : priority == 1 ? 6 : 1);
            int first = file.getFirstPieceNumber(), last = first + Math.max(0, file.getNumPieces() - 1);
            JsonArray range = new JsonArray();
            range.add(first);
            range.add(last);
            row.add("piece_range", range);
            int count = 0;
            for (int i = first; i >= 0 && i <= last && i < availability.length; i++) if (availability[i] > 0) count++;
            row.addProperty("availability", availability.length == 0 ? -1 : file.getLength() == 0 ? 1 : (double)count / (last - first + 1));
            if (seedFlag && result.size() == 0) row.addProperty("is_seed", d.isComplete(false));
            result.add(row);
        }
        return result;
    }

    static Object pieces(Download d, String action) {
        if (!TorrentView.metadata(d)) return List.of();
        if (action.equals("pieceAvailability")) return availability(d);
        if (action.equals("pieceHashes")) {
            byte[][] hashes = d.getTorrent().getPieces();
            return hashes == null ? List.of() : Arrays.stream(hashes).map(Helpers::hex).toList();
        }
        var manager = d.getPeerManager();
        int[] states = new int[Math.toIntExact(d.getTorrent().getPieceCount())];
        if (manager != null) {
            for (Piece piece : manager.getPieces())
                states[piece.getIndex()] = piece.isDone() ? 2 : piece.isDownloading() ? 1 : 0;
        } else if (d.isComplete(true)) Arrays.fill(states, 2);
        else if (!ViewInternals.loadStoppedPieces(d, states)) { //TODO: Internal usage
            for (DiskManagerFileInfo file : d.getDiskManagerFileInfo()) {
                if (file.getLength() <= 0 || file.getLength() != file.getDownloaded()) continue;
                int first = file.getFirstPieceNumber();
                Arrays.fill(states, first, Math.min(states.length, first + file.getNumPieces()), 2);
            }
        }
        return states;
    }
}
