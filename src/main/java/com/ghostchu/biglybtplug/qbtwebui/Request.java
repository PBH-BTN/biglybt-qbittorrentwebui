package com.ghostchu.biglybtplug.qbtwebui;

import java.io.*;
import java.net.URLDecoder;
import java.util.*;
import java.util.regex.*;
import static java.nio.charset.StandardCharsets.*;

public final class Request {
    private static final int MAX_BODY = 64 * 1024 * 1024;
    private static final Pattern PARAM = Pattern.compile(";\\s*([\\w-]+)=(?:\"([^\"]*)\"|([^;\\r\\n]+))");

    public final String session;
    public final Map<String, String> params;
    public final Map<String, byte[]> files;

    public Request(String session, Map<String, String> params, Map<String, byte[]> files) {
        this.session = session;
        this.params = params;
        this.files = files;
    }

    public String get(String key) { return get(key, ""); }
    public String get(String key, String fallback) { return params.getOrDefault(key, fallback); }
    public String require(String key) {
        if (!params.containsKey(key)) throw new ApiError(400, "Missing parameter: " + key);
        return get(key);
    }
    public boolean bool(String key, boolean fallback) {
        return switch (get(key).toLowerCase(Locale.ROOT)) {
            case "true", "1", "yes", "on" -> true;
            case "false", "0", "no", "off" -> false;
            default -> fallback;
        };
    }
    public int integer(String key, int fallback) {
        try { return Integer.parseInt(get(key)); } catch (NumberFormatException e) { return fallback; }
    }
    public long number(String key, long fallback) {
        try { return Long.parseLong(get(key)); } catch (NumberFormatException e) { return fallback; }
    }

    static Request parse(String sid, String query, String type, InputStream in) throws IOException {
        return parse(sid,query,type,in,MAX_BODY);
    }

    static Request parse(String sid, String query, String type, InputStream in, int maxSize) throws IOException {
        Request r = new Request(sid, new LinkedHashMap<>(), new LinkedHashMap<>());
        if (in == null) {
            r.form(query);
        } else {
            byte[] body = in.readNBytes(maxSize + 1);
            if (body.length > maxSize) throw new ApiError(413, "Payload too large");
            if (type.regionMatches(true, 0, "multipart/form-data", 0, 19)) {
                String boundary = attribute(type, "boundary");
                if (boundary == null || boundary.isBlank() || boundary.length() > 200)
                    throw new ApiError(400, "Missing multipart boundary");
                r.multipart(body, boundary);
            } else {
                r.form(new String(body, UTF_8));
            }
        }
        return r;
    }

    private void form(String value) {
        for (String pair : value.split("&")) {
            if (pair.isEmpty()) continue;
            int i = pair.indexOf('=');
            String key = i < 0 ? pair : pair.substring(0,i);
            params.put(URLDecoder.decode(key, UTF_8), i < 0 ? "" : URLDecoder.decode(pair.substring(i+1), UTF_8));
        }
    }

    private static String attribute(String header, String key) {
        Matcher m = PARAM.matcher(header);
        while (m.find()) {
            if (key.equalsIgnoreCase(m.group(1))) return m.group(2) != null ? m.group(2) : m.group(3).trim();
        }
        return null;
    }

    private void multipart(byte[] bytes, String boundary) {
        // Single-byte indexing keeps arbitrary bencoded payloads intact.
        String raw = new String(bytes, ISO_8859_1);
        String delim = "--" + boundary;
        int pos = raw.indexOf(delim);
        int count = 0;
        while (pos >= 0) {
            pos += delim.length();
            if (raw.startsWith("--",pos)) return;
            int headEnd = raw.indexOf("\r\n\r\n", pos);
            if (++count > 2048 || headEnd < 0 || headEnd - pos > 16384) break;
            String header = new String(bytes, pos, headEnd-pos, UTF_8);
            String key = attribute(header, "name");
            String filename = attribute(header, "filename");
            int start = headEnd+4;
            int end = raw.indexOf("\r\n" + delim, start);
            if (end < 0 || key == null) break;
            if (filename != null && !filename.isEmpty()) {
                if (end-start > 32*1024*1024) throw new ApiError(413, "File too large");
                files.put(filename, Arrays.copyOfRange(bytes, start, end));
            } else {
                params.put(key, new String(bytes,start,end-start,UTF_8));
            }
            pos = end+2;
        }
        throw new ApiError(400, "Invalid multipart data");
    }
}
