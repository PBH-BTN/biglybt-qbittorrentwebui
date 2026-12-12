package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.components.UITextArea;
import com.biglybt.pif.ui.config.*;
import com.biglybt.pif.ui.model.BasicPluginConfigModel;
import com.google.gson.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import static com.ghostchu.biglybtplug.qbtwebui.Extras.*;

/** Native PIF controls. Lists reflect the same library and jobs as the WebUI.
 * Editors are explicit drafts so a background refresh never overwrites user input. */
final class ExtrasGui {
    private final Context c;
    private final BasicPluginConfigModel model;
    private final ParameterTabFolder tabs;
    private final boolean zh;
    private final List<Parameter> fields = new ArrayList<>();
    private final Map<UITextArea, String> previous = new IdentityHashMap<>();
    private final List<Editor> editors = new ArrayList<>();
    private UITextArea feeds, articles, rules, engines, jobs, results, tasks;
    private StringParameter searchId, feedPath;
    private IntParameter articlePage, searchPage;
    private volatile List<Extras.ArticleRow> displayed = List.of();
    private InfoParameter feedback;

    ExtrasGui(Context c, BasicPluginConfigModel model, ParameterTabFolder tabs) {
        this.c = c;
        this.model = model;
        this.tabs = tabs;
        zh = "zh".equals(c.pi.getUtilities().getLocaleUtilities().getCurrentLocale().getLanguage());
        feeds();
        rules();
        searches();
        creator();
    }

    private String tr(String en, String cn) { return zh ? cn : en; }
    private String label(String en, String cn) { return "!" + tr(en, cn) + "!"; }

    private <T extends Parameter> T field(T value) { fields.add(value); return value; }

    private StringParameter input(String key, String en, String cn) {
        return field(model.addStringParameter2("extras." + key, label(en, cn), ""));
    }

    private BooleanParameter toggle(String key, String en, String cn, boolean def) {
        return field(model.addBooleanParameter2("extras." + key, label(en, cn), def));
    }

    private UITextArea output(String en, String cn, int height) {
        var text = model.addTextArea(label(en, cn));
        text.setProperty(UITextArea.PT_HEIGHT_HINT, height);
        if (text instanceof Parameter p) field(p);
        return text;
    }

    private void begin(String en, String cn) {
        feedback = field(model.addInfoParameter2(label(en, cn), ""));
        feedback.setTextSelectable(true);
    }

    private void end(String en, String cn) {
        tabs.addTab(model.createGroup(label(en, cn), fields.toArray(Parameter[]::new)));
        fields.clear();
    }

    @FunctionalInterface private interface Run { String perform() throws Exception; }

    @FunctionalInterface private interface Fetch { JsonObject get(String key) throws Exception; }

    private final class Editor {
        private final StringParameter key;
        private final Fetch fetch;
        private final Supplier<List<?>> draft;
        private final Consumer<JsonObject> apply;
        private final InfoParameter status = feedback;
        private String loadedKey;
        private JsonObject loaded;
        private List<?> original;

        Editor(StringParameter key, Fetch fetch, Supplier<List<?>> draft, Consumer<JsonObject> apply) {
            this.key = key;
            this.fetch = fetch;
            this.draft = draft;
            this.apply = apply;
            editors.add(this);
        }

        synchronized String load() throws Exception {
            String id = key.getValue();
            JsonObject current = fetch.get(id);
            if (current == null) throw new IllegalArgumentException(tr("Not found", "不存在"));
            apply.accept(current);
            original = draft.get();
            loadedKey = id;
            loaded = current;
            return tr("Loaded", "已读取");
        }

        synchronized void sync() throws Exception {
            if (loaded == null || !key.getValue().equals(loadedKey)) return;
            JsonObject latest = fetch.get(loadedKey);
            if (loaded.equals(latest)) return;
            if (latest == null) {
                loaded = null;
                status.setValue(tr("Removed or renamed in WebUI", "WebUI 已删除或重命名"));
            } else if (original.equals(draft.get())) {
                apply.accept(latest);
                original = draft.get();
                loaded = latest;
                status.setValue(tr("Updated from WebUI", "已从 WebUI 更新"));
            } else {
                String warning = tr("WebUI changed. Draft retained. Reload to discard edits.",
                    "WebUI 已更改，已保留草稿。重新读取可放弃本地编辑。");
                if (!warning.equals(status.getValue())) status.setValue(warning);
            }
        }
    }

    private void button(String en, String cn, Run run) {
        var info = feedback;
        var button = field(model.addActionParameter2("!!", label(en, cn)));
        button.addListener(ignored -> {
            button.setEnabled(false);
            info.setValue(tr("Working…", "处理中…"));
            c.executor.execute(() -> {
                try {
                    info.setValue(run.perform());
                    refresh();
                } catch (Exception ex) {
                    info.setValue(Objects.toString(ex.getMessage(), ex.getClass().getSimpleName()));
                } finally {
                    button.setEnabled(true);
                }
            });
        });
    }

    private JsonElement call(String path, String... pairs) throws Exception {
        Map<String, String> args = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) args.put(pairs[i], pairs[i + 1]);
        Reply reply = c.extras.handle(path, new Request("native", args, Map.of()));
        if (reply.data == null || reply.data.length == 0) return JsonNull.INSTANCE;
        return JsonParser.parseString(new String(reply.data, StandardCharsets.UTF_8));
    }

    private String run(String path, String... pairs) throws Exception {
        call(path, pairs);
        return tr("Done", "完成");
    }

    private void feeds() {
        begin("RSS action", "订阅操作");
        feeds = output("Folder path • unread / total • URL", "目录路径 • 未读 / 总数 • 地址", 118);
        var path = input("feed.path", "Path (folder\\feed)", "路径（目录\\订阅名）");
        feedPath = path;
        var url = input("feed.url", "Feed URL", "订阅地址");
        var seconds = field(model.addIntParameter2("extras.feed.seconds",
            label("Interval, seconds (0 = default)", "刷新间隔，秒（0 为默认值）"), 0, 0, Integer.MAX_VALUE));
        Editor editor = new Editor(path, selected -> {
            JsonObject item = call("rss/items").getAsJsonObject();
            for (String name : selected.split("\\\\")) {
                if (!item.has(name) || !item.get(name).isJsonObject()) return null;
                item = item.getAsJsonObject(name);
            }
            return item;
        }, () -> List.of(url.getValue(), seconds.getValue()), item -> {
            url.setValue(value(item, "url", ""));
            seconds.setValue(number(item, "refreshInterval", 0));
        });
        button("Load feed", "读取订阅", editor::load);
        button("Add folder", "添加目录", () -> run("rss/addFolder", "path", path.getValue()));
        button("Add feed", "添加订阅", () -> {
            call("rss/addFeed", "path", path.getValue(), "url", url.getValue(), "refreshInterval", Integer.toString(seconds.getValue()));
            if (path.getValue().isEmpty()) path.setValue(url.getValue());
            return editor.load();
        });
        button("Save URL and interval", "保存地址和间隔", () -> {
            call("rss/setFeedURL", "path", path.getValue(), "url", url.getValue());
            call("rss/setFeedRefreshInterval", "path", path.getValue(), "refreshInterval", Integer.toString(seconds.getValue()));
            return editor.load();
        });
        var dest = input("feed.dest", "New path", "目标路径");
        button("Move / rename", "移动或重命名", () -> run("rss/moveItem", "itemPath", path.getValue(), "destPath", dest.getValue()));
        button("Refresh feed or folder", "刷新订阅或目录", () -> run("rss/refreshItem", "itemPath", path.getValue()));
        button("Mark as read", "标为已读", () -> run("rss/markAsRead", "itemPath", path.getValue()));
        button("Remove feed or folder", "移除订阅或目录", () -> run("rss/removeItem", "path", path.getValue()));
        articlePage = field(model.addIntParameter2("extras.feed.page",
            label("Article page (100 per page)", "文章页码（每页 100 条）"), 1, 1, 1000000));
        path.addListener(ignored -> articlePage.setValue(1));
        articles = output("Articles in selected feed • unread marked with *", "所选订阅的文章（* 表示未读）", 128);
        var index = field(model.addIntParameter2("extras.feed.index",
            label("Article number on this page", "本页文章序号"), 1, 1, 100));
        button("Mark article as read", "将选中文章标为已读", () -> {
            var row = article(index.getValue());
            return run("rss/markAsRead", "itemPath", row.path(), "articleId", row.id());
        });
        button("Add article torrent", "添加文章中的种子", () -> {
            var row = article(index.getValue());
            Extras.add(c, "native", row.torrentUrl(), new HashMap<>());
            return run("rss/markAsRead", "itemPath", row.path(), "articleId", row.id());
        });
        end("RSS feeds", "RSS 订阅");
    }

    private Extras.ArticleRow article(int index) {
        var snapshot = displayed;
        if (index < 1 || index > snapshot.size() || !snapshot.get(index - 1).path().equals(feedPath.getValue()))
            throw new IllegalArgumentException(tr("Select a displayed article", "请选择列表中显示的文章"));
        return snapshot.get(index - 1);
    }

    private Path outputFile(StringParameter draft, String extension) {
        String filename = draft.getValue().trim();
        if (!filename.toLowerCase(Locale.ROOT).endsWith(extension))
            throw new IllegalArgumentException(tr("Enter an output path ending in ", "请填写文件路径，后缀为 ") + extension);
        return Path.of(filename);
    }

    private void rules() {
        begin("Rule action", "规则操作");
        rules = output("Rules and feed URLs", "规则与订阅地址", 96);
        var name = input("rule.name", "Rule", "规则名");
        var enabled = toggle("rule.enabled", "Enabled", "启用", true);
        var feed = input("rule.feeds", "Affected URLs (one per line)", "适用订阅地址（每行一个）");
        feed.setMultiLine(2);
        var include = input("rule.must", "Must contain", "必须包含");
        var exclude = input("rule.not", "Must not contain", "不得包含");
        var regex = toggle("rule.regex", "Regular expressions", "使用正则表达式", false);
        var smart = toggle("rule.smart", "Smart episode filter", "智能剧集过滤", false);
        var episode = input("rule.episodes", "Episode filter", "剧集过滤");
        var priority = field(model.addIntParameter2("extras.rule.priority", label("Priority (lower first)", "优先级（小值优先）"), 0));
        var days = field(model.addIntParameter2("extras.rule.days", label("Ignore subsequent matches, days", "忽略后续匹配的天数"), 0, 0, 36500));
        var category = input("rule.category", "Category", "分类");
        var tags = input("rule.tags", "Tags (comma-separated)", "标签（以逗号分隔）");
        var folder = input("rule.folder", "Save path", "保存路径");
        var stopped = field(model.addStringListParameter2("extras.rule.stopped", label("Add stopped", "添加后停止"),
            new String[]{"default", "true", "false"}, zh ? new String[]{"默认", "总是", "从不"}
                : new String[]{"Default", "Always", "Never"}, "default"));
        var layout = field(model.addStringListParameter2("extras.rule.layout", label("Content layout", "内容布局"),
            new String[]{"default", "Original", "Subfolder", "NoSubfolder"},
            zh ? new String[]{"默认", "原始布局", "创建子目录", "不创建子目录"}
               : new String[]{"Default", "Original", "Create subfolder", "No subfolder"}, "default"));
        var history = field(model.addInfoParameter2(label("Last match • matched episodes", "上次匹配 • 已匹配剧集"), ""));
        Editor editor = new Editor(name, selected -> call("rss/rules").getAsJsonObject().getAsJsonObject(selected),
            () -> List.of(enabled.getValue(), feed.getValue(), include.getValue(), exclude.getValue(), regex.getValue(),
                smart.getValue(), episode.getValue(), priority.getValue(), days.getValue(), category.getValue(),
                tags.getValue(), folder.getValue(), stopped.getValue(), layout.getValue()), r -> {
            enabled.setValue(flag(r, "enabled", true));
            feed.setValue(join(r, "affectedFeeds", "\n"));
            include.setValue(value(r, "mustContain", ""));
            exclude.setValue(value(r, "mustNotContain", ""));
            regex.setValue(flag(r, "useRegex", false));
            smart.setValue(flag(r, "smartFilter", false));
            episode.setValue(value(r, "episodeFilter", ""));
            priority.setValue(number(r, "priority", 0));
            days.setValue(number(r, "ignoreDays", 0));
            var p = r.getAsJsonObject("torrentParams");
            category.setValue(value(p, "category", ""));
            tags.setValue(join(p, "tags", ", "));
            folder.setValue(value(p, "save_path", ""));
            stopped.setValue(value(p, "stopped", "default"));
            layout.setValue(value(p, "content_layout", "default"));
            history.setValue(value(r, "lastMatch", "") + "   " + join(r, "previouslyMatchedEpisodes", ", "));
        });
        button("Load rule", "读取规则", editor::load);
        button("Create / save rule", "新建或保存规则", () -> {
            String key = name.getValue().trim();
            if (key.isEmpty()) throw new IllegalArgumentException(tr("Enter a name", "请填写规则名"));
            var r = call("rss/rules").getAsJsonObject().getAsJsonObject(key);
            if (r == null) r = FeedRule.normalize(new JsonObject());
            r.addProperty("enabled", enabled.getValue());
            r.add("affectedFeeds", list(feed.getValue(), "\\R"));
            r.addProperty("mustContain", include.getValue());
            r.addProperty("mustNotContain", exclude.getValue());
            r.addProperty("useRegex", regex.getValue());
            r.addProperty("smartFilter", smart.getValue());
            r.addProperty("episodeFilter", episode.getValue());
            r.addProperty("priority", priority.getValue());
            r.addProperty("ignoreDays", days.getValue());
            var p = r.getAsJsonObject("torrentParams");
            p.addProperty("category", category.getValue());
            p.add("tags", list(tags.getValue(), ","));
            p.addProperty("save_path", folder.getValue());
            if (!folder.getValue().isBlank()) p.addProperty("use_auto_tmm", false);
            else p.remove("use_auto_tmm");
            if ("default".equals(stopped.getValue())) p.remove("stopped");
            else p.addProperty("stopped", Boolean.parseBoolean(stopped.getValue()));
            if ("default".equals(layout.getValue())) p.remove("content_layout");
            else p.addProperty("content_layout", layout.getValue());
            call("rss/setRule", "ruleName", key, "ruleDef", r.toString());
            name.setValue(key);
            return editor.load();
        });
        var newName = input("rule.dest", "New rule name", "新规则名");
        button("Rename", "重命名", () -> run("rss/renameRule", "ruleName", name.getValue(), "newRuleName", newName.getValue()));
        button("Duplicate", "复制规则", () -> run("rss/cloneRule", "sourceName", name.getValue(), "cloneName", newName.getValue()));
        button("Remove rule", "移除规则", () -> run("rss/removeRule", "ruleName", name.getValue()));
        var matches = output("Matching articles", "匹配文章", 88);
        button("Preview matches", "预览匹配", () -> {
            var data = call("rss/matchingArticles", "ruleName", name.getValue()).getAsJsonObject();
            var titles = new StringJoiner("\n");
            for (String key : data.keySet()) titles.add(key + "\n" + join(data, key, "\n"));
            matches.setText(titles.toString());
            return tr("Done", "完成");
        });
        var file = input("rule.file", "Rules file (.json)", "规则文件（.json）");
        button("Import rules", "导入规则", () -> {
            Path input = outputFile(file, ".json");
            if (Files.size(input) > 32L * 1024 * 1024) throw new IllegalArgumentException(tr("File too large", "文件过大"));
            c.extras.handle("rss/importRules", new Request("native", Map.of(), Map.of(input.getFileName().toString(), Files.readAllBytes(input))));
            return tr("Imported", "已导入");
        });
        button("Export to new file", "导出到新文件", () -> {
            Path output = outputFile(file, ".json");
            Reply data = c.extras.handle("rss/exportRules", new Request("native", Map.of(), Map.of()));
            Files.write(output, data.data, StandardOpenOption.CREATE_NEW);
            return output.toString();
        });
        end("RSS rules", "RSS 规则");
    }

    private static JsonArray list(String input, String delim) {
        var result = new JsonArray();
        Arrays.stream(input.split(delim)).map(String::strip).filter(s -> !s.isEmpty()).forEach(result::add);
        return result;
    }

    private static String join(JsonObject o, String k, String sep) {
        var text = new StringJoiner(sep);
        for (var v : o.getAsJsonArray(k)) if (v.isJsonPrimitive()) text.add(v.getAsString());
        return text.toString();
    }

    private void searches() {
        begin("Search action", "搜索操作");
        engines = output("Provider IDs and names", "搜索引擎 ID 和名称", 86);
        var template = input("search.template", "OpenSearch XML URL or RSS template with {searchTerms}",
            "OpenSearch XML 地址或含 {searchTerms} 的 RSS 模板");
        button("Install", "安装引擎", () -> run("search/installPlugin", "sources", template.getValue()));
        button("Update templates", "更新模板", () -> run("search/updatePlugins"));
        var engine = input("search.engine", "Provider IDs (| separated, blank = enabled)", "引擎 ID（以 | 分隔，留空选择已启用）");
        button("Enable", "启用引擎", () -> run("search/enablePlugin", "names", engine.getValue(), "enable", "true"));
        button("Disable", "停用引擎", () -> run("search/enablePlugin", "names", engine.getValue(), "enable", "false"));
        button("Uninstall template", "卸载模板", () -> run("search/uninstallPlugin", "names", engine.getValue()));
        var pattern = input("search.pattern", "Search terms", "关键词");
        searchId = input("search.id", "Search ID", "搜索 ID");
        button("Load query and providers", "读取搜索条件和引擎", () -> {
            if (searchId.getValue().isBlank()) throw new IllegalArgumentException(tr("Enter a search ID", "请填写搜索 ID"));
            var job = call("search/status", "id", searchId.getValue()).getAsJsonArray().get(0).getAsJsonObject();
            pattern.setValue(value(job, "pattern", ""));
            engine.setValue(join(job, "plugins", "|"));
            return tr("Loaded", "已读取");
        });
        button("Start", "开始搜索", () -> {
            JsonObject response = call("search/start", "plugins", engine.getValue().isBlank() ? "enabled" : engine.getValue(),
                "pattern", pattern.getValue(), "category", "all").getAsJsonObject();
            String id = response.get("id").getAsString();
            searchId.setValue(id);
            return id;
        });
        button("Stop", "停止搜索", () -> run("search/stop", "id", searchId.getValue()));
        button("Delete search", "删除搜索", () -> run("search/delete", "id", searchId.getValue()));
        jobs = output("ID • query • status • result count", "ID • 关键词 • 状态 • 结果数", 66);
        searchPage = field(model.addIntParameter2("extras.search.page",
            label("Result page (100 per page)", "结果页码（每页 100 条）"), 1, 1, 200));
        searchId.addListener(ignored -> searchPage.setValue(1));
        results = output("Results • bytes • seeders / leechers • provider", "搜索结果 • 字节 • 做种 / 下载 • 引擎", 120);
        var index = field(model.addIntParameter2("extras.search.index", label("Result number", "结果序号"), 1, 1, Integer.MAX_VALUE));
        searchPage.addListener(ignored -> index.setValue((searchPage.getValue() - 1) * 100 + 1));
        button("Add result", "添加搜索结果", () -> {
            var rows = call("search/results", "id", searchId.getValue(), "offset", Integer.toString(index.getValue() - 1),
                "limit", "1").getAsJsonObject().getAsJsonArray("results");
            if (rows.size() == 0) throw new IllegalArgumentException(tr("Unknown result", "结果不存在"));
            var row = rows.get(0).getAsJsonObject();
            return run("search/downloadTorrent", "torrentUrl", value(row, "fileUrl", ""), "pluginName", value(row, "engineName", ""));
        });
        end("Search", "搜索");
    }

    private void creator() {
        begin("Creator action", "制种操作");
        var source = input("create.path", "Source file or directory", "源文件或目录");
        var outputPath = input("create.output", "Output .torrent (optional)", "输出 .torrent 路径（可选）");
        var format = field(model.addStringListParameter2("extras.create.format", label("Format", "格式"),
            new String[]{"hybrid", "v1", "v2"}, new String[]{"Hybrid", "v1", "v2"}, "hybrid"));
        var size = field(model.addIntParameter2("extras.create.size", label("Piece size in bytes (0 = auto)", "分片字节数（0 自动）"),
            0, 0, 128 * 1024 * 1024));
        var hidden = toggle("create.ignore", "Ignore dotfiles", "忽略点文件", true);
        var priv = toggle("create.private", "Private torrent", "私有种子", false);
        var seed = toggle("create.seed", "Start seeding", "开始做种", false);
        var trackers = input("create.trackers", "Trackers (blank line between tiers)", "Tracker（分组间空一行）");
        trackers.setMultiLine(3);
        var seeds = input("create.web", "Web seeds (one per line)", "Web Seed（每行一个）");
        seeds.setMultiLine(2);
        var comment = input("create.comment", "Comment", "备注");
        var origin = input("create.origin", "Source tag", "来源标记");
        var id = input("create.id", "Task ID", "任务 ID");
        button("Load task settings", "读取任务选项", () -> {
            if (id.getValue().isBlank()) throw new IllegalArgumentException(tr("Enter a task ID", "请填写任务 ID"));
            var job = call("torrentcreator/status", "taskID", id.getValue()).getAsJsonArray().get(0).getAsJsonObject();
            source.setValue(value(job, "sourcePath", ""));
            outputPath.setValue(value(job, "torrentFilePath", ""));
            format.setValue(value(job, "format", "hybrid"));
            size.setValue(number(job, "pieceSize", 0));
            hidden.setValue(flag(job, "ignoreDotfiles", true));
            priv.setValue(flag(job, "private", false));
            // The status API omits startSeeding. Never reuse the previous form's seeding choice.
            seed.setValue(false);
            trackers.setValue(job.has("trackers") ? join(job, "trackers", "\n") : "");
            seeds.setValue(job.has("urlSeeds") ? join(job, "urlSeeds", "\n") : "");
            comment.setValue(value(job, "comment", ""));
            origin.setValue(value(job, "source", ""));
            return tr("Loaded. Start seeding is off.", "已读取，默认关闭开始做种。");
        });
        button("Create torrent", "制作种子", () -> {
            var job = call("torrentcreator/addTask", "sourcePath", source.getValue(), "torrentFilePath", outputPath.getValue(),
                "format", format.getValue(), "pieceSize", Integer.toString(size.getValue()), "private", Boolean.toString(priv.getValue()),
                "ignoreDotfiles", Boolean.toString(hidden.getValue()), "startSeeding", Boolean.toString(seed.getValue()),
                "trackers", encode(trackers), "urlSeeds", encode(seeds), "comment", comment.getValue(), "source", origin.getValue());
            String key = job.getAsJsonObject().get("taskID").getAsString();
            id.setValue(key);
            return key;
        });
        button("Export task to new output file", "将任务导出到新文件", () -> {
            Path output = outputFile(outputPath, ".torrent");
            Reply data = c.extras.handle("torrentcreator/torrentFile", new Request("native", Map.of("taskID", id.getValue()), Map.of()));
            Files.write(output, data.data, StandardOpenOption.CREATE_NEW);
            return output.toString();
        });
        button("Cancel / remove task", "取消或移除任务", () -> run("torrentcreator/deleteTask", "taskID", id.getValue()));
        tasks = output("ID • source • status", "ID • 源路径 • 状态", 125);
        end("Torrent creator", "制作种子");
    }

    private static String encode(StringParameter value) {
        return value.getValue().lines().map(s -> URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"))
            .collect(Collectors.joining("|"));
    }

    private void show(UITextArea area, StringJoiner lines) {
        String text = lines.toString();
        if (!text.equals(previous.put(area, text))) area.setText(text);
    }

    synchronized void refresh() {
        try {
            for (var editor : editors) editor.sync();
            var list = new StringJoiner("\n");
            for (var entry : call("rss/rules").getAsJsonObject().entrySet()) {
                var rule = entry.getValue().getAsJsonObject();
                list.add((flag(rule, "enabled", true) ? "✓ " : "– ") + entry.getKey() + "   " + join(rule, "affectedFeeds", ", "));
            }
            show(rules, list);
            show(feeds, c.extras.feedSummary());
            String feed = feedPath.getValue();
            var rows = c.extras.articles(feed, (articlePage.getValue() - 1) * 100);
            list = new StringJoiner("\n");
            int position = 0;
            for (var row : rows) list.add(++position + ". " + (row.read() ? "" : "* ") + row.title());
            show(articles, list);
            displayed = rows;
            list = new StringJoiner("\n");
            for (var e : call("search/plugins").getAsJsonArray()) {
                var p = e.getAsJsonObject();
                list.add((flag(p, "enabled", true) ? "✓ " : "– ") + value(p, "name", "") + "   " + value(p, "fullName", ""));
            }
            show(engines, list);
            list = new StringJoiner("\n");
            String selected = searchId.getValue();
            int count = 0;
            for (var e : call("search/status").getAsJsonArray()) {
                var job = e.getAsJsonObject();
                String id = value(job, "id", "");
                if (id.equals(selected)) count = number(job, "total", 0);
                list.add(id + "   " + value(job, "pattern", "") + "   " + value(job, "status", "") + "   " + value(job, "total", "0"));
            }
            show(jobs, list);
            list = new StringJoiner("\n");
            int n = (searchPage.getValue() - 1) * 100;
            if (n < count) {
                var hits = call("search/results", "id", selected, "offset", Integer.toString(n), "limit", "100")
                    .getAsJsonObject().getAsJsonArray("results");
                for (var e : hits) {
                    var row = e.getAsJsonObject();
                    list.add(++n + ".  " + value(row, "fileName", "") + "   " + value(row, "fileSize", "") + " B   "
                        + value(row, "nbSeeders", "-") + " / " + value(row, "nbLeechers", "-") + "   " + value(row, "engineName", ""));
                }
            }
            show(results, list);
            list = new StringJoiner("\n");
            for (var e : call("torrentcreator/status").getAsJsonArray()) {
                var task = e.getAsJsonObject();
                list.add(value(task, "taskID", "") + "   " + value(task, "sourcePath", "") + "   " + value(task, "status", "")
                    + (task.has("progress") ? " " + value(task, "progress", "") + "%" : "") + " " + value(task, "errorMessage", ""));
            }
            show(tasks, list);
        } catch (Exception e) { c.log("Unable to refresh extra settings: " + e.getClass().getSimpleName()); }
    }
}
