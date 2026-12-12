package io.github.biglyqbt;

import java.io.*;
import java.net.URLEncoder;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.*;

public final class Reply {
    int code = 200;
    byte[] data;
    Path path;
    final Map<String,String> headers = new LinkedHashMap<>();

    private Reply(String mime, String filename) {
        headers.put("Content-Type", mime);
        if (filename != null) {
            String safe = filename.replaceAll("[\\p{Cntrl}\"\\\\/]", "_");
            headers.put("Content-Disposition", "attachment; filename=\"" + safe.replaceAll("[^ -~]", "_")
                    + "\"; filename*=UTF-8''" + URLEncoder.encode(safe, UTF_8).replace("+","%20"));
        }
    }

    public static Reply json(Object value) {
        return bytes(Helpers.GSON.toJson(value).getBytes(UTF_8), "application/json", null);
    }
    public static Reply text(String value) {
        return bytes(value.getBytes(UTF_8), "text/plain; charset=UTF-8", null);
    }
    public static Reply ok() { return text(""); }
    public static Reply bytes(byte[] data, String mime, String filename) {
        Reply r = new Reply(mime, filename);
        r.data = data;
        return r;
    }
    public static Reply file(Path path, String mime, String filename) {
        Reply r = new Reply(mime, filename);
        r.path = path;
        return r;
    }
    public Reply status(int code) { this.code = code; return this; }
    Reply header(String key, String value) { headers.put(key, value); return this; }

    // PIF's regular response buffers streams and does not preserve every API status.
    void write(OutputStream out, boolean head) throws IOException {
        String reason = switch (code) {
            case 200 -> "OK";
            case 202 -> "Accepted";
            case 204 -> "No Content";
            case 304 -> "Not Modified";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 409 -> "Conflict";
            case 413 -> "Content Too Large";
            case 415 -> "Unsupported Media Type";
            case 429 -> "Too Many Requests";
            case 501 -> "Not Implemented";
            case 503 -> "Service Unavailable";
            default -> "Internal Server Error";
        };
        boolean empty = code == 204 || code == 304;
        if (!empty) headers.put("Content-Length", Long.toString(path == null ? data.length : Files.size(path)));
        headers.put("Connection", "close");
        headers.putIfAbsent("Cache-Control", "no-store");
        headers.put("X-Content-Type-Options", "nosniff");
        StringBuilder h = new StringBuilder("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        headers.forEach((k,v) -> {
            if (v.indexOf('\r') < 0 && v.indexOf('\n') < 0) h.append(k).append(": ").append(v).append("\r\n");
        });
        out.write(h.append("\r\n").toString().getBytes(ISO_8859_1));
        if (!head && !empty) {
            if (path == null) out.write(data);
            else Files.copy(path, out);
        }
        out.flush();
    }
}
