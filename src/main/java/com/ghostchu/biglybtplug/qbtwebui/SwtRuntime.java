package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.UIInstance;
import com.biglybt.ui.swt.pif.UISWTInstance;
import com.biglybt.ui.swt.pif.UISWTParameterContext;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.*;
import java.util.List;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** All target collections, listeners and widgets are confined to this Display. */
final class SwtRuntime implements Desktop.Backend {
    private final Context c;
    private final Display display;
    private final Semaphore encoders = new Semaphore(2);
    // Bound long polls independently from Javalin's pool for user input and frames.
    private final Semaphore waiters = new Semaphore(12);
    private final SwtPaints paints;
    private final SwtDelta deltas = new SwtDelta(32 * 1024 * 1024);
    private final Map<String,Session> sessions = new HashMap<>();
    private volatile boolean closed;

    SwtRuntime(Context c, UIInstance instance) {
        this.c = c;
        display = ((UISWTInstance)instance).getDisplay();
        if (display == null || display.isDisposed()) throw new ApiError(503,"SWT display unavailable");
        paints = new SwtPaints(display);
    }

    private static final class Target {
        final String id = UUID.randomUUID().toString();
        final SwtInput input = new SwtInput();
        final SwtWindowMenu bar = new SwtWindowMenu();
        final SwtPaints.Stamp paint = new SwtPaints.Stamp();
        final int permission;
        final Shell window;
        final Request request;
        Control control;
        Object parameter;
        long touched = System.nanoTime(), frame, earliest, seq = -1, lastEvent;
        volatile long nextCapture;
        volatile boolean retired;
        Point size;

        Target(Shell window,Request request,int permission) {
            this.window = window;
            this.request = request;
            this.permission = permission;
        }
    }

    private final class Session {
        final SwtTargets targets = new SwtTargets(c,display);
        final Map<String,Target> live = new LinkedHashMap<>();
        final Map<Shell,Target> windows = new IdentityHashMap<>();
        final String sid;
        long touched = System.nanoTime();
        Target focused;

        Session(String sid) { this.sid = sid; }

        private void remove(Target t) {
            if (live.remove(t.id) == null) return;
            t.retired = true;
            deltas.forget(t.id);
            paints.forget(t.paint);
            if (focused == t) focused = null;
            t.input.clear();
            t.bar.clear();
            if (t.window != null) windows.remove(t.window);
            else if (t.control != null && !t.control.isDisposed()) {
                if (t.parameter != null) t.control.getShell().dispose();
                else if (!"custom".equals(t.request.get("scope"))) targets.release(t.control);
            }
        }

        private void close() {
            for (Target target : List.copyOf(live.values())) remove(target);
            targets.close();
        }

        private void sweep(long now) {
            for (Target t : List.copyOf(live.values())) {
                t.bar.expire(now);
                if ((t.window != null && t.window.isDisposed()) || (t.window == null &&
                        (t.control.isDisposed() || now-t.touched > TimeUnit.MINUTES.toNanos(3)))) remove(t);
                else if (t == focused && now-t.lastEvent > TimeUnit.SECONDS.toNanos(30)) {
                    t.input.resetButtons();
                }
            }
        }

        private Target get(Request r) {
            Target t = live.get(r.require("id"));
            if (t == null) throw new ApiError(410,"View expired");
            t.touched = System.nanoTime();
            return t;
        }

        private List<Map<String,Object>> windows() {
            c.desktop.require(sid,3,false);
            List<Shell> shells = targets.windows();
            for (Target t : List.copyOf(windows.values())) if (!shells.contains(t.window)) remove(t);
            for (Shell shell : shells) windows.computeIfAbsent(shell, s -> {
                Target t = new Target(s,null,3);
                live.put(t.id,t);
                return t;
            });
            var rows = new ArrayList<Map<String,Object>>();
            for (Shell shell : shells) {
                Target t = windows.get(shell);
                Map<String,Object> row = new LinkedHashMap<>(targets.describe(shell));
                row.put("id",t.id);
                row.put("menus",t.bar.list(shell,Boolean.TRUE.equals(row.get("main"))));
                String icon = HostNavigationSwt.icon(shell.getImage());
                if (icon != null) row.put("image",icon);
                Target parent = windows.get(shell.getParent());
                row.put("parent",parent == null ? "" : parent.id);
                rows.add(row);
            }
            return rows;
        }

        private void createParameter(Target t) {
            Request r = t.request;
            var context = c.hostSettings.widget(r);
            if (!(context instanceof UISWTParameterContext parameter))
                throw new ApiError(409,"This parameter does not provide a SWT control");
            Shell owner = new Shell(display,SWT.NO_TRIM | SWT.NO_FOCUS | SWT.TOOL);
            try {
                owner.setData(SwtTargetsWindows.OFFSCREEN,Boolean.TRUE);
                owner.setLayout(new org.eclipse.swt.layout.FillLayout());
                Composite panel = new Composite(owner,SWT.NONE);
                panel.setLayout(new GridLayout(1,false));
                parameter.create(panel);
                int width = r.integer("width",640);
                owner.setAlpha(0);
                owner.setBounds(display.getBounds().x-width-128,display.getBounds().y,width,r.integer("height",220));
                owner.setVisible(true);
                owner.layout(true,true);
                t.parameter = context;
                t.control = panel;
            } catch (RuntimeException | Error e) {
                owner.dispose();
                throw e;
            }
        }

        private Object open(Request r) {
            if (live.size()-windows.size() >= 16) throw new ApiError(429,"Too many active views");
            int w = r.integer("width",640), h = r.integer("height",320);
            if (w <= 0 || h <= 0 || w>4096 || h>4096 || (long)w*h>8388608L)
                throw new ApiError(400,"Invalid view size");
            String scope = r.require("scope");
            int level = switch (scope) {
                case "custom","navigation","search","rss" -> 3;
                default -> 1;
            };
            c.desktop.require(sid,level,level == 3);
            Target t = new Target(null,r,level);
            switch (scope) {
                case "parameter" -> createParameter(t);
                case "custom" -> t.control = (Control)c.navigation.resolveCustom(sid,r.require("id"));
                default -> t.control = targets.open(r);
            }
            if (t.control == null || t.control.isDisposed()) throw new ApiError(410,"Control not available");
            live.put(t.id,t);
            return Map.of("id",t.id);
        }

        private Control resolve(Target t,boolean write,boolean update) {
            c.desktop.require(sid,t.permission,write);
            if (t.window != null) {
                if (write && Boolean.TRUE.equals(targets.describe(t.window).get("blocked")))
                    throw new ApiError(409,"A modal window is blocking this target");
                Control now = targets.content(t.window);
                if (now != t.control) {
                    t.input.clear();
                    t.control = now;
                    t.size = null;
                }
            } else if (t.parameter != null) {
                if (c.hostSettings.widget(t.request) != t.parameter) throw new ApiError(410,"Setting removed");
            } else if (t.request.get("scope").equals("custom")) {
                if (c.navigation.resolveCustom(sid,t.request.get("id")) != t.control)
                    throw new ApiError(410,"Custom item removed");
            } else targets.refresh(t.control,update);
            if (t.control == null || t.control.isDisposed()) throw new ApiError(410,"Control disposed");
            if (write && t.window == null && targets.blocked(t.control))
                throw new ApiError(409,"A modal window is blocking this target");
            return t.control;
        }

        SwtFrame capture(Request r) {
            Target t = get(r);
            Control control = resolve(t,false,!r.bool("repaint",false));
            t.nextCapture = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200);
            Point size = SwtFrame.size(control);
            long frame = t.frame+1;
            SwtFrame image = paints.capture(control,c.desktop.background(),frame,t.permission,t.paint);
            if (!size.equals(t.size)) {
                t.earliest = frame;
                t.size = size;
            }
            t.frame = frame;
            return image;
        }

        private List<SwtPaints.Watch> changes(Request r) {
            String[] entries = r.require("since").split(",",-1);
            if (entries.length > 64) throw new ApiError(400,"Too many targets");
            List<SwtPaints.Watch> result = new ArrayList<>();
            for (String entry : entries) {
                int index = entry.indexOf(':');
                if (index < 1) throw new ApiError(400,"Invalid target");
                Target t = live.get(entry.substring(0,index));
                if (t == null || t.frame == 0) throw new ApiError(410,"View expired");
                c.desktop.require(sid,t.permission,false);
                long revision;
                try { revision = Long.parseLong(entry.substring(index+1)); }
                catch (NumberFormatException e) { throw new ApiError(400,"Invalid paint revision"); }
                if (revision < 1 || revision > t.paint.revision()) throw new ApiError(409,"Invalid paint revision");
                result.add(new SwtPaints.Watch(t.id,t.paint,revision));
            }
            return result;
        }

        private Object input(Request r) {
            Target t = get(r);
            String type = r.require("type");
            // A late focus-out may arrive after a modal dialog has blocked its parent.
            Control control = type.equals("blur") ? null : resolve(t,true,false);
            long seq = r.number("seq",-1), frame = r.number("frame",-1);
            if (seq <= t.seq) throw new ApiError(409,"Duplicate or stale event");
            if (!type.equals("blur") && (t.size == null || frame < Math.max(t.earliest,t.frame-2)
                    || frame > t.frame || !SwtFrame.size(control).equals(t.size)))
                throw new ApiError(409,"Layout changed. Refresh the view");
            t.seq = seq;
            t.lastEvent = System.nanoTime();
            if (type.equals("blur")) {
                if (focused == t) { focused = null; t.input.blur(); }
                return Map.of();
            }
            if (type.equals("focus") || type.equals("down")) {
                if (focused != null && focused != t) focused.input.clear();
                focused = t;
            }
            if (focused != t && !type.equals("menu")) throw new ApiError(409,"View is not focused");
            return t.input.send(control,r);
        }

        // A normal WebUI page may inspect the host menu with a full grant
        // without taking control. The shell must still be BiglyBT's main one,
        // including when minimized to the tray. No other window is eligible.
        private void mainBar(Target t, boolean dismiss) {
            if (closed || t.retired || t.window == null || live.get(t.id) != t)
                throw new ApiError(410,"Main window expired");
            var access = c.desktop.menuAccess(sid);
            if (access == null || access.ui() == null) throw new ApiError(403,"Full desktop control required");
            if (access.busy() && !dismiss) throw new ApiError(409,"Another session has control");
            var state = targets.describe(t.window);
            if (!Boolean.TRUE.equals(state.get("main"))) throw new ApiError(403,"Not the main window");
            if (Boolean.TRUE.equals(state.get("blocked")) && !dismiss)
                throw new ApiError(409,"A modal dialog is blocking the main window");
        }

        private Object action(String route,Request r) {
            return switch (route) {
                case "desktop/views" -> targets.list(r);
                case "desktop/windows" -> windows();
                case "desktop/open" -> open(r);
                case "desktop/close" -> {
                    Target t = get(r);
                    if (t.window != null) throw new ApiError(409,"Use a window action");
                    remove(t);
                    yield Map.of();
                }
                case "desktop/input" -> input(r);
                case "desktop/menu" -> {
                    Target t = get(r);
                    if (r.bool("mainBar",false)) {
                        mainBar(t,false);
                        yield t.bar.update(t.window,r);
                    }
                    if (!c.desktop.canInput(sid)) throw new ApiError(403,"Control required");
                    Control control = resolve(t,false,false);
                    if (targets.blocked(control)) throw new ApiError(409,"Window blocked");
                    yield t.window != null && r.bool("bar",false)
                            ? t.bar.update(t.window,r) : t.input.updateMenu(r);
                }
                case "desktop/window" -> {
                    if ("menu".equals(r.get("action")) && r.bool("mainBar",false)) {
                        c.desktop.require(sid,3,false);
                        Target t = get(r);
                        mainBar(t,r.bool("dismiss",false));
                        yield t.bar.request(t.window,r,() -> {
                            mainBar(t,false);
                            c.desktop.require(sid,3,true);
                        },c::log);
                    }
                    c.desktop.require(sid,3,true);
                    Target t = get(r);
                    if (t.window == null) throw new ApiError(409,"Not a window");
                    if ("menu".equals(r.get("action"))) {
                        var state = targets.describe(t.window);
                        if (Boolean.TRUE.equals(state.get("blocked")) || Boolean.TRUE.equals(state.get("minimized")))
                            throw new ApiError(409,"Window is not interactive");
                        yield t.bar.request(t.window,r,() -> c.desktop.require(sid,3,true),c::log);
                    }
                    if (r.get("action").equals("close") && Boolean.TRUE.equals(targets.describe(t.window).get("main"))
                            && !r.bool("confirmed",false)) throw new ApiError(409,"Confirmation required");
                    targets.window(t.window,r);
                    yield Map.of();
                }
                default -> throw new ApiError(404,"Unknown desktop operation");
            };
        }
    }

    // A burst shares one round trip, but every input retains its own order,
    // focus, permission and frame checks. A menu response ends a burst.
    private Reply batch(Request r) {
        if (r.get("batch").length() > 65536) throw new ApiError(413,"Input batch too large");
        var json = com.google.gson.JsonParser.parseString(r.get("batch"));
        if (!json.isJsonArray() || json.getAsJsonArray().isEmpty() || json.getAsJsonArray().size() > 16)
            throw new ApiError(400,"Invalid input batch");
        List<Request> events = new ArrayList<>();
        for (var item : json.getAsJsonArray()) {
            if (!item.isJsonObject() || item.getAsJsonObject().size() > 20)
                throw new ApiError(400,"Invalid input event");
            Map<String,String> fields = new HashMap<>();
            for (var field : item.getAsJsonObject().entrySet()) {
                if (!field.getValue().isJsonPrimitive()) throw new ApiError(400,"Invalid input field");
                fields.put(field.getKey(),field.getValue().getAsString());
            }
            fields.put("id",r.require("id"));
            Request event = new Request(r.session,fields,Map.of());
            if (events.size()+1 < json.getAsJsonArray().size() &&
                    Set.of("context","menu","blur").contains(event.require("type")))
                throw new ApiError(400,"Invalid input order");
            events.add(event);
        }
        return Reply.json(SwtThread.call(display,() -> {
            Session session = session(r.session);
            Object result = null;
            var urls = new ArrayList<String>();
            for (Request event : events) {
                result = session.input(event);
                if (result instanceof Map<?,?> data && data.get("url") instanceof String url) urls.add(url);
            }
            if (!urls.isEmpty()) {
                // A later move/blur must not discard the preceding link click.
                var response = new LinkedHashMap<String,Object>();
                if (result instanceof Map<?,?> data) data.forEach((k,v) -> response.put((String)k,v));
                response.put("url",urls.get(0));
                if (urls.size() > 1) response.put("urls",urls);
                return response;
            }
            return result;
        }));
    }

    private Session session(String sid) {
        if (closed || !c.access.authenticated(sid)) throw new ApiError(403,"Session expired");
        c.desktop.require(sid,1,false);
        if (!sessions.containsKey(sid) && sessions.size() >= 12) throw new ApiError(429,"Too many view sessions");
        Session s = sessions.computeIfAbsent(sid,Session::new);
        s.touched = System.nanoTime();
        return s;
    }

    @Override public Reply handle(String route,Request r) {
        if (route.equals("desktop/input") && r.params.containsKey("batch")) return batch(r);
        if (route.equals("desktop/changes")) {
            if (!waiters.tryAcquire()) throw new ApiError(429,"Too many pending repaint requests");
            try {
                var watch = SwtThread.call(display,() -> session(r.session).changes(r));
                var ids = paints.await(watch);
                if (closed || !c.access.authenticated(r.session)) throw new ApiError(403,"Session expired");
                c.desktop.require(r.session,1,false);
                return Reply.json(Map.of("ids",ids));
            } finally { waiters.release(); }
        }
        if (!route.equals("desktop/frame"))
            return Reply.json(SwtThread.call(display,() -> session(r.session).action(route,r)));
        long base = r.params.containsKey("base") ? r.number("base",-2) : -1;
        if (base < -1) throw new ApiError(400,"Invalid image reference");
        if (!encoders.tryAcquire()) throw new ApiError(429,"Renderer busy");
        try {
            Target target = SwtThread.call(display,() -> session(r.session).get(r));
            SwtFrame frame;
            // The HTTP worker absorbs early requests and clock jitter. No SWT
            // callback takes this lock, sleeps or waits for network I/O.
            synchronized (target) {
                long remaining = target.nextCapture - System.nanoTime();
                if (remaining > 0) {
                    try { TimeUnit.NANOSECONDS.sleep(remaining); }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new ApiError(503,"Frame interrupted");
                    }
                }
                frame = SwtThread.call(display,() -> session(r.session).capture(r));
            }
            SwtDelta.Result result = deltas.encode(target.id,frame,base);
            if (closed || target.retired) {
                deltas.forget(target.id);
                throw new ApiError(410,"View expired");
            }
            if (closed || !c.access.authenticated(r.session)) throw new ApiError(403,"Session expired");
            c.desktop.require(r.session,frame.permission,false);
            return Reply.bytes(result.data(),"image/webp",null)
                    .status(result.data().length == 0 ? 204 : 200)
                    .header("X-Base",Long.toString(result.base()))
                    .header("X-Input-Batch","16")
                    .header("X-Left",Integer.toString(result.x()))
                    .header("X-Top",Integer.toString(result.y()))
                    .header("X-Frame",Long.toString(frame.number))
                    .header("X-Paint",Long.toString(frame.paint))
                    .header("X-Width",Integer.toString(frame.width))
                    .header("X-Height",Integer.toString(frame.height));
        } finally { encoders.release(); }
    }

    @Override public void expire() {
        if (closed || display.isDisposed()) return;
        display.asyncExec(() -> {
            long now = System.nanoTime();
            for (Session s : List.copyOf(sessions.values())) {
                if (now-s.touched > TimeUnit.MINUTES.toNanos(5)) dispose(s.sid);
                else s.sweep(now);
            }
        });
    }

    private void dispose(String sid) {
        Session removed = sessions.remove(sid);
        if (removed != null) removed.close();
    }

    @Override public void drop(String sid) {
        if (!display.isDisposed()) display.asyncExec(() -> {
            if (sid == null) for (String key : List.copyOf(sessions.keySet())) dispose(key);
            else dispose(sid);
        });
    }

    @Override public void close() {
        closed = true;
        deltas.clear();
        drop(null);
    }
}
