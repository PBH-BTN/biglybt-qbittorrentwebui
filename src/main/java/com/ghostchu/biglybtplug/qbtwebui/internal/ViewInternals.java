package com.ghostchu.biglybtplug.qbtwebui.internal;

import com.biglybt.pif.PluginInterface;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.tag.Tag;
import com.biglybt.pif.peers.Peer;
import com.biglybt.pif.torrent.Torrent;
import com.biglybt.core.torrent.TOTorrent; //TODO: Internal usage
import com.biglybt.core.download.DownloadManagerState; //TODO: Internal usage
import com.biglybt.pifimpl.local.PluginCoreUtils; //TODO: Internal usage
import com.biglybt.plugin.dht.DHTPlugin; //TODO: Internal usage
import com.biglybt.core.dht.router.DHTRouterStats; //TODO: Internal usage
import com.biglybt.core.disk.DiskManagerFactory; //TODO: Internal usage
import com.biglybt.core.disk.impl.resume.RDResumeHandler; //TODO: Internal usage
import com.biglybt.core.diskmanager.cache.CacheFileManagerFactory; //TODO: Internal usage
import com.biglybt.core.diskmanager.cache.CacheFileManagerException; //TODO: Internal usage
import com.biglybt.core.tracker.AllTrackersManager; //TODO: Internal usage
import java.util.Map;

/** Small gaps in the PIF. Keep host-specific types out of the public signatures. */
public final class ViewInternals {
    private ViewInternals() {}

    public record Connection(String protocol, String peerIdClient, String encryption) {}

    public static Connection connection(Peer peer) {
        var p = PluginCoreUtils.unwrap(peer); //TODO: Internal usage
        if (p == null) return new Connection("", "", "");
        return new Connection(p.getProtocol(), p.getClientNameFromPeerID(), p.getEncryption()); //TODO: Internal usage
    }

    // The PIF getFullHash(int) does not declare the type constants.
    public static byte[] fullHash(Torrent torrent, boolean v2) {
        return torrent.getFullHash(v2 ? TOTorrent.TT_V2 : TOTorrent.TT_V1); //TODO: Internal usage
    }

    // The PIF Tag only exposes read operations and listeners.
    public static void assign(Tag tag, Download download, boolean add) {
        var nativeTag = (com.biglybt.core.tag.Tag)tag; //TODO: Internal usage
        var item = PluginCoreUtils.unwrap(download); //TODO: Internal usage
        if (add) nativeTag.addTaggable(item); //TODO: Internal usage
        else nativeTag.removeTaggable(item); //TODO: Internal usage
    }

    public static void delete(Tag tag) {
        ((com.biglybt.core.tag.Tag)tag).removeTag(); //TODO: Internal usage
    }

    public record Stats(long wanted, long downloadedSession, long uploadedSession, long completedAt,
                        long lastSeen, long failedBytes, int piecesDone) {}

    // PIF Piece instances disappear when stopped. Inspect the persisted resume map only on
    // an explicit piece-states request, never load every torrent's resume data for a poll.
    public static boolean loadStoppedPieces(Download download, int[] states) {
        var dm = PluginCoreUtils.unwrapIfPossible(download); //TODO: Internal usage
        if (dm == null) return false;
        var resume = dm.getDownloadState().getResumeData(); //TODO: Internal usage
        if (resume == null || !(resume.get("data") instanceof Map<?,?> data) //TODO: Internal usage
                || !(data.get("resume data") instanceof byte[] bits) || bits.length != states.length) return false; //TODO: Internal usage
        for (int i = 0; i < bits.length; i++)
            states[i] = bits[i] == RDResumeHandler.PIECE_DONE ? 2 : 0; //TODO: Internal usage
        return true;
    }

    public record Queues(long reads, long writes, long queuedBytes, long bufferBytes, double hitRate, int announces) {}

    // No disk-cache counters on DownloadManagerStats. Report native BiglyBT I/O, not placeholders.
    public static Queues queues() {
        var disk = DiskManagerFactory.getDiskAccessController().getStats(); //TODO: Internal usage
        long buffers = 0;
        double hitRate = 0;
        try {
            var cache = CacheFileManagerFactory.getSingleton().getStats(); //TODO: Internal usage
            buffers = cache.getUsedSize(); //TODO: Internal usage
            long hits = cache.getBytesReadFromCache(); //TODO: Internal usage
            long bytes = hits + cache.getBytesReadFromFile(); //TODO: Internal usage
            if (bytes > 0) hitRate = 100.0 * hits / bytes;
        } catch (CacheFileManagerException ignored) { //TODO: Internal usage
            // Host may have no cache.
        }
        var tracker = AllTrackersManager.getAllTrackers().getAnnounceStats(); //TODO: Internal usage
        int announces = tracker == null ? 0 : tracker.getPublicPendingCount() + tracker.getPrivatePendingCount(); //TODO: Internal usage
        return new Queues(disk.getReadRequestsQueued(), disk.getWriteRequestsQueued(), //TODO: Internal usage
                disk.getReadBytesQueued() + disk.getWriteBytesQueued(), buffers, hitRate, announces); //TODO: Internal usage
    }

    // PIF lacks per-session download counters and exact selected size, completion date and piece counts.
    public static Stats stats(Download download) {
        var dm = PluginCoreUtils.unwrapIfPossible(download); //TODO: Internal usage
        if (dm == null) return null;
        var stats = dm.getStats(); //TODO: Internal usage
        var state = dm.getDownloadState(); //TODO: Internal usage
        var peers = dm.getPeerManager(); //TODO: Internal usage
        var picker = peers == null ? null : peers.getPiecePicker(); //TODO: Internal usage
        long completed = state.getLongParameter(DownloadManagerState.PARAM_DOWNLOAD_COMPLETED_TIME); //TODO: Internal usage
        return new Stats(stats.getSizeExcludingDND(), stats.getSessionDataBytesReceived(), //TODO: Internal usage
            stats.getSessionDataBytesSent(), completed, stats.getAvailWentBadTime(), //TODO: Internal usage
            stats.getHashFailBytes(), picker == null ? -1 : picker.getNbPiecesDone()); //TODO: Internal usage
    }

    // PIF does not expose aggregate DHT routing table counts.
    public static long dhtContacts(PluginInterface pi) {
        var plugin = pi.getPluginManager().getPluginInterfaceByClass(DHTPlugin.class); //TODO: Internal usage
        if (plugin == null || !plugin.getPluginState().isOperational()) return 0;
        var networks = ((DHTPlugin)plugin.getPlugin()).getDHTs(); //TODO: Internal usage
        long peers = 0;
        if (networks != null) for (var network : networks) {
            if (network != null)
                peers += network.getRouter().getStats().getStats()[DHTRouterStats.ST_CONTACTS_LIVE]; //TODO: Internal usage
        }
        return peers;
    }
}
