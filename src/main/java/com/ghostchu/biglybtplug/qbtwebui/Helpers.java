package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.download.Download;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.util.*;

public final class Helpers {
    private Helpers() {}
    public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    public static String hex(byte[] bytes) {
        return bytes == null ? "" : HexFormat.of().formatHex(bytes);
    }

    public static String hash(Download d) {
        return hex(d.getTorrentHash());
    }

    public static List<Download> select(Context c, String hashes) {
        boolean all = "all".equalsIgnoreCase(hashes);
        Set<String> requested = new HashSet<>(Arrays.asList(hashes.toLowerCase(Locale.ROOT).split("\\|")));
        List<Download> found = new ArrayList<>();
        for (Download d : c.pi.getDownloadManager().getDownloads()) {
            if (d.isRemoved() || d.getFlag(Download.FLAG_METADATA_DOWNLOAD)) continue;
            if (all || requested.contains(hash(d))) found.add(d);
        }
        return found;
    }

    public static Download find(Context c, String hash) {
        if (hash.matches("(?i)[a-f0-9]{40}")) {
            try {
                Download d = c.pi.getDownloadManager().getDownload(HexFormat.of().parseHex(hash));
                if (d != null && !d.isRemoved() && !d.getFlag(Download.FLAG_METADATA_DOWNLOAD)) return d;
            } catch (com.biglybt.pif.download.DownloadException e) {
                throw new ApiError(409, "Cannot access download");
            }
        }
        throw new ApiError(404, "Torrent not found");
    }
}
