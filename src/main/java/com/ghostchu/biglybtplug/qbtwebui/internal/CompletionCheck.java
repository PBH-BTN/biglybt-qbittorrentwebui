package com.ghostchu.biglybtplug.qbtwebui.internal;

import com.biglybt.pif.PluginConfig;
import com.google.gson.JsonObject;

/** The PIF has no public key for the host's recheck after completion. */
public final class CompletionCheck {
    private CompletionCheck() {}
    public static boolean read(PluginConfig cfg) {
        return cfg.getUnsafeBooleanParameter("Check Pieces on Completion"); //TODO: Internal usage
    }
    public static void set(PluginConfig cfg,boolean value) {
        cfg.setUnsafeBooleanParameter("Check Pieces on Completion",value); //TODO: Internal usage
    }
    public static void fileOptions(PluginConfig cfg,JsonObject out) {
        out.addProperty("incomplete_files_ext",cfg.getUnsafeBooleanParameter("Rename Incomplete Files")); //TODO: Internal usage
        out.addProperty("preallocate_all",cfg.getUnsafeBooleanParameter("Zero New")); //TODO: Internal usage
    }
    public static void setFileOptions(PluginConfig cfg,JsonObject patch) {
        if (patch.has("incomplete_files_ext"))
            cfg.setUnsafeBooleanParameter("Rename Incomplete Files",patch.get("incomplete_files_ext").getAsBoolean()); //TODO: Internal usage
        if (patch.has("preallocate_all"))
            cfg.setUnsafeBooleanParameter("Zero New",patch.get("preallocate_all").getAsBoolean()); //TODO: Internal usage
    }
}
