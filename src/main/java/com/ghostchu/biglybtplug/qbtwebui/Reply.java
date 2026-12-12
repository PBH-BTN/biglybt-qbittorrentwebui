package com.ghostchu.biglybtplug.qbtwebui;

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

    void write(io.javalin.http.Context ctx, boolean head) throws IOException {
        headers.putIfAbsent("Cache-Control","no-store");
        headers.put("X-Content-Type-Options","nosniff");
        ctx.status(code);
        headers.forEach((name,value) -> {
            if (value.indexOf('\r') < 0 && value.indexOf('\n') < 0) ctx.header(name,value);
        });
        if (code == 204 || code == 304) return;
        if (head) {
            ctx.res().setContentLengthLong(path == null ? data.length : Files.size(path));
            return;
        }
        if (path == null) ctx.result(data);
        else ctx.result(Files.newInputStream(path));
    }
}
