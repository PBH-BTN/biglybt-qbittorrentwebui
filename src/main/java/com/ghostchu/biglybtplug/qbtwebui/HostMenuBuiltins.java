package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.disk.DiskManagerFileInfo;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.peers.Peer;
import com.google.gson.JsonObject;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.IntStream;

import static com.ghostchu.biglybtplug.qbtwebui.HostMenuItem.*;

/** Desktop menu equivalents that do not require a window, widget or active SWT selection. */
final class HostMenuBuiltins {
    private final Context c;
    private final HostMenuSelection s;
    private final String session;
    private final boolean chinese;
    private final String desktop;
    private final String unavailable;

    HostMenuBuiltins(Context c, HostMenuSelection s, String session, boolean chinese) {
        this.c = c;
        this.s = s;
        this.session = session;
        this.chinese = chinese;
        desktop = t("Requires the local BiglyBT desktop", "需要使用本机 BiglyBT 桌面界面");
        unavailable = t("Unavailable for the current selection", "所选项目当前不支持此操作");
    }

    private String t(String en, String zh) { return chinese ? zh : en; }

    List<HostMenuItem> items() {
        return switch (s.scope()) {
            case "main" -> main();
            case "download" -> downloads();
            case "file" -> files();
            case "peer" -> peers();
            default -> throw new ApiError(400, "Invalid menu scope");
        };
    }

    private void transfer(String operation, Map<String, String> params) throws Exception {
        c.views.handle("transfer/" + operation, new Request(session, params, Map.of()));
    }

    private void torrent(String operation, Map<String, String> options) throws Exception {
        Map<String, String> params = new HashMap<>(options);
        params.put("hashes", s.hashes());
        if (s.downloads().size() == 1) params.put("hash", s.hashes());
        c.torrents.handle("torrents/" + operation, new Request(session, params, Map.of()));
    }

    private HostMenuItem command(String operation, String text) {
        return new HostMenuItem(operation, text, v -> torrent(operation, Map.of()));
    }

    private HostMenuItem speed(boolean upload, IntStream rates, Action action) {
        int[] values = rates.distinct().limit(2).toArray();
        String value = values.length == 1 && values[0] >= 0 ? Integer.toString((int)Math.ceil(values[0] / 1024.0)) : "";
        return new HostMenuItem(upload ? "up" : "down",
                upload ? t("Upload limit…", "上传限速…") : t("Download limit…", "下载限速…"),
                v -> action.run(Long.toString(Long.parseLong(v) * 1024)))
                .number(t("KiB/s per item (0 for unlimited)", "每项 KiB/s（0 表示不限速）"),
                        value, 0, Integer.MAX_VALUE / 1024);
    }

    private List<HostMenuItem> main() {
        var manager = c.pi.getDownloadManager();
        boolean alt = c.pi.getPluginconfig().getPluginBooleanParameter("limits.alternative", false);
        JsonObject limits = new JsonObject();
        c.views.populateLimits(limits);
        String prefix = alt ? "alt_" : "";
        return List.of(
            group("file", t("File", "文件"),
                client("add", t("Open torrent file…", "打开种子文件…")),
                client("addLink", t("Open torrent link…", "打开种子链接…"))),
            group("transfers", t("Transfers", "传输"),
                new HostMenuItem("startAll", t("Start all", "全部开始"), v -> manager.startAllDownloads())
                    .confirm(t("Start all downloads in BiglyBT?", "开始 BiglyBT 中的所有任务？")),
                new HostMenuItem("stopAll", t("Stop all", "全部停止"), v -> manager.stopAllDownloads())
                    .confirm(t("Stop all downloads in BiglyBT?", "停止 BiglyBT 中的所有任务？")),
                new HostMenuItem("pauseAll", t("Pause all", "全部暂停"), v -> transfer("pauseSession", Map.of()))
                    .when(manager.canPauseDownloads(), t("No active downloads", "没有可暂停的任务")),
                new HostMenuItem("resumeAll", t("Resume all", "全部恢复"), v -> transfer("resumeSession", Map.of()))
                    .when(manager.canResumeDownloads(), t("No paused downloads", "没有已暂停的任务")),
                separator(),
                new HostMenuItem("alt", t("Alternative speed limits", "备用速度限制"),
                    v -> transfer("setSpeedLimitsMode", Map.of("mode", alt ? "0" : "1"))).check(alt),
                speed(false, IntStream.of(limits.get(prefix + "dl_limit").getAsInt()),
                    v -> transfer("setDownloadLimit", Map.of("limit", v))),
                speed(true, IntStream.of(limits.get(prefix + "up_limit").getAsInt()),
                    v -> transfer("setUploadLimit", Map.of("limit", v)))),
            group("tools", t("Tools", "工具"),
                client("settings", t("BiglyBT settings", "BiglyBT 设置")),
                client("desktop", t("Desktop access and rendering", "窗口控制与渲染设置")),
                client("preferences", t("WebUI preferences", "WebUI 首选项")),
                client("statistics", t("Statistics", "统计信息"))),
            group("help", t("Help", "帮助"), client("about", t("About this WebUI", "关于此 WebUI")))
        );
    }

    private List<HostMenuItem> downloads() {
        List<Download> downloads = s.downloads();
        Download first = downloads.get(0);
        boolean forced = downloads.stream().allMatch(Download::isForceStart);
        boolean paused = downloads.stream().allMatch(Download::isPaused);
        boolean metadata = downloads.stream().allMatch(TorrentView::metadata);
        boolean canStop = downloads.stream().anyMatch(d -> d.getState() != Download.ST_STOPPED || d.isPaused());
        JsonObject prefs = c.prefs();
        boolean queue = !prefs.has("queueing_enabled") || prefs.get("queueing_enabled").getAsBoolean();
        String one = t("Select one torrent", "请选择单个任务");
        return List.of(
            command("start", t("Start", "开始")),
            new HostMenuItem("pause", t("Pause", "暂停"), v -> {
                for (var d : downloads) {
                    if (paused) d.resume();
                    else if (!d.isPaused() && d.getState() != Download.ST_STOPPED) d.pause();
                }
            }).check(paused).when(canStop, unavailable),
            command("stop", t("Stop", "停止")).when(canStop, unavailable),
            new HostMenuItem("force", t("Force start", "强制开始"),
                    v -> torrent("setForceStart", Map.of("value", Boolean.toString(!forced)))).check(forced),
            group("queue", t("Queue", "队列"),
                command("topPrio", t("Move to top", "移到顶部")),
                command("increasePrio", t("Move up", "向上移动")),
                command("decreasePrio", t("Move down", "向下移动")),
                command("bottomPrio", t("Move to bottom", "移到底部")))
                .when(queue, t("Queueing is disabled", "未启用队列")),
            group("speed", t("Speed limits", "速度限制"),
                speed(false, downloads.stream().mapToInt(Download::getDownloadRateLimitBytesPerSecond),
                        v -> torrent("setDownloadLimit", Map.of("limit", v))),
                speed(true, downloads.stream().mapToInt(Download::getUploadRateLimitBytesPerSecond),
                        v -> torrent("setUploadLimit", Map.of("limit", v)))),
            separator(),
            categories(downloads),
            tags(downloads),
            new HostMenuItem("rename", t("Rename display name…", "更改显示名称…"),
                    v -> torrent("rename", Map.of("name", v)))
                    .input(t("Display name", "显示名称"), first.getName()).when(downloads.size() == 1, one),
            location(downloads),
            command("reannounce", t("Update tracker", "更新 Tracker")).when(metadata, unavailable),
            command("recheck", t("Force recheck", "强制重新校验"))
                    .when(metadata && downloads.stream().noneMatch(Download::isChecking), unavailable)
                    .confirm(t("Temporarily stop and recheck the selected torrents?", "暂时停止并校验所选任务？")),
            new HostMenuItem("show", t("Show in file manager", "在文件管理器中显示"), null).disable(desktop),
            separator(),
            new HostMenuItem("remove", t("Remove from library", "从库中移除"),
                    v -> torrent("delete", Map.of("deleteFiles", "false")))
                    .confirm(t("Remove the selected torrents and keep downloaded data?",
                            "移除所选任务并保留已下载的数据？"))
        );
    }

    private HostMenuItem location(List<Download> downloads) {
        var paths = downloads.stream().map(d -> TorrentOptions.string(TorrentOptions.read(c, d), "save_path",
                Objects.toString(d.getStats().getDownloadDirectory(), ""))).distinct().limit(2).toList();
        return new HostMenuItem("location", t("Change save location…", "更改保存目录…"), v -> {
            try {
                Path target = Path.of(v.trim());
                if (!target.isAbsolute()) throw new ApiError(400, "Enter an absolute directory on the host");
                torrent("setLocation", Map.of("location", target.normalize().toString()));
            } catch (InvalidPathException e) {
                throw new ApiError(400, "Invalid directory");
            }
        }).directory(t("Directory on the host", "宿主机目录"), paths.size() == 1 ? paths.get(0) : "")
            .confirm(t("Change the save directory and turn off automatic management? Data may move now or on completion.",
                    "更改保存目录并关闭自动管理？数据可能立即移动，也可能在下载完成后移动。"))
            .when(downloads.stream().noneMatch(d -> d.isMoving() || d.isChecking()), unavailable);
    }

    private HostMenuItem categories(List<Download> downloads) {
        var menu = group("categories", t("Category", "分类"));
        var groups = new Groups(c);
        var names = new TreeSet<>(c.views.categories().keySet());
        names.add("");
        for (String name : names.stream().limit(256).toList()) {
            boolean selected = downloads.stream().allMatch(d -> groups.category(d).equals(name));
            menu.children.add(new HostMenuItem("category/" + name,
                    name.isEmpty() ? t("Uncategorized", "未分类") : name,
                    v -> c.views.handle("torrents/setCategory", new Request(session,
                            Map.of("hashes", s.hashes(), "category", name), Map.of())))
                    .check(selected).type("radio"));
        }
        return menu;
    }

    private HostMenuItem tags(List<Download> downloads) {
        var menu = group("tags", t("Tags", "标签"));
        var groups = new Groups(c);
        var names = groups.allTags();
        var assigned = downloads.stream().map(d -> groups.tags(d, names)).toList();
        for (String name : names.stream().limit(256).toList()) {
            if (name.isBlank() || !name.equals(name.strip()) || name.contains(",")) continue;
            boolean selected = assigned.stream().allMatch(set -> set.contains(name));
            menu.children.add(new HostMenuItem("tag/" + name, name,
                    v -> c.views.handle(selected ? "torrents/removeTags" : "torrents/addTags",
                            new Request(session, Map.of("hashes", s.hashes(), "tags", name), Map.of())))
                    .check(selected));
        }
        return menu.when(!menu.children.isEmpty(), t("No available tags", "没有可用的标签"));
    }

    private static void setPriority(DiskManagerFileInfo file, int priority) {
        if (file.isDeleted()) file.setDeleted(false);
        file.setNumericPriority(priority);
        file.setSkipped(false);
    }

    private HostMenuItem priority(int value, String label) {
        return new HostMenuItem("priority/" + value, label,
                v -> s.files().forEach(f -> setPriority(f, value)))
                .check(s.files().stream().allMatch(f -> !f.isSkipped() && !f.isDeleted()
                        && f.getNumericPriority() == value)).type("radio");
    }

    // FilesViewMenuUtil.changePriorityAuto ranks selected files above all other wanted files.
    private void autoPriority(Download d) {
        Set<Integer> selected = new HashSet<>();
        for (var file : s.files()) selected.add(file.getIndex());
        long next = 0;
        for (var file : d.getDiskManagerFileInfo()) {
            if (!selected.contains(file.getIndex()) && !file.isSkipped())
                next = Math.max(next, (long) file.getNumericPriority() + 1);
        }
        next += selected.size();
        if (next > (long) Integer.MAX_VALUE + 1) throw new ApiError(409, "File priority overflow");
        for (var file : s.files()) setPriority(file, (int)--next);
    }

    private List<HostMenuItem> files() {
        Download d = s.downloads().get(0);
        var file = s.files().get(0);
        String path = TorrentDetails.relative(d, file);
        String folder = path.substring(0, path.lastIndexOf('/') + 1);
        var root = Path.of(d.getSavePath()).toAbsolutePath().normalize().getParent();
        boolean linked = root == null || !root.resolve(path).normalize().equals(file.getFile(true).toPath().toAbsolutePath().normalize());
        String numeric = s.files().stream().allMatch(f -> f.getNumericPriority() == file.getNumericPriority())
                ? Integer.toString(file.getNumericPriority()) : "";
        return List.of(
            group("priority", t("Priority", "优先级"),
                priority(2, t("Highest", "最高")), priority(1, t("High", "高")),
                priority(0, t("Normal", "普通")), priority(-1, t("Low", "低")),
                new HostMenuItem("skip", t("Skip", "跳过"),
                        v -> torrent("filePrio", Map.of("id", s.indexes(), "priority", "0")))
                        .check(s.files().stream().allMatch(f -> f.isSkipped() || f.isDeleted())).type("radio"),
                separator(),
                new HostMenuItem("numeric", t("Numeric priority…", "数字优先级…"),
                        v -> s.files().forEach(f -> setPriority(f, Integer.parseInt(v))))
                        .number(t("Priority", "优先级"), numeric, Integer.MIN_VALUE + 1, Integer.MAX_VALUE),
                new HostMenuItem("autoPriority", t("Prioritize in selection order", "按选择顺序设置优先级"),
                        v -> autoPriority(d))),
            new HostMenuItem("fileRename", t("Rename file…", "重命名文件…"), value -> {
                String name = value.trim();
                if (name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\"))
                    throw new ApiError(400, "Enter a file name without a path");
                torrent("renameFile", Map.of("oldPath", path, "newPath", folder + name));
            }).input(t("File name", "文件名"), path.substring(folder.length()))
                .confirm(t("Rename this file on disk? BiglyBT may briefly stop the torrent.",
                        "重命名磁盘上的文件？BiglyBT 可能短暂停止任务。"))
                .when(!linked && s.files().size() == 1, t("Select one file in the torrent folder", "请选择种子目录内的单个文件")),
            new HostMenuItem("open", t("Open locally", "在本机打开"), null).disable(desktop),
            new HostMenuItem("show", t("Show in file manager", "在文件管理器中显示"), null).disable(desktop)
        );
    }

    private List<HostMenuItem> peers() {
        List<Peer> peers = s.connections();
        boolean priority = peers.stream().allMatch(Peer::isPriorityConnection);
        boolean snubbed = peers.stream().allMatch(Peer::isSnubbed);
        boolean numeric = peers.stream().allMatch(p -> p.getIp().matches("[0-9a-fA-F:.]+")
                && (p.getIp().contains(":") || p.getIp().matches("\\d+(\\.\\d+){3}")));
        return List.of(
            new HostMenuItem("priority", t("Priority connection", "优先连接"),
                v -> peers.forEach(p -> p.setPriorityConnection(!priority))).check(priority),
            new HostMenuItem("snub", t("Block upload", "阻止上传"),
                v -> peers.forEach(p -> p.setSnubbed(!snubbed))).check(snubbed)
                .when(s.downloads().get(0).isComplete(false), t("Available when seeding", "仅做种时可用")),
            speed(false, peers.stream().mapToInt(p -> p.getStats().getDownloadRateLimit()),
                v -> peers.forEach(p -> p.getStats().setDownloadRateLimit(Integer.parseInt(v)))),
            speed(true, peers.stream().mapToInt(p -> p.getStats().getUploadRateLimit()),
                v -> peers.forEach(p -> p.getStats().setUploadRateLimit(Integer.parseInt(v)))),
            separator(),
            new HostMenuItem("disconnect", t("Disconnect", "断开连接"),
                v -> peers.forEach(p -> p.getManager().removePeer(p)))
                .confirm(t("Disconnect the selected peers?", "断开与所选用户的连接？")),
            new HostMenuItem("ban", t("Ban IP addresses", "封禁 IP 地址"),
                v -> transfer("banPeers", Map.of("peers", s.peers())))
                .confirm(t("Ban these IP addresses across all BiglyBT torrents?", "在所有 BiglyBT 任务中封禁这些 IP 地址？"))
                .when(numeric, t("Only IP peers can be banned", "仅支持封禁 IP 地址"))
        );
    }
}
