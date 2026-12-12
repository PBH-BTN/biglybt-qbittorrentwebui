package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.config.ConfigSection;
import com.biglybt.pif.ui.config.Parameter;
import com.biglybt.pif.ui.model.BasicPluginConfigModel;
import com.biglybt.pifimpl.local.ui.config.ConfigSectionRepository; //TODO: Internal usage
import com.biglybt.ui.config.BasicPluginConfigImpl; //TODO: Internal usage
import com.google.gson.*;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.util.*;

/** Resolve current models for every request. Never look up a setting by a key supplied by a client. */
final class HostSettings implements AutoCloseable {
    private final Context c;
    private List<HostCoreSection> core; //TODO: Internal usage
    private boolean closed;
    private int mode = -1;
    private final Map<BasicPluginConfigModel,String> generations = new WeakHashMap<>();

    HostSettings(Context c) {
        this.c = c;
    }

    private static String title(HostText locale, String key, String fallback) {
        if (key.startsWith("!") && key.endsWith("!") && key.length()>1)
            return key.substring(1,key.length()-1);
        String text = locale.localise(key);
        if (text == null) text = locale.localise(fallback);
        return text == null || text.isBlank() ? fallback : text;
    }

    private record Section(String id, String raw, String parent, String label, int mode,
            HostCoreSection host, BasicPluginConfigModel model, boolean preferences) {} //TODO: Internal usage

    // On BiglyBT 4.2.0.0 UIManagerImpl.destroy removes the section from the repository
    // but leaves the model in getPluginConfigModels(). Match by identity, never by title:
    // the old and replacement models may have the very same owner and section name.
    private Set<BasicPluginConfigModel> currentModels() {
        Set<BasicPluginConfigModel> models = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var item : c.pi.getUIManager().getPluginConfigModels()) {
            if (item instanceof BasicPluginConfigModel model) models.add(model);
        }
        Set<BasicPluginConfigModel> live = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            Field ref = BasicPluginConfigImpl.class.getDeclaredField("model_ref"); //TODO: Internal usage
            if (!ref.trySetAccessible()) return Set.of(); //TODO: Internal usage
            for (var item : ConfigSectionRepository.getInstance().getList()) { //TODO: Internal usage
                if (!(item instanceof BasicPluginConfigImpl)) continue; //TODO: Internal usage
                Object model = ((Reference<?>)ref.get(item)).get(); //TODO: Internal usage
                if (model instanceof BasicPluginConfigModel m && models.contains(m)) live.add(m);
            }
        } catch (ReflectiveOperationException | SecurityException | LinkageError e) {
            // Fail closed for plugin settings when liveness cannot be determined.
            return Set.of();
        }
        generations.keySet().retainAll(live);
        return live;
    }

    private Map<String,Section> discover() {
        if (closed) throw new ApiError(409,"Plugin unloading");
        var locale = new HostText(c);
        if (core == null) core = HostCoreSection.create(); //TODO: Internal usage
        int nextMode = c.pi.getPluginconfig().getUnsafeIntParameter("User Mode",0); //TODO: Internal usage
        if (mode != nextMode) {
            // Connection and Transfer decide which controls to create at build time.
            for (var section : core) section.close(); //TODO: Internal usage
            mode = nextMode;
        }
        var sections = new LinkedHashMap<String,Section>();
        for (var item : core) {
            String id = item.id; //TODO: Internal usage
            sections.put(id,new Section(id,id,item.parent,title(locale,item.nameKey(),id),item.mode,item,null,false)); //TODO: Internal usage
        }
        // Take a fresh snapshot, so an unloaded plugin can never be accessed by an old section URL.
        var plugins = new ArrayList<>(currentModels());
        plugins.sort(Comparator.comparing(m -> Objects.toString(m.getSection(),""),String.CASE_INSENSITIVE_ORDER));
        for (var model : plugins) {
            String raw = model.getSection();
            if (raw == null || raw.isBlank()) continue;
            String parent = Objects.toString(model.getParentSection(),ConfigSection.SECTION_PLUGINS);
            String owner = Objects.toString(model.getPluginInterface().getPluginID(),"");
            String id = "p/" + generations.computeIfAbsent(model,k -> UUID.randomUUID().toString()) + "/" + raw;
            boolean own = owner.equals(c.pi.getPluginID());
            sections.put(id,new Section(id,raw,parent,title(locale,"ConfigView.section."+raw,raw),0,null,model,own));
        }
        return sections;
    }

    private Reply list(Map<String,Section> available) {
        var byName = new HashMap<String,String>();
        for (Section def : available.values()) byName.putIfAbsent(def.raw,def.id);
        var parents = new HashMap<String,String>();
        for (Section def : available.values()) {
            String parent = ConfigSection.SECTION_ROOT.equals(def.parent) ? "" : byName.getOrDefault(def.parent,"");
            parents.put(def.id,parent);
        }
        var out = new JsonArray();
        for (Section def : available.values()) {
            String parent = parents.get(def.id);
            // Even a poorly formed third-party model must not make the navigation tree recursive.
            var seen = new HashSet<String>();
            seen.add(def.id);
            for (String cursor=parent; !cursor.isEmpty(); cursor=parents.getOrDefault(cursor,"")) {
                if (!seen.add(cursor)) { parent = ""; break; }
            }
            var item = new JsonObject();
            item.addProperty("id",def.id);
            item.addProperty("parent",parent);
            item.addProperty("label",HostMarkup.plainText(def.label));
            item.addProperty("mode",def.mode);
            item.addProperty("plugin",def.model!=null);
            if (def.preferences) item.addProperty("client","preferences");
            if (def.host != null && def.raw.equals(ConfigSection.SECTION_TRACKER))
                item.addProperty("client","group");
            out.add(item);
        }
        return Reply.json(Map.of("mode",Math.min(2,Math.max(0,mode)),"sections",out));
    }

    private HostParameters parameters(Section section) {
        Parameter[] ps = section.host != null
                ? section.host.open(c.pi.getUtilities().getLocaleUtilities().getCurrentLocale()) : section.model.getParameters(); //TODO: Internal usage
        return new HostParameters(c,ps,section.host!=null,section.id);
    }

    synchronized com.biglybt.pif.ui.config.UIParameterContext widget(Request request) {
        Section section = discover().get(request.require("section"));
        if (section == null || section.preferences) throw new ApiError(410,"Section unavailable");
        return parameters(section).widget(request.require("id"));
    }

    synchronized Reply handle(String route, Request request) throws Exception {
        var available = discover();
        if (route.equals("config/sections")) return list(available);
        Section section = available.get(request.require("section"));
        if (section == null) throw new ApiError(404,"Unknown or unloaded configuration section");
        if (section.preferences) throw new ApiError(409,"Open WebUI preferences");
        HostParameters params = parameters(section);
        switch (route) {
            case "config/parameters" -> {}
            case "config/update" -> {
                JsonArray changes = JsonParser.parseString(request.require("changes")).getAsJsonArray();
                if (changes.isEmpty() || changes.size()>256) throw new ApiError(400,"Expected 1 to 256 changes");
                params.update(changes);
            }
            case "config/action" -> {
                if (!request.bool("confirmed",false)) throw new ApiError(409,"Confirmation required");
                params.action(request.require("id"));
            }
            default -> throw new ApiError(404,"Unknown operation");
        }
        if (!route.equals("config/parameters")) {
            if (section.host != null) section.host.save(); //TODO: Internal usage
            c.pi.getPluginconfig().save();
            params = parameters(section);
        }
        return Reply.json(Map.of("parameters",params.describe()));
    }

    synchronized void expire() {
        if (core != null) for (var section:core) section.expire(); //TODO: Internal usage
    }

    @Override public synchronized void close() {
        closed = true;
        if (core != null) for (var section:core) section.close(); //TODO: Internal usage
        core = null;
        generations.clear();
    }
}
