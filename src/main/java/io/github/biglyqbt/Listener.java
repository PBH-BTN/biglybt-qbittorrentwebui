package io.github.biglyqbt;

import com.biglybt.pif.tracker.Tracker;
import com.biglybt.pif.tracker.web.*;
import com.google.gson.JsonParseException;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.*;
import java.nio.file.Files;
import java.io.*;
import java.net.*;
import java.util.*;

final class Listener implements TrackerWebPageGenerator {
    private final Context c;
    private final TrackerWebContext server;
    private final HttpsServer tls;
    private final Properties routes = new Properties();
    private final String cookieName;
    final String address;

    Listener(Context c, JsonObject settings) throws Exception {
        this.c = c;
        String host = settings.get("web_ui_address").getAsString();
        int port = settings.get("web_ui_port").getAsInt();
        try (InputStream in = getClass().getResourceAsStream("/routes.properties")) {
            routes.load(in);
        }
        cookieName = "QBT_SID_" + port;
        InetAddress bind = InetAddress.getByName(host.equals("*") ? "0.0.0.0" : host);
        if (settings.get("use_https").getAsBoolean()) {
            // PIF PR_HTTPS cannot select a per-listener certificate chain.
            var ssl = Certificates.load(settings);
            server = null;
            tls = HttpsServer.create(new InetSocketAddress(bind,port),64);
            tls.setHttpsConfigurator(new HttpsConfigurator(ssl));
            tls.setExecutor(c.executor);
            tls.createContext("/",this::handleTls);
            tls.start();
        } else {
            tls = null;
            server = c.pi.getTracker().createWebContext("qBittorrent WebUI", port, Tracker.PR_HTTP,
                    bind, Map.of(Tracker.PR_NON_BLOCKING,false));
            server.setEnableKeepAlive(false);
            server.addPageGenerator(this);
        }
        address = host + ":" + port;
    }
    void close() {
        if (server != null) server.destroy();
        if (tls != null) tls.stop(0);
    }

    // HttpsServer.stop waits for the current exchange. A preferences POST may itself
    // be that exchange, so let a separate thread drain it after releasing the socket.
    void retire() {
        if (tls == null) { close(); return; }
        Thread drain = new Thread(() -> tls.stop(2), "qbtwebui-https-drain");
        drain.setDaemon(true);
        drain.start();
        try {
            for (int n = 0; n < 50 && drain.isAlive(); n++) {
                try (ServerSocket probe = new ServerSocket()) {
                    probe.setReuseAddress(true);
                    probe.bind(tls.getAddress());
                    break;
                } catch (IOException busy) { Thread.sleep(10); }
            }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private record Incoming(String method, String url, Map<?,?> headers, InputStream in, InetAddress ip, InetAddress local) {}

    private void handleTls(HttpExchange exchange) throws IOException {
        try (exchange) {
            Map<String,String> headers = new HashMap<>();
            exchange.getRequestHeaders().forEach((k,v)->headers.put(k.toLowerCase(Locale.ROOT),v.get(0)));
            Reply reply = respond(new Incoming(exchange.getRequestMethod(),exchange.getRequestURI().toASCIIString(),
                    headers, exchange.getRequestBody(),exchange.getRemoteAddress().getAddress(),exchange.getLocalAddress().getAddress()));
            reply.headers.putIfAbsent("Cache-Control","no-store");
            reply.headers.put("X-Content-Type-Options","nosniff");
            reply.headers.forEach((k,v)->exchange.getResponseHeaders().set(k,v));
            long len = reply.path == null ? reply.data.length : Files.size(reply.path);
            if ("HEAD".equals(exchange.getRequestMethod()) || reply.code==204 || reply.code==304 || len==0) len=-1;
            exchange.sendResponseHeaders(reply.code,len);
            if (len>0) {
                if (reply.path!=null) Files.copy(reply.path,exchange.getResponseBody());
                else exchange.getResponseBody().write(reply.data);
            }
        }
    }

    @Override public boolean generate(TrackerWebPageRequest req, TrackerWebPageResponse res) throws IOException {
        String method = req.getHeader().split(" ",2)[0];
        var reply = respond(new Incoming(method,req.getURL(),req.getHeaders(),req.getInputStream(),
                req.getClientAddress2().getAddress(),req.getLocalAddress().getAddress()));
        reply.write(res.getRawOutputStream(),method.equals("HEAD"));
        return true;
    }

    private Reply respond(Incoming req) {
        Reply reply;
        try {
            reply = process(req);
        } catch (ApiError e) {
            reply = Reply.text(Objects.toString(e.getMessage(),"")).status(e.status);
        } catch (IllegalArgumentException | JsonParseException | IllegalStateException e) {
            reply = Reply.text("Bad Request").status(400);
        } catch (Exception | LinkageError e) {
            c.log("Request failed: " + e.getClass().getSimpleName() + " at " +
                    (e.getStackTrace().length == 0 ? "unknown" : e.getStackTrace()[0]));
            reply = Reply.text("Internal Server Error").status(500);
        }
        if (c.settings.flag("web_ui_clickjacking_protection_enabled")) {
            reply.header("X-Frame-Options","SAMEORIGIN");
            reply.header("Content-Security-Policy","frame-ancestors 'self'");
        }
        if (c.settings.flag("web_ui_use_custom_http_headers_enabled")) {
            for (String line : c.settings.string("web_ui_custom_http_headers").split("\\R")) {
                String[] pair = line.split(":",2);
                if (pair.length == 2 && pair[0].matches("(?i)X-[a-z0-9-]+")) reply.header(pair[0],pair[1].trim());
            }
        }
        return reply;
    }

    private static String header(Map<?,?> h,String key) { return Objects.toString(h.get(key), ""); }

    private Reply process(Incoming req) throws Exception {
        Map<?,?> headers = req.headers();
        String method = req.method();
        if (!Set.of("GET","HEAD","POST").contains(method)) throw new ApiError(405,"Method Not Allowed");
        String[] url = req.url().split("\\?",2);
        String path = url[0];
        String auth = header(headers,"authorization");
        boolean bearer = auth.regionMatches(true,0,"Bearer ",0,7);
        InetAddress ip = req.ip();
        boolean proxy = c.settings.flag("web_ui_reverse_proxy_enabled") &&
                Access.listed(ip,c.settings.string("web_ui_reverse_proxies_list"));
        if (proxy) {
            String[] ips = header(headers,"x-forwarded-for").split(",");
            for (int i = ips.length-1; i >= 0; i--) {
                String part = ips[i].trim();
                if (!part.matches("[0-9a-fA-F:.]+")) break;
                ip = InetAddress.getByName(part);
                if (!Access.listed(ip,c.settings.string("web_ui_reverse_proxies_list"))) break;
            }
        }
        String host = header(headers,"host");
        if (proxy && !header(headers,"x-forwarded-host").isBlank()) host = header(headers,"x-forwarded-host");
        boolean secure = tls != null || proxy && "https".equalsIgnoreCase(header(headers,"x-forwarded-proto"));
        validate(host,secure,headers,bearer,req.local());
        String sid = c.access.identify(ip,header(headers,"cookie"),auth,cookieName);

        Reply reply;
        if (path.startsWith("/api/biglybt/v1/")) {
            if (sid.isEmpty()) throw new ApiError(403,"Forbidden");
            String route = path.substring("/api/biglybt/v1/".length());
            boolean write = switch (route) {
                case "config/sections", "config/parameters", "menus/list" -> false;
                case "config/update", "config/action", "menus/invoke" -> true;
                default -> throw new ApiError(404,"Not Found");
            };
            if (!method.equals(write ? "POST" : "GET")) throw new ApiError(405,"Method Not Allowed");
            if (write && (url.length > 1 || !header(headers,"content-type").split(";",2)[0].trim()
                    .equalsIgnoreCase("application/x-www-form-urlencoded")))
                throw new ApiError(400,"Expected form body");
            Request r = Request.parse(sid, url.length > 1 ? url[1] : "", header(headers,"content-type"),
                    write ? req.in() : null, 1024 * 1024);
            reply = route.startsWith("menus/") ? c.hostMenus.handle(route,r) : c.hostSettings.handle(route,r);
            reply.header("Cache-Control","no-store");
        } else if (!path.startsWith("/api/v2/")) {
            if (bearer) throw new ApiError(404,"Not Found");
            reply = c.ui.get(path,!sid.isEmpty());
        } else {
            String route = path.substring(8);
            if (bearer && route.startsWith("auth/") || sid.isEmpty() && !route.equals("auth/login"))
                throw new ApiError(403,"Forbidden");
            if (!routes.containsKey(route)) throw new ApiError(404,"Not Found");
            if (!method.equals("POST") && routes.getProperty(route).equals("POST"))
                throw new ApiError(405,"Method Not Allowed");
            Request r = Request.parse(sid,url.length > 1 ? url[1] : "",header(headers,"content-type"),
                    method.equals("POST") ? req.in() : null);
            if (route.equals("auth/login")) {
                if (sid.isEmpty()) sid = c.access.login(ip.getHostAddress(),r.get("username"),r.get("password"));
                reply = Reply.ok().status(204);
            } else if (route.equals("auth/logout")) {
                c.access.logout(sid);
                sid = "";
                reply = Reply.ok().header("Set-Cookie",cookieName+"=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax");
            } else {
                reply = dispatch(route,r);
            }
        }
        if (!bearer && !sid.isEmpty()) {
            int timeout = c.settings.integer("web_ui_session_timeout");
            reply.header("Set-Cookie",cookieName+"="+sid+"; Path=/; HttpOnly; SameSite=Lax; Max-Age="
                    + (timeout <= 0 ? 31536000 : timeout)
                    + (secure && c.settings.flag("web_ui_secure_cookie_enabled") ? "; Secure" : ""));
        }
        return reply;
    }

    private void validate(String authority, boolean secure, Map<?,?> headers, boolean bearer, InetAddress local) {
        URI request = URI.create((secure ? "https://" : "http://") + authority);
        String host = request.getHost();
        if (host == null || request.getUserInfo()!=null || !authority.equals(request.getRawAuthority()))
            throw new ApiError(401,"Invalid host");
        if (c.settings.flag("web_ui_host_header_validation_enabled")) {
            var allowed = Arrays.asList(c.settings.string("web_ui_domain_list").toLowerCase(Locale.ROOT).split("[,;\\s]+"));
            boolean valid = allowed.contains("*") || allowed.contains(host.toLowerCase(Locale.ROOT))
                    || host.equalsIgnoreCase("localhost") || host.equalsIgnoreCase(c.settings.string("web_ui_address"));
            if (!valid && host.matches("[\\[\\]a-fA-F\\d.:]+")) {
                try { valid = InetAddress.getByName(host).equals(local); } catch (UnknownHostException ignored) {}
            }
            if (!valid) throw new ApiError(401,"Invalid host");
        }
        if (!bearer && c.settings.flag("web_ui_csrf_protection_enabled")) {
            if ("cross-site".equals(header(headers,"sec-fetch-site"))) throw new ApiError(401,"Invalid origin");
            for (String key : List.of("origin","referer")) {
                String v = header(headers,key);
                if (v.isEmpty()) continue;
                URI uri = URI.create(v);
                if (!authority.equalsIgnoreCase(uri.getRawAuthority()) || !request.getScheme().equalsIgnoreCase(uri.getScheme()))
                    throw new ApiError(401,"Invalid origin");
            }
        }
    }

    private Reply dispatch(String route, Request r) throws Exception {
        return switch (route.split("/",2)[0]) {
            case "transfer","sync" -> c.views.handle(route,r);
            case "rss","search","torrentcreator" -> c.extras.handle(route,r);
            case "torrents" -> switch (route.substring(9)) {
                case "SSLParameters", "setSSLParameters" -> throw new ApiError(501,"Per-torrent SSL is unavailable");
                case "count","info","properties","trackers","files","webseeds","pieceHashes","pieceStates",
                     "pieceAvailability","uploadLimit","downloadLimit","setCategory","createCategory","editCategory",
                     "removeCategories","categories","addTags","setTags","removeTags","createTags","deleteTags","tags"
                    -> c.views.handle(route,r);
                default -> c.torrents.handle(route,r);
            };
            default -> c.app.handle(route,r);
        };
    }
}
