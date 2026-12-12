package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.download.Download;
import com.biglybt.pif.ui.config.*;
import com.biglybt.pif.ui.model.BasicPluginConfigModel;
import com.google.gson.JsonObject;

import java.nio.file.Path;
import java.util.*;

import static com.ghostchu.biglybtplug.qbtwebui.Helpers.*;
import static com.ghostchu.biglybtplug.qbtwebui.TorrentOptions.*;

/** PIF's list parameter has fixed choices, so a searchable cursor selects live downloads. */
final class TaskGui {
    private final Context c;
    private final boolean zh;
    private final StringParameter filter;
    private final InfoParameter selected, feedback;
    private final BooleanParameter automatic, temporary, firstLast, sequential, superSeed;
    private final DirectoryParameter save, temp;
    private final FloatParameter ratio;
    private final IntParameter seedMinutes, idleMinutes;
    private final StringListParameter mode, action;
    private final ActionParameter apply;
    private final Parameter[] controls;
    private String selectedHash;
    private Draft original;
    private boolean busy;

    private record Draft(boolean automatic, String save, String temp, boolean firstLast,
                         boolean sequential, boolean superSeed, float ratio, int seedMinutes,
                         int idleMinutes, String mode, String action) {
        Map<String,String> limits() {
            return Map.of("ratioLimit", Float.toString(ratio), "seedingTimeLimit", Integer.toString(seedMinutes),
                "inactiveSeedingTimeLimit", Integer.toString(idleMinutes), "shareLimitsMode", mode, "shareLimitAction", action);
        }
    }

    TaskGui(Context c, BasicPluginConfigModel model, ParameterTabFolder tabs) {
        this.c = c;
        zh = c.pi.getUtilities().getLocaleUtilities().getCurrentLocale().getLanguage().equals("zh");
        filter = model.addStringParameter2("task.filter", label("Name or hash", "任务名或哈希"), "");
        filter.setHintText(tr("Leave empty to browse all torrents", "留空浏览全部任务"));
        filter.setWidthInCharacters(44);
        var search = model.addActionParameter2(null, label("Find", "查找"));
        var prev = model.addActionParameter2(null, label("Previous match", "上一个匹配项"));
        var next = model.addActionParameter2(null, label("Next match", "下一个匹配项"));
        selected = model.addInfoParameter2(label("Selected torrent", "当前任务"), "");
        selected.setTextSelectable(true);
        automatic = model.addBooleanParameter2("task.auto", label("Automatic management", "自动管理保存位置"), false);
        save = model.addDirectoryParameter2("task.save", label("Save path", "保存目录"), "");
        temporary = model.addBooleanParameter2("task.temporary", label("Separate incomplete directory", "使用独立的未完成下载目录"), false);
        temp = model.addDirectoryParameter2("task.temp", label("Incomplete directory", "未完成下载目录"), "");
        firstLast = model.addBooleanParameter2("task.edges", label("Prioritize first and last pieces", "优先下载首尾分片"), false);
        sequential = model.addBooleanParameter2("task.sequential", label("Sequential download", "顺序下载"), false);
        superSeed = model.addBooleanParameter2("task.super", label("Super seeding", "超级做种"), false);
        var note = model.addLabelParameter2(label("For the limits below, -2 inherits category or global settings and -1 means unlimited.",
            "下列限制中，-2 表示沿用分类或全局设置，-1 表示无限制。"));
        ratio = model.addFloatParameter2("task.ratio", label("Share ratio", "分享率"), -2, -2, 1_000_000, true, 3);
        seedMinutes = model.addIntParameter2("task.seed", label("Seeding time (min)", "做种时间（分钟）"), -2, -2, Integer.MAX_VALUE);
        idleMinutes = model.addIntParameter2("task.idle", label("Inactive seeding time (min)", "不活跃做种时间（分钟）"), -2, -2, Integer.MAX_VALUE);
        mode = model.addStringListParameter2("task.mode", label("Trigger", "触发条件"),
            new String[]{"Default", "MatchAny", "MatchAll"},
            new String[]{tr("Inherit", "继承"), tr("Any limit", "满足任意限制"), tr("All limits", "满足全部限制")}, "Default");
        action = model.addStringListParameter2("task.action", label("When a limit is met", "达到限制后"),
            new String[]{"Default", "Stop", "Remove", "RemoveWithContent", "EnableSuperSeeding"},
            new String[]{tr("Inherit", "继承"), tr("Stop", "停止"), tr("Remove torrent", "移除任务"),
                tr("Remove torrent and delete files", "移除任务并删除文件"), tr("Enable super seeding", "启用超级做种")}, "Default");
        apply = model.addActionParameter2(null, label("Apply to selected torrent", "应用到当前任务"));
        var reset = model.addActionParameter2(null, label("Discard edits and reload", "放弃修改并重新加载"));
        feedback = model.addInfoParameter2(label("Status", "状态"), "");
        feedback.setTextSelectable(true);
        controls = new Parameter[]{automatic, save, temporary, temp, firstLast, sequential, superSeed,
            ratio, seedMinutes, idleMinutes, mode, action, apply};
        tabs.addTab(model.createGroup(label("Torrent options", "任务选项"), filter, search, prev, next, selected,
            automatic, save, temporary, temp, firstLast, sequential, superSeed, note, ratio, seedMinutes, idleMinutes,
            mode, action, apply, reset, feedback));
        search.addListener(p -> selectMatch(0, false));
        prev.addListener(p -> selectMatch(-1, false));
        next.addListener(p -> selectMatch(1, false));
        reset.addListener(p -> selectMatch(0, true));
        apply.addListener(p -> submit());
        automatic.addListener(p -> enable());
        temporary.addListener(p -> enable());
        selectMatch(0, true);
    }

    private String tr(String en, String cn) { return zh ? cn : en; }
    private String label(String en, String cn) { return "!" + tr(en, cn) + "!"; }

    private synchronized void enable() {
        boolean editing = !busy && original != null;
        for (var field : controls) field.setEnabled(editing);
        save.setEnabled(editing && !automatic.getValue());
        temporary.setEnabled(editing && !automatic.getValue());
        temp.setEnabled(editing && !automatic.getValue() && temporary.getValue());
    }

    private Draft snapshot(Download d) {
        JsonObject data = read(c, d);
        var peers = d.getPeerManager();
        return new Draft(bool(data, "auto_tmm", false),
            string(data, "save_path", Path.of(d.getSavePath()).toAbsolutePath().getParent().toString()),
            string(data, "download_path", ""), bool(data, "f_l_piece_prio", false),
            d.getFlag(Download.FLAG_SEQUENTIAL_DOWNLOAD),
            bool(data, "super_seeding", peers != null && peers.isSuperSeeding()),
            Float.parseFloat(string(data, "ratio_limit", "-2")),
            Integer.parseInt(string(data, "seeding_time_limit", "-2")),
            Integer.parseInt(string(data, "inactive_seeding_time_limit", "-2")),
            string(data, "share_limits_mode", "Default"), string(data, "share_limit_action", "Default"));
    }

    private Draft draft() {
        return new Draft(automatic.getValue(), save.getValue(), temporary.getValue() ? temp.getValue() : "",
            firstLast.getValue(), sequential.getValue(), superSeed.getValue(), ratio.getValue(),
            seedMinutes.getValue(), idleMinutes.getValue(), mode.getValue(), action.getValue());
    }

    private void load(Download d) {
        if (d == null) {
            original = null;
            selectedHash = null;
            selected.setValue(tr("No matching torrents", "没有匹配的任务"));
        } else {
            selectedHash = hash(d);
            selected.setValue(d.getName() + "\n" + selectedHash);
            original = snapshot(d);
            automatic.setValue(original.automatic);
            save.setValue(original.save);
            temporary.setValue(!original.temp.isEmpty());
            temp.setValue(original.temp);
            firstLast.setValue(original.firstLast);
            sequential.setValue(original.sequential);
            superSeed.setValue(original.superSeed);
            ratio.setValue(original.ratio);
            seedMinutes.setValue(original.seedMinutes);
            idleMinutes.setValue(original.idleMinutes);
            mode.setValue(original.mode);
            action.setValue(original.action);
        }
        enable();
    }

    private synchronized void selectMatch(int delta, boolean discard) {
        if (busy) return;
        if (!discard && original != null && !draft().equals(original)) {
            feedback.setValue(tr("Apply or discard your changes before switching torrents.", "切换任务前请先应用或放弃修改。"));
            return;
        }
        String term = filter.getValue().strip().toLowerCase(Locale.ROOT);
        var found = select(c, "all").stream().filter(d -> d.getTorrent() != null &&
            (term.isEmpty() || hash(d).contains(term) || d.getName().toLowerCase(Locale.ROOT).contains(term))).toList();
        int current = -1;
        if (delta != 0 || discard)
            for (int i = 0; i < found.size(); i++) if (hash(found.get(i)).equals(selectedHash)) current = i;
        int index = current < 0 ? 0 : Math.floorMod(current + delta, found.size());
        load(found.isEmpty() ? null : found.get(index));
        feedback.setValue(found.isEmpty() ? "" : (index + 1) + " / " + found.size());
    }

    synchronized void refresh() {
        if (busy) return;
        if (original == null) {
            if (!select(c, "all").isEmpty()) selectMatch(0, true);
            return;
        }
        boolean dirty = !draft().equals(original);
        Download d;
        try { d = find(c, selectedHash); }
        catch (ApiError e) {
            if (!dirty) selectMatch(0, true);
            else feedback.setValue(tr("Selected torrent was removed. Discard this draft to continue.", "当前任务已移除，放弃本次修改后可继续。"));
            return;
        }
        if (!snapshot(d).equals(original)) {
            if (!dirty) load(d);
            else feedback.setValue(tr("Settings changed externally. Your edits are preserved.", "设置已在其他位置更改，已保留您的编辑。"));
        } else {
            String text = d.getName() + "\n" + selectedHash;
            if (!text.equals(selected.getValue())) selected.setValue(text);
        }
    }

    private synchronized void submit() {
        if (busy || original == null) return;
        Draft edited = draft();
        if (!edited.automatic && (edited.save.isBlank() || (temporary.getValue() && edited.temp.isBlank()))) {
            feedback.setValue(tr("Choose a directory first.", "请先选择目录。"));
            return;
        }
        if (edited.ratio < 0 && edited.ratio != -2 && edited.ratio != -1) {
            feedback.setValue(tr("Invalid share ratio", "分享率无效"));
            return;
        }
        busy = true;
        enable();
        feedback.setValue(tr("Applying changes…", "正在应用修改…"));
        c.executor.execute(() -> {
            try {
                Download d = find(c, selectedHash);
                if (!snapshot(d).equals(original))
                    throw new IllegalStateException(tr("Settings changed. Reload before applying.", "设置已在其他位置更改，请先重新加载。"));
                if (edited.automatic != original.automatic)
                    change("setAutoManagement", Map.of("enable", Boolean.toString(edited.automatic)));
                if (!edited.automatic) {
                    if (!edited.save.equals(original.save)) change("setSavePath", Map.of("path", edited.save));
                    if (!edited.temp.equals(original.temp)) change("setDownloadPath", Map.of("path", edited.temp));
                }
                if (edited.firstLast != original.firstLast) change("toggleFirstLastPiecePrio", Map.of());
                if (edited.sequential != original.sequential) change("toggleSequentialDownload", Map.of());
                if (edited.superSeed != original.superSeed)
                    change("setSuperSeeding", Map.of("value", Boolean.toString(edited.superSeed)));
                if (!edited.limits().equals(original.limits())) change("setShareLimits", edited.limits());
                synchronized (this) { load(d); }
                feedback.setValue(tr("Applied", "已应用"));
            } catch (Exception e) {
                feedback.setValue(Objects.toString(e.getMessage(), e.getClass().getSimpleName()));
            } finally {
                synchronized (this) { busy = false; enable(); }
            }
        });
    }

    private void change(String route, Map<String,String> options) throws Exception {
        var params = new HashMap<>(options);
        params.put("hashes", selectedHash);
        params.put("id", selectedHash);
        c.torrents.handle("torrents/" + route, new Request("settings", params, Map.of()));
    }
}
