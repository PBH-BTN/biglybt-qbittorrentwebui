package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.download.Download;
import com.biglybt.pif.tag.Tag;
import com.biglybt.pif.tag.TagManager;
import com.biglybt.pif.torrent.TorrentAttribute;
import com.google.gson.*;
import com.ghostchu.biglybtplug.qbtwebui.internal.ViewInternals; //TODO: Internal usage

import java.nio.file.Path;
import java.util.*;
import static com.ghostchu.biglybtplug.qbtwebui.Helpers.*;

/** Native categories and manual tags, with per-category WebAPI options stored separately. */
final class Groups {
    private final Context c;
    private final TorrentAttribute category;
    private final TagManager tags;
    private final JsonObject settings;
    private static final String CONFIG = "category.options";

    Groups(Context c) {
        this.c = c;
        category = c.pi.getTorrentManager().getAttribute(TorrentAttribute.TA_CATEGORY);
        tags = c.pi.getUtilities().getTagManager();
        settings = JsonParser.parseString(c.pi.getPluginconfig().getPluginStringParameter(CONFIG, "{}")).getAsJsonObject();
    }

    String category(Download d) {
        return Objects.toString(d.getAttribute(category), "");
    }

    SortedSet<String> allTags() {
        var result = new TreeSet<String>();
        for (Tag t : tags.getTags()) result.add(t.getTagName());
        return result;
    }

    Set<String> tags(Download d, Set<String> manual) {
        var names = new TreeSet<String>();
        for (Tag tag : d.getTags()) {
            if (manual.contains(tag.getTagName()) && tags.lookupTag(tag.getTagName()) == tag) names.add(tag.getTagName());
        }
        return names;
    }

    synchronized JsonObject categories() {
        JsonObject result = new JsonObject();
        for (String name : category.getDefinedValues()) result.add(name, options(name));
        return result;
    }

    synchronized JsonObject categoryOptions(String name) {
        if (name == null || name.isEmpty()) return null;
        return settings.has(name) ? options(name) : null;
    }

    private JsonObject options(String name) {
        if (settings.has(name)) return settings.getAsJsonObject(name).deepCopy();
        JsonObject obj = new JsonObject();
        obj.addProperty("name", name);
        obj.addProperty("savePath", "");
        obj.add("download_path", JsonNull.INSTANCE);
        obj.addProperty("ratio_limit", -2);
        obj.addProperty("seeding_time_limit", -2);
        obj.addProperty("inactive_seeding_time_limit", -2);
        obj.addProperty("share_limit_action", "Default");
        obj.addProperty("share_limits_mode", "Default");
        return obj;
    }

    String path(String name) {
        Path base = Path.of(c.savePath());
        if (name == null || name.isEmpty()) return base.toString();
        validate(name);
        String save;
        synchronized (this) { save = options(name).get("savePath").getAsString(); }
        return base.resolve(save.isEmpty() ? name : save).normalize().toString();
    }

    private static void validate(String name) {
        if (name.isEmpty()) throw new ApiError(400, "Category cannot be empty");
        if (name.contains("\\") || name.indexOf('\0') >= 0 || name.matches("^[A-Za-z]:.*"))
            throw new ApiError(409, "Incorrect category name");
        for (String part : name.split("/", -1))
            if (part.isEmpty() || part.equals(".") || part.equals(".."))
                throw new ApiError(409, "Incorrect category name");
    }

    private static void setOptions(Request r, JsonObject obj) {
        if (r.params.containsKey("savePath")) obj.addProperty("savePath", r.get("savePath"));
        if (r.params.containsKey("downloadPathEnabled")) {
            switch (r.get("downloadPathEnabled").toLowerCase(Locale.ROOT)) {
                case "" -> obj.add("download_path", JsonNull.INSTANCE);
                case "false", "0" -> obj.addProperty("download_path", false);
                case "true", "1" -> obj.addProperty("download_path", r.get("downloadPath"));
                default -> throw new ApiError(400, "Invalid downloadPathEnabled");
            }
        }
        for (var field : Map.of("ratioLimit", "ratio_limit", "seedingTimeLimit", "seeding_time_limit",
                "inactiveSeedingTimeLimit", "inactive_seeding_time_limit").entrySet()) {
            if (!r.params.containsKey(field.getKey())) continue;
            try {
                double n = Double.parseDouble(r.get(field.getKey()));
                if (!Double.isFinite(n) || (n < 0 && n != -1 && n != -2)) throw new NumberFormatException();
                if (field.getKey().equals("ratioLimit")) obj.addProperty(field.getValue(), n);
                else obj.addProperty(field.getValue(), Integer.parseInt(r.get(field.getKey())));
            } catch (NumberFormatException e) {
                throw new ApiError(400, "Invalid " + field.getKey());
            }
        }
        if (r.params.containsKey("shareLimitsMode")) {
            String value = r.get("shareLimitsMode");
            if (!Set.of("Default", "MatchAny", "MatchAll").contains(value)) throw new ApiError(400, "Invalid shareLimitsMode");
            obj.addProperty("share_limits_mode", value);
        }
        if (r.params.containsKey("shareLimitAction")) {
            String value = r.get("shareLimitAction");
            if (!Set.of("Default", "Stop", "Remove", "RemoveWithContent", "EnableSuperSeeding").contains(value))
                throw new ApiError(400, "Invalid shareLimitAction");
            obj.addProperty("share_limit_action", value);
        }
    }

    private synchronized void changeCategory(Request r, boolean create) {
        String name = r.require("category");
        validate(name);
        boolean exists = Arrays.asList(category.getDefinedValues()).contains(name);
        if (exists && create) throw new ApiError(409, "Unable to create category");
        if (!exists && !create) throw new ApiError(404, "Category does not exist");
        JsonObject obj = options(name);
        setOptions(r, obj);
        if (create) category.addDefinedValue(name);
        settings.add(name, obj);
        c.pi.getPluginconfig().setPluginParameter(CONFIG, settings.toString());
    }

    private synchronized void removeCategories(String names) {
        Set<String> defined = new HashSet<>(Arrays.asList(category.getDefinedValues()));
        for (String name : names.split("\\R")) {
            if (!defined.contains(name)) continue;
            for (Download d : c.pi.getDownloadManager().getDownloads(false)) {
                if (category(d).equals(name)) d.setAttribute(category, null);
            }
            category.removeDefinedValue(name);
            settings.remove(name);
        }
        c.pi.getPluginconfig().setPluginParameter(CONFIG, settings.toString());
    }

    private static Set<String> parseTags(String values) {
        var result = new LinkedHashSet<String>();
        for (String value : values.split(",")) if (!value.isBlank()) result.add(value.strip());
        return result;
    }

    private synchronized Tag ensureTag(String name) {
        Tag t = tags.lookupTag(name);
        if (t == null) t = tags.createTag(name);
        if (t == null) throw new ApiError(409, "Unable to create tag");
        return t;
    }

    void organize(Download d, String name, String labels) throws Exception {
        if (name != null && !category(d).equals(name)) {
            if (!name.isEmpty()) validate(name);
            d.setAttribute(category, name.isEmpty() ? null : name);
            c.torrents.onCategoryChanged(d);
        }
        if (labels != null) for (String label : parseTags(labels)) ViewInternals.assign(ensureTag(label), d, true); //TODO: Internal usage
    }

    Reply handle(String action, Request r) throws Exception {
        switch (action) {
            case "categories" -> { return Reply.json(categories()); }
            case "tags" -> { return Reply.json(allTags()); }
            case "createCategory", "editCategory" -> {
                changeCategory(r, action.equals("createCategory"));
                if (action.equals("editCategory"))
                    for (Download d : select(c, "all")) if (category(d).equals(r.get("category"))) c.torrents.onCategoryChanged(d);
            }
            case "removeCategories" -> removeCategories(r.require("categories"));
            case "setCategory" -> {
                String value = r.require("category");
                for (Download d : select(c, r.require("hashes"))) organize(d, value, null);
            }
            case "createTags", "deleteTags" -> {
                for (String name : parseTags(r.require("tags"))) {
                    if (action.equals("createTags")) ensureTag(name);
                    else {
                        Tag t = tags.lookupTag(name);
                        if (t != null) ViewInternals.delete(t); //TODO: Internal usage
                    }
                }
            }
            case "setTags", "addTags", "removeTags" -> {
                boolean remove = action.equals("removeTags");
                Set<String> names = parseTags(remove ? r.get("tags") : r.require("tags"));
                Set<String> manual = allTags();
                for (Download d : select(c, r.require("hashes"))) {
                    Set<String> previous = tags(d, manual);
                    if (!action.equals("addTags")) for (String name : previous) {
                        if (remove ? names.isEmpty() || names.contains(name) : !names.contains(name)) {
                            Tag t = tags.lookupTag(name);
                            if (t != null) ViewInternals.assign(t, d, false); //TODO: Internal usage
                        }
                    }
                    if (!remove) for (String name : names)
                        if (!previous.contains(name)) ViewInternals.assign(ensureTag(name), d, true); //TODO: Internal usage
                }
                if (action.equals("setTags")) return Reply.ok().status(204);
            }
            default -> throw new ApiError(404, "Endpoint does not exist");
        }
        return Reply.ok();
    }
}
