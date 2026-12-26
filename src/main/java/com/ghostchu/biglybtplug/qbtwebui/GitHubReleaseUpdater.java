package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.PluginInterface;
import com.biglybt.pif.logging.LoggerChannel;
import com.biglybt.pif.update.UpdatableComponent;
import com.biglybt.pif.update.Update;
import com.biglybt.pif.update.UpdateChecker;
import com.biglybt.pif.update.UpdateInstaller;
import com.biglybt.pif.utils.resourcedownloader.ResourceDownloader;
import com.biglybt.pif.utils.resourcedownloader.ResourceDownloaderAdapter;
import com.biglybt.pif.utils.resourcedownloader.ResourceDownloaderException;
import com.biglybt.pif.utils.resourcedownloader.ResourceDownloaderFactory;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class GitHubReleaseUpdater implements UpdatableComponent {
    static final String CONFIG_AUTO_UPDATE = "updater.autoUpdate";
    private static final String REPO = "PBH-BTN/biglybt-qbittorrentwebui";
    private static final String LATEST_RELEASE_API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String MANIFEST_ASSET_NAME = "update-manifest.json";
    private static final int TIMEOUT_MS = 10_000;
    private static final String[] GITHUB_MIRRORS = {
            "https://gh-proxy.com/",
            "https://gh-proxy.org/",
            "https://hk.gh-proxy.com/",
            "https://v6.gh-proxy.com/",
            "https://wget.la/"
    };

    private final PluginInterface pi;
    private volatile boolean unloaded;

    GitHubReleaseUpdater(PluginInterface pi) {
        this.pi = pi;
    }

    void unload() {
        this.unloaded = true;
    }

    @Override
    public String getName() {
        String name = pi.getPluginName();
        return (name == null || name.isBlank()) ? "qBittorrent WebUI" : name;
    }

    @Override
    public int getMaximumCheckTime() {
        return 60;
    }

    @Override
    public void checkForUpdate(UpdateChecker checker) {
        if (unloaded || !pi.getPluginconfig().getPluginBooleanParameter(CONFIG_AUTO_UPDATE, true)) {
            checker.completed();
            return;
        }
        try {
            checker.reportProgress("Checking GitHub Releases for " + getName());
            JsonObject release = fetchJsonWithMirrors(LATEST_RELEASE_API);
            if (release == null || getBoolean(release, "draft") || getBoolean(release, "prerelease")) {
                checker.completed();
                return;
            }
            String manifestUrl = findAssetUrlByName(release, MANIFEST_ASSET_NAME);
            JsonObject manifest = manifestUrl != null ? fetchJsonWithMirrors(manifestUrl) : null;
            if (manifest != null && !isCompatible(manifest)) {
                logInfo("Skipping " + getName() + " update: incompatible with BiglyBT "
                        + pi.getApplicationVersion() + " / Java " + Runtime.version().feature());
                checker.completed();
                return;
            }

            String preferredJar = manifest != null ? getString(manifest, "jarFile") : null;
            AssetInfo asset = preferredJar != null ? findAssetByName(release, preferredJar) : null;
            if (asset == null) {
                asset = findJarAsset(release);
            }
            if (asset == null) {
                checker.completed();
                return;
            }
            String remoteVersion = manifest != null && getString(manifest, "version") != null
                    ? normalizeVersion(getString(manifest, "version"))
                    : extractVersion(asset.name, getString(release, "tag_name"));
            String currentVersion = normalizeVersion(pi.getPluginVersion());
            if (remoteVersion.isEmpty() || compareVersions(remoteVersion, currentVersion) <= 0) {
                checker.completed();
                return;
            }
            String htmlUrl = getString(release, "html_url");
            String[] description = buildDescription(getString(release, "body"), htmlUrl);
            ResourceDownloader rd = createDownloaderWithMirrors(asset.url);

            Update update = checker.addUpdate(
                    getName(),
                    description,
                    pi.getPluginVersion(),
                    remoteVersion,
                    rd,
                    Update.RESTART_REQUIRED_YES
            );
            if (htmlUrl != null && !htmlUrl.isEmpty()) {
                update.setDescriptionURL(htmlUrl);
            }

            rd.addListener(new ResourceDownloaderAdapter() {
                @Override
                public boolean completed(ResourceDownloader downloader, InputStream data) {
                    return installUpdate(update, remoteVersion, data);
                }

                @Override
                public void failed(ResourceDownloader downloader, ResourceDownloaderException e) {
                    if (!downloader.isCancelled()) {
                        logWarn("Failed to download " + getName() + " update " + remoteVersion, e);
                    }
                    update.complete(false);
                }
            });
            checker.completed();
        } catch (Throwable e) {
            logWarn("Failed to check GitHub Releases for " + getName(), e);
            checker.setFailed(e);
        }
    }

    private boolean isCompatible(JsonObject manifest) {
        String bbtVersion = normalizeVersion(pi.getApplicationVersion());
        String minBbt = normalizeVersion(getString(manifest, "minBiglyBTVersion"));
        String maxBbt = normalizeVersion(getString(manifest, "maxBiglyBTVersion"));
        if (!minBbt.isEmpty() && !bbtVersion.isEmpty() && compareVersions(bbtVersion, minBbt) < 0) {
            return false;
        }
        if (!maxBbt.isEmpty() && !bbtVersion.isEmpty() && compareVersions(bbtVersion, maxBbt) > 0) {
            return false;
        }
        if (manifest.has("minJavaVersion") && !manifest.get("minJavaVersion").isJsonNull()) {
            try {
                int minJava = manifest.get("minJavaVersion").getAsInt();
                if (minJava > 0 && Runtime.version().feature() < minJava) {
                    return false;
                }
            } catch (Exception ignored) {
            }
        }
        return true;
    }

    private ResourceDownloader createDownloaderWithMirrors(String directUrl) throws IOException {
        ResourceDownloaderFactory rdf = pi.getUtilities().getResourceDownloaderFactory();
        List<ResourceDownloader> candidates = new ArrayList<>(1 + GITHUB_MIRRORS.length);
        candidates.add(rdf.create(URI.create(directUrl).toURL()));
        for (String mirror : GITHUB_MIRRORS) {
            candidates.add(rdf.create(URI.create(mirror + directUrl).toURL()));
        }
        return rdf.getAlternateDownloader(candidates.toArray(new ResourceDownloader[0]));
    }

    private boolean installUpdate(Update update, String newVersion, InputStream data) {
        try {
            String dirPath = pi.getPluginDirectoryName();
            if (dirPath == null || dirPath.isBlank()) {
                throw new IOException("Plugin directory is unavailable");
            }
            File pluginDir = new File(dirPath);
            String targetName = pi.getPluginID() + "_" + newVersion + ".jar";
            File targetFile = new File(pluginDir, targetName);

            UpdateInstaller installer = update.getCheckInstance().createInstaller();
            installer.addResource(targetName, data);
            installer.addMoveAction(targetName, targetFile.getAbsolutePath());

            File[] existing = pluginDir.listFiles();
            if (existing != null) {
                for (File file : existing) {
                    if (file.isFile() && file.getName().endsWith(".jar") && !file.getName().equals(targetName)) {
                        installer.addRemoveAction(file.getAbsolutePath());
                    }
                }
            }
            update.complete(true);
            return true;
        } catch (Throwable e) {
            logWarn("Failed to stage " + getName() + " update " + newVersion, e);
            update.complete(false);
            return false;
        }
    }

    private JsonObject fetchJsonWithMirrors(String targetUrl) throws IOException {
        List<String> candidates = new ArrayList<>(1 + GITHUB_MIRRORS.length);
        candidates.add(targetUrl);
        for (String mirror : GITHUB_MIRRORS) {
            candidates.add(mirror + targetUrl);
        }
        IOException lastError = null;
        for (String candidate : candidates) {
            try {
                JsonObject obj = fetchJson(candidate);
                if (obj != null) {
                    return obj;
                }
                return null;
            } catch (IOException e) {
                lastError = e;
            }
        }
        if (lastError != null) {
            throw lastError;
        }
        return null;
    }

    private JsonObject fetchJson(String urlStr) throws IOException {
        URL url = URI.create(urlStr).toURL();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(TIMEOUT_MS);
        conn.setReadTimeout(TIMEOUT_MS);
        conn.setRequestProperty("Accept", "application/vnd.github+json, application/json");
        conn.setRequestProperty("User-Agent", "biglybt-qbittorrentwebui/" + pi.getPluginVersion());
        int status = conn.getResponseCode();
        if (status == HttpURLConnection.HTTP_NOT_FOUND) {
            conn.disconnect();
            return null;
        }
        if (status != HttpURLConnection.HTTP_OK) {
            conn.disconnect();
            throw new IOException("HTTP " + status + " from " + urlStr);
        }
        try (InputStreamReader reader = new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (parsed != null && parsed.isJsonObject()) {
                return parsed.getAsJsonObject();
            }
            throw new IOException("Invalid JSON response from " + urlStr);
        } finally {
            conn.disconnect();
        }
    }

    private String findAssetUrlByName(JsonObject release, String targetName) {
        AssetInfo info = findAssetByName(release, targetName);
        return info != null ? info.url : null;
    }

    private AssetInfo findAssetByName(JsonObject release, String targetName) {
        JsonArray assets = release.has("assets") && release.get("assets").isJsonArray()
                ? release.getAsJsonArray("assets")
                : null;
        if (assets == null || targetName == null) {
            return null;
        }
        for (JsonElement element : assets) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject asset = element.getAsJsonObject();
            String name = getString(asset, "name");
            String url = getString(asset, "browser_download_url");
            if (targetName.equals(name) && url != null) {
                return new AssetInfo(name, url);
            }
        }
        return null;
    }

    private AssetInfo findJarAsset(JsonObject release) {
        JsonArray assets = release.has("assets") && release.get("assets").isJsonArray()
                ? release.getAsJsonArray("assets")
                : null;
        if (assets == null) {
            return null;
        }
        AssetInfo fallback = null;
        String prefix = pi.getPluginID() + "_";
        for (JsonElement element : assets) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject asset = element.getAsJsonObject();
            String name = getString(asset, "name");
            String url = getString(asset, "browser_download_url");
            if (name == null || url == null || !name.endsWith(".jar")) {
                continue;
            }
            String lower = name.toLowerCase();
            if (lower.endsWith("-sources.jar") || lower.endsWith("-javadoc.jar")) {
                continue;
            }
            if (name.startsWith(prefix)) {
                return new AssetInfo(name, url);
            }
            if (fallback == null) {
                fallback = new AssetInfo(name, url);
            }
        }
        return fallback;
    }

    private String extractVersion(String assetName, String tagName) {
        String prefix = pi.getPluginID() + "_";
        if (assetName != null && assetName.startsWith(prefix) && assetName.endsWith(".jar")) {
            String fromName = assetName.substring(prefix.length(), assetName.length() - 4).trim();
            if (!fromName.isEmpty()) {
                return normalizeVersion(fromName);
            }
        }
        return normalizeVersion(tagName);
    }

    private void logInfo(String message) {
        LoggerChannel channel = pi.getLogger().getChannel("qBittorrent WebUI");
        if (channel != null) {
            channel.log(message);
        }
    }

    private void logWarn(String message, Throwable error) {
        LoggerChannel channel = pi.getLogger().getChannel("qBittorrent WebUI");
        if (channel != null) {
            channel.log(message, error);
        }
    }

    private static String[] buildDescription(String body, String htmlUrl) {
        List<String> lines = new ArrayList<>();
        if (body != null && !body.isBlank()) {
            for (String line : body.split("\\r?\\n")) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    lines.add(trimmed);
                }
                if (lines.size() >= 12) {
                    break;
                }
            }
        }
        if (lines.isEmpty()) {
            lines.add("New version available on GitHub Releases.");
        }
        if (htmlUrl != null && !htmlUrl.isBlank()) {
            lines.add("Release: " + htmlUrl);
        }
        return lines.toArray(new String[0]);
    }

    static String normalizeVersion(String raw) {
        if (raw == null) {
            return "";
        }
        String v = raw.trim();
        if (v.startsWith("v") || v.startsWith("V")) {
            v = v.substring(1);
        }
        return v;
    }

    static int compareVersions(String left, String right) {
        String[] a = left.split("[._-]");
        String[] b = right.split("[._-]");
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            String sa = i < a.length ? a[i] : "0";
            String sb = i < b.length ? b[i] : "0";
            int cmp = compareSegment(sa, sb);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    private static int compareSegment(String sa, String sb) {
        boolean aNum = isDigits(sa);
        boolean bNum = isDigits(sb);
        if (aNum && bNum) {
            try {
                return Long.compare(Long.parseLong(sa), Long.parseLong(sb));
            } catch (NumberFormatException ignored) {
                return sa.compareTo(sb);
            }
        }
        return sa.compareToIgnoreCase(sb);
    }

    private static boolean isDigits(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String getString(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : null;
    }

    private static boolean getBoolean(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() && obj.get(key).getAsBoolean();
    }

    private record AssetInfo(String name, String url) {}
}
