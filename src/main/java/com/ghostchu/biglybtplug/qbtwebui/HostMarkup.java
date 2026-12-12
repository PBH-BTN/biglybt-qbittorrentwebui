package com.ghostchu.biglybtplug.qbtwebui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Render host-provided descriptions without interpreting arbitrary HTML. */
final class HostMarkup {
    private HostMarkup() {}

    private static final Pattern EMBEDDED_SECRET = Pattern.compile(
            "(?i)\\w{1,20}://[^\\s/?#]+@|(?:pass(?:word|wd|key)?|pwd|token|cookie|secret|authorization|key|auth|sid|密码|密钥)"
                    + "\\s*[:=：]\\s*\\S+|/[a-f0-9]{24,}/|-----BEGIN .*PRIVATE KEY");

    static boolean unsafeText(String text) {
        return text != null && EMBEDDED_SECRET.matcher(text).find();
    }

    static boolean safeLink(String text) {
        if (text == null || unsafeText(text)) return false;
        try {
            URI uri = URI.create(text);
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null
                    && !unsafeText(uri.getQuery()) && !unsafeText(uri.getFragment()) && !unsafeText(uri.getPath());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    // PIF uses SWT Link markup in labels and read-only descriptions. Parse only
    // this small vocabulary. In particular "<none>" is a literal proxy username.
    private static final Pattern ANCHOR = Pattern.compile("(?i)<a\\s+([^<>]*+)>([^<>]*+)</a\\s*>");
    private static final Pattern HREF = Pattern.compile("(?i)(?:^|\\s)href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"']+))");
    private static final Pattern BREAK = Pattern.compile("(?i)<br\\s*/?>");
    private static final Pattern STYLE = Pattern.compile("(?i)</?(?:b|i|u|em|strong)\\s*>");

    private static String unescape(String text) {
        return text.replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", "\u00a0").replace("&amp;", "&");
    }

    static String plainText(String text) {
        if (text == null || text.indexOf('<') < 0) return text;
        text = BREAK.matcher(STYLE.matcher(text).replaceAll("")).replaceAll("\n");
        return unescape(ANCHOR.matcher(text).replaceAll("$2"));
    }

    // Keep a plain string for search, controls and older clients. Only validated
    // links get a structured representation. Never parse an editable value.
    static void displayText(JsonObject row, String key, String text) {
        row.addProperty(key, plainText(text));
        if (text.indexOf('<') < 0) return;
        Matcher anchors = ANCHOR.matcher(BREAK.matcher(STYLE.matcher(text).replaceAll("")).replaceAll("\n"));
        JsonArray parts = new JsonArray();
        StringBuilder pending = new StringBuilder();
        boolean linked = false;
        while (anchors.find()) {
            Matcher attr = HREF.matcher(anchors.group(1));
            String caption = unescape(anchors.group(2));
            String url = null;
            if (attr.find()) {
                String raw = attr.group(1) != null ? attr.group(1) : attr.group(2) != null ? attr.group(2) : attr.group(3);
                url = unescape(raw.strip());
            }
            if (!safeLink(url) || caption.isBlank()) {
                anchors.appendReplacement(pending, "$2");
                continue;
            }
            anchors.appendReplacement(pending, "");
            if (!pending.isEmpty()) parts.add(unescape(pending.toString()));
            pending.setLength(0);
            JsonObject link = new JsonObject();
            link.addProperty("text", caption);
            link.addProperty("url", url);
            parts.add(link);
            linked = true;
        }
        if (linked) {
            anchors.appendTail(pending);
            if (!pending.isEmpty()) parts.add(unescape(pending.toString()));
            row.add(key + "Parts", parts);
        }
    }
}
