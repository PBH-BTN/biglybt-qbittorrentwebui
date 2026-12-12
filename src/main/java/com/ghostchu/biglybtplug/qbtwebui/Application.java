package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.PluginManager;
import com.biglybt.pif.download.DownloadCompletionListener;
import com.google.gson.*;
import jakarta.mail.*;
import jakarta.mail.internet.*;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.net.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static java.nio.charset.StandardCharsets.UTF_8;

final class Application {
    private final Context c;
    private final DownloadCompletionListener completion;
    private JsonObject client;
    private volatile JsonArray cookies;
    Application(Context c) throws IOException {
        this.c = c;
        client = c.load("client.json");
        var jar = c.load("cookies.json");
        cookies = jar.has("cookies") ? jar.getAsJsonArray("cookies") : new JsonArray();
        completion = d -> {
            if (c.settings.flag("mail_notification_enabled")) {
                c.executor.execute(() -> {
                    try { sendMail("Download complete: " + d.getName()); }
                    catch (Exception e) { c.log("Email failed: " + e.getClass().getSimpleName()); }
                });
            }
        };
        c.pi.getDownloadManager().getGlobalDownloadEventNotifier().addCompletionListener(completion);
    }

    void close() { c.pi.getDownloadManager().getGlobalDownloadEventNotifier().removeCompletionListener(completion); }
    private static final Map<String,Object> UI_FIELDS = Map.ofEntries(
            Map.entry("qbt_date_format","default"),Map.entry("qbt_color_scheme","default"),
            Map.entry("qbt_display_density","default"),Map.entry("qbt_full_url_tracker_column",false),
            Map.entry("qbt_use_virtual_list",true),Map.entry("qbt_add_new_torrent_dialog_enabled",true),
            Map.entry("qbt_hide_zero_status_filters",false),Map.entry("qbt_use_alt_row_colors",false),
            Map.entry("qbt_dblclick_download","1"), Map.entry("qbt_dblclick_complete","1"),Map.entry("qbt_dblclick_filter","1"));
    static final String[] UI_KEYS = UI_FIELDS.keySet().stream().sorted().toArray(String[]::new);
    synchronized JsonObject guiPrefs() {
        JsonObject out = c.prefs();
        UI_FIELDS.forEach((key, initial) -> {
            var v = client.get(key);
            out.add(key,v != null && v.isJsonPrimitive() && (v.getAsJsonPrimitive().isBoolean()==(initial instanceof Boolean))
                    ? v : Helpers.GSON.toJsonTree(initial));
        });
        return out;
    }

    synchronized void setUI(JsonObject values) {
        if (values.size()==0) return;
        for (String key : List.of("qbt_color_scheme","qbt_display_density"))
            if (values.has(key) && values.get(key).getAsString().equals("default")) values.add(key,JsonNull.INSTANCE);
        clientData("clientdata/store",new Request("gui", Map.of("data",Helpers.GSON.toJson(values)),Map.of()));
    }
    Reply handle(String path,Request r) throws Exception {
        return switch(path) {
            case "app/version" -> Reply.text("v5.3.1");
            case "app/webapiVersion" -> Reply.text("2.16.2");
            case "app/buildInfo" -> {
                String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
                yield Reply.json(Map.of("qt","","libtorrent","","boost","","openssl","","zlib","",
                        "bitness",Integer.parseInt(System.getProperty("sun.arch.data.model","64")),
                        "platform",os.startsWith("win")?"windows":os.startsWith("mac")?"macos":"linux",
                        "biglybt",c.pi.getApplicationVersion(),"java",System.getProperty("java.version")));
            }
            case "app/processInfo" -> Reply.json(Map.of("launch_time",ManagementFactory.getRuntimeMXBean().getStartTime()/1000));
            case "app/defaultSavePath" -> Reply.text(c.savePath());
            case "app/preferences" -> {
                var prefs = c.prefs();
                prefs.add("biglybt_editable",Helpers.GSON.toJsonTree(Settings.EDITABLE));
                yield Reply.json(prefs);
            }
            case "app/setPreferences" -> {
                c.settings.change(JsonParser.parseString(r.require("json")).getAsJsonObject());
                yield Reply.ok();
            }
            case "app/getDirectoryContent" -> directory(r);
            case "app/getFreeSpaceAtPath" -> {
                File p = new File(r.require("path")).getAbsoluteFile();
                while (p != null && !p.exists()) p = p.getParentFile();
                yield Reply.text(Long.toString(p == null ? -1 : p.getUsableSpace()));
            }
            case "app/networkInterfaceList","app/networkInterfaceAddressList" -> interfaces(path.endsWith("AddressList"),r);
            case "app/rotateAPIKey" -> Reply.json(Map.of("apiKey",c.access.rotate(true)));
            case "app/deleteAPIKey" -> { c.access.rotate(false); yield Reply.ok().status(204); }
            case "app/cookies" -> Reply.json(cookies);
            case "app/setCookies" -> {
                setCookies(JsonParser.parseString(r.require("cookies")).getAsJsonArray());
                yield Reply.ok();
            }
            case "app/shutdown" -> {
                c.executor.schedule(() -> {
                    try { PluginManager.stopClient(); } catch (Exception e) { c.log("Shutdown declined by BiglyBT"); }
                },250,TimeUnit.MILLISECONDS);
                yield Reply.ok();
            }
            case "app/sendTestEmail" -> { sendMail("Test message from qBittorrent WebUI for BiglyBT"); yield Reply.ok(); }
            case "clientdata/load","clientdata/store" -> clientData(path,r);
            case "log/main","log/peers" -> log(path,r);
            default -> throw new ApiError(404,"Not Found");
        };
    }

    private synchronized Reply clientData(String path,Request r) {
        if (path.endsWith("/load")) {
            if (r.get("keys").isEmpty()) return Reply.json(client);
            var selected = new JsonObject();
            for (var el : JsonParser.parseString(r.get("keys")).getAsJsonArray()) {
                if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString())
                    throw new ApiError(400,"Expected string keys");
                if (client.has(el.getAsString())) selected.add(el.getAsString(),client.get(el.getAsString()));
            }
            return Reply.json(selected);
        }
        var next = client.deepCopy();
        for (var e : JsonParser.parseString(r.require("data")).getAsJsonObject().entrySet()) {
            if (e.getValue().isJsonNull()) next.remove(e.getKey()); else next.add(e.getKey(),e.getValue());
        }
        if (Helpers.GSON.toJson(next).getBytes(UTF_8).length > 1048576) throw new ApiError(409,"Client data exceeds 1 MiB");
        c.store("client.json",next);
        client = next;
        return Reply.ok().status(204);
    }

    private Reply log(String path,Request r) {
        int last = r.integer("last_known_id",-1);
        List<Map<String,Object>> out = new ArrayList<>();
        if (path.endsWith("/main")) {
            synchronized (c.messages) {
                if (r.bool("info",true)) for (var e : c.messages) if ((int)e.get("id") > last) out.add(e);
            }
        } else {
            int index = 0;
            for (var peer : c.pi.getIPFilter().getBlockedIPs()) {
                if (++index <= last) continue;
                out.add(Map.of("id",index,"ip",peer.getBlockedIP(),"blocked",true,"timestamp",peer.getBlockedTime()/1000,
                        "reason",peer.getBlockingRange() == null ? "" : Objects.toString(peer.getBlockingRange().getDescription(),"")));
            }
        }
        return Reply.json(out);
    }

    private static Reply directory(Request r) throws IOException {
        Path dir = Path.of(r.require("dirPath"));
        if (!dir.isAbsolute()) throw new ApiError(400,"Invalid directory path");
        if (!Files.isDirectory(dir)) throw new ApiError(404,"Directory does not exist");
        String mode = r.get("mode","all");
        if (!Set.of("all","dirs","files").contains(mode)) throw new ApiError(400,"Invalid mode");
        List<Object> result = new ArrayList<>();
        try (DirectoryStream<Path> children = Files.newDirectoryStream(dir)) {
            for (Path child : children) {
                try {
                    if (Files.isHidden(child)) continue;
                    var a = Files.readAttributes(child,BasicFileAttributes.class);
                    if (a.isDirectory() && mode.equals("files") || !a.isDirectory() && mode.equals("dirs")) continue;
                    if (r.bool("withMetadata",false)) {
                        var info = new LinkedHashMap<String,Object>();
                        info.put("name",child.getFileName().toString());
                        info.put("type",a.isDirectory()?"dir":"file");
                        if (!a.isDirectory()) info.put("size",a.size());
                        info.put("creation_date",a.creationTime().toMillis()/1000);
                        info.put("last_access_date",a.lastAccessTime().toMillis()/1000);
                        info.put("last_modification_date",a.lastModifiedTime().toMillis()/1000);
                        result.add(info);
                    } else result.add(child.toString().replace(File.separatorChar,'/'));
                } catch (NoSuchFileException | AccessDeniedException ignored) {}
            }
        }
        return Reply.json(result);
    }

    private static Reply interfaces(boolean addresses,Request r) throws SocketException {
        String filter = addresses ? r.require("iface") : "";
        List<Object> items = new ArrayList<>();
        for (var nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (nic.getInterfaceAddresses().isEmpty()) continue;
            if (!addresses) items.add(Map.of("name",nic.getDisplayName(),"value",nic.getName()));
            else if (filter.isEmpty() || nic.getName().equals(filter)) {
                for (var addr : Collections.list(nic.getInetAddresses())) items.add(addr.getHostAddress());
            }
        }
        return Reply.json(items);
    }

    synchronized void setCookies(JsonArray values) {
        for (var value : values) {
            JsonObject cookie = value.getAsJsonObject();
            for (String key : List.of("domain","path","name","value")) {
                if (!cookie.has(key) || cookie.get(key).getAsString().matches("(?s).*[\\r\\n].*"))
                    throw new ApiError(400,"Invalid cookie");
            }
            if (cookie.get("domain").getAsString().isBlank()) throw new ApiError(400,"Missing cookie domain");
        }
        JsonObject store = new JsonObject();
        store.add("cookies",values);
        c.store("cookies.json",store);
        cookies = values.deepCopy();
    }
    String cookieData() { return Helpers.GSON.toJson(cookies); }
    String cookiesFor(String url) {
        URI uri = URI.create(url);
        String host = uri.getHost();
        if (host == null) return "";
        StringJoiner result = new StringJoiner("; ");
        for (var value : cookies) {
            JsonObject item = value.getAsJsonObject();
            String domain = item.get("domain").getAsString().toLowerCase(Locale.ROOT);
            String path = item.get("path").getAsString();
            if (!host.equalsIgnoreCase(domain) && !(domain.startsWith(".") &&
                    ("."+host.toLowerCase(Locale.ROOT)).endsWith(domain))) continue;
            if (!uri.getPath().startsWith(path)) continue;
            long exp = item.has("expirationDate") ? item.get("expirationDate").getAsLong() : 0;
            if (exp>0 && exp<System.currentTimeMillis()/1000) continue;
            result.add(item.get("name").getAsString()+"="+item.get("value").getAsString());
        }
        return result.toString();
    }

    void sendMail(String subject) throws MessagingException {
        Settings s = c.settings;
        String endpoint = s.string("mail_notification_smtp");
        String mode = s.string("mail_notification_encryption_type");
        if (endpoint.isBlank()) throw new ApiError(409,"Configure SMTP first");
        URI server = URI.create("smtp://" + endpoint);
        if (server.getHost() == null) throw new ApiError(400,"Invalid SMTP server");
        Properties props = new Properties();
        props.setProperty("mail.smtp.host",server.getHost());
        props.setProperty("mail.smtp.port",""+(server.getPort()>0 ? server.getPort() : mode.equals("SMTPS")?465:mode.equals("STARTTLS")?587:25));
        props.setProperty("mail.smtp.ssl.enable",String.valueOf(mode.equals("SMTPS")));
        props.setProperty("mail.smtp.ssl.checkserveridentity","true");
        props.setProperty("mail.smtp.starttls.enable",String.valueOf(mode.equals("STARTTLS")));
        props.setProperty("mail.smtp.starttls.required",String.valueOf(mode.equals("STARTTLS")));
        props.setProperty("mail.smtp.connectiontimeout","10000");
        props.setProperty("mail.smtp.timeout","10000");
        boolean auth = s.flag("mail_notification_auth_enabled");
        props.setProperty("mail.smtp.auth",String.valueOf(auth));
        ClassLoader prev = Thread.currentThread().getContextClassLoader();
        try {
            Thread.currentThread().setContextClassLoader(getClass().getClassLoader());
            Session session = Session.getInstance(props);
            MimeMessage message = new MimeMessage(session);
            message.setFrom(new InternetAddress(s.string("mail_notification_sender")));
            message.setRecipients(Message.RecipientType.TO,s.string("mail_notification_email"));
            message.setSubject(subject.replaceAll("[\\r\\n]"," "), "UTF-8");
            message.setText(subject,"UTF-8");
            if (auth) Transport.send(message,s.string("mail_notification_username"),s.string("mail_notification_password"));
            else Transport.send(message);
        } finally { Thread.currentThread().setContextClassLoader(prev); }
    }
}
