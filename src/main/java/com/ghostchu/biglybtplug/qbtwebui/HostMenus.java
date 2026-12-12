package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.menus.MenuItem;

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** Session-bound menus. A client can select a listed command but cannot supply an operation name. */
final class HostMenus implements AutoCloseable {
    private static final long LIFETIME = TimeUnit.MINUTES.toNanos(2);
    private static final int MAX_SNAPSHOTS = 96;
    private final Context c;
    private final Map<String, Snapshot> snapshots = new LinkedHashMap<>();
    private final ReentrantLock plugins = new ReentrantLock();
    private volatile boolean closed;

    private record Command(List<String> path, Map<String, Object> state, WeakReference<MenuItem> owner) {}
    private record Snapshot(String session, HostMenuSelection.Stamp selection, long created, long generation,
                            Map<String, Command> commands) {}

    HostMenus(Context c) { this.c = c; }

    Reply handle(String route, Request r) throws Exception {
        if (r.session == null || r.session.isEmpty()) throw new ApiError(403, "Forbidden");
        if (closed) throw new ApiError(503, "Menus unavailable");
        var prefs = c.prefs();
        boolean chinese = prefs.has("locale") && prefs.get("locale").getAsString().startsWith("zh");
        return switch (route) {
            case "menus/list" -> list(r, chinese);
            case "menus/invoke" -> invoke(r, chinese);
            default -> throw new ApiError(404, "Unknown menu endpoint");
        };
    }

    private static ApiError stale() {
        return new ApiError(409, "Menu expired or changed. Reopen it and try again.");
    }

    private void lockPlugins() {
        if (!plugins.tryLock()) throw new ApiError(409, "A plugin menu is busy. Please try again.");
    }

    private List<HostMenuItem> dynamic(HostMenuSelection selection, boolean chinese, MenuItem root,
                                       Desktop.MenuAccess access) {
        try {
            return new HostMenuPlugins(c, chinese, root, access).items(selection);
        } catch (LinkageError | RuntimeException e) {
            // BiglyBT installations without the menu registry still support built-in actions.
            return List.of(HostMenuItem.group("unavailable", chinese ? "插件" : "Plugins")
                    .disable(chinese ? "无法使用宿主菜单注册表" : "Host menu registry unavailable"));
        }
    }

    private Reply list(Request r, boolean chinese) {
        HostMenuSelection selection = HostMenuSelection.resolve(c, r);
        var items = new ArrayList<>(new HostMenuBuiltins(c, selection, r.session, chinese).items());
        var access = selection.scope().equals("main") ? c.desktop.menuAccess(r.session) : null;
        long generation = access == null ? -1 : access.generation();
        lockPlugins();
        try {
            if (access != null && access.ui() != null) {
                items.addAll(HostMenuSwt.call(c, access, r.session, false,
                        () -> dynamic(selection, chinese, null, access)));
            } else items.addAll(dynamic(selection, chinese, null, access));
        } finally {
            plugins.unlock();
        }
        String nonce = UUID.randomUUID().toString();
        var snapshot = new Snapshot(r.session, new HostMenuSelection.Stamp(selection), System.nanoTime(),
                generation, new HashMap<>());
        var view = export(items, List.of(), nonce, snapshot.commands);
        synchronized (snapshots) {
            if (closed) throw new ApiError(503, "Menus unavailable");
            snapshots.values().removeIf(s -> snapshot.created - s.created >= LIFETIME);
            while (snapshots.size() >= MAX_SNAPSHOTS) snapshots.remove(snapshots.keySet().iterator().next());
            snapshots.put(nonce, snapshot);
        }
        var reply = Reply.json(Map.of("items", view));
        if (access != null) c.desktop.requireForwarding(generation);
        return reply;
    }

    private static List<String> path(List<String> ancestors, HostMenuItem item) {
        var next = new ArrayList<>(ancestors);
        next.add(item.key);
        next.add((String)item.view.get("label"));
        return List.copyOf(next);
    }

    private static List<Map<String, Object>> export(List<HostMenuItem> items, List<String> ancestors,
                                                     String nonce, Map<String, Command> commands) {
        List<Map<String, Object>> out = new ArrayList<>(items.size());
        for (var item : items) {
            var descriptor = new LinkedHashMap<>(item.view);
            String id = nonce + "." + UUID.randomUUID();
            descriptor.put("id", id);
            var path = path(ancestors, item);
            if (Boolean.TRUE.equals(item.view.get("enabled"))) {
                if (item.action != null) commands.put(id, new Command(path, Map.copyOf(item.view),
                        item.owner == null ? null : new WeakReference<>(item.owner)));
                if (!item.children.isEmpty()) descriptor.put("children", export(item.children, path, nonce, commands));
            }
            out.add(descriptor);
        }
        return out;
    }

    private static HostMenuItem match(List<HostMenuItem> items, Command command, int depth) {
        for (HostMenuItem item : items) {
            if (!Boolean.TRUE.equals(item.view.get("enabled")) || !command.path.get(depth).equals(item.key)
                    || !command.path.get(depth + 1).equals(item.view.get("label"))) continue;
            if (depth + 2 < command.path.size()) return match(item.children, command, depth + 2);
            if (item.action != null && command.state.equals(item.view)
                    && (command.owner == null ? item.owner == null : command.owner.get() == item.owner)) return item;
        }
        throw stale();
    }

    private Reply invoke(Request r, boolean chinese) throws Exception {
        String id = r.require("id");
        if (id.length() != 73 || id.charAt(36) != '.') throw stale();
        Snapshot snapshot;
        Command command;
        synchronized (snapshots) {
            snapshot = snapshots.get(id.substring(0, 36));
            if (snapshot == null || System.nanoTime() - snapshot.created >= LIFETIME) throw stale();
            if (!snapshot.session.equals(r.session)) throw new ApiError(403, "Forbidden");
            if (!snapshot.selection.matches(r)) throw stale();
            command = snapshot.commands.get(id);
            if (command == null) throw stale();
            if (command.state.containsKey("confirm") && !"true".equals(r.get("confirmed")))
                throw new ApiError(409, "Confirmation required");
            // Consume atomically before dispatch, including operation failures and concurrent retries.
            snapshot.commands.remove(id);
        }

        var selection = HostMenuSelection.resolve(c, r);
        if (!snapshot.selection.current(selection)) throw stale();
        if (command.owner == null) {
            var menu = new HostMenuBuiltins(c, selection, r.session, chinese).items();
            var item = match(menu, command, 0);
            String value = item.validated(r);
            if (closed || !snapshot.selection.current(selection)) throw stale();
            item.action.run(value);
            return Reply.json(Map.of("ok", true));
        }

        // Re-query the current registry and rebuild the selected plugin's submenu for this selection.
        // Never invoke cached closures or the callback of a replacement plugin with the same key.
        MenuItem root = command.owner.get();
        if (root == null) throw stale();
        lockPlugins();
        try {
            if (Boolean.TRUE.equals(command.state.get("swt"))) {
                c.desktop.requireForwarding(snapshot.generation);
                var access = c.desktop.menuAccess(r.session);
                if (access == null || access.ui() == null || access.generation() != snapshot.generation)
                    throw new ApiError(403, "Full desktop control required");
                return HostMenuSwt.call(c, access, r.session, true, () -> {
                    var item = match(dynamic(selection, chinese, root, access), command, 0);
                    String value = item.validated(r);
                    if (closed || !snapshot.selection.current(selection) || HostMenuSwt.blocked()) throw stale();
                    c.desktop.requireForwarding(snapshot.generation);
                    c.desktop.require(r.session, 3, true);
                    item.action.run(value);
                    return Reply.json(Map.of("ok", true, "desktop", true));
                });
            }
            var item = match(dynamic(selection, chinese, root, null), command, 0);
            String value = item.validated(r);
            if (closed || !snapshot.selection.current(selection)) throw stale();
            item.action.run(value);
            return Reply.json(Map.of("ok", true, "message",
                    chinese ? "已将操作发送给宿主插件" : "Command sent to the host plugin"));
        } finally {
            plugins.unlock();
        }
    }

    @Override public void close() {
        synchronized (snapshots) {
            closed = true;
            snapshots.clear();
        }
    }
}
