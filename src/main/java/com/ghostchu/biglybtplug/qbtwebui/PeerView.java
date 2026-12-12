package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.disk.DiskManagerFileInfo;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.peers.Peer;
import com.biglybt.pif.peers.Piece;
import com.google.gson.JsonObject;
import com.ghostchu.biglybtplug.qbtwebui.internal.ViewInternals; //TODO: Internal usage

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

final class PeerView {
    private final Context c;
    private final Map<String,String> hostNames = new ConcurrentHashMap<>();
    private final Semaphore pending = new Semaphore(8);

    PeerView(Context c) { this.c = c; }

    private String host(InetAddress address) {
        String ip = address.getHostAddress();
        if (hostNames.size() > 4096) hostNames.clear();
        if (hostNames.containsKey(ip) || !pending.tryAcquire()) return hostNames.getOrDefault(ip, "");
        hostNames.put(ip, "");
        c.executor.execute(() -> {
            try { hostNames.put(ip, Objects.toString(c.pi.getUtilities().reverseDNSLookup(address), "")); }
            finally { pending.release(); }
        });
        return "";
    }

    private void location(JsonObject row, String ip, boolean resolveNames, boolean resolveCountries) {
        String hostName = "", country = "", code = "";
        if ((resolveNames || resolveCountries) && ip.matches("[0-9a-fA-F:.]+")) {
            try {
                InetAddress address = InetAddress.getByName(ip);
                if (resolveNames) hostName = host(address);
                if (resolveCountries) for (var provider : c.pi.getUtilities().getLocationProviders()) {
                    if (provider.isDestroyed()) continue;
                    String iso = provider.getISO3166CodeForIP(address);
                    if (iso == null || iso.isEmpty()) continue;
                    code = iso.toLowerCase(Locale.ROOT);
                    country = Objects.toString(provider.getCountryNameForIP(address, Locale.ENGLISH), "");
                    break;
                }
            } catch (UnknownHostException | RuntimeException ignored) {}
        }
        row.addProperty("country", country);
        row.addProperty("country_code", code);
        row.addProperty("host_name", hostName);
    }

    private static void flags(JsonObject row, Peer peer, String encryption) {
        Map<String,String> flags = new LinkedHashMap<>();
        if (peer.isInteresting()) flags.put(peer.isChoked() ? "d" : "D", peer.isChoked() ? "Interested, choked" : "Downloading");
        else if (!peer.isChoked()) flags.put("K", "Peer unchoked us, not interested");
        if (peer.isInterested()) flags.put(peer.isChoking() ? "u" : "U", peer.isChoking() ? "Peer interested, choked" : "Uploading");
        else if (!peer.isChoking()) flags.put("?", "Peer unchoked, not interested");
        if (peer.isOptimisticUnchoke()) flags.put("O", "Optimistic unchoke");
        if (peer.isSnubbed()) flags.put("S", "Peer snubbed");
        if (peer.isIncoming()) flags.put("I", "Incoming connection");
        if (peer.getDescriptor() != null) {
            String source = peer.getDescriptor().getPeerSource();
            if ("DHT".equals(source)) flags.put("H", "From DHT");
            if ("PeerExchange".equals(source)) flags.put("X", "From peer exchange");
        }
        if (encryption != null && !encryption.isBlank() && !encryption.equalsIgnoreCase("Plain"))
            flags.put("E", encryption);
        row.addProperty("flags", String.join("", flags.keySet()));
        row.addProperty("flags_desc", String.join(", ", flags.values()));
    }

    private static String requestedFiles(Download d, DiskManagerFileInfo[] files, Peer peer) {
        int[] pieces = peer.getOutgoingRequestedPieceNumbers();
        if (pieces == null || pieces.length == 0) return "";
        StringJoiner names = new StringJoiner("\n");
        for (var file : files) {
            int first = file.getFirstPieceNumber();
            if (first <= pieces[0] && pieces[0] < first + file.getNumPieces()) names.add(TorrentDetails.relative(d, file));
        }
        return names.toString();
    }

    JsonObject snapshot(Download d) {
        var prefs = c.prefs();
        boolean names = prefs.has("resolve_peer_host_names") && prefs.get("resolve_peer_host_names").getAsBoolean();
        boolean countries = !prefs.has("resolve_peer_countries") || prefs.get("resolve_peer_countries").getAsBoolean();
        var pm = d.getPeerManager();
        JsonObject result = new JsonObject(), peers = new JsonObject();
        result.addProperty("show_flags", countries);
        result.add("peers", peers);
        if (pm == null) return result;
        boolean metadata = TorrentView.metadata(d);
        DiskManagerFileInfo[] files = metadata ? d.getDiskManagerFileInfo() : new DiskManagerFileInfo[0];
        BitSet missing = new BitSet();
        if (metadata && !d.isComplete(false)) {
            for (Piece piece : pm.getPieces()) if (!piece.isDone() && piece.isNeeded()) missing.set(piece.getIndex());
        }
        int wanted = missing.cardinality();
        for (Peer peer : pm.getPeers()) {
            if (peer.isMyPeer()) continue;
            String ip = peer.getIp();
            if (ip == null || ip.isEmpty()) continue;
            JsonObject row = new JsonObject();
            var stats = peer.getStats();
            var connection = ViewInternals.connection(peer); //TODO: Internal usage
            double progress = Math.max(0, Math.min(1, peer.getPercentDoneInThousandNotation() / 1000.0));
            row.addProperty("client", Objects.toString(peer.getClient(), ""));
            row.addProperty("peer_id_client", Objects.toString(connection.peerIdClient(), ""));
            row.addProperty("connection", Objects.toString(connection.protocol(), ""));
            row.addProperty("progress", progress);
            row.addProperty("dl_speed", stats.getDownloadAverage());
            row.addProperty("up_speed", stats.getUploadAverage());
            row.addProperty("downloaded", stats.getTotalReceived());
            row.addProperty("uploaded", stats.getTotalSent());
            flags(row, peer, connection.encryption());
            int relevant = 0;
            boolean[] available = peer.getAvailable();
            if (available != null) {
                for (int i = missing.nextSetBit(0); i >= 0 && i < available.length; i = missing.nextSetBit(i + 1))
                    if (available[i]) relevant++;
            }
            row.addProperty("relevance", wanted == 0 ? 0 : (double)relevant / wanted);
            long size = metadata ? d.getTorrent().getSize() : stats.getTotalSent();
            row.addProperty("contribution", size <= 0 ? 0 : stats.getTotalSent() / (size * (progress <= 0 ? 1 : progress)));
            if (metadata) row.addProperty("files", requestedFiles(d, files, peer));
            if (ip.endsWith(".i2p")) {
                row.addProperty("i2p_dest", ip);
                peers.add(ip, row);
            } else {
                int port = peer.getPort();
                row.addProperty("ip", ip);
                row.addProperty("port", port);
                location(row, ip, names, countries);
                peers.add((ip.contains(":") ? "[" + ip + "]" : ip) + ":" + port, row);
            }
        }
        return result;
    }
}
