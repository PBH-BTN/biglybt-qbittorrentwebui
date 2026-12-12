package com.ghostchu.biglybtplug.qbtwebui;

import com.google.gson.*;
import java.util.*;
import java.util.function.Supplier;

/** The sender retains both the last acknowledged and last transmitted snapshot.
 * A retried poll can thus recover a lost reply without a full refresh. */
final class SyncCursor {
    private int latestId, acceptedId;
    private JsonObject latest, accepted;

    synchronized JsonObject sync(int rid, Supplier<JsonObject> source) {
        JsonObject now = source.get();
        if (rid == latestId && rid > 0) {
            acceptedId = rid;
            accepted = latest;
        }
        boolean full = rid <= 0 || rid != acceptedId;
        if (full) {
            acceptedId = 0;
            accepted = null;
        }
        JsonObject out = new JsonObject();
        if (full) {
            out.addProperty("full_update", true);
            now.entrySet().forEach(e -> out.add(e.getKey(), e.getValue()));
        } else {
            for (String key : now.keySet()) {
                JsonElement next = now.get(key), old = accepted.get(key);
                if (next.equals(old)) continue;
                if (key.equals("tags")) {
                    tags(out, old.getAsJsonArray(), next.getAsJsonArray());
                } else if (key.equals("server_state")) {
                    out.add(key, delta(old.getAsJsonObject(), next.getAsJsonObject()));
                } else if (next.isJsonObject()) {
                    keyed(out, key, old.getAsJsonObject(), next.getAsJsonObject());
                } else out.add(key, next);
            }
        }
        latestId = latestId % 1_000_000 + 1;
        latest = now;
        out.addProperty("rid", latestId);
        return out;
    }

    private static JsonObject delta(JsonObject old, JsonObject next) {
        JsonObject changed = new JsonObject();
        for (String field : next.keySet()) {
            if (!next.get(field).equals(old.get(field))) changed.add(field, next.get(field));
        }
        return changed;
    }

    private static void keyed(JsonObject out, String key, JsonObject old, JsonObject next) {
        JsonObject changed = new JsonObject();
        JsonArray removed = new JsonArray();
        for (String id : next.keySet()) {
            JsonElement value = next.get(id);
            if (value.equals(old.get(id))) continue;
            if (old.has(id) && value.isJsonObject()) changed.add(id, delta(old.getAsJsonObject(id), value.getAsJsonObject()));
            else changed.add(id, value);
        }
        for (String id : old.keySet()) if (!next.has(id)) removed.add(id);
        if (changed.size() > 0) out.add(key, changed);
        if (removed.size() > 0) out.add(key + "_removed", removed);
    }

    private static void tags(JsonObject out, JsonArray old, JsonArray next) {
        Set<JsonElement> remaining = new LinkedHashSet<>(old.asList());
        JsonArray added = new JsonArray(), removed = new JsonArray();
        for (JsonElement name : next) if (!remaining.remove(name)) added.add(name);
        remaining.forEach(removed::add);
        if (added.size() > 0) out.add("tags", added);
        if (removed.size() > 0) out.add("tags_removed", removed);
    }
}
