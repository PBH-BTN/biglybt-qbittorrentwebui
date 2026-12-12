package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.UIInstance;
import com.biglybt.pif.ui.config.*;
import com.google.gson.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.*;
import java.util.regex.Pattern;

import static com.ghostchu.biglybtplug.qbtwebui.HostMarkup.*;
import static com.ghostchu.biglybtplug.qbtwebui.HostParameterValues.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * One section of host-owned controls. No client-supplied string is ever used as a
 * configuration key. Rebuild the same mapping on each read, update or action.
 */
final class HostParameters {
    private static final SecretKeySpec ID_KEY = new SecretKeySpec(new SecureRandom().generateSeed(32), "HmacSHA256");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)pass(?:word|wd|phrase|key)|(?:^|[^a-z0-9])(?:pass|pwd|pin|key)(?:[^a-z0-9]|$)|secret|token|cookie|credential"
                    + "|(?:api|access|auth|private|client|session|signing|encryption)[. _-]?(?:key|code|id)|密码|密钥|令牌");
    private static final Pattern EXECUTION = Pattern.compile(
            "(?i)script(?!ion)|command|(?:^|[^a-z])(?:cmd|exec|exe|shell|jvm|java|bat|powershell)(?:[^a-z]|$)"
                    + "|execut(?:e|able|ion)|azexec|launch|autorun|脚本|命令|执行|可执行");
    private static final Pattern SYSTEM_SETTING = Pattern.compile(
            "(?i)advanced option|security\\.jar\\.tools|stop explicit|on (?:downloading|seeding) complete do" //TODO: Internal usage
                    + "|start on login|auto restart when idle|force terminate after|security\\.cert\\.auto\\.install" //TODO: Internal usage
                    + "|\\.(?:root dir|root resource|home page|password disabled whitelist)$"); //TODO: Internal usage
    private static final String[] MODE_LABELS = {"ConfigView.section.mode.beginner", //TODO: Internal usage
            "ConfigView.section.mode.intermediate", "ConfigView.section.mode.advanced"}; //TODO: Internal usage
    private static final Pattern PROXY_SERVER = Pattern.compile("Proxy\\.Data\\.(Host|Port|Username|Password)(?:\\.(\\d+))?"); //TODO: Internal usage

    private record Field(Parameter p, String base, String type, List<Parameter> chain, boolean restricted) {}
    private record Rule(BooleanParameter source, boolean selected) {}
    private record Change(Field field, boolean reset, Object value) {}

    private final String section;
    private final boolean core;
    private final HostText locale;
    private final Desktop desktop;
    private final long forwardingVersion;
    private final Map<String, Field> fields = new LinkedHashMap<>();
    private final Map<Parameter, Field> index = new IdentityHashMap<>();
    private final Map<Parameter, List<Rule>> incoming = new IdentityHashMap<>();
    private final Set<Parameter> proxyControls = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Parameter, String> proxyTitles = new IdentityHashMap<>();

    HostParameters(Context c, Parameter[] params, boolean core, String section) {
        this.section = section;
        this.core = core;
        this.locale = new HostText(c);
        this.desktop = c.desktop;
        this.forwardingVersion = desktop.forwardingVersion();
        Map<String, Integer> counters = new HashMap<>();
        Set<Parameter> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Parameter> ordered = new ArrayList<>(Arrays.asList(params));
        // Most sections supply a flat list. Some plugins supply only their top-level groups.
        for (int i = 0; i < ordered.size(); i++) {
            Parameter p = ordered.get(i);
            if (p == null || !seen.add(p)) continue;
            try {
                Parameter[] children = HostParameterBridge.children(p); //TODO: Internal usage
                if (children != null) Collections.addAll(ordered, children);
                if (p instanceof BooleanParameter source) {
                    addRules(source, true);
                    addRules(source, false);
                }
                String type = type(p);
                if (type == null) continue;
                List<Parameter> chain = hierarchy(p);
                if (!visible(chain)) continue;
                String key = Objects.toString(p.getConfigKeyName(), "");
                String identity = key + " " + Objects.toString(p.getLabelKey(), "");
                boolean secret = SECRET.matcher(identity).find();
                if (p instanceof StringParameter && secret) type = "password";
                boolean restricted = EXECUTION.matcher(identity).find() || SYSTEM_SETTING.matcher(key).find()
                        || (!core && EXECUTION.matcher(section).find())
                        || (secret && !(p instanceof BooleanParameter) && !"password".equals(type));
                if (p instanceof StringListParameter choice) {
                    for (String v : choice.getValues()) {
                        if (v != null && (EXECUTION.matcher(v).find() || unsafeText(v))) restricted = true;
                    }
                }
                if (key.isBlank()) {
                    key = Objects.toString(p.getLabelKey(), "");
                    if (p instanceof ActionParameter a) key += "\0" + a.getActionID();
                }
                String seed = core + "\0" + section + "\0" + type + "\0" + key;
                String base = "p" + token(seed + "\0" + counters.merge(seed, 1, Integer::sum), null);
                Field field = new Field(p, base, type, chain, restricted);
                fields.put(base, field);
                index.put(p, field);
            } catch (RuntimeException ignored) {
                // Omit malformed third-party controls without putting their text or values in the logs.
            }
        }
        if (core && "proxy".equals(section)) bindProxyControls(); //TODO: Internal usage
    }

    private static String token(String seed, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(ID_KEY);
            mac.update(seed.getBytes(UTF_8));
            if (data != null) {
                mac.update((byte)0);
                mac.update(data);
            }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(mac.doFinal(), 16));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String id(Field f) {
        if (!"password".equals(f.type)) return f.base;
        // A keyed revision checks for concurrent changes without shipping a password or its stored hash.
        byte[] current = f.p instanceof PasswordParameter p ? p.getValue()
                : Objects.toString(((StringParameter) f.p).getValue(), "").getBytes(UTF_8);
        return f.base + "_" + token(f.base, current);
    }

    private static List<Parameter> hierarchy(Parameter p) {
        List<Parameter> chain = new ArrayList<>();
        Set<Parameter> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        while (p != null) {
            if (!seen.add(p)) throw invalid();
            chain.add(p);
            p = HostParameterBridge.parent(p); //TODO: Internal usage
        }
        Collections.reverse(chain);
        return chain;
    }

    private boolean visible(List<Parameter> chain) {
        for (Parameter p : chain) {
            if (!p.isVisible()) return false;
            boolean web = p.isForUIType("web");
            if (!web && !p.isForUIType(UIInstance.UIT_SWT)) return false;
            // PIF UIParameter can advertise all UI types even though its
            // context only knows how to create a native SWT control.
            if ((!web || p instanceof UIParameter)
                    && (forwardingVersion < 0 || desktop.forwardingVersion() != forwardingVersion)) return false;
        }
        return true;
    }

    private void addRules(BooleanParameter source, boolean selected) {
        Rule rule = new Rule(source, selected);
        for (Parameter target : HostParameterBridge.dependents(source, selected)) { //TODO: Internal usage
            incoming.computeIfAbsent(target, ignored -> new ArrayList<>()).add(rule);
        }
    }

    // ConfigSectionConnectionProxy uses listeners instead of PIF selection dependencies.
    // Mirror only those controls whose native enabled state agrees with the listener.
    private void bindProxyControls() {
        Map<String, BooleanParameter> switches = new HashMap<>();
        for (Field f : fields.values()) {
            if (f.p instanceof BooleanParameter b) switches.put(b.getConfigKeyName(), b);
        }
        BooleanParameter tracker = switches.get("Enable.Proxy"); //TODO: Internal usage
        BooleanParameter peer = switches.get("Proxy.Data.Enable"); //TODO: Internal usage
        BooleanParameter same = switches.get("Proxy.Data.Same"); //TODO: Internal usage
        if (tracker == null || peer == null || same == null) return;
        for (Field f : fields.values()) {
            String key = Objects.toString(f.p.getConfigKeyName(), "");
            List<Rule> requirements;
            switch (key) {
                case "Enable.SOCKS", "Proxy.Host", "Proxy.Port", "Proxy.Username", "Proxy.Password" -> //TODO: Internal usage
                        requirements = List.of(new Rule(tracker, true));
                case "Proxy.Data.Same", "Proxy.Data.SOCKS.inform", "Proxy.Data.SOCKS.version", "Proxy.Data.NoProxy.PeerSet" -> //TODO: Internal usage
                        requirements = List.of(new Rule(peer, true));
                default -> {
                    var name = PROXY_SERVER.matcher(key);
                    if (!name.matches()) continue;
                    requirements = List.of(new Rule(peer, true), new Rule(same, false));
                    String title = locale.localise("ConfigView.section.proxy.servergroup"); //TODO: Internal usage
                    Parameter parent = HostParameterBridge.parent(f.p); //TODO: Internal usage
                    if (parent != null && title != null && title.contains("%1")) {
                        proxyTitles.put(parent, title.replace("%1", Objects.requireNonNullElse(name.group(2), "1")));
                    }
                }
            }
            if (f.p.isEnabled() == requirements.stream().allMatch(rule -> satisfied(rule, Collections.emptyMap()))) {
                proxyControls.add(f.p);
                incoming.computeIfAbsent(f.p, ignored -> new ArrayList<>()).addAll(requirements);
            }
        }
    }

    // Include indirect requirements (a checkbox in a disabled group cannot enable a child).
    private Set<Rule> rules(Field f) {
        Set<Rule> result = new LinkedHashSet<>();
        Set<Parameter> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Parameter> pending = new ArrayDeque<>(f.chain);
        while (!pending.isEmpty()) {
            Parameter p = pending.removeFirst();
            if (!seen.add(p)) continue;
            for (Rule rule : incoming.getOrDefault(p, List.of())) {
                if (rule.source == f.p || !result.add(rule)) continue;
                Field parent = index.get(rule.source);
                if (parent != null) pending.addAll(parent.chain);
            }
        }
        return result;
    }

    private static boolean satisfied(Rule rule, Map<String, Boolean> projected) {
        Boolean edited = projected.get(rule.source.getConfigKeyName());
        return (edited == null ? rule.source.getValue() : edited) == rule.selected;
    }

    private boolean safeAction(Field f, ActionParameter a) {
        if (!core || !HostParameterBridge.canFire(a)) return false; //TODO: Internal usage
        String button = a.getActionResource();
        return switch (section) {
            case "stats" -> ("Button.set".equals(button) || "Button.clear".equals(button)) //TODO: Internal usage
                    && f.chain.stream().anyMatch(p -> p instanceof ParameterGroup group
                    && "ConfigView.section.transfer".equals(group.getGroupTitleKey())); //TODO: Internal usage
            case "torrents" -> "Button.add".equals(button) && "ConfigView.label.addanotherfolder".equals(a.getLabelKey()); //TODO: Internal usage
            case "style.tags" -> "ConfigView.label.addanothertag".equals(button); //TODO: Internal usage
            default -> false;
        };
    }

    private boolean enabled(Field f) {
        if (f.restricted || !visible(f.chain)) return false;
        for (Parameter p : f.chain) {
            if (!p.isEnabled() && !(p == f.p && proxyControls.contains(p))) return false;
        }
        if (f.p instanceof ActionParameter action) return safeAction(f, action);
        if (f.p instanceof UIParameter || f.p instanceof HyperlinkParameter || f.p instanceof InfoParameter || f.p instanceof LabelParameter) return false;
        if (f.p instanceof FileParameter && !HostParameterBridge.canSetFile(f.p)) return false; //TODO: Internal usage
        return f.p.getConfigKeyName() != null && !f.p.getConfigKeyName().isBlank();
    }

    /**
     * The two core plugin links show the intended directory even before it exists.
     * The native click target is then its parent. Neither path is a web link.
     */
    private String pluginDirectory(HyperlinkParameter link) {
        if (!core || !ConfigSection.SECTION_PLUGINS.equals(section)) return null;
        String target = link.getHyperlink();
        String display = localize(link.getLinkTextKey()).replace("&&", "&");
        if (target == null || display.isBlank() || unsafeText(target) || unsafeText(display)) return null;
        try {
            Path destination = Path.of(target).normalize();
            Path shown = Path.of(display).normalize();
            if (!destination.isAbsolute() || !shown.isAbsolute()) return null;
            if (destination.equals(shown)) return display;
            if (destination.equals(shown.getParent()) && "plugins".equals(shown.getFileName().toString())) return display;
        } catch (InvalidPathException ignored) {
            // Do not try to interpret a non-file target as a local path.
        }
        return null;
    }

    private String localize(String key) {
        if (key == null || key.isBlank() || "_blank".equals(key)) return "";
        String label = key;
        if (key.length() >= 2 && key.startsWith("!") && key.endsWith("!")) label = key.substring(1, key.length() - 1);
        else label = Objects.requireNonNullElse(locale.localise(key), key);
        // A built-in label contains the literal password placeholder "<pairing access code>".
        if ("webui.pairing.autoauth".equals(key) && unsafeText(label)) //TODO: Internal usage
            return locale.chinese() ? "启用默认密码保护" : "Enable default password protection";
        return label == null || unsafeText(label) ? "" : label.strip();
    }

    private String label(Parameter p) {
        // SWT places these numbers beside checkboxes. In independent rows the checkbox
        // title alone would leave the limit, units or scope ambiguous.
        if (core && "transfer".equals(section)) {
            String alternate = switch (Objects.toString(p.getConfigKeyName(),"")) {
                case "Max Upload Speed Seeding KBs" -> locale.chinese() ? "仅做种时的上传限速 (KB/s)" : "Upload limit when only seeding (KB/s)"; //TODO: Internal usage
                case "Max Uploads Seeding" -> locale.chinese() ? "仅做种时每个种子的上传槽位" : "Upload slots per torrent when only seeding"; //TODO: Internal usage
                case "Max.Peer.Connections.Per.Torrent.When.Seeding" -> locale.chinese() ? "仅做种时每个种子的最大连接数" : "Connections per torrent when only seeding"; //TODO: Internal usage
                default -> null;
            };
            if (alternate != null) return alternate;
        }
        String key = p.getLabelKey();
        if (key != null) return localize(key);
        String text = p.getLabelText();
        return text == null || unsafeText(text) ? "" : text.strip();
    }

    private JsonArray options(Object[] values, String[] labels) {
        JsonArray options = new JsonArray();
        for (int i = 0; i < values.length; i++) {
            Object value = values[i];
            if (value == null || unsafeText(value.toString())) continue;
            String text = labels != null && i < labels.length ? localize(labels[i]) : "";
            JsonObject option = new JsonObject();
            option.add("value", value instanceof Integer n ? new JsonPrimitive(n) : new JsonPrimitive((String) value));
            option.addProperty("label", text.isBlank() ? value.toString() : plainText(text));
            options.add(option);
        }
        return options;
    }

    UIParameterContext widget(String id) {
        desktop.requireForwarding(forwardingVersion);
        Field f = fields.get(id);
        if (f == null || f.restricted || !(f.p instanceof UIParameter widget) || !visible(f.chain)
                || !f.chain.stream().allMatch(Parameter::isEnabled)
                || !widget.isForUIType(UIInstance.UIT_SWT)) throw forbidden();
        checkRules(f,Map.of());
        return widget.getContext();
    }

    JsonArray describe() {
        JsonArray result = new JsonArray();
        for (Field field : fields.values()) {
            try {
                JsonObject row = describe(field);
                if (row != null) result.add(row);
            } catch (RuntimeException ignored) {
                // Plugins can be removed or rebuild their parameter model at any time.
            }
        }
        if (forwardingVersion >= 0) desktop.requireForwarding(forwardingVersion);
        return result;
    }

    private JsonObject describe(Field f) {
        Parameter p = f.p;
        if (!visible(f.chain)) return null;
        JsonObject row = new JsonObject();
        String text = label(p);
        String presentation = f.restricted ? "label" : f.type;
        List<String> groups = new ArrayList<>();
        int mode = 0;
        for (Parameter item : f.chain) {
            mode = Math.max(mode, item.getMinimumRequiredUserMode());
            if (item instanceof ParameterGroup group) {
                String name = proxyTitles.getOrDefault(group, localize(group.getGroupTitleKey()));
                if (!name.isBlank()) groups.add(plainText(name));
            }
            if (!item.isForUIType("web")) row.addProperty("desktop", true);
        }
        if (!groups.isEmpty()) row.addProperty("group", String.join(" / ", groups));
        row.addProperty("mode", Math.min(mode, 2));

        boolean writable = enabled(f);
        boolean linkEnabled = !f.restricted && (p instanceof HyperlinkParameter || p instanceof LabelParameter
                || p instanceof InfoParameter) && f.chain.stream().allMatch(Parameter::isEnabled);
        JsonArray requires = new JsonArray();
        for (Rule rule : rules(f)) {
            Field source = index.get(rule.source);
            if (source == null || source.restricted) {
                if (!satisfied(rule, Collections.emptyMap())) {
                    writable = false;
                    linkEnabled = false;
                }
                continue;
            }
            JsonObject requirement = new JsonObject();
            requirement.addProperty("id", source.base);
            requirement.addProperty("value", rule.selected);
            requires.add(requirement);
            if (text.isEmpty() && !(p instanceof ActionParameter || p instanceof LabelParameter)) text = label(rule.source);
        }
        if (!requires.isEmpty()) row.add("requires", requires);

        boolean zh = locale.chinese();
        if (f.restricted || p instanceof ActionParameter a && !safeAction(f, a)) {
            row.addProperty("reason", zh ? "请在 BiglyBT 桌面客户端操作" : "Use the BiglyBT desktop client");
        }
        if (f.restricted) {
            if (text.isEmpty()) return null;
        } else if (p instanceof UIParameter) {
            if (text.isEmpty()) text = zh ? "自绘组件" : "Custom control";
            linkEnabled = f.chain.stream().allMatch(Parameter::isEnabled);
        } else if (p instanceof HyperlinkParameter link) {
            String url = link.getHyperlink();
            if (safeLink(url)) {
                String button = localize(link.getLinkTextKey());
                row.addProperty("url", url);
                row.addProperty("button", button.isEmpty() ? url : plainText(button));
                if (text.isEmpty()) text = button.isEmpty() ? url : button;
            } else {
                String path = pluginDirectory(link);
                if (path == null) return null;
                presentation = "info";
                linkEnabled = false;
                text = localize("ConfigView.label.directory"); //TODO: Internal usage
                row.addProperty("value", path);
            }
        } else if (p instanceof ActionParameter action) {
            String button = localize(action.getActionResource());
            if (button.isEmpty() && text.isEmpty()) return null;
            if (text.isEmpty()) text = button;
            row.addProperty("button", plainText(button.isEmpty() ? text : button));
        } else if (p instanceof LabelParameter) {
            if (text.isEmpty()) return null;
        } else {
            if (!"password".equals(f.type)) {
                JsonPrimitive current = read(p);
                if (current.isString() && unsafeText(current.getAsString())) return null;
                if (p instanceof InfoParameter && current.getAsString().isBlank() && text.isEmpty()) return null;
                if (p instanceof InfoParameter) displayText(row, "value", current.getAsString());
                else row.add("value", current);
            }
            if (p instanceof StringListParameter list) row.add("options", options(list.getValues(), list.getLabels()));
            if (p instanceof IntListParameter list) {
                String[] labels = core && "mode".equals(section) ? MODE_LABELS : list.getLabels(); //TODO: Internal usage
                row.add("options", options(Arrays.stream(list.getValues()).boxed().toArray(), labels));
            }
            if (p instanceof ParameterWithSuffix s && !"password".equals(f.type)) {
                String suffix = localize(s.getSuffixLabelKey());
                if (!suffix.isEmpty()) displayText(row, "suffix", suffix);
            }
            if (p instanceof ParameterWithHint h && !"password".equals(f.type)) {
                String hint = localize(h.getHintKey());
                if (!hint.isEmpty()) row.addProperty("hint", plainText(hint));
            }
            describeBounds(p, row);
            if (text.isEmpty() && p instanceof InfoParameter) text = localize("GeneralView.section.info"); //TODO: Internal usage
            if (text.isEmpty() && "password".equals(f.type)) text = localize("authenticator.password"); //TODO: Internal usage
            if (text.isEmpty()) text = groups.isEmpty() ? localize("label.value") : groups.get(groups.size() - 1); //TODO: Internal usage
        }
        row.addProperty("id", id(f));
        if ("password".equals(f.type)) row.addProperty("fieldId",f.base);
        row.addProperty("type", presentation);
        if (f.restricted) row.addProperty("label", plainText(text));
        else displayText(row, "label", text);
        if ((p instanceof LabelParameter || p instanceof InfoParameter) && !(p instanceof HyperlinkParameter))
            linkEnabled &= row.has("labelParts") || row.has("valueParts") || row.has("suffixParts");
        row.addProperty("enabled", writable || linkEnabled);
        boolean resettable = writable && !(p instanceof ActionParameter) && HostParameterBridge.hasOverride(p); //TODO: Internal usage
        row.addProperty("resettable", resettable);
        if (resettable && p instanceof BooleanParameter b)
            row.addProperty("resetValue", HostParameterBridge.defaultSelection(b)); //TODO: Internal usage
        return row;
    }

    private Field resolve(String supplied, boolean action) {
        if (supplied == null || supplied.length() < 23) throw forbidden();
        Field f = fields.get(supplied.substring(0, 23));
        if (f == null || (f.p instanceof ActionParameter) != action || !enabled(f)) throw forbidden();
        if (!id(f).equals(supplied)) throw conflict();
        return f;
    }

    private void checkRules(Field f, Map<String, Boolean> projected) {
        for (Rule rule : rules(f)) {
            Field source = index.get(rule.source);
            if (source != null && !source.restricted && !enabled(source)) throw forbidden();
            if (!satisfied(rule, projected)) throw forbidden();
        }
    }

    private static boolean reset(JsonObject change) {
        if (!change.has("reset")) return false;
        JsonElement raw = change.get("reset");
        if (!raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isBoolean()) throw invalid();
        return raw.getAsBoolean();
    }

    void update(JsonArray changes) throws Exception {
        if (changes == null || changes.isEmpty()) throw invalid();
        List<Change> plan = new ArrayList<>();
        Map<String, Boolean> projected = new HashMap<>();
        Set<String> changedKeys = new HashSet<>();
        for (JsonElement element : changes) {
            if (!element.isJsonObject()) throw invalid();
            JsonObject change = element.getAsJsonObject();
            Field f = resolve(string(change.get("id")), false);
            Parameter p = f.p;
            if (!changedKeys.add(p.getConfigKeyName())) throw invalid();
            boolean reset = reset(change);
            if (reset == change.has("value")) throw invalid();
            if ("password".equals(f.type)) {
                if (change.has("old")) throw invalid();
            } else {
                JsonPrimitive current = read(p);
                if (current.isString() && unsafeText(current.getAsString())) throw forbidden();
                if (!matches(change.get("old"), current)) throw conflict();
            }
            Object value = null;
            if (reset) {
                if (!HostParameterBridge.hasOverride(p)) throw conflict(); //TODO: Internal usage
            } else {
                value = parse(p, change.get("value"));
                try {
                    if (!HostParameterBridge.valid(p, value)) throw invalid(); //TODO: Internal usage
                } catch (RuntimeException e) {
                    // Validator messages may echo secret inputs.
                    throw invalid();
                }
            }
            if (p instanceof BooleanParameter b) {
                projected.put(p.getConfigKeyName(), reset ? HostParameterBridge.defaultSelection(b) : (Boolean)value); //TODO: Internal usage
            }
            plan.add(new Change(f, reset, value));
        }

        // Validate the complete projected state before calling any setter. Host listeners
        // may rebuild controls or adjust related settings synchronously during a write.
        for (Change change : plan) checkRules(change.field, projected);
        // Apply proxy switches before the fields they enable, even for unordered API changes.
        if (!proxyControls.isEmpty()) plan.sort(Comparator.comparingInt(change -> rules(change.field).size()));
        try {
            for (Change change : plan) {
                Parameter p = change.field.p;
                if (proxyControls.contains(p) && !p.isEnabled()) throw conflict();
                if (change.reset) {
                    if (!p.resetToDefault()) throw conflict();
                } else {
                    write(p, change.value);
                }
            }
        } catch (RuntimeException e) {
            throw new ApiError(409, "BiglyBT could not apply all changes. Reload this section.");
        }
    }

    void action(String id) throws Exception {
        Field f = resolve(id, true);
        checkRules(f, Collections.emptyMap());
        HostParameterBridge.fire((ActionParameter) f.p); //TODO: Internal usage
    }

    private static ApiError forbidden() {
        return new ApiError(403, "This BiglyBT control is unavailable");
    }

    private static ApiError conflict() {
        return new ApiError(409, "This BiglyBT setting changed. Reload this section.");
    }
}
