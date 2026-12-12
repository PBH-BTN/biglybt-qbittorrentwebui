package com.ghostchu.biglybtplug.qbtwebui;

import com.google.gson.JsonParseException;
import com.google.gson.JsonObject;
import io.javalin.Javalin;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.util.thread.QueuedThreadPool;

import java.io.*;
import java.net.*;
import java.util.*;

final class Listener {
    private final Context c;
    private final Javalin server;
    private ServerConnector connector;
    private final boolean tls;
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
        tls = settings.get("use_https").getAsBoolean();
        var ssl = tls ? Certificates.load(settings) : null;
        address = host + ":" + port;
        // Jetty discovers services via the thread context loader. Startup can
        // run on BiglyBT's own configuration thread when the address changes.
        Thread thread = Thread.currentThread();
        ClassLoader prior = thread.getContextClassLoader();
        thread.setContextClassLoader(getClass().getClassLoader());
        try {
            server = Javalin.create(config -> {
                config.startup.showJavalinBanner = false;
                config.startup.showOldJavalinVersionWarning = false;
                config.startup.startupWatcherEnabled = false;
                config.http.maxRequestSize = 64L << 20;
                var workers = new QueuedThreadPool(48,4,30000);
                workers.setName("qbtwebui-http-" + port);
                workers.setDaemon(true);
                config.jetty.threadPool = workers;
                config.jetty.modifyServer(jetty -> {
                    jetty.setStopTimeout(4000);
                    jetty.setStopAtShutdown(false);
                });
                config.jetty.addConnector((jetty,http) -> {
                    http.setSendServerVersion(false);
                    http.setRequestHeaderSize(32768);
                    var http11 = new HttpConnectionFactory(http);
                    if (ssl == null) connector = new ServerConnector(jetty,1,1,http11);
                    else {
                        var factory = new SslContextFactory.Server();
                        factory.setSslContext(ssl);
                        http.addCustomizer(new SecureRequestCustomizer());
                        connector = new ServerConnector(jetty,1,1,
                                new SslConnectionFactory(factory,http11.getProtocol()),http11);
                    }
                    connector.setHost(bind.getHostAddress());
                    connector.setPort(port);
                    connector.setIdleTimeout(30000);
                    return connector;
                });
                // Authentication and routing need the original encoded URI and
                // stream, including for qBittorrent's multipart upload format.
                config.routes.before(ctx -> {
                    handle(ctx);
                    ctx.skipRemainingHandlers();
                });
            });
            try { server.start(); }
            catch (RuntimeException | LinkageError failure) {
                try { server.stop(); } catch (RuntimeException ignored) {}
                throw failure;
            }
        } finally { thread.setContextClassLoader(prior); }
    }

    void close() { server.stop(); }

    void retire() {
        // A preferences POST can replace its own listener. Free the port now
        // and let Jetty drain that response on a separate lifecycle thread.
        connector.close();
        Thread drain = new Thread(this::close, "qbtwebui-http-drain");
        drain.setDaemon(true);
        drain.start();
    }

    private record Incoming(String method, String url, Map<?,?> headers, InputStream in, InetAddress ip, InetAddress local) {}

    private void handle(io.javalin.http.Context ctx) throws IOException {
        var req = ctx.req();
        Map<String,String> headers = new HashMap<>();
        for (var names = req.getHeaderNames(); names.hasMoreElements();) {
            String name = names.nextElement();
            headers.put(name.toLowerCase(Locale.ROOT),req.getHeader(name));
        }
        String path = req.getRequestURI();
        if (req.getQueryString() != null) path += "?" + req.getQueryString();
        var reply = respond(new Incoming(req.getMethod(),path,headers,req.getInputStream(),
                InetAddress.getByName(req.getRemoteAddr()),InetAddress.getByName(req.getLocalAddr())));
        reply.write(ctx,"HEAD".equals(req.getMethod()));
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
        boolean secure = tls || proxy && "https".equalsIgnoreCase(header(headers,"x-forwarded-proto"));
        validate(host,secure,headers,bearer,req.local());
        String sid = c.access.identify(ip,header(headers,"cookie"),auth,cookieName);

        Reply reply;
        if (path.startsWith("/api/biglybt/v1/")) {
            if (sid.isEmpty()) throw new ApiError(403,"Forbidden");
            String route = path.substring("/api/biglybt/v1/".length());
            boolean desktop = route.startsWith("desktop/");
            boolean navigation = route.startsWith("navigation/");
            if ((desktop || navigation) && !bearer) validateOrigin(host,secure,headers);
            if (desktop && bearer) throw new ApiError(403,"Password login required");
            boolean write = switch (route) {
                case "desktop/status","desktop/views","desktop/windows","desktop/frame","desktop/changes",
                     "desktop/menu","navigation/list" -> false;
                case "desktop/acquire","desktop/release","desktop/revoke","desktop/configure","desktop/input",
                     "desktop/window","desktop/open","desktop/close","navigation/invoke" -> true;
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
            reply = desktop ? c.desktop.handle(route,r) : navigation ? c.navigation.handle(route,r)
                    : route.startsWith("menus/") ? c.hostMenus.handle(route,r) : c.hostSettings.handle(route,r);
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
                if (sid.isEmpty() || !c.access.authenticated(sid) && !r.get("password").isEmpty())
                    sid = c.access.login(ip.getHostAddress(),r.get("username"),r.get("password"));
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
        if (!bearer && c.settings.flag("web_ui_csrf_protection_enabled")) validateOrigin(authority,secure,headers);
    }

    private void validateOrigin(String authority, boolean secure, Map<?,?> headers) {
            if ("cross-site".equals(header(headers,"sec-fetch-site"))) throw new ApiError(401,"Invalid origin");
            for (String key : List.of("origin","referer")) {
                String v = header(headers,key);
                if (v.isEmpty()) continue;
                URI uri = URI.create(v);
                if (!authority.equalsIgnoreCase(uri.getRawAuthority()) || !(secure ? "https" : "http").equalsIgnoreCase(uri.getScheme()))
                    throw new ApiError(401,"Invalid origin");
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
