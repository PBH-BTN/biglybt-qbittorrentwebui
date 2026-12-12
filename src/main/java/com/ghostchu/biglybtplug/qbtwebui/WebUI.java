package com.ghostchu.biglybtplug.qbtwebui;

import com.google.gson.*;
import java.io.*;
import java.net.URLDecoder;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.concurrent.ConcurrentHashMap;
import static java.nio.charset.StandardCharsets.UTF_8;

final class WebUI {
    private static final Pattern TR = Pattern.compile("QBT_TR\\((.*?)\\)QBT_TR\\[CONTEXT=(\\w+)\\]");
    private final Context c;
    private final String languages;
    private final List<String> locales;
    private final Map<String,byte[]> cache = new ConcurrentHashMap<>();
    private String locale;
    private String customRoot = "";
    private JsonObject translations;

    WebUI(Context c) throws IOException {
        this.c = c;
        locales = new String(resource("i18n/locales.txt"), UTF_8).lines().toList();
        StringBuilder html = new StringBuilder();
        for (String code : locales) {
            Locale lang = Locale.forLanguageTag(code.split("@")[0].replace('_','-'));
            html.append("<option value=\"").append(code).append("\">")
                    .append(lang.getDisplayName(lang)).append("</option>\n");
        }
        languages = html.toString();
    }

    private static byte[] resource(String path) throws IOException {
        try (InputStream in = WebUI.class.getResourceAsStream("/" + path)) {
            if (in == null) throw new ApiError(404, "Not Found");
            return in.readAllBytes();
        }
    }

    private static String htmlText(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // Read the versions from the packaged dependencies, including transitive Jetty.
    private static String dependencyVersion(String artifact) throws IOException {
        try (InputStream in = WebUI.class.getResourceAsStream("/META-INF/maven/" + artifact + "/pom.properties")) {
            if (in == null) return "—";
            Properties metadata = new Properties();
            metadata.load(in);
            return htmlText(metadata.getProperty("version", "—"));
        }
    }

    private static String notice(String file) throws IOException {
        return htmlText(new String(resource("META-INF/" + file), UTF_8));
    }

    private String about(String page) throws IOException {
        return page.replace("${PLUGIN_VERSION}", htmlText(Objects.toString(c.pi.getPluginVersion(), "—")))
                .replace("${JAVALIN_VERSION}", dependencyVersion("io.javalin/javalin"))
                .replace("${JETTY_VERSION}", dependencyVersion("org.eclipse.jetty/jetty-server"))
                .replace("${GSON_VERSION}", dependencyVersion("com.google.code.gson/gson"))
                .replace("${MAIL_VERSION}", dependencyVersion("org.eclipse.angus/jakarta.mail"))
                .replace("${ACTIVATION_VERSION}", dependencyVersion("org.eclipse.angus/angus-activation"))
                .replace("${QBT_AUTHORS}", notice("AUTHORS"))
                .replace("${QBT_COPYING}", notice("qBittorrent-COPYING"))
                .replace("${GPL_V2}", notice("COPYING.GPLv2"))
                .replace("${GPL_V3}", notice("COPYING.GPLv3"));
    }

    private String translate(String text) {
        return TR.matcher(text).replaceAll(match -> {
            String original = match.group(1);
            JsonElement translated = translations.get(match.group(2) + "\t" + original);
            return Matcher.quoteReplacement((translated == null ? original : translated.getAsString())
                    .replace("\"", "&#34;"));
        }).replace("${LANG}",locale.substring(0,2)).replace("${CACHEID}","531" + Integer.toUnsignedString(locale.hashCode(),36))
          .replace("${LANGUAGE_OPTIONS}", languages);
    }

    static Path checkFolder(String value) {
        Path dir = Path.of(value);
        if (!dir.isAbsolute() || !Files.isRegularFile(dir.resolve("public/index.html"))
                || !Files.isRegularFile(dir.resolve("private/index.html")))
            throw new ApiError(409,"Choose a WebUI folder containing public/index.html and private/index.html");
        return dir;
    }

    private byte[] read(String name) throws IOException {
        if (customRoot.isEmpty()) return resource(name);
        String relative = name.substring(4);
        Path base = checkFolder(customRoot).toRealPath();
        Path file = base.resolve(relative);
        if (!Files.isRegularFile(file)) throw new ApiError(404,"Not Found");
        Path real = file.toRealPath();
        if (!real.startsWith(base.resolve(relative.split("/",2)[0])) || Files.size(real)>10*1024*1024)
            throw new ApiError(403,"Forbidden");
        return Files.readAllBytes(real);
    }

    synchronized Reply get(String requestPath, boolean loggedIn) throws IOException {
        String path = requestPath.equals("/") ? "/index.html" : URLDecoder.decode(requestPath, UTF_8);
        if (!path.matches("/[A-Za-z0-9_@./ +-]+") || path.contains("..") || path.contains("/./"))
            throw new ApiError(400,"Invalid path");
        String current = c.settings.string("locale");
        String root = c.settings.flag("alternative_webui_enabled") ? c.settings.string("alternative_webui_path") : "";
        if (!root.equals(customRoot)) {
            customRoot = root;
            cache.clear();
        }
        if (!locales.contains(current)) current = "en";
        if (!current.equals(locale)) {
            translations = JsonParser.parseString(new String(resource("i18n/" + current + ".json"), UTF_8)).getAsJsonObject();
            locale = current;
            cache.clear();
        }
        String name = "www/" + (loggedIn ? "private" : "public") + path;
        String mime = switch (path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
            case "html" -> "text/html; charset=UTF-8";
            case "js" -> "application/javascript; charset=UTF-8";
            case "css" -> "text/css; charset=UTF-8";
            case "svg" -> "image/svg+xml";
            case "png" -> "image/png";
            case "gif" -> "image/gif";
            case "ico" -> "image/x-icon";
            case "txt" -> "text/plain; charset=UTF-8";
            case "woff2" -> "font/woff2";
            default -> "application/octet-stream";
        };
        byte[] bytes = cache.get(name);
        if (bytes == null) {
            try { bytes = read(name); }
            catch (ApiError missing) {
                if (!loggedIn) throw missing;
                bytes = read("www/public" + path);
            }
            if (mime.contains("charset")) {
                String text = translate(new String(bytes,UTF_8));
                if (customRoot.isEmpty() && name.equals("www/private/views/about.html")) text = about(text);
                bytes = text.getBytes(UTF_8);
            }
            if (customRoot.isEmpty()) cache.put(name,bytes);
        }
        Reply r = Reply.bytes(bytes,mime,null);
        if (mime.startsWith("image/")) r.header("Cache-Control", "private, max-age=604800");
        return r;
    }
}
