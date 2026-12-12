package com.ghostchu.biglybtplug.qbtwebui.internal;

import com.biglybt.core.torrent.TOTorrent; //TODO: Internal usage
import com.biglybt.core.torrent.TOTorrentCreator; //TODO: Internal usage
import com.biglybt.core.torrent.TOTorrentFactory; //TODO: Internal usage
import com.biglybt.core.torrent.TOTorrentProgressListener; //TODO: Internal usage

import java.io.File;
import java.net.URL;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** PIF TorrentManager exposes only automatic piece size, v1 and unfiltered inputs. */
public final class CreationBackend {
    private CreationBackend() {}

    public static Map<?, ?> hash(File input, URL tracker, String format, int pieceSize, boolean filtered,
                                 IntConsumer progress, Consumer<Runnable> cancellation) throws Exception {
        int type = switch (format) {
            case "v1" -> TOTorrent.TT_V1; //TODO: Internal usage
            case "v2" -> TOTorrent.TT_V2; //TODO: Internal usage
            default -> TOTorrent.TT_V1_V2; //TODO: Internal usage
        };
        TOTorrentCreator creator = pieceSize > 0 //TODO: Internal usage
            ? TOTorrentFactory.createFromFileOrDirWithFixedPieceLength(type, input, tracker, false, pieceSize) //TODO: Internal usage
            : TOTorrentFactory.createFromFileOrDirWithComputedPieceLength(type, input, tracker, false); //TODO: Internal usage
        creator.setFileIsLayoutDescriptor(filtered); //TODO: Internal usage
        creator.addListener(new TOTorrentProgressListener() { //TODO: Internal usage
            public void reportProgress(int percent) { progress.accept(percent); }
            public void reportCurrentTask(String description) {}
        });
        cancellation.accept(creator::cancel); //TODO: Internal usage
        return creator.create().serialiseToMap(); //TODO: Internal usage
    }
}
