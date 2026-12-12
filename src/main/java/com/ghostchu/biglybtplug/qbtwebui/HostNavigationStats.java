package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.PluginConfig;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.network.ConnectionManager;
import com.biglybt.plugin.dht.DHTPlugin; //TODO: Internal usage
import com.biglybt.core.CoreFactory; //TODO: Internal usage
import com.biglybt.core.config.impl.TransferSpeedValidator; //TODO: Internal usage
import com.biglybt.core.util.DisplayFormatters; //TODO: Internal usage

import java.text.NumberFormat;
import java.util.*;
import java.util.concurrent.*;

import static com.ghostchu.biglybtplug.qbtwebui.HostNavigation.*;

/** The DHT population estimate and the routing table count in qBittorrent have different meanings. */
final class HostNavigationStats {
    private final Context c;
    private final PluginConfig config;
    private record Population(String state, long count) {}
    private volatile Population population = new Population("starting", -1);
    private final ScheduledFuture<?> dht;

    HostNavigationStats(Context c) {
        this.c = c;
        config = c.pi.getPluginconfig();
        dht = c.executor.scheduleWithFixedDelay(this::sampleDht, 0, 10, TimeUnit.SECONDS);
    }

    void close() { dht.cancel(false); }

    private void sampleDht() {
        try {
            var pi = c.pi.getPluginManager().getPluginInterfaceByClass(DHTPlugin.class); //TODO: Internal usage
            if (pi == null) {
                population = new Population("disabled", -1);
                return;
            }
            var plugin = (DHTPlugin)pi.getPlugin(); //TODO: Internal usage
            population = switch (plugin.getStatus()) { //TODO: Internal usage
                case DHTPlugin.STATUS_DISABLED -> new Population("disabled", -1); //TODO: Internal usage
                case DHTPlugin.STATUS_FAILED -> new Population("failed", -1); //TODO: Internal usage
                case DHTPlugin.STATUS_RUNNING -> { //TODO: Internal usage
                    var nets = plugin.getDHTs(); //TODO: Internal usage
                    if (nets.length == 0 || nets[0] == null) yield new Population("starting", -1); //TODO: Internal usage
                    yield new Population("running", nets[0].getControl().getStats().getEstimatedDHTSize()); //TODO: Internal usage
                }
                default -> new Population("starting", -1);
            };
        } catch (RuntimeException | LinkageError e) { population = new Population("failed", -1); }
    }

    void library(Frame f) {
        int total = 0, simple = 0, incomplete = 0;
        for (var d : c.pi.getDownloadManager().getDownloads()) {
            if (d.isRemoved() || d.getFlag(Download.FLAG_METADATA_DOWNLOAD)) continue;
            total++;
            if (!d.getFlag(Download.FLAG_LOW_NOISE)) simple++;
            if (!d.isComplete(false)) incomplete++;
        }
        String reason = f.tr("The BiglyBT desktop is not attached", "未连接 BiglyBT 桌面界面");
        f.tree("library", c, f.tr("My Torrents", "我的种子"), "folder", "").put("group", true);
        f.tree("all", c, f.tr("Library", "媒体库"), "library", "library")
                .put("badge", simple == total ? "" + total : simple + " | " + total)
                .put("tip", f.tr("Without low-noise transfers / all transfers", "排除低噪声任务 / 全部任务"))
                .put("filter", "all");
        f.tree("incomplete", c, f.tr("Downloading", "下载中"), "down", "library")
                .put("badge", "" + incomplete).put("reason", reason);
        f.tree("complete", c, f.tr("Completed", "已完成"), "complete", "library")
                .put("badge", "" + (total - incomplete)).put("filter", "completed");
        f.tree("options", c, "BiglyBT", "folder", "").put("group", true);
        f.tree("settings", c, f.tr("Settings", "设置"), "settings", "options").put("settings", true);
    }

    private Item status(Frame f, String key, String label, String icon) {
        var nativeItem = f.byKey.get(key);
        if (nativeItem != null) return nativeItem;
        if (f.nativeStatus && !key.equals("statusDown") && !key.equals("statusUp")) return null;
        return f.status(key, c, label, icon);
    }

    void status(Frame f) {
        var stats = c.pi.getDownloadManager().getStats();
        long sent = stats.getOverallDataBytesSent(), received = stats.getOverallDataBytesReceived();
        double ratio = Math.floor(1000.0 * sent / (received + 1.0)) / 1000;
        var sr = status(f, "srStatus", f.tr("Share ratio", "分享率"), "ratio");
        if (sr != null) sr.put("raw", ratio).put("unit", "ratio").put("level", ratio < .5 ? "bad" : ratio < .9 ? "warn" : "good")
                .view.putIfAbsent("tip", f.tr("Lifetime share ratio ", "累计分享率 ") + ratio);
        var nat = status(f, "natStatus", "NAT", "network");
        if (nat != null) {
            var manager = c.pi.getConnectionManager();
            int value = manager.getNATStatus();
            nat.put("raw", value).put("level", switch (value) {
                case ConnectionManager.NAT_OK -> "good";
                case ConnectionManager.NAT_PROBABLY_OK -> "warn";
                case ConnectionManager.NAT_BAD -> "bad";
                default -> "unknown";
            });
            var text = manager.getNATStatusEx();
            if (text != null && text.length > 1) nat.view.putIfAbsent("tip", Objects.toString(text[1], ""));
        }
        var ips = c.pi.getIPFilter();
        var filter = status(f, "ipBlocked", "IPs: " + ips.getNumberOfBlockedIPs(), "shield");
        if (filter != null) {
            filter.put("raw", ips.getNumberOfBlockedIPs()).put("unit", "blocked").put("ranges", ips.getNumberOfRanges())
                    .put("banned", ips.getNumberOfBannedIPs()).put("active", ips.isEnabled());
            filter.view.putIfAbsent("tip", f.tr("IP filter · blocked / banned ", "IP 过滤 · 已拦截 / 已封禁 ")
                    + ips.getNumberOfBlockedIPs() + " / " + ips.getNumberOfBannedIPs());
        }
        Population pop = population;
        String dhtText = switch (pop.state) {
            case "disabled" -> f.tr("DHT disabled", "DHT 已禁用");
            case "failed" -> f.tr("DHT failed", "DHT 失败");
            case "running" -> NumberFormat.getIntegerInstance(f.chinese ? Locale.CHINA : Locale.US).format(pop.count)
                    + f.tr(" users online", " 位用户在线");
            default -> f.tr("DHT initializing", "DHT 初始化中");
        };
        var dhtItem = status(f, "dhtStatus", dhtText, "globe");
        if (dhtItem != null) {
            dhtItem.put("state", pop.state).put("unit", "estimated_users");
            if (pop.count >= 0) dhtItem.put("raw", pop.count);
            dhtItem.put("tip", f.tr("Estimated users on the first BiglyBT DHT network", "BiglyBT 首个 DHT 网络的估算用户数"));
        }
        rate(f, false, stats.getDataReceiveRate(), stats.getProtocolReceiveRate());
        rate(f, true, stats.getDataSendRate(), stats.getProtocolSendRate());
    }

    private long limit(boolean up) {
        return config.getCoreLongParameter(up ? PluginConfig.CORE_PARAM_LONG_MAX_UPLOAD_SPEED_KBYTES_PER_SEC
                : PluginConfig.CORE_PARAM_LONG_MAX_DOWNLOAD_SPEED_KBYTES_PER_SEC);
    }

    private void rate(Frame f, boolean up, long data, long protocol) {
        long limit = limit(up);
        boolean seedMode = up && config.getCoreBooleanParameter(PluginConfig.CORE_PARAM_BOOLEAN_MAX_UPLOAD_SPEED_SEEDING);
        long seedLimit = up ? config.getCoreLongParameter(PluginConfig.CORE_PARAM_LONG_MAX_UPLOAD_SPEED_SEEDING_KBYTES_PER_SEC) : 0;
        boolean seedActive = seedMode && c.pi.getDownloadManager().isSeedingOnly();
        boolean available = false, auto = false;
        if (up) try {
            var core = CoreFactory.getSingleton(); //TODO: Internal usage
            available = TransferSpeedValidator.isAutoUploadAvailable(core); //TODO: Internal usage
            auto = available && TransferSpeedValidator.isAutoSpeedActive(core.getGlobalManager()); //TODO: Internal usage
        } catch (LinkageError | RuntimeException ignored) {}
        String diff = !seedActive ? "" : seedLimit == 0 ? "+∞K" : (seedLimit >= limit ? "+" : "") + (seedLimit - limit) + "K";
        String speed = DisplayFormatters.formatDataProtByteCountToKiBEtcPerSec(data, protocol); //TODO: Internal usage
        String text = (limit > 0 ? "[" + limit + "K" + diff + "] " : "") + (auto ? "* " : "") + speed;
        Item item = status(f, up ? "statusUp" : "statusDown", text, up ? "up" : "down");
        String name = up ? f.tr("Upload", "上传") : f.tr("Download", "下载");
        String tip = name + f.tr(" · data + protocol ", " · 数据 + 协议 ") + data + " + " + protocol + " B/s"
                + (auto ? f.tr(" · automatic upload", " · 自动上传调速") : "")
                + (seedActive ? f.tr(" · seeding only ", " · 仅做种限速 ") + seedLimit + " KiB/s" : "");
        item.put("raw", data).put("protocol", protocol).put("limit", limit * 1024).put("unit", "B/s")
                .put("rate", up ? "up" : "down").put("tip", tip);
        item.action(up ? "rate.up" : "rate.down", c, name + f.tr(" limit…", "限速…"), "number",
                Map.of("value", limit));
        if (!up) return;
        item.put("auto", auto).put("seedActive", seedActive).put("seedLimit", seedLimit * 1024);
        item.action("rate.auto", c, f.tr("Automatic upload", "自动上传调速"), "toggle",
                Map.of("checked", config.getCoreBooleanParameter(PluginConfig.CORE_PARAM_BOOLEAN_AUTO_SPEED_ON), "available", available));
        item.action("rate.autoSeed", c, f.tr("Automatic upload while seeding", "仅做种时自动调速"), "toggle",
                Map.of("checked", config.getCoreBooleanParameter(PluginConfig.CORE_PARAM_BOOLEAN_AUTO_SPEED_SEEDING_ON), "available", available));
        item.action("rate.seedMode", c, f.tr("Separate seeding limit", "仅做种时单独限速"), "toggle", Map.of("checked", seedMode));
        item.action("rate.seed", c, f.tr("Seeding upload limit…", "仅做种时上传限速…"), "number", Map.of("value", seedLimit));
    }

    synchronized Reply invoke(Request request, Command cmd) throws Exception {
        switch (cmd.op) {
            case "rate.up", "rate.down", "rate.seed" -> {
                long n = request.number("value", -1);
                if (n < 0 || n > Integer.MAX_VALUE / 1024) throw new ApiError(400, "Invalid KiB/s limit");
                boolean up = cmd.op.equals("rate.up");
                boolean seed = cmd.op.equals("rate.seed");
                String key = PluginConfig.CORE_PARAM_LONG_MAX_UPLOAD_SPEED_SEEDING_KBYTES_PER_SEC;
                long prior = seed ? config.getCoreLongParameter(key) : limit(up);
                if (!Objects.equals(prior, cmd.descriptor.get("value"))) throw stale();
                if (seed) config.setCoreLongParameter(key, n);
                else c.views.handle("transfer/" + (up ? "setUploadLimit" : "setDownloadLimit"),
                        new Request(request.session, Map.of("limit", Long.toString(n * 1024)), Map.of()));
            }
            case "rate.auto", "rate.autoSeed", "rate.seedMode" -> {
                String key = switch (cmd.op) {
                    case "rate.auto" -> PluginConfig.CORE_PARAM_BOOLEAN_AUTO_SPEED_ON;
                    case "rate.autoSeed" -> PluginConfig.CORE_PARAM_BOOLEAN_AUTO_SPEED_SEEDING_ON;
                    default -> PluginConfig.CORE_PARAM_BOOLEAN_MAX_UPLOAD_SPEED_SEEDING;
                };
                boolean value = config.getCoreBooleanParameter(key);
                if (!Objects.equals(value, cmd.descriptor.get("checked"))) throw stale();
                if (!value && Boolean.FALSE.equals(cmd.descriptor.get("available"))) throw new ApiError(409, "Auto speed unavailable");
                config.setCoreBooleanParameter(key, !value);
            }
            default -> throw stale();
        }
        return Reply.json(Map.of("ok", true));
    }
}
