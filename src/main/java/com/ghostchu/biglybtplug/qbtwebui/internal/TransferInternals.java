package com.ghostchu.biglybtplug.qbtwebui.internal;

import com.biglybt.pif.PluginInterface;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.peers.PeerManager;
import com.biglybt.pif.torrent.TorrentException;

import com.biglybt.core.peermanager.piecepicker.PiecePicker; //TODO: Internal usage
import com.biglybt.core.peermanager.piecepicker.PiecePriorityProvider; //TODO: Internal usage
import com.biglybt.core.tracker.TrackerPeerSource; //TODO: Internal usage
import com.biglybt.pifimpl.local.PluginCoreUtils; //TODO: Internal usage
import com.biglybt.plugin.extseed.ExternalSeedPlugin; //TODO: Internal usage

import java.nio.charset.StandardCharsets;
import java.util.*;

public final class TransferInternals implements AutoCloseable {
    // PIF exposes file priority but has no scoped per-piece priority provider.
    private record Boost(PiecePicker picker, PiecePriorityProvider provider) { //TODO: Internal usage
        void detach() {
            picker.removePriorityProvider(provider); //TODO: Internal usage
        }
    }

    private final Map<Download, Boost> boosts = new HashMap<>();

    public synchronized void firstLast(Download d, boolean enabled) {
        Boost previous = boosts.get(d);
        PeerManager manager = enabled ? d.getPeerManager() : null;
        PiecePicker picker = manager == null ? null : PluginCoreUtils.unwrap(manager).getPiecePicker(); //TODO: Internal usage
        if (previous != null) {
            if (picker == previous.picker) return;
            boosts.remove(d);
            previous.detach();
        }
        if (picker == null) return;
        long[] priorities = new long[(int) d.getTorrent().getPieceCount()];
        for (var file : d.getDiskManagerFileInfo()) {
            if (file.getNumPieces() == 0) continue;
            int first = file.getFirstPieceNumber(), last = first + file.getNumPieces() - 1;
            if (first >= 0 && last < priorities.length) priorities[first] = priorities[last] = 50_000;
        }
        PiecePriorityProvider provider = ignored -> priorities; //TODO: Internal usage
        picker.addPriorityProvider(provider); //TODO: Internal usage
        boosts.put(d, new Boost(picker, provider));
    }

    public synchronized void removeInactive() {
        boosts.entrySet().removeIf(entry -> {
            if (!entry.getKey().isRemoved() && entry.getKey().getPeerManager() != null) return false;
            entry.getValue().detach();
            return true;
        });
    }

    @Override public synchronized void close() {
        boosts.values().forEach(Boost::detach);
        boosts.clear();
    }

    public static void superSeed(Download d, boolean value) {
        PeerManager manager = d.getPeerManager();
        if (manager == null) return;
        var peers = PluginCoreUtils.unwrap(manager); //TODO: Internal usage
        if (peers.isSuperSeedMode() != value && peers.canToggleSuperSeedMode()) //TODO: Internal usage
            peers.setSuperSeedMode(value); //TODO: Internal usage
    }

    // PIF has only a download-wide tracker update, without per-source or DHT selection.
    public static void updateSources(Download d, Set<String> urls) {
        var dm = PluginCoreUtils.unwrap(d); //TODO: Internal usage
        if (dm == null) return;
        for (var source : dm.getTrackerPeerSources()) { //TODO: Internal usage
            boolean selected = urls.isEmpty() ? source.getType() == TrackerPeerSource.TP_DHT //TODO: Internal usage
                : source.getURL() != null && urls.contains(source.getURL().toExternalForm()); //TODO: Internal usage
            if (selected && source.canManuallyUpdate()) source.manualUpdate(); //TODO: Internal usage
        }
    }

    // PIF's torrent setMapProperty cannot store the BEP 19 list of byte strings.
    public static void updateWebSeeds(PluginInterface pi, Download d, Collection<String> urls) throws TorrentException {
        var core = PluginCoreUtils.unwrap(d.getTorrent()); //TODO: Internal usage
        if (urls.isEmpty()) core.removeAdditionalProperty("url-list"); //TODO: Internal usage
        else core.setAdditionalListProperty("url-list", urls.stream() //TODO: Internal usage
            .map(url -> url.getBytes(StandardCharsets.UTF_8))
            .collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new)));
        d.getTorrent().save();
        var host = pi.getPluginManager().getPluginInterfaceByClass(ExternalSeedPlugin.class); //TODO: Internal usage
        if (host != null && host.getPlugin() instanceof ExternalSeedPlugin plugin) //TODO: Internal usage
            plugin.downloadChanged(d); //TODO: Internal usage
    }
}
