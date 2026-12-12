package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.utils.search.*;
import com.biglybt.pif.utils.xml.rss.*;
import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import static com.ghostchu.biglybtplug.qbtwebui.Extras.*;
import static com.ghostchu.biglybtplug.qbtwebui.Helpers.GSON;
import static com.biglybt.pif.utils.search.SearchResult.*;

/** PIF MetaSearch providers and declarative OpenSearch RSS/Atom templates. */
final class Searches {
    private static final String CONFIG = "search-engines.json", SESSION = "searches.json";
    private final Context c;
    private final Map<String, Template> templates = new LinkedHashMap<>();
    private final Set<String> disabled = new HashSet<>();
    private final Map<Integer, Job> jobs = new LinkedHashMap<>();
    private boolean providerUnavailable;

    private record Template(String source, String title, String query) {}
    private record Entry(String fileName, String fileUrl, long fileSize, long nbSeeders, long nbLeechers,
                         String engineName, String siteUrl, String descrLink, long pubDate) {}

    private static final class Job {
        int id;
        String pattern, category;
        List<String> plugins;
        List<Entry> results = new ArrayList<>();
        transient int running;
        transient ScheduledFuture<?> timeout;
        transient final List<Future<?>> workers = new ArrayList<>();

        String status() { return running > 0 ? "Running" : "Stopped"; }

        Map<String, Object> info() {
            return Map.of("id", id, "status", status(), "pattern", pattern, "category", category,
                "plugins", plugins, "total", results.size());
        }
    }

    Searches(Context context) {
        c = context;
        JsonObject state = read(c, CONFIG);
        if (state.has("templates")) state.getAsJsonObject("templates").entrySet().forEach(e ->
            templates.put(e.getKey(), GSON.fromJson(e.getValue(), Template.class)));
        if (state.has("disabled")) state.getAsJsonArray("disabled").forEach(v -> disabled.add(v.getAsString()));
        if (Files.exists(c.dir.resolve(SESSION)) && flag(c.prefs(), "store_search_jobs", false)) {
            read(c, SESSION).entrySet().forEach(e -> {
                Job job = GSON.fromJson(e.getValue(), Job.class);
                if (!flag(c.prefs(), "store_search_job_results", false)) job.results.clear();
                jobs.put(job.id, job);
            });
        }
    }

    private void persist() {
        try {
            var prefs = c.prefs();
            if (!flag(prefs, "store_search_jobs", false)) {
                Files.deleteIfExists(c.dir.resolve(SESSION));
                return;
            }
            if (flag(prefs, "store_search_job_results", false)) save(c, SESSION, jobs);
            else {
                Map<Integer, Object> summary = new LinkedHashMap<>();
                jobs.forEach((id, job) -> summary.put(id, job.info()));
                save(c, SESSION, summary);
            }
        } catch (IOException ex) { c.log("Failed to save searches: " + ex.getMessage()); }
    }

    private void saveConfig() throws IOException {
        save(c, CONFIG, Map.of("templates", templates, "disabled", disabled));
    }

    synchronized void close() {
        jobs.values().forEach(this::stop);
        persist();
        jobs.clear();
    }

    private static String key(SearchProvider p) {
        return "biglybt-" + p.getProperty(SearchProvider.PR_ID);
    }

    private Map<String, SearchProvider> providers() {
        Map<String, SearchProvider> found = new LinkedHashMap<>();
        try {
            SearchInitiator initiator = c.pi.getUtilities().getSearchInitiator();
            if (initiator != null) for (var p : initiator.getProviders()) found.put(key(p), p);
            providerUnavailable = false;
        } catch (SearchException e) {
            if (!providerUnavailable) c.log("BiglyBT search unavailable: " + e.getMessage());
            providerUnavailable = true;
        }
        return found;
    }

    private Map<String, Object> plugin(String name, String title, String url) {
        return Map.of("name", name, "fullName", title, "url", url, "version", "1.0",
            "supportedCategories", List.of(Map.of("id", "all", "name", "All")), "enabled", !disabled.contains(name));
    }

    private synchronized Reply plugins() {
        var plugins = new ArrayList<Map<String, Object>>();
        providers().forEach((id, p) -> plugins.add(plugin(id, Objects.toString(p.getProperty(SearchProvider.PR_NAME), id),
            Objects.toString(p.getProperty(SearchProvider.PR_REFERER), ""))));
        templates.forEach((id, t) -> plugins.add(plugin(id, t.title, website(t.query.replace("{searchTerms}", "")))));
        return Reply.json(plugins);
    }

    synchronized String referer(String downloader) {
        Template template = templates.get(downloader);
        if (template != null) return website(template.query.replace("{searchTerms}", ""));
        SearchProvider p = providers().get(downloader);
        if (p == null) throw new ApiError(400, "Unknown search provider");
        return Objects.toString(p.getProperty(SearchProvider.PR_REFERER), "");
    }

    Reply handle(String action, Request r) throws Exception {
        switch (action) {
            case "plugins" -> { return plugins(); }
            case "installPlugin", "updatePlugins" -> {
                List<String> sources;
                if (action.equals("installPlugin")) sources = Arrays.asList(r.require("sources").split("\\|"));
                else synchronized (this) { sources = templates.values().stream().map(Template::source).toList(); }
                Map<String, Template> loaded = new LinkedHashMap<>();
                for (String src : sources) {
                    Template template = template(src.trim());
                    String id = "rss-" + UUID.nameUUIDFromBytes(template.source.getBytes(StandardCharsets.UTF_8));
                    loaded.put(id, template);
                }
                synchronized (this) {
                    if (action.equals("updatePlugins")) loaded.keySet().retainAll(templates.keySet());
                    templates.putAll(loaded);
                    saveConfig();
                }
                return Reply.ok();
            }
            case "downloadTorrent" -> {
                var params = new HashMap<String, String>();
                params.put("downloader", r.require("pluginName"));
                add(c, r.session, r.require("torrentUrl"), params);
                return Reply.ok();
            }
            default -> { return manage(action, r); }
        }
    }

    private static Template template(String src) throws Exception {
        String query = src;
        String title = "";
        if (src.toLowerCase(Locale.ROOT).matches(".*\\.py(?:[?#].*)?$"))
            throw new ApiError(409, "Nova Python plugins require a separate runtime. Use a BiglyBT provider or OpenSearch RSS template.");
        if (!src.contains("{searchTerms}")) {
            var conn = (HttpURLConnection) http(src).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            try (var in = conn.getInputStream()) {
                var factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
                var doc = factory.newDocumentBuilder().parse(new ByteArrayInputStream(in.readNBytes(256 * 1024)));
                var names = doc.getElementsByTagNameNS("*", "ShortName");
                if (names.getLength() > 0) title = names.item(0).getTextContent().strip();
                var urls = doc.getElementsByTagNameNS("*", "Url");
                for (int i = 0; i < urls.getLength(); ++i) {
                    Element element = (Element) urls.item(i);
                    if (!Set.of("application/rss+xml", "application/atom+xml").contains(element.getAttribute("type"))) continue;
                    query = element.getAttribute("template");
                    break;
                }
            } catch (Exception e) { throw new ApiError(409, "Unable to load OpenSearch description."); }
            finally { conn.disconnect(); }
        }
        if (!query.contains("{searchTerms}")) throw new ApiError(409, "Missing {searchTerms} RSS template.");
        var site = http(query.replace("{searchTerms}", "query"));
        return new Template(src, title.isBlank() ? site.getHost() : title, query);
    }

    private synchronized Reply manage(String action, Request r) throws Exception {
        if (action.equals("start")) return start(r);
        if (action.equals("uninstallPlugin") || action.equals("enablePlugin")) {
            boolean remove = action.equals("uninstallPlugin");
            if (!remove) r.require("enable");
            var names = Arrays.stream(r.require("names").split("\\|")).map(String::trim).toList();
            if (remove && names.stream().anyMatch(name -> !templates.containsKey(name)))
                throw new ApiError(409, "BiglyBT search providers must be uninstalled in BiglyBT.");
            for (String name : names) {
                if (remove) templates.remove(name);
                if (remove || r.bool("enable", false)) disabled.remove(name);
                else disabled.add(name);
            }
            saveConfig();
            return Reply.ok();
        }
        int id = r.integer("id", 0);
        if (action.equals("status") && id == 0) return Reply.json(jobs.values().stream().map(Job::info).toList());
        r.require("id");
        Job job = jobs.get(id);
        if (job == null) throw new ApiError(404, "Search not found");
        switch (action) {
            case "status" -> { return Reply.json(List.of(job.info())); }
            case "stop", "delete" -> {
                stop(job);
                if (action.equals("delete")) jobs.remove(id);
                persist();
                return Reply.ok();
            }
            case "results" -> {
                int total = job.results.size();
                int offset = r.integer("offset", 0), limit = r.integer("limit", 0);
                if (offset < 0) offset += total;
                if (offset < 0 || offset > total) throw new ApiError(409, "Offset is out of range");
                int end = limit <= 0 ? total : offset + Math.min(limit, total - offset);
                return Reply.json(Map.of("status", job.status(), "total", total, "results", job.results.subList(offset, end)));
            }
            default -> throw new ApiError(404, "Endpoint does not exist");
        }
    }

    private Reply start(Request r) {
        if (jobs.values().stream().filter(j -> j.running > 0).count() >= 5)
            throw new ApiError(409, "Unable to create more than 5 concurrent searches.");
        Job job = new Job();
        job.pattern = r.require("pattern").strip();
        job.category = r.require("category").strip();
        String selected = r.require("plugins").strip();
        Map<String, SearchProvider> providers = providers();
        Set<String> available = new LinkedHashSet<>(providers.keySet());
        available.addAll(templates.keySet());
        switch (selected.toLowerCase(Locale.ROOT)) {
            case "all" -> {}
            case "enabled", "multi" -> available.removeAll(disabled);
            default -> available.retainAll(Arrays.asList(selected.split("\\|")));
        }
        if (available.isEmpty()) throw new ApiError(409, "No matching search providers");
        job.plugins = List.copyOf(available);
        providers.keySet().retainAll(available);
        do { job.id = ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE); } while (jobs.containsKey(job.id));
        jobs.put(job.id, job);
        job.running = (providers.isEmpty() ? 0 : 1) + available.size() - providers.size();
        job.timeout = c.executor.schedule(() -> {
            synchronized (this) { if (job.running > 0) { stop(job); persist(); } }
        }, 2, TimeUnit.MINUTES);
        if (!providers.isEmpty()) job.workers.add(c.executor.submit(() -> searchPif(job, providers.values())));
        for (String id : available) {
            Template template = templates.get(id);
            if (template != null) job.workers.add(c.executor.submit(() -> searchFeed(job, id, template)));
        }
        persist();
        return Reply.json(Map.of("id", job.id));
    }

    private void stop(Job job) {
        job.running = 0;
        if (job.timeout != null) job.timeout.cancel(false);
        for (var worker : job.workers) worker.cancel(true);
        job.workers.clear();
    }

    private synchronized void finish(Job job) {
        if (job.running > 0 && --job.running == 0) {
            job.timeout.cancel(false);
            job.workers.clear();
            persist();
        }
    }

    private synchronized void result(Job job, Entry entry) {
        if (job.running > 0 && !entry.fileUrl.isBlank() && job.results.size() < 20000) job.results.add(entry);
    }

    private static String website(String url) {
        try {
            URI uri = URI.create(url);
            if (uri.getHost() != null) return uri.getScheme() + "://" + uri.getHost();
        } catch (IllegalArgumentException ignored) {}
        return "";
    }

    private static long count(SearchResult r, int key) {
        return r.getProperty(key) instanceof Number n ? n.longValue() : -1;
    }

    private static Entry entry(SearchProvider p, SearchResult result) {
        String link = Objects.toString(result.getProperty(PR_TORRENT_LINK), "");
        if (link.isBlank()) link = Objects.toString(result.getProperty(PR_DOWNLOAD_LINK), "");
        if (link.isBlank() && result.getProperty(PR_HASH) instanceof byte[] hash) {
            if (hash.length == 20) link = "magnet:?xt=urn:btih:" + Helpers.hex(hash);
            if (hash.length == 32) link = "magnet:?xt=urn:btmh:1220" + Helpers.hex(hash);
        }
        String detail = Objects.toString(result.getProperty(PR_DETAILS_LINK), "");
        return new Entry(Objects.toString(result.getProperty(PR_NAME), ""), link, count(result, PR_SIZE),
            count(result, PR_SEED_COUNT), count(result, PR_LEECHER_COUNT), key(p),
            website(detail.isEmpty() ? link : detail), detail,
            result.getProperty(PR_PUB_DATE) instanceof Date d ? d.getTime() / 1000 : -1);
    }

    private void searchPif(Job job, Collection<SearchProvider> selected) {
        try {
            c.pi.getUtilities().getSearchInitiator().createSearch(selected.toArray(SearchProvider[]::new),
                Map.of(SearchInitiator.PR_SEARCH_TERM, job.pattern), new SearchListener() {
                    @Override public void receivedResults(SearchProviderResults[] batches) {
                        for (var batch : batches) {
                            SearchResult[] hits = batch.getResults();
                            if (hits == null) continue;
                            for (var hit : hits) result(job, entry(batch.getProvider(), hit));
                        }
                    }
                    @Override public void completed() { finish(job); }
                });
        } catch (Exception ex) {
            c.log("MetaSearch failed: " + ex.getClass().getSimpleName());
            finish(job);
        }
    }

    private static long decimal(String s) {
        try { return Long.parseLong(s); }
        catch (NumberFormatException ignored) { return -1; }
    }

    private void searchFeed(Job job, String id, Template template) {
        try {
            String url = template.query.replace("{searchTerms}", URLEncoder.encode(job.pattern, StandardCharsets.UTF_8));
            for (var channel : channels(c, url)) for (RSSItem item : channel.getItems()) {
                if (Thread.currentThread().isInterrupted()) return;
                var node = item.getNode();
                var enclosure = node.getChild("enclosure");
                long size = decimal(enclosure == null ? child(node, "size") : attr(enclosure, "length"));
                long seeds = decimal(child(node, "seeders")), leechers = decimal(child(node, "leechers"));
                for (var n : node.getChildren()) {
                    if (!"attr".equalsIgnoreCase(n.getName())) continue;
                    switch (attr(n, "name")) {
                        case "seeders" -> seeds = decimal(attr(n, "value"));
                        case "leechers" -> leechers = decimal(attr(n, "value"));
                        case "size" -> size = decimal(attr(n, "value"));
                    }
                }
                Date date = item.getPublicationDate();
                result(job, new Entry(Objects.toString(item.getTitle(), ""), torrentUrl(item), size,
                    seeds, leechers, id, website(url), Objects.toString(item.getLink(), ""), date != null ? date.getTime()/1000 : -1));
            }
        } catch (Exception e) { c.log("Search feed failed: " + e.getClass().getSimpleName()); }
        finally { finish(job); }
    }
}
