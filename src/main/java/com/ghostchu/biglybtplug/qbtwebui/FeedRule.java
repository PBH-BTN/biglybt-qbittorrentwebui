package com.ghostchu.biglybtplug.qbtwebui;

import com.google.gson.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;

import static com.ghostchu.biglybtplug.qbtwebui.Extras.*;

final class FeedRule {
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern EPISODE = Pattern.compile("\\b(?:s(\\d{1,4})[ ._-]?e|(\\d{1,4})x)(\\d{1,4})(?!\\d)", FLAGS);
    private static final String SMART = "s(\\d+)e(\\d+)\n(\\d+)x(\\d+)\n(\\d{4}[.-]\\d{1,2}[.-]\\d{1,2})\n(\\d{1,2}[.-]\\d{1,2}[.-]\\d{4})";
    private static final Map<String, String> PARAMS = Map.ofEntries(
        Map.entry("save_path", "savepath"), Map.entry("category", "category"), Map.entry("stopped", "stopped"),
        Map.entry("use_download_path", "useDownloadPath"), Map.entry("download_path", "downloadPath"),
        Map.entry("use_auto_tmm", "autoTMM"), Map.entry("content_layout", "contentLayout"),
        Map.entry("seed_mode", "skip_checking"), Map.entry("add_to_top_of_queue", "addToTopOfQueue"),
        Map.entry("upload_limit", "upLimit"), Map.entry("download_limit", "dlLimit"),
        Map.entry("ratio_limit", "ratioLimit"), Map.entry("seeding_time_limit", "seedingTimeLimit"),
        Map.entry("inactive_seeding_time_limit", "inactiveSeedingTimeLimit"), Map.entry("stop_condition", "stopCondition"));

    private FeedRule() {}

    static JsonObject normalize(JsonObject rule) {
        rule.addProperty("enabled", flag(rule, "enabled", true));
        for (String key : List.of("useRegex", "smartFilter")) rule.addProperty(key, flag(rule, key, false));
        for (String key : List.of("priority", "ignoreDays")) rule.addProperty(key, number(rule, key, 0));
        for (String key : List.of("mustContain", "mustNotContain", "episodeFilter", "lastMatch"))
            rule.addProperty(key, value(rule, key, ""));
        for (String key : List.of("affectedFeeds", "previouslyMatchedEpisodes")) {
            var entries = new JsonArray();
            if (rule.has(key) && rule.get(key).isJsonArray()) {
                for (JsonElement e : rule.getAsJsonArray(key))
                    if (e.isJsonPrimitive()) entries.add(e.getAsString());
            } else if (!value(rule, key, "").isEmpty()) entries.add(rule.get(key).getAsString());
            rule.add(key, entries);
        }
        JsonObject p;
        if (rule.has("torrentParams") && rule.get("torrentParams").isJsonObject()) p = rule.getAsJsonObject("torrentParams");
        else {
            p = new JsonObject();
            p.addProperty("category", value(rule, "assignedCategory", ""));
            p.addProperty("save_path", value(rule, "savePath", ""));
            if (!p.get("save_path").getAsString().isEmpty()) p.addProperty("use_auto_tmm", false);
            if (rule.has("addPaused")) p.add("stopped", rule.get("addPaused"));
            if (rule.has("torrentContentLayout")) p.add("content_layout", rule.get("torrentContentLayout"));
            rule.add("torrentParams", p);
        }
        for (String k : List.of("ssl_certificate", "ssl_private_key", "ssl_dh_params")) {
            if (!value(p, k, "").isEmpty()) throw new ApiError(409, "Per-torrent SSL is unavailable.");
            p.remove(k);
        }
        if (!p.has("tags") || !p.get("tags").isJsonArray()) p.add("tags", new JsonArray());
        for (String k : List.of("category", "save_path", "download_path")) p.addProperty(k, value(p, k, ""));
        rule.add("assignedCategory", p.get("category"));
        rule.add("savePath", p.get("save_path"));
        rule.add("addPaused", p.get("stopped"));
        rule.add("torrentContentLayout", p.get("content_layout"));
        return rule;
    }

    static Map<String, String> parameters(JsonObject rule) {
        var p = rule.getAsJsonObject("torrentParams");
        var args = new HashMap<String, String>();
        PARAMS.forEach((key, apiKey) -> {
            String v = value(p, key, "");
            if (!v.isEmpty()) args.put(apiKey, v);
        });
        if ("default".equals(args.get("category"))) args.remove("category");
        var tags = new StringJoiner(",");
        for (var tag : p.getAsJsonArray("tags"))
            if (tag.isJsonPrimitive() && !tag.getAsString().isBlank()) tags.add(tag.getAsString());
        if (tags.length() > 0) args.put("tags", tags.toString());
        return args;
    }

    static boolean applies(JsonObject rule, String url) {
        return rule.getAsJsonArray("affectedFeeds").contains(new JsonPrimitive(url));
    }

    private static long timestamp(String text) {
        if (text.isEmpty()) return 0;
        try { return ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond(); }
        catch (DateTimeException ignored) { return 0; }
    }

    static long timestamp(JsonObject article) {
        return timestamp(value(article, "date", ""));
    }

    private static boolean contains(String title, String expression, boolean regex) {
        if (regex) return Pattern.compile(expression, FLAGS).matcher(title).find();
        for (String alt : expression.split("\\|", -1)) {
            boolean all = true;
            for (String token : alt.trim().split("\\s+")) {
                String pattern = Pattern.quote(token).replace("*", "\\E.*\\Q").replace("?", "\\E.\\Q");
                if (!Pattern.compile(pattern, FLAGS).matcher(title).find()) { all = false; break; }
            }
            if (all) return true;
        }
        return false;
    }

    private static boolean acceptsEpisode(String title, String filter) {
        Matcher m = EPISODE.matcher(title);
        String[] parts = filter.toLowerCase(Locale.ROOT).split("x", 2);
        if (!m.find() || parts.length != 2 || !filter.endsWith(";")) return false;
        int season = Integer.parseInt(m.group(m.group(1) != null ? 1 : 2));
        int episode = Integer.parseInt(m.group(3));
        int target = Integer.parseInt(parts[0]);
        for (String segment : parts[1].split(";")) {
            if (segment.isBlank()) continue;
            String[] range = segment.split("-", 2);
            int min = Integer.parseInt(range[0]);
            if (range.length == 1 && season == target && episode == min) return true;
            if (range.length == 2 && range[1].isEmpty()) {
                if (season > target || (season == target && episode >= min)) return true;
            } else if (range.length == 2 && season == target && episode >= min && episode <= Integer.parseInt(range[1])) return true;
        }
        return false;
    }

    /** Null rejects an article. Empty accepts without tracking an episode. */
    static String match(JsonObject rule, JsonObject article, JsonObject prefs) {
        String title = value(article, "title", "");
        int days = number(rule, "ignoreDays", 0);
        long last = timestamp(value(rule, "lastMatch", ""));
        if (days > 0 && last > 0 && timestamp(article) < last + 86400L * days) return null;
        boolean regex = flag(rule, "useRegex", false);
        String include = value(rule, "mustContain", "");
        String exclude = value(rule, "mustNotContain", "");
        String filter = value(rule, "episodeFilter", "");
        try {
            if (!include.isEmpty() && !contains(title, include, regex)) return null;
            if (!exclude.isEmpty() && contains(title, exclude, regex)) return null;
            if (!filter.isEmpty() && !acceptsEpisode(title, filter)) return null;
            if (!flag(rule, "smartFilter", false)) return "";
            String patterns = value(prefs, "rss_smart_episode_filters", "");
            for (String pattern : (patterns.isBlank() ? SMART : patterns).split("\\R")) {
                if (pattern.isBlank()) continue;
                Matcher m = Pattern.compile(pattern, FLAGS).matcher(title);
                if (!m.find()) continue;
                StringJoiner key = new StringJoiner("x");
                for (int n = 1; n <= m.groupCount(); n++) {
                    String g = m.group(n);
                    if (g != null && !g.isEmpty()) key.add(g.matches("\\d+") ? g.replaceFirst("^0+(?!$)", "") : g);
                }
                if (key.length() == 0) continue;
                String token = key.toString();
                var history = rule.getAsJsonArray("previouslyMatchedEpisodes");
                if (!history.contains(new JsonPrimitive(token))) return token;
                if (!flag(prefs, "rss_download_repack_proper_episodes", true)) return null;
                String up = title.toUpperCase(Locale.ROOT);
                if (up.contains("REPACK")) token += "-REPACK";
                if (up.contains("PROPER")) token += "-PROPER";
                return history.contains(new JsonPrimitive(token)) ? null : token;
            }
        } catch (PatternSyntaxException | NumberFormatException ignored) {
            // Match upstream's empty preview for invalid expressions.
        }
        return null;
    }
}
