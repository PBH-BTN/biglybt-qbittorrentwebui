package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.utils.xml.rss.*;
import com.google.gson.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

import static com.ghostchu.biglybtplug.qbtwebui.Extras.*;
import static com.ghostchu.biglybtplug.qbtwebui.Helpers.GSON;

/** Item paths are independent of feed URLs. Keep article IDs and read flags across refreshes. */
final class FeedLibrary {
    private static final String FILE = "rss.json";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM uuuu HH:mm:ss xx", Locale.ENGLISH)
        .withZone(ZoneOffset.UTC);

    private static final class Feed {
        String uid = "{" + UUID.randomUUID() + "}";
        String url = "", title = "", lastBuildDate = "";
        long interval, refreshed;
        boolean hasError;
        List<JsonObject> articles = new ArrayList<>();
        transient boolean loading;
        boolean folder() { return url.isEmpty(); }
    }

    private final Context c;
    private final ScheduledFuture<?> timer;
    // A slow feed must not hold up session expiration, UI refresh or normal task controls.
    private final ExecutorService fetches = Executors.newFixedThreadPool(2, task -> {
        Thread t = new Thread(task, "qBittorrent RSS");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Feed> items = new TreeMap<>();
    private final Map<String, JsonObject> rules = new LinkedHashMap<>();
    private final Set<String> pending = new HashSet<>();
    private long nextFetch;
    private boolean closed;

    FeedLibrary(Context c) {
        this.c = c;
        var data = read(c, FILE);
        if (data.has("items")) data.getAsJsonObject("items").entrySet().forEach(e ->
            items.put(e.getKey(), GSON.fromJson(e.getValue(), Feed.class)));
        if (data.has("rules")) data.getAsJsonObject("rules").entrySet().forEach(e ->
            rules.put(e.getKey(), e.getValue().getAsJsonObject()));
        timer = c.executor.scheduleWithFixedDelay(this::tick, 2, 1, TimeUnit.SECONDS);
    }

    synchronized void close() {
        closed = true;
        timer.cancel(false);
        fetches.shutdownNow();
    }

    synchronized StringJoiner summary() {
        var lines = new StringJoiner("\n");
        items.forEach((path, feed) -> {
            if (feed.folder()) lines.add("[" + path + "]");
            else {
                long unread = feed.articles.stream().filter(a -> !flag(a, "isRead", false)).count();
                String indicator = feed.loading ? "… " : feed.hasError ? "⚠ " : "";
                lines.add(indicator + path + "   " + unread + " / " + feed.articles.size() + "   " + feed.url);
            }
        });
        return lines;
    }

    /** Keep the UI refresh bounded even when each feed carries large article descriptions. */
    synchronized List<Extras.ArticleRow> articles(String path, int offset) {
        Feed feed = items.get(path);
        if (feed == null || feed.folder()) return List.of();
        return feed.articles.stream().skip(offset).limit(100)
            .map(a -> new Extras.ArticleRow(path, value(a, "id", ""), value(a, "title", ""),
                value(a, "torrentURL", ""), flag(a, "isRead", false))).toList();
    }

    private void persist() throws IOException {
        save(c, FILE, Map.of("items", items, "rules", rules));
    }

    private void flush() {
        try { persist(); }
        catch (IOException e) { c.log("Failed to save RSS state: " + e.getMessage()); }
    }

    private static String parent(String path) {
        return path.substring(0, Math.max(0, path.lastIndexOf('\\')));
    }

    private static String name(String path) {
        return path.substring(path.lastIndexOf('\\') + 1);
    }

    private void checkDest(String path) {
        if (path.isBlank() || path.startsWith("\\") || path.endsWith("\\") || path.contains("\\\\")
                || path.chars().filter(ch -> ch == '\\').count() > 64 || items.containsKey(path))
            throw new ApiError(409, "Invalid or duplicate RSS item path.");
        String p = parent(path);
        if (!p.isEmpty() && (!items.containsKey(p) || !items.get(p).folder()))
            throw new ApiError(409, "Parent folder doesn't exist.");
    }

    private static boolean under(String path, String root) {
        return root.isEmpty() || path.equals(root) || path.startsWith(root + "\\");
    }

    private Feed getFeed(String path) {
        Feed f = items.get(path);
        if (f == null || f.folder()) throw new ApiError(409, "Feed doesn't exist.");
        return f;
    }

    private void setUrl(Feed feed, String url) {
        http(url);
        if (url.equals(feed.url)) return;
        if (items.values().stream().anyMatch(f -> url.equals(f.url)))
            throw new ApiError(409, "RSS feed with given URL already exists.");
        if (!feed.folder()) for (var rule : rules.values()) {
            JsonArray feeds = rule.getAsJsonArray("affectedFeeds");
            for (int i = 0; i < feeds.size(); ++i)
                if (feed.url.equals(feeds.get(i).getAsString())) feeds.set(i, new JsonPrimitive(url));
        }
        feed.url = url;
        feed.refreshed = 0;
    }

    private JsonObject tree(boolean data) {
        Map<String, JsonObject> nodes = new HashMap<>();
        nodes.put("", new JsonObject());
        for (var entry : items.entrySet()) {
            String path = entry.getKey();
            Feed f = entry.getValue();
            var node = new JsonObject();
            nodes.get(parent(path)).add(name(path), node);
            nodes.put(path, node);
            if (f.folder()) continue;
            node.addProperty("uid", f.uid);
            node.addProperty("url", f.url);
            if (f.interval > 0) node.addProperty("refreshInterval", f.interval);
            if (data) {
                node.addProperty("title", f.title);
                node.addProperty("lastBuildDate", f.lastBuildDate);
                node.addProperty("isLoading", f.loading);
                node.addProperty("hasError", f.hasError);
                node.add("articles", GSON.toJsonTree(f.articles));
            }
        }
        return nodes.get("");
    }

    synchronized Reply handle(String action, Request r) throws Exception {
        switch (action) {
            case "items" -> { return Reply.json(tree(r.bool("withData", false))); }
            case "addFolder", "addFeed" -> {
                String path = r.require("path");
                Feed f = new Feed();
                if (action.equals("addFeed")) {
                    setUrl(f, r.require("url"));
                    if (path.isEmpty()) path = f.url;
                    f.interval = Math.max(0, r.number("refreshInterval", 0));
                }
                checkDest(path);
                items.put(path, f);
            }
            case "setFeedURL" -> setUrl(getFeed(r.require("path")), r.require("url"));
            case "setFeedRefreshInterval" -> {
                r.require("refreshInterval");
                long seconds = r.number("refreshInterval", -1);
                if (seconds < 0) throw new ApiError(400, "Invalid 'refreshInterval' value");
                getFeed(r.require("path")).interval = seconds;
                persist();
                return Reply.ok().status(204);
            }
            case "removeItem", "moveItem" -> {
                boolean move = action.equals("moveItem");
                String src = r.require(move ? "itemPath" : "path");
                if (!items.containsKey(src)) throw new ApiError(409, "Item doesn't exist.");
                String dest = move ? r.require("destPath") : "";
                if (move) {
                    checkDest(dest);
                    if (under(dest, src)) throw new ApiError(409, "Cannot move folder into itself.");
                }
                Map<String, Feed> moved = new TreeMap<>();
                items.entrySet().removeIf(entry -> {
                    if (!under(entry.getKey(), src)) return false;
                    if (move) moved.put(dest + entry.getKey().substring(src.length()), entry.getValue());
                    return true;
                });
                items.putAll(moved);
            }
            case "refreshItem", "markAsRead" -> {
                String path = r.require("itemPath");
                if (!path.isEmpty() && !items.containsKey(path)) return Reply.ok().status(204);
                items.forEach((key, feed) -> {
                    if (feed.folder() || !under(key, path)) return;
                    if (action.equals("refreshItem")) schedule(feed);
                    else for (JsonObject article : feed.articles)
                        if (!r.params.containsKey("articleId") ||
                                (key.equals(path) && r.get("articleId").equals(article.get("id").getAsString())))
                            article.addProperty("isRead", true);
                });
            }
            case "rules" -> { return Reply.json(GSON.toJsonTree(rules)); }
            case "exportRules" -> {
                return Reply.bytes(GSON.toJson(rules).getBytes(StandardCharsets.UTF_8),
                    "application/json", "rss-downloader-rules.json");
            }
            case "importRules" -> {
                if (r.files.size() != 1) throw new ApiError(400, "Exactly one rules file is required");
                var data = parse(new String(r.files.values().iterator().next(), StandardCharsets.UTF_8));
                Map<String, JsonObject> incoming = new LinkedHashMap<>();
                for (var e : data.entrySet()) {
                    if (!e.getValue().isJsonObject()) throw new ApiError(400, "Invalid RSS rule");
                    incoming.put(e.getKey(), FeedRule.normalize(e.getValue().getAsJsonObject()));
                }
                rules.putAll(incoming);
                persist();
                return Reply.ok().status(204);
            }
            case "setRule" -> rules.put(r.require("ruleName"), FeedRule.normalize(parse(r.require("ruleDef"))));
            case "removeRule" -> rules.remove(r.require("ruleName"));
            case "cloneRule", "renameRule" -> {
                boolean clone = action.equals("cloneRule");
                String src = r.require(clone ? "sourceName" : "ruleName");
                String dest = r.require(clone ? "cloneName" : "newRuleName");
                if (rules.containsKey(src) && !rules.containsKey(dest)) {
                    rules.put(dest, rules.get(src).deepCopy());
                    if (!clone) rules.remove(src);
                }
            }
            case "matchingArticles" -> {
                var rule = rules.get(r.require("ruleName"));
                var prefs = c.prefs();
                var result = new JsonObject();
                if (rule != null) items.forEach((path, feed) -> {
                    if (feed.folder() || !FeedRule.applies(rule, feed.url)) return;
                    var titles = new JsonArray();
                    for (var a : feed.articles)
                        if (FeedRule.match(rule, a, prefs) != null) titles.add(a.get("title"));
                    if (titles.size() > 0) result.add(name(path), titles);
                });
                return Reply.json(result);
            }
            default -> throw new ApiError(404, "Endpoint does not exist");
        }
        persist();
        return Reply.ok();
    }

    private static JsonObject parse(String json) {
        try { return JsonParser.parseString(json).getAsJsonObject(); }
        catch (RuntimeException ex) { throw new ApiError(400, "Invalid RSS rules JSON"); }
    }

    private synchronized void tick() {
        long now = Instant.now().getEpochSecond();
        if (closed || now < nextFetch || items.isEmpty()) return;
        try {
            JsonObject prefs = c.prefs();
            if (!flag(prefs, "rss_processing_enabled", false)) return;
            long refresh = Math.max(1, number(prefs, "rss_refresh_interval", 30)) * 60L;
            int delay = Math.max(0, number(prefs, "rss_fetch_delay", 2));
            for (Feed feed : items.values()) {
                long interval = feed.interval > 0 ? feed.interval : refresh;
                if (feed.folder() || feed.loading || now - feed.refreshed < interval) continue;
                schedule(feed);
                nextFetch = now + delay;
                if (delay > 0) break;
            }
        } catch (RuntimeException ex) { c.log("RSS scheduler: " + ex.getMessage()); }
    }

    private void schedule(Feed feed) {
        if (closed || feed.loading) return;
        feed.loading = true;
        String url = feed.url;
        fetches.execute(() -> {
            try {
                var channels = channels(c, url);
                if (channels.length == 0) throw new IOException("No RSS channel");
                var articles = new ArrayList<JsonObject>();
                for (RSSChannel channel : channels) {
                    for (RSSItem item : channel.getItems()) {
                        if (Thread.currentThread().isInterrupted()) return;
                        articles.add(article(item));
                    }
                }
                synchronized (this) {
                    if (closed || !feed.url.equals(url) || !items.containsValue(feed)) return;
                    feed.title = Objects.toString(channels[0].getTitle(), "");
                    feed.lastBuildDate = child(channels[0].getNode(), "lastBuildDate");
                    merge(feed, articles);
                    feed.hasError = false;
                }
            } catch (Exception ex) {
                synchronized (this) { feed.hasError = true; }
                c.log("RSS refresh failed: " + ex.getClass().getSimpleName());
            } finally {
                synchronized (this) {
                    feed.loading = false;
                    if (!closed && feed.url.equals(url) && items.containsValue(feed)) {
                        feed.refreshed = Instant.now().getEpochSecond();
                        flush();
                    }
                }
            }
        });
    }

    private static JsonObject article(RSSItem item) {
        var a = new JsonObject();
        String link = Objects.toString(item.getLink(), child(item.getNode(), "link"));
        String url = torrentUrl(item);
        String title = Objects.toString(item.getTitle(), "");
        String uid = item.getUID();
        if (uid == null || uid.isBlank()) uid = !url.isEmpty() ? url : title;
        Date date = item.getPublicationDate();
        a.addProperty("id", uid);
        a.addProperty("date", DATE.format(date == null ? Instant.now() : date.toInstant()));
        a.addProperty("title", title);
        a.addProperty("description", Objects.toString(item.getDescription(), child(item.getNode(), "summary")));
        a.addProperty("link", link);
        a.addProperty("torrentURL", url);
        a.addProperty("author", child(item.getNode(), "author"));
        a.addProperty("isRead", false);
        return a;
    }

    private void merge(Feed feed, List<JsonObject> incoming) {
        JsonObject prefs = c.prefs();
        Map<String, JsonObject> byId = new LinkedHashMap<>();
        feed.articles.forEach(a -> byId.put(a.get("id").getAsString(), a));
        Set<String> fresh = new HashSet<>();
        for (var article : incoming) {
            String id = article.get("id").getAsString();
            if (byId.putIfAbsent(id, article) == null) fresh.add(id);
        }
        feed.articles = byId.values().stream()
            .sorted(Comparator.<JsonObject>comparingLong(FeedRule::timestamp).reversed())
            .limit(Math.max(0, number(prefs, "rss_max_articles_per_feed", 50))).toList();
        if (!flag(prefs, "rss_auto_downloading_enabled", false)) return;
        var ordered = rules.values().stream().filter(rule -> flag(rule, "enabled", true) && FeedRule.applies(rule, feed.url))
            .sorted(Comparator.comparingInt(rule -> number(rule, "priority", 0))).toList();
        for (var article : feed.articles) {
            if (!fresh.contains(article.get("id").getAsString())) continue;
            String source = value(article, "torrentURL", "");
            if (source.isBlank() || pending.contains(source)) continue;
            for (var rule : ordered) {
                String episode = FeedRule.match(rule, article, prefs);
                if (episode == null) continue;
                var params = FeedRule.parameters(rule);
                rule.add("lastMatch", article.get("date"));
                if (!episode.isEmpty()) rule.getAsJsonArray("previouslyMatchedEpisodes").add(episode);
                pending.add(source);
                c.executor.execute(() -> download(feed, article, source, params));
                break;
            }
        }
    }

    private void download(Feed feed, JsonObject article, String source, Map<String, String> params) {
        try {
            synchronized (this) { if (closed || !items.containsValue(feed)) return; }
            add(c, "rss", source, params);
            synchronized (this) {
                article.addProperty("isRead", true);
                if (!closed) flush();
            }
        } catch (Exception e) { c.log("RSS auto-add failed: " + e.getClass().getSimpleName()); }
        finally { synchronized (this) { pending.remove(source); } }
    }
}
