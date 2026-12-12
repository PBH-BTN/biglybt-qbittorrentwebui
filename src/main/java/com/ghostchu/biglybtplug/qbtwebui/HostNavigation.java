package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.UIInstance;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Session-local, live navigation. The core class has no SWT types in its public or private signatures. */
final class HostNavigation implements AutoCloseable {
    private final Context c;
    private final Map<String, Session> sessions = new LinkedHashMap<>(16, .75f, true);
    private final HostNavigationStats stats;
    private volatile boolean closed;
    private volatile boolean attached;

    HostNavigation(Context c) {
        this.c = c;
        stats = new HostNavigationStats(c);
    }

    static final class Session {
        final AtomicBoolean reading = new AtomicBoolean();
        volatile Snapshot latest = new Snapshot("", Map.of(), Map.of());
        volatile long touched = System.nanoTime();
        // Only accessed on the SWT thread. Never identify a notice by its position.
        WeakReference<Object> alert = new WeakReference<>(null);
        String alertToken;
    }

    record Snapshot(String version, Map<String, Item> byId, Map<String, Item> byKey) {}

    static final class Command {
        final String op;
        final WeakReference<Object> target;
        final Map<String, Object> descriptor;

        Command(String op, Object target, Map<String,Object> descriptor) {
            this.op = op;
            this.target = new WeakReference<>(target);
            this.descriptor = descriptor;
        }
    }

    static final class Item {
        final String id;
        final String key;
        final WeakReference<Object> owner;
        final Map<String, Object> view = new LinkedHashMap<>();
        final Map<String, Command> actions = new LinkedHashMap<>();
        private final List<Map<String,Object>> buttons = new ArrayList<>();
        private Item previous;

        Item(Item old, Object identity, String key, String zone, String label, String icon) {
            previous = old != null && old.owner.get() == identity ? old : null;
            this.key = key;
            owner = new WeakReference<>(identity);
            id = previous == null ? UUID.randomUUID().toString() : previous.id;
            put("id", id).put("zone", zone).put("label", label).put("icon", icon).put("actions", buttons);
            if (zone.equals("tree")) {
                put("layout", UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString());
            }
        }

        Item put(String name, Object value) {
            if (value != null) view.put(name, value);
            return this;
        }

        Item action(String op, String label, String kind) {
            return action(op, owner.get(), label, kind, Map.of());
        }

        Item action(String op, Object identity, String label, String kind, Map<String, ?> options) {
            if (identity == null) return this;
            Map<String, Object> descriptor = new LinkedHashMap<>(options);
            descriptor.put("label", label);
            descriptor.put("kind", kind);
            var cmd = new Command(op, identity, descriptor);
            String token = null;
            if (previous != null) for (var e : previous.actions.entrySet()) {
                var old = e.getValue();
                if (old.op.equals(op) && old.target.get() == identity && old.descriptor.size() == descriptor.size() + 1
                        && old.descriptor.entrySet().containsAll(descriptor.entrySet())) {
                    token = e.getKey();
                    break;
                }
            }
            if (token == null) token = UUID.randomUUID().toString();
            descriptor.put("id", token);
            actions.put(token, cmd);
            buttons.add(descriptor);
            return this;
        }
    }

    static final class Frame {
        final boolean chinese;
        boolean nativeStatus;
        final Snapshot prior;
        final Map<String, Item> byKey = new LinkedHashMap<>();
        final Map<String, Item> byId = new LinkedHashMap<>();

        Frame(boolean chinese, Snapshot prior) {
            this.chinese = chinese;
            this.prior = prior;
        }

        String tr(String en, String zh) { return chinese ? zh : en; }

        Item add(String key, Object identity, String zone, String label, String icon) {
            Item item = new Item(prior.byKey.get(key), identity, key, zone, label, icon);
            byKey.put(key, item);
            byId.put(item.id, item);
            return item;
        }

        Item tree(String key, Object identity, String label, String icon, String parent) {
            return add(key, identity, "tree", label, icon).put("parent", byKey.containsKey(parent) ? byKey.get(parent).id : "");
        }

        Item status(String key, Object identity, String label, String icon) {
            return add(key, identity, "status", label, icon);
        }

        Snapshot freeze() {
            for (Item item : byId.values()) item.previous = null;
            return new Snapshot(UUID.randomUUID().toString(), byId, byKey);
        }
    }

    private synchronized Session session(String sid, boolean create) {
        if (closed) throw new ApiError(503, "Navigation closed");
        if (sid == null || sid.isEmpty()) throw new ApiError(403, "Forbidden");
        long now = System.nanoTime();
        sessions.values().removeIf(s -> now - s.touched > TimeUnit.MINUTES.toNanos(5));
        Session s = sessions.get(sid);
        if (s == null) {
            if (!create) throw stale();
            if (sessions.size() >= 32) sessions.remove(sessions.keySet().iterator().next());
            sessions.put(sid, s = new Session());
        }
        s.touched = now;
        return s;
    }

    static ApiError stale() { return new ApiError(409, "Navigation item changed. Refresh and try again."); }

    private UIInstance swt() {
        for (var ui : c.pi.getUIManager().getUIInstances()) {
            if (UIInstance.UIT_SWT.equals(ui.getUIType())) return ui;
        }
        return null;
    }

    Reply handle(String route, Request r) throws Exception {
        return switch (route) {
            case "navigation/list" -> list(r);
            case "navigation/invoke" -> invoke(r);
            default -> throw new ApiError(404, "Unknown navigation endpoint");
        };
    }

    private Reply list(Request r) throws Exception {
        long version = c.desktop.forwardingVersion();
        Session s = session(r.session, true);
        if (!s.reading.compareAndSet(false, true)) throw new ApiError(409, "Refresh already in progress");
        try {
            var prefs = c.prefs();
            boolean zh = prefs.has("locale") && prefs.get("locale").getAsString().startsWith("zh");
            Snapshot prior = s.latest;
            Frame frame = new Frame(zh, prior);
            UIInstance ui = version < 0 ? null : swt();
            boolean nativeTree = false;
            if (ui != null) {
                try {
                    attached = true;
                    nativeTree = HostNavigationSwt.fill(c, version, ui, frame);
                } catch (Exception | LinkageError e) {
                    frame = new Frame(zh, prior);
                }
            }
            if (!nativeTree) stats.library(frame);
            stats.status(frame);
            Snapshot next = frame.freeze();
            boolean full = prior.version.isEmpty() || !prior.version.equals(r.get("version"));
            List<Map<String, Object>> changes = new ArrayList<>();
            for (var entry : next.byId.entrySet()) {
                var old = prior.byId.get(entry.getKey());
                Item item = entry.getValue();
                if (full || old == null || !item.view.equals(old.view)) changes.add(item.view);
            }
            Reply reply = Reply.json(Map.of("version", next.version, "full", full, "native", nativeTree,
                    "items", changes, "order", next.byId.keySet()));
            if (ui != null) c.desktop.requireForwarding(version);
            s.latest = next;
            return reply;
        } finally {
            s.reading.set(false);
        }
    }

    private Item target(String sid, String id) {
        var item = session(sid, false).latest.byId.get(id);
        if (item == null || item.owner.get() == null) throw stale();
        return item;
    }

    private Reply invoke(Request r) throws Exception {
        long version = c.desktop.forwardingVersion();
        Item item = target(r.session, r.require("id"));
        Command action = item.actions.get(r.require("action"));
        if (action == null || action.target.get() == null) throw stale();
        if (action.descriptor.containsKey("confirm") && !"true".equals(r.get("confirmed")))
            throw new ApiError(409, "Confirmation required");
        if (action.op.startsWith("rate.")) return stats.invoke(r, action);
        c.desktop.requireForwarding(version);
        UIInstance ui = swt();
        if (ui == null) throw stale();
        if (!c.desktop.canControl(r.session)) throw new ApiError(403, "Desktop control required");
        Reply reply = HostNavigationSwt.invoke(c, version, ui, session(r.session, false), item, action, r);
        c.desktop.requireForwarding(version);
        return reply;
    }

    // Both methods run in the caller's SWT thread. Keep SWT signatures out of the headless class.
    Object resolve(String sid, String id) {
        if (!c.desktop.canControl(sid)) throw new ApiError(403, "Desktop control required");
        Item item = target(sid, id);
        if (!"tree".equals(item.view.get("zone")) || !Boolean.TRUE.equals(item.view.get("open"))) throw stale();
        return HostNavigationSwt.entry(item);
    }

    Object resolveCustom(String sid, String id) {
        if (!c.desktop.canControl(sid)) throw new ApiError(403, "Desktop control required");
        Item item = target(sid, id);
        if (!Boolean.TRUE.equals(item.view.get("custom"))) throw stale();
        return HostNavigationSwt.control(item);
    }

    synchronized void reset() {
        sessions.clear();
        if (attached) {
            attached = false;
            try { HostNavigationSwt.close(); }
            catch (LinkageError | RuntimeException ignored) {}
        }
    }

    @Override public synchronized void close() {
        closed = true;
        reset();
        stats.close();
    }
}
