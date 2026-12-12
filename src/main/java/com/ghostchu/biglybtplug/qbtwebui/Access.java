package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.PluginConfig;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.PBEKeySpec;

final class Access {
    private final Context c;
    private final PluginConfig cfg;
    private final SecureRandom random = new SecureRandom();
    private final Map<String,Long> sessions = new LinkedHashMap<>(16, .75f, true);
    private final Set<String> authenticated = new HashSet<>();
    synchronized boolean authenticated(String sid) { return authenticated.contains(sid); }
    private void drop(String sid) {
        authenticated.remove(sid);
        c.views.dropSession(sid);
        if (c.desktop != null) c.desktop.drop(sid);
    }
    private final Map<String,Failures> failures = new HashMap<>();
    private record Failures(int count, long until) {}
    volatile String temporary = "";
    private volatile String password;
    private volatile String key;

    Access(Context c) {
        this.c = c;
        cfg = c.pi.getPluginconfig();
        password = cfg.getPluginStringParameter("password.hash", "");
        key = cfg.getPluginStringParameter("api.key", "");
        if (password.isEmpty()) {
            temporary = token(12);
            password = encode(temporary, token(16));
            c.logger.log("Temporary WebUI password for this session: " + temporary);
        }
    }

    private String token(int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    private static String encode(String value, String salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(value.toCharArray(),salt.getBytes(StandardCharsets.UTF_8),210000,256);
            return salt + ":" + Helpers.hex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
    private static boolean matches(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
    synchronized void resetPassword(String value) {
        if (value.length() < 6) throw new ApiError(400,"Password must be at least six characters");
        password = encode(value, token(16));
        temporary = "";
        cfg.setPluginParameter("password.hash",password);
        clearSessions();
    }
    synchronized void clearSessions() {
        sessions.keySet().forEach(this::drop);
        sessions.clear();
    }
    String key() { return key; }
    synchronized String rotate(boolean enable) {
        if (!key.isEmpty()) c.views.dropSession(key);
        key = enable ? "qbt_" + token(21) : "";
        cfg.setPluginParameter("api.key", key);
        return key;
    }

    synchronized String start() {
        int max = c.settings.integer("web_ui_sessions_count_limit");
        if (max <= 0) max = 1024;
        while (sessions.size() >= max) logout(sessions.keySet().iterator().next());
        String sid = token(24);
        sessions.put(sid,System.currentTimeMillis());
        return sid;
    }
    synchronized void logout(String sid) {
        sessions.remove(sid);
        drop(sid);
    }
    synchronized void expire() {
        long now = System.currentTimeMillis();
        long ttl = 1000L * c.settings.integer("web_ui_session_timeout");
        if (ttl > 0) sessions.entrySet().removeIf(e -> {
            if (now - e.getValue() < ttl) return false;
            drop(e.getKey());
            return true;
        });
        failures.values().removeIf(f -> f.until <= now);
    }

    synchronized String login(String client,String username,String pass) {
        Failures f = failures.get(client);
        int max = c.settings.integer("web_ui_max_auth_fail_count");
        long now = System.currentTimeMillis();
        if (f != null && f.until <= now) f = null;
        if (max > 0 && f != null && f.count >= max) throw new ApiError(403,"IP address banned");
        if (!matches(password,encode(pass,password.split(":")[0])) || !c.settings.string("web_ui_username").equals(username)) {
            if (max > 0) failures.put(client,new Failures(f == null ? 1 : f.count+1,
                    now + c.settings.integer("web_ui_ban_duration") * 1000L));
            throw new ApiError(401,"Unauthorized");
        }
        failures.remove(client);
        String sid = start();
        authenticated.add(sid);
        return sid;
    }

    static boolean listed(InetAddress address, String list) {
        for (String item : list.split("[,;\\s]+")) {
            try {
                String[] parts = item.split("/", -1);
                if (!parts[0].matches("[0-9a-fA-F:.]+")) continue;
                byte[] subnet = InetAddress.getByName(parts[0]).getAddress();
                byte[] ip = address.getAddress();
                if (subnet.length != ip.length) continue;
                int bits = parts.length == 1 ? ip.length * 8 : Integer.parseInt(parts[1]);
                if (bits < 0 || bits > ip.length*8) continue;
                int pos = 0;
                for (; pos < bits; pos++)
                    if (((ip[pos/8]^subnet[pos/8]) & (128 >> pos%8)) != 0) break;
                if (pos == bits) return true;
            } catch (UnknownHostException | NumberFormatException ignored) {}
        }
        return false;
    }

    synchronized String identify(InetAddress client, String cookie, String auth, String cookieName) {
        if (auth.regionMatches(true,0,"Bearer ",0,7)) {
            if (key.isEmpty() || !matches(auth.substring(7).trim(),key)) throw new ApiError(403,"Forbidden");
            return key;
        }
        expire();
        for (String pair : cookie.split(";")) {
            String s = pair.trim();
            if (!s.startsWith(cookieName + "=")) continue;
            String sid = s.substring(cookieName.length()+1);
            if (sessions.replace(sid,System.currentTimeMillis()) != null) return sid;
        }
        if ((client.isLoopbackAddress() && c.settings.flag("bypass_local_auth"))
                || (c.settings.flag("bypass_auth_subnet_whitelist_enabled")
                && listed(client,c.settings.string("bypass_auth_subnet_whitelist")))) return start();
        if (auth.regionMatches(true,0,"Basic ",0,6)) {
            String[] parts = new String(Base64.getDecoder().decode(auth.substring(6)),StandardCharsets.UTF_8).split(":",2);
            if (parts.length != 2) throw new ApiError(401,"Unauthorized");
            return login(client.getHostAddress(),parts[0],parts[1]);
        }
        return "";
    }
}
