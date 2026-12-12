package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.utils.xml.rss.*;
import com.biglybt.pif.utils.xml.simpleparser.SimpleXMLParserDocumentNode;
import com.google.gson.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import static com.ghostchu.biglybtplug.qbtwebui.Helpers.GSON;

/** Shared integration with the primary add pipeline and BiglyBT's RSS/Atom parser. */
final class Extras {
    private final FeedLibrary rss;
    private final Searches search;
    private final CreationTasks creator;

    Extras(Context c) {
        rss = new FeedLibrary(c);
        search = new Searches(c);
        creator = new CreationTasks(c);
    }

    Reply handle(String path, Request r) throws Exception {
        int sep = path.indexOf('/');
        String action = path.substring(sep + 1);
        return switch (path.substring(0, sep)) {
            case "rss" -> rss.handle(action, r);
            case "search" -> search.handle(action, r);
            case "torrentcreator" -> creator.handle(action, r);
            default -> throw new ApiError(404, "Endpoint does not exist");
        };
    }

    void close() {
        rss.close();
        search.close();
        creator.close();
    }

    String referer(String downloader) { return search.referer(downloader); }
    StringJoiner feedSummary() { return rss.summary(); }
    record ArticleRow(String path, String id, String title, String torrentUrl, boolean read) {}
    List<ArticleRow> articles(String path, int offset) { return rss.articles(path, offset); }

    static void add(Context c, String session, String source, Map<String, String> params) throws Exception {
        String url = source.strip();
        if (!url.matches("(?i)(https?://|magnet:\\?).+"))
            throw new ApiError(400, "Invalid torrent URL");
        params.put("urls", url);
        c.torrents.handle("torrents/add", new Request(session, params, Map.of()));
    }

    static JsonObject read(Context c, String name) {
        Path file = c.dir.resolve(name);
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file)) {
                return JsonParser.parseReader(reader).getAsJsonObject();
            } catch (Exception e) {
                c.log("Unable to load " + name + ": " + e.getMessage());
            }
        }
        return new JsonObject();
    }

    static void save(Context c, String name, Object data) throws IOException {
        Path file = c.dir.resolve(name);
        Files.createDirectories(c.dir);
        Path temp = Files.createTempFile(c.dir, name, ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temp)) {
                GSON.toJson(data, writer);
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    static String value(JsonObject object, String key, String fallback) {
        JsonElement val = object.get(key);
        return val != null && val.isJsonPrimitive() ? val.getAsString() : fallback;
    }

    static boolean flag(JsonObject object, String key, boolean fallback) {
        return Boolean.parseBoolean(value(object, key, Boolean.toString(fallback)));
    }

    static int number(JsonObject obj, String key, int fallback) {
        try { return Integer.parseInt(value(obj, key, "")); }
        catch (NumberFormatException e) { return fallback; }
    }

    static URL http(String url) {
        try {
            URI u = URI.create(url);
            if (u.getHost() != null && ("http".equalsIgnoreCase(u.getScheme()) || "https".equalsIgnoreCase(u.getScheme())))
                return u.toURL();
        } catch (MalformedURLException | IllegalArgumentException ignored) {}
        throw new ApiError(409, "Invalid HTTP(S) feed URL.");
    }

    static RSSChannel[] channels(Context c, String url) throws Exception {
        URL source = http(url);
        for (int hops = 0; hops <= 5; ++hops) {
            HttpURLConnection conn = (HttpURLConnection) source.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml, */*");
            String cookies = c.cookiesFor(source.toExternalForm());
            if (!cookies.isEmpty()) conn.setRequestProperty("Cookie", cookies);
            try {
                int status = conn.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    // Re-evaluate domain and cookie policy for every redirect target.
                    source = http(new URL(source, conn.getHeaderField("Location")).toExternalForm());
                    continue;
                }
                try (InputStream in = conn.getInputStream()) {
                    byte[] data = in.readNBytes(8 * 1024 * 1024 + 1);
                    if (data.length > 8 * 1024 * 1024) throw new IOException("Feed too large");
                    if (new String(data, StandardCharsets.ISO_8859_1).replace("\0", "").contains("<!DOCTYPE"))
                        throw new IOException("Feed document types are not supported");
                    return c.pi.getUtilities().getRSSFeed(source, new ByteArrayInputStream(data)).getChannels();
                }
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("Too many feed redirects");
    }

    static String attr(SimpleXMLParserDocumentNode node, String key) {
        return node.getAttribute(key) == null ? "" : node.getAttribute(key).getValue();
    }

    static String child(SimpleXMLParserDocumentNode node, String name) {
        var element = node.getChild(name);
        return element == null ? "" : Objects.toString(element.getValue(), "").trim();
    }

    static String torrentUrl(RSSItem item) {
        var node = item.getNode();
        String magnet = child(node, "magnetURI");
        if (!magnet.isEmpty()) return magnet;
        String fallback = Objects.toString(item.getLink(), child(node, "link"));
        for (var n : node.getChildren()) {
            if ("enclosure".equalsIgnoreCase(n.getName()) && !attr(n, "url").isEmpty())
                return attr(n, "url");
            if ("link".equalsIgnoreCase(n.getName()) && !attr(n, "href").isEmpty()) {
                if ("enclosure".equalsIgnoreCase(attr(n, "rel"))) return attr(n, "href");
                if (fallback.isEmpty()) fallback = attr(n, "href");
            }
        }
        return fallback;
    }
}
