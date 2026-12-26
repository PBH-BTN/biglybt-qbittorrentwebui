package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.config.*;
import com.biglybt.pif.ui.model.BasicPluginConfigModel;
import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class Gui {
    private final Context c;
    private final BasicPluginConfigModel model;
    private final ParameterTabFolder tabs;
    private final boolean zh;
    private final InfoParameter temporary, apiKey, status;
    private final TaskGui task;
    private final CategoriesGui categories;
    private final ExtrasGui extras;
    private final BooleanParameter alternate;
    private final PasswordParameter password, mailPassword, proxyPassword;
    private final StringParameter cookies;
    private final Map<String,Parameter> editors = new LinkedHashMap<>();
    private final Map<String,JsonElement> seen = new HashMap<>();
    private boolean wasAlt;
    private String savedCookies;
    private boolean closed;

    Gui(Context c) throws Exception {
        this.c = c;
        zh = c.pi.getUtilities().getLocaleUtilities().getCurrentLocale().getLanguage().equals("zh");
        model = c.pi.getUIManager().createBasicPluginConfigModel("qbtwebui");
        model.setLocalizedName("qBittorrent WebUI");
        status = model.addInfoParameter2(label("Status","状态"),"");
        ActionParameter apply = model.addActionParameter2(label("Global settings","全局设置"),label("Apply changes","应用更改"));
        ActionParameter reload = model.addActionParameter2(label("Discard unsaved edits","放弃未保存修改"),label("Reload","重新读取"));
        temporary = model.addInfoParameter2(label("Temporary login password","本次启动的临时登录密码"),"");
        temporary.setTextSelectable(true);
        model.addBooleanParameter2(GitHubReleaseUpdater.CONFIG_AUTO_UPDATE, label("Check for updates automatically","自动检查更新"), true);
        tabs = model.createTabFolder();
        c.desktop.bind(model,tabs,zh);
        List<Parameter> more = new ArrayList<>();
        password = model.addPasswordParameter2("gui.new_password",label("New password (6+ characters)","新密码（至少 6 位）"),PasswordParameter.ET_PLAIN,null);
        password.setValue("");
        more.add(password);
        apiKey = model.addInfoParameter2(label("API key","API 密钥"),"");
        apiKey.setTextSelectable(true);
        more.add(apiKey);
        more.add(action("Rotate API key","生成新密钥",()->c.access.rotate(true)));
        more.add(action("Revoke API key","撤销密钥",()->c.access.rotate(false)));
        group(label("Web server","Web 服务"),Settings.SERVER,more);
        group(label("Downloads","下载"),Settings.DOWNLOADS,List.of());
        alternate = model.addBooleanParameter2("gui.alt",label("Use alternative speed limits","使用备用限速"),false);
        group(label("Speed and queue","速度与队列"),Settings.LIMITS,List.of(alternate));
        proxyPassword = model.addPasswordParameter2("gui.proxy_password",label("Replace proxy password","更改代理密码"),PasswordParameter.ET_PLAIN,null);
        proxyPassword.setValue("");
        group(label("Connections","连接"),Settings.NETWORK,List.of(proxyPassword));
        group(label("Watched folders and backup","监控目录和备份"),Settings.ARCHIVE,
                List.of(model.addLabelParameter2(label("Use a JSON object mapping absolute folders to 0 (same), 1 (default) or an absolute save path. Removal applies to newly watched files.",
                "用 JSON 对象将监控目录映射到 0（原目录）、1（默认目录）或绝对保存路径。自动删除仅作用于新增的监控种子文件。"))));
        group(label("Advanced","高级"),Settings.ADVANCED,List.of());
        group(label("Interface and feeds","界面与订阅"),Settings.UI,List.of());
        group(label("Browser display","浏览器显示"),Application.UI_KEYS,List.of());
        mailPassword = model.addPasswordParameter2("gui.smtp_password",label("Replace SMTP password","更新 SMTP 密码"),PasswordParameter.ET_PLAIN,null);
        mailPassword.setValue("");
        cookies = model.addStringParameter2("gui.cookie_jar",label("Download cookies (JSON array)","下载 Cookie（JSON 数组）"),"[]");
        cookies.setMultiLine(4);
        group(label("Mail and cookies","邮件与 Cookie"),Settings.MAIL,List.of(mailPassword,
                action("Send test mail","发送测试邮件",()->c.app.sendMail("qBittorrent WebUI test")),cookies));
        categories = new CategoriesGui(c,model,tabs);
        task = new TaskGui(c,model,tabs);
        extras = new ExtrasGui(c,model,tabs);
        apply.addListener(p->run(this::applyChanges));
        reload.addListener(p->run(()->sync(true)));
        sync(true);
        status.setValue(zh ? "已加载设置" : "Settings loaded");
    }

    private String label(String en,String cn) { return "!" + (zh ? cn : en) + "!"; }
    @FunctionalInterface private interface Activity { void execute() throws Exception; }
    private void run(Activity activity) {
        c.executor.execute(() -> {
            try {
                activity.execute();
                sync(false);
                status.setValue(zh ? "已同步" : "Synchronized");
            } catch (Exception e) {
                status.setValue(Objects.toString(e.getMessage(),e.getClass().getSimpleName()));
            }
        });
    }
    private ActionParameter action(String en,String cn,Activity task) {
        var button = model.addActionParameter2("",label(en,cn));
        button.addListener(p -> run(task));
        return button;
    }

    private void group(String name,String[] keys,List<Parameter> extra) {
        JsonObject prefs = c.app.guiPrefs();
        List<Parameter> controls = new ArrayList<>();
        for (String key : keys) {
            if (key.equals("mail_notification_password") || key.equals("proxy_password")) continue;
            String id = "gui.pref." + key;
            String title = "qbtwebui." + key;
            if (key.equals("scan_dirs")) {
                var input = model.addStringParameter2(id,title,"{}");
                input.setMultiLine(4);
                editors.put(key,input);
                controls.add(input);
                continue;
            }
            JsonPrimitive value = prefs.getAsJsonPrimitive(key);
            Parameter field;
            String[] options = switch (key) {
                case "qbt_color_scheme" -> new String[]{"default","light","dark"};
                case "qbt_display_density" -> new String[]{"default","compact"};
                case "share_limits_mode" -> new String[]{"MatchAny","MatchAll"};
                case "torrent_content_layout" -> new String[]{"Original","Subfolder","NoSubfolder"};
                case "torrent_stop_condition" -> new String[]{"None","MetadataReceived","FilesChecked"};
                case "mail_notification_encryption_type" -> new String[]{"None","SMTPS","STARTTLS"};
                default -> null;
            };
            if (options != null) field = model.addStringListParameter2(id,title,options,options,value.getAsString());
            else if (value.isBoolean()) field = model.addBooleanParameter2(id,title,value.getAsBoolean());
            else if (key.equals("max_ratio")) field = model.addFloatParameter2(id,title,value.getAsFloat(),0,Float.MAX_VALUE,true,3);
            else if (value.isNumber()) field = model.addIntParameter2(id,title,value.getAsInt(),-1,Integer.MAX_VALUE);
            else if (key.equals("ip_filter_path") || key.startsWith("web_ui_https_"))
                field = model.addStringParameter2(id,title,value.getAsString());
            else if (key.endsWith("_path") || key.endsWith("_dir")) field = model.addDirectoryParameter2(id,title,value.getAsString());
            else {
                StringParameter input = model.addStringParameter2(id,title,value.getAsString());
                if (key.equals("excluded_file_names") || key.equals("add_trackers") || key.equals("banned_IPs") || key.equals("web_ui_custom_http_headers"))
                    input.setMultiLine(3);
                field = input;
            }
            editors.put(key,field);
            controls.add(field);
        }
        controls.addAll(extra);
        tabs.addTab(model.createGroup(name,controls.toArray(Parameter[]::new)));
    }

    private static void put(Parameter field,JsonElement value) {
        if (value.isJsonObject()) {
            ((StringParameter)field).setValue(Helpers.GSON.toJson(value));
            return;
        }
        if (field instanceof BooleanParameter p) p.setValue(value.getAsBoolean());
        else if (field instanceof IntParameter p) p.setValue(value.getAsInt());
        else if (field instanceof FloatParameter p) p.setValue(value.getAsFloat());
        else if (field instanceof StringListParameter p) p.setValue(value.getAsString());
        else if (field instanceof DirectoryParameter p) p.setValue(value.getAsString());
        else if (field instanceof StringParameter p) p.setValue(value.getAsString());
    }
    private static JsonElement read(Parameter field) {
        if (field instanceof BooleanParameter p) return new JsonPrimitive(p.getValue());
        if (field instanceof IntParameter p) return new JsonPrimitive(p.getValue());
        if (field instanceof FloatParameter p) return new JsonPrimitive(p.getValue());
        if (field instanceof StringListParameter p) return new JsonPrimitive(p.getValue());
        if (field instanceof DirectoryParameter p) return new JsonPrimitive(p.getValue());
        String value = ((StringParameter)field).getValue();
        if (field.getConfigKeyName().endsWith(".scan_dirs")) {
            try { return JsonParser.parseString(value).getAsJsonObject(); }
            catch (RuntimeException incomplete) { return JsonNull.INSTANCE; }
        }
        return new JsonPrimitive(value);
    }
    private synchronized void sync(boolean reset) {
        if (closed) return;
        JsonObject live = c.app.guiPrefs();
        editors.forEach((key,field) -> {
            JsonElement before = seen.get(key), now = live.get(key);
            if (reset || (!now.equals(before) && read(field).equals(before))) {
                put(field,now);
                seen.put(key,now);
            }
        });
        if (reset || alternate.getValue() == wasAlt) {
            wasAlt = c.pi.getPluginconfig().getPluginBooleanParameter("limits.alternative",false);
            if (alternate.getValue() != wasAlt) alternate.setValue(wasAlt);
        }
        if (reset || cookies.getValue().equals(savedCookies)) {
            savedCookies = c.app.cookieData();
            if (!cookies.getValue().equals(savedCookies)) cookies.setValue(savedCookies);
        }
        if (reset) { password.setValue(""); mailPassword.setValue(""); proxyPassword.setValue(""); }
        if (!apiKey.getValue().equals(c.access.key())) apiKey.setValue(c.access.key());
        if (!temporary.getValue().equals(c.access.temporary)) {
            temporary.setValue(c.access.temporary);
            temporary.setVisible(!c.access.temporary.isEmpty());
        }
    }

    private synchronized void applyChanges() throws Exception {
        if (closed) return;
        var changes = new JsonObject();
        JsonObject live = c.app.guiPrefs();
        var uiChanges = new JsonObject();
        for (var e : editors.entrySet()) {
            String k = e.getKey();
            JsonElement value = read(e.getValue());
            if (value.equals(seen.get(k))) continue;
            if (!live.get(k).equals(seen.get(k)) && !live.get(k).equals(value))
                throw new ApiError(409, (zh?"设置已从其他位置修改，请重新读取 ":"Setting changed externally, reload ") + k);
            if (k.startsWith("qbt_")) uiChanges.add(k,value);
            else changes.add(k,value);
        }
        if (password.getValue().length>0) changes.addProperty("web_ui_password",new String(password.getValue(),StandardCharsets.UTF_8));
        if (mailPassword.getValue().length>0) changes.addProperty("mail_notification_password",new String(mailPassword.getValue(),StandardCharsets.UTF_8));
        if (proxyPassword.getValue().length>0) changes.addProperty("proxy_password",new String(proxyPassword.getValue(),StandardCharsets.UTF_8));
        proxyPassword.setValue("");
        password.setValue("");
        mailPassword.setValue("");
        if (!cookies.getValue().equals(savedCookies)) {
            if (!c.app.cookieData().equals(savedCookies)) throw new ApiError(409,"Cookies changed externally, reload");
            c.app.setCookies(JsonParser.parseString(cookies.getValue()).getAsJsonArray());
        }
        c.settings.change(changes);
        c.app.setUI(uiChanges);
        if (alternate.getValue()!=wasAlt)
            c.views.handle("transfer/setSpeedLimitsMode",new Request("gui",Map.of("mode",alternate.getValue()?"1":"0"),Map.of()));
        sync(true);
    }

    void refresh() {
        sync(false);
        categories.refresh();
        task.refresh();
        extras.refresh();
    }
    synchronized void close() {
        closed=true;
        proxyPassword.setValue("");
        password.setValue("");
        mailPassword.setValue("");
        cookies.setValue("[]");
        model.destroy();
    }
}
