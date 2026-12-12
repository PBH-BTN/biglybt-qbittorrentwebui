package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.PluginConfig;
import com.google.gson.*;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import com.ghostchu.biglybtplug.qbtwebui.internal.CompletionCheck; //TODO: Internal usage
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static java.nio.charset.StandardCharsets.UTF_8;
import static com.biglybt.pif.PluginConfig.*;

final class Settings {
    private final Context c;
    private final PluginConfig cfg;
    private volatile JsonObject local;
    private static final Map<String,String> NUMBERS = Map.of(
            "listen_port",CORE_PARAM_INT_INCOMING_TCP_PORT,
            "max_connec",CORE_PARAM_INT_MAX_CONNECTIONS_GLOBAL,
            "max_connec_per_torrent",CORE_PARAM_INT_MAX_CONNECTIONS_PER_TORRENT,
            "max_uploads_per_torrent",CORE_PARAM_INT_MAX_UPLOADS,
            "max_active_downloads",CORE_PARAM_INT_MAX_DOWNLOADS,
            "max_active_torrents",CORE_PARAM_INT_MAX_ACTIVE,
            "max_active_uploads",CORE_PARAM_INT_MAX_ACTIVE_SEEDING);

    static final String[] SERVER = keys("""
        web_ui_address web_ui_port web_ui_username locale web_ui_domain_list
        web_ui_max_auth_fail_count web_ui_ban_duration web_ui_session_timeout web_ui_sessions_count_limit
        bypass_local_auth bypass_auth_subnet_whitelist_enabled bypass_auth_subnet_whitelist
        web_ui_host_header_validation_enabled web_ui_csrf_protection_enabled web_ui_clickjacking_protection_enabled
        web_ui_secure_cookie_enabled web_ui_reverse_proxy_enabled web_ui_reverse_proxies_list
        web_ui_use_custom_http_headers_enabled web_ui_custom_http_headers
        use_https web_ui_https_cert_path web_ui_https_key_path alternative_webui_enabled alternative_webui_path
        """);
    static final String[] DOWNLOADS = keys("""
        save_path temp_path_enabled temp_path auto_tmm_enabled torrent_changed_tmm_enabled
        add_stopped_enabled add_to_top_of_queue torrent_content_layout torrent_stop_condition preallocate_all incomplete_files_ext
        excluded_file_names_enabled excluded_file_names add_trackers_enabled add_trackers merge_trackers
        use_category_paths_in_manual_mode category_changed_tmm_enabled save_path_changed_tmm_enabled
        max_ratio_enabled max_ratio max_seeding_time_enabled max_seeding_time
        max_inactive_seeding_time_enabled max_inactive_seeding_time max_ratio_act share_limits_mode
        """);
    static final String[] LIMITS = keys("""
        up_limit dl_limit alt_up_limit alt_dl_limit queueing_enabled max_active_downloads
        scheduler_enabled schedule_from_hour schedule_from_min schedule_to_hour schedule_to_min scheduler_days
        max_active_uploads max_active_torrents max_connec max_connec_per_torrent max_uploads_per_torrent listen_port ip_filter_enabled
        """);
    static final String[] UI = keys("""
        file_log_enabled file_log_path file_log_backup_enabled file_log_max_size file_log_delete_old file_log_age file_log_age_type
        resolve_peer_host_names resolve_peer_countries refresh_interval confirm_torrent_deletion confirm_torrent_recheck confirm_remove_all_tags
        confirm_remove_tracker_from_all_torrents delete_torrent_content_files app_instance_name
        store_search_jobs store_search_job_results rss_refresh_interval rss_fetch_delay rss_max_articles_per_feed
        rss_processing_enabled rss_auto_downloading_enabled rss_download_repack_proper_episodes rss_smart_episode_filters
        """);
    static final String[] MAIL = keys("""
        mail_notification_enabled mail_notification_sender mail_notification_email mail_notification_smtp
        mail_notification_encryption_type mail_notification_auth_enabled mail_notification_username mail_notification_password
        """);
    static final Set<String> EDITABLE = new TreeSet<>();
    static final String[] NETWORK = new TreeSet<>(NetworkPrefs.keys()).toArray(String[]::new);
    static final String[] ARCHIVE = DownloadPrefs.keys().stream().filter(k->!Arrays.asList(DOWNLOADS).contains(k)).sorted().toArray(String[]::new);
    static final String[] ADVANCED = keys("recheck_completed_torrents current_network_interface current_interface_address");
    static {
        for (String[] group : List.of(SERVER,DOWNLOADS,LIMITS,UI,MAIL,NETWORK,ARCHIVE,ADVANCED)) EDITABLE.addAll(Arrays.asList(group));
        EDITABLE.add("web_ui_password");
    }
    private static String[] keys(String list) { return list.trim().split("\\s+"); }

    Settings(Context c) throws IOException {
        this.c = c;
        cfg = c.pi.getPluginconfig();
        try (InputStream in = getClass().getResourceAsStream("/defaults.json")) {
            local = JsonParser.parseReader(new InputStreamReader(Objects.requireNonNull(in),UTF_8)).getAsJsonObject();
        }
        String locale = c.pi.getUtilities().getLocaleUtilities().getCurrentLocale().toString();
        local.addProperty("file_log_path",c.dir.resolve("logs").toString());
        if (locale.startsWith("zh")) local.addProperty("locale",locale.equals("zh_TW") ? "zh_TW" : "zh_CN");
        for (var entry : c.load("settings.json").entrySet()) local.add(entry.getKey(),entry.getValue());
    }

    String string(String key) { return local.get(key).getAsString(); }
    int integer(String key) { return local.get(key).getAsInt(); }
    boolean flag(String key) { return local.get(key).getAsBoolean(); }

    String savePath() {
        String path = cfg.getCoreStringParameter(CORE_PARAM_STRING_DEFAULT_SAVE_PATH);
        return path == null || path.isBlank() ? Path.of(System.getProperty("user.home"),"Downloads").toString() : path;
    }

    JsonObject snapshot() {
        JsonObject out = local.deepCopy();
        NUMBERS.forEach((k,v) -> {
            int n = cfg.getCoreIntParameter(v);
            out.addProperty(k,n == 0 && k.startsWith("max_") ? -1 : n);
        });
        out.addProperty("save_path",savePath());
        out.addProperty("ip_filter_enabled",c.pi.getIPFilter().isEnabled());
        if (c.views != null) c.views.populateLimits(out);
        if (c.network != null) c.network.populate(out);
        if (c.downloadPrefs != null) out.addProperty("add_trackers_url_list",c.downloadPrefs.trackerList());
        out.addProperty("recheck_completed_torrents",CompletionCheck.read(cfg)); //TODO: Internal usage
        CompletionCheck.fileOptions(cfg,out); //TODO: Internal usage
        String bind = cfg.getCoreStringParameter(CORE_PARAM_STRING_LOCAL_BIND_IP);
        try {
            boolean literal = bind.contains(":") || bind.matches("[0-9.]+");
            NetworkInterface nic = bind.isBlank() ? null : literal ? NetworkInterface.getByInetAddress(InetAddress.getByName(bind)) : NetworkInterface.getByName(bind);
            out.addProperty("current_network_interface",nic == null ? "" : nic.getName());
            out.addProperty("current_interface_name",nic == null ? "" : nic.getDisplayName());
            out.addProperty("current_interface_address",literal ? bind : "");
        } catch (IOException ignored) { }
        if (c.access != null) out.addProperty("web_ui_api_key",c.access.key());
        return out;
    }

    synchronized void change(JsonObject values) throws Exception {
        JsonObject current = snapshot();
        JsonObject next = local.deepCopy();
        JsonObject changed = new JsonObject();
        for (var entry : values.entrySet()) {
            String k = entry.getKey();
            JsonElement v = entry.getValue();
            if (v.equals(current.get(k))) continue;
            if (!EDITABLE.contains(k)) throw new ApiError(409,"Unsupported setting: " + k);
            if (k.equals("scan_dirs") && v.isJsonObject()) {
                next.add(k,v);
                changed.add(k,v);
                continue;
            }
            if (!v.isJsonPrimitive()) throw new ApiError(400,"Invalid setting: " + k);
            JsonPrimitive old = k.equals("web_ui_password") ? new JsonPrimitive("") : current.getAsJsonPrimitive(k);
            if (old.isBoolean() != v.getAsJsonPrimitive().isBoolean() || old.isNumber() != v.getAsJsonPrimitive().isNumber())
                throw new ApiError(400,"Invalid type: " + k);
            if (old.isNumber() && !Double.isFinite(v.getAsDouble())) throw new ApiError(400,"Invalid number");
            changed.add(k,v);
            if (!k.equals("web_ui_password") && !k.equals("proxy_password")) next.add(k,v);
        }
        if (changed.size() == 0) return;
        int port = next.get("web_ui_port").getAsInt();
        String bind = next.get("web_ui_address").getAsString();
        if (bind.isBlank() || port < 1 || port > 65535) throw new ApiError(400,"Invalid listener address or port");
        if (!bind.equals("*")) InetAddress.getByName(bind);
        if (next.get("web_ui_username").getAsString().length()<3) throw new ApiError(400,"Invalid username");
        if (changed.has("web_ui_password") && changed.get("web_ui_password").getAsString().length() < 6)
            throw new ApiError(400,"Password must be at least six characters");
        if (changed.has("save_path") && !Path.of(next.get("save_path").getAsString()).isAbsolute())
            throw new ApiError(400,"Expected absolute save path");
        if (next.get("refresh_interval").getAsInt() < 100) throw new ApiError(400,"Refresh interval too short");
        for (String k : List.of("rss_refresh_interval","rss_max_articles_per_feed")) {
            if (next.get(k).getAsInt() < 1) throw new ApiError(400,"Invalid " + k);
        }
        for (String k : List.of("web_ui_max_auth_fail_count","web_ui_session_timeout","web_ui_ban_duration",
                "web_ui_sessions_count_limit","rss_fetch_delay")) {
            if (next.get(k).getAsInt() < 0) throw new ApiError(400,"Invalid " + k);
        }
        if (changed.has("listen_port") && (next.get("listen_port").getAsInt() < 1 || next.get("listen_port").getAsInt()>65535))
            throw new ApiError(400,"Invalid listening port");
        for (String k : List.of("schedule_from_hour","schedule_from_min","schedule_to_hour","schedule_to_min","scheduler_days")) {
            int max = k.endsWith("hour") ? 23 : k.endsWith("min") ? 59 : 9;
            if (next.get(k).getAsInt()<0 || next.get(k).getAsInt()>max) throw new ApiError(400,"Invalid " + k);
        }
        if (next.get("alternative_webui_enabled").getAsBoolean()) WebUI.checkFolder(next.get("alternative_webui_path").getAsString());
        if (next.get("file_log_enabled").getAsBoolean() && !Path.of(next.get("file_log_path").getAsString()).isAbsolute())
            throw new ApiError(400,"Use an absolute log directory");
        boolean rebind = changed.has("web_ui_address") || changed.has("web_ui_port") || changed.has("use_https")
                || (next.get("use_https").getAsBoolean() && (changed.has("web_ui_https_cert_path") || changed.has("web_ui_https_key_path")));
        if (rebind && next.get("use_https").getAsBoolean()) Certificates.load(next);
        c.downloadPrefs.apply(next,changed);
        if (changed.has("current_network_interface") || changed.has("current_interface_address")) {
            String address = changed.has("current_interface_address") ? changed.get("current_interface_address").getAsString() : "";
            String nic = changed.has("current_network_interface") ? changed.get("current_network_interface").getAsString() : current.get("current_network_interface").getAsString();
            if (!nic.isEmpty() && NetworkInterface.getByName(nic)==null) throw new ApiError(400,"Unknown network interface");
            if (!address.isEmpty() && (!address.matches("[a-fA-F0-9:.%]+") || NetworkInterface.getByInetAddress(InetAddress.getByName(address))==null))
                throw new ApiError(400,"Not a local address");
            cfg.setCoreStringParameter(CORE_PARAM_STRING_LOCAL_BIND_IP,address.isEmpty()?nic:address);
        }
        if (changed.has("recheck_completed_torrents")) CompletionCheck.set(cfg,next.get("recheck_completed_torrents").getAsBoolean()); //TODO: Internal usage
        CompletionCheck.setFileOptions(cfg,changed); //TODO: Internal usage
        c.network.apply(changed);
        if (rebind) c.rebind(next);
        if (changed.has("web_ui_password")) c.access.resetPassword(changed.get("web_ui_password").getAsString());
        if (changed.has("web_ui_username")) c.access.clearSessions();
        if (changed.has("save_path")) cfg.setCoreStringParameter(CORE_PARAM_STRING_DEFAULT_SAVE_PATH,next.get("save_path").getAsString());
        if (changed.has("ip_filter_enabled")) c.pi.getIPFilter().setEnabled(next.get("ip_filter_enabled").getAsBoolean());
        NUMBERS.forEach((k,v) -> {
            if (changed.has(k)) cfg.setCoreIntParameter(v,Math.max(0,changed.get(k).getAsInt()));
        });
        if (changed.has("listen_port")) cfg.setCoreIntParameter(CORE_PARAM_INT_INCOMING_UDP_PORT,changed.get("listen_port").getAsInt());
        c.views.applyLimits(changed);
        JsonObject saved = new JsonObject();
        for (String key : EDITABLE) if (next.has(key) && !NetworkPrefs.keys().contains(key)) saved.add(key,next.get(key));
        c.store("settings.json",saved);
        local = next;
        c.schedule.refresh();
        if (changed.has("save_path")) c.torrents.onSavePathChanged();
        cfg.save();
    }
}
