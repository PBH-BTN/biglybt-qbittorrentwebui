package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.config.*;
import com.biglybt.pif.ui.model.BasicPluginConfigModel;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.*;

/** PIF editor for native categories and qBittorrent's additional category options. */
final class CategoriesGui {
    private final Context c;
    private final boolean zh;
    private final InfoParameter list, status;
    private final StringParameter name;
    private final DirectoryParameter save, download;
    private final StringListParameter downloadMode, mode, action;
    private final FloatParameter ratio;
    private final IntParameter minutes, inactive;
    private final ActionParameter edit, remove;
    private JsonObject loaded;
    private Map<String,String> original;
    private boolean saving;

    CategoriesGui(Context c, BasicPluginConfigModel model, ParameterTabFolder tabs) {
        this.c = c;
        zh = c.pi.getUtilities().getLocaleUtilities().getCurrentLocale().getLanguage().equals("zh");
        String k = "gui.category.";
        list = model.addInfoParameter2(label("Existing categories", "已有分类"), "");
        list.setTextSelectable(true);
        name = model.addStringParameter2(k + "name", label("Category name", "分类名称"), "");
        name.setGenerateIntermediateEvents(true);
        ActionParameter load = model.addActionParameter2(label("Enter a name to edit its options", "输入已有分类名称后读取选项"),
            label("Load / reset", "读取或重置"));
        save = model.addDirectoryParameter2(k + "save", label("Save path", "保存路径"), "");
        downloadMode = model.addStringListParameter2(k + "downloadMode", label("Incomplete files", "未完成文件"),
            new String[]{"inherit", "off", "on"}, zh ? new String[]{"继承全局设置", "使用保存路径", "单独指定目录"}
                : new String[]{"Use global settings", "Use save path", "Use separate directory"}, "inherit");
        download = model.addDirectoryParameter2(k + "download", label("Download path", "下载路径"), "");
        downloadMode.addAndFireListener(p -> download.setEnabled("on".equals(downloadMode.getValue())));
        var note = model.addLabelParameter2(label("For limits, use -2 to inherit or -1 for unlimited.",
            "以下限制填 -2 表示继承，-1 表示无限制。"));
        ratio = model.addFloatParameter2(k + "ratio", label("Share ratio", "分享率"), -2, -2, Float.MAX_VALUE, true, 3);
        minutes = model.addIntParameter2(k + "minutes", label("Seeding time (minutes)", "做种时长（分钟）"), -2, -2, Integer.MAX_VALUE);
        inactive = model.addIntParameter2(k + "inactive", label("Inactive seeding time (minutes)", "不活跃做种时长（分钟）"), -2, -2, Integer.MAX_VALUE);
        mode = model.addStringListParameter2(k + "mode", label("Match limits", "限制匹配条件"),
            new String[]{"Default", "MatchAny", "MatchAll"}, zh ? new String[]{"继承", "任一条件", "全部条件"}
                : new String[]{"Inherit", "Any", "All"}, "Default");
        action = model.addStringListParameter2(k + "action", label("When limits are met", "达到限制时"),
            new String[]{"Default", "Stop", "Remove", "RemoveWithContent", "EnableSuperSeeding"},
            zh ? new String[]{"继承", "停止", "移除任务", "移除任务并删除数据", "启用超级做种"}
               : new String[]{"Inherit", "Stop", "Remove torrent", "Remove torrent and data", "Enable super seeding"}, "Default");
        ActionParameter create = model.addActionParameter2(label("New category", "新分类"), label("Create", "创建"));
        edit = model.addActionParameter2(label("Loaded category", "已读取分类"), label("Save changes", "保存修改"));
        remove = model.addActionParameter2(label("Remove category and keep downloads", "删除分类并保留下载任务"), label("Remove", "删除"));
        status = model.addInfoParameter2(label("Category editor", "分类编辑状态"), "");
        tabs.addTab(model.createGroup(label("Categories", "分类"), list, name, load, save, downloadMode, download, note,
                ratio, minutes, inactive, mode, action, create, edit, remove, status));
        load.addListener(p -> reload());
        create.addListener(p -> submit("createCategory"));
        edit.addListener(p -> submit("editCategory"));
        remove.addListener(p -> submit("removeCategories"));
        name.addListener(p -> enableActions());
        refresh();
        if (!name.getValue().isBlank()) reload();
    }

    private String label(String en, String cn) { return "!" + (zh ? cn : en) + "!"; }

    private void message(String en, String cn) {
        String text = zh ? cn : en;
        if (!text.equals(status.getValue())) status.setValue(text);
    }

    private Map<String,String> values() {
        String dm = downloadMode.getValue();
        return Map.of("category", name.getValue(), "savePath", save.getValue(),
            "downloadPathEnabled", dm.equals("inherit") ? "" : Boolean.toString(dm.equals("on")),
            "downloadPath", download.getValue(), "ratioLimit", Float.toString(ratio.getValue()),
            "seedingTimeLimit", Integer.toString(minutes.getValue()),
            "inactiveSeedingTimeLimit", Integer.toString(inactive.getValue()),
            "shareLimitsMode", mode.getValue(), "shareLimitAction", action.getValue());
    }

    private synchronized void enableActions() {
        boolean loadedName = !saving && loaded != null && loaded.get("name").getAsString().equals(name.getValue());
        if (edit.isEnabled() != loadedName) edit.setEnabled(loadedName);
        if (remove.isEnabled() != loadedName) remove.setEnabled(loadedName);
    }

    private synchronized void reload() {
        JsonObject options = c.views.categories().getAsJsonObject(name.getValue());
        loaded = options;
        save.setValue(options == null ? "" : options.get("savePath").getAsString());
        JsonElement path = options == null ? null : options.get("download_path");
        boolean inherit = path == null || path.isJsonNull();
        boolean directory = !inherit && path.getAsJsonPrimitive().isString();
        downloadMode.setValue(inherit ? "inherit" : directory ? "on" : "off");
        download.setValue(directory ? path.getAsString() : "");
        ratio.setValue(options == null ? -2 : options.get("ratio_limit").getAsFloat());
        minutes.setValue(options == null ? -2 : options.get("seeding_time_limit").getAsInt());
        inactive.setValue(options == null ? -2 : options.get("inactive_seeding_time_limit").getAsInt());
        mode.setValue(options == null ? "Default" : options.get("share_limits_mode").getAsString());
        action.setValue(options == null ? "Default" : options.get("share_limit_action").getAsString());
        original = values();
        enableActions();
        if (options == null) message("Ready to create a category", "可以创建新分类");
        else message("Loaded " + name.getValue(), "已读取 " + name.getValue());
    }

    synchronized void refresh() {
        var all = c.views.categories();
        String names = String.join(" · ", new TreeSet<>(all.keySet()));
        if (!names.equals(list.getValue())) list.setValue(names);
        enableActions();
        if (saving || loaded == null || !loaded.get("name").getAsString().equals(name.getValue())) return;
        if (!loaded.equals(all.get(name.getValue()))) {
            if (original.equals(values())) reload();
            else message("Changed externally. Reload before saving.", "分类已在其他位置修改，保存前请重新读取。");
        }
    }

    private synchronized void submit(String operation) {
        if (saving) return;
        Map<String,String> form = values();
        String selected = form.get("category");
        if (selected.isBlank() || selected.contains("\n") || selected.contains("\r")) {
            message("Enter a valid category name", "请输入有效的分类名称");
            return;
        }
        if (!operation.equals("createCategory") && (loaded == null || !loaded.equals(c.views.categories().get(selected)))) {
            message("Reload the category first", "请先重新读取分类");
            return;
        }
        Map<String,String> params = operation.equals("removeCategories") ? Map.of("categories", selected) : form;
        saving = true;
        enableActions();
        c.executor.execute(() -> {
            try {
                c.views.handle("torrents/" + operation, new Request("settings", params, Map.of()));
                synchronized (this) {
                    if (form.equals(values())) reload();
                    message("Updated " + selected, "已更新 " + selected);
                }
            } catch (Exception e) {
                message("Could not update category. " + e.getMessage(), "无法更新分类。" + e.getMessage());
            } finally {
                synchronized (this) {
                    saving = false;
                    refresh();
                }
            }
        });
    }
}
