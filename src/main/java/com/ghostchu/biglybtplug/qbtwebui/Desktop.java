package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.*;
import com.biglybt.pif.ui.config.*;
import com.biglybt.pif.ui.model.BasicPluginConfigModel;

import java.util.*;
import java.util.concurrent.TimeUnit;

/** Does not resolve SWT classes until a graphical UI attaches. */
final class Desktop implements UIManagerListener, AutoCloseable {
    private static final int FULL_CONTROL = 3;
    interface Backend {
        Reply handle(String route, Request request);
        void drop(String session);
        void expire();
        void close();
    }

    private final Context c;
    private volatile Backend backend;
    private UIInstance attached;
    private IntListParameter maximum, mode;
    private IntParameter timeout;
    private BooleanParameter forwarding, background;
    private InfoParameter controller;
    private boolean zh, closed;
    private long revision, lastInput, generation;
    private String owner = "";

    Desktop(Context c) { this.c = c; }

    void bind(BasicPluginConfigModel model, ParameterTabFolder tabs, boolean chinese) {
        zh = chinese;
        int[] levels = {0,1,2,FULL_CONTROL};
        String[] names = zh ? new String[]{"关闭","只读视图","交互式视图","完整窗口控制"}
                : new String[]{"Disabled","View only","Interactive views","Full window control"};
        forwarding = model.addBooleanParameter2("desktop.forwarding",label("Allow SWT forwarding","允许 SWT 转发"),true);
        maximum = model.addIntListParameter2("desktop.maximum",label("Local authorization limit","本机授权上限"),levels,names,FULL_CONTROL);
        mode = model.addIntListParameter2("desktop.mode",label("WebUI access","WebUI 访问模式"),levels,names,FULL_CONTROL);
        if (mode.getValue() > maximum.getValue()) mode.setValue(maximum.getValue());
        timeout = model.addIntParameter2("desktop.timeout",label("Idle timeout (seconds)","空闲超时（秒）"),300,30,3600);
        background = model.addBooleanParameter2("desktop.background",label("Include background when forwarding SWT","转发 SWT 时包含背景"),false);
        controller = model.addInfoParameter2(label("Control session","控制会话"),"");
        var revoke = model.addActionParameter2("",label("Revoke access","撤销控制授权"));
        var note = model.addLabelParameter2(label("Turning off forwarding ends active sessions and keeps the access limits. Use Revoke access to clear authorization.",
                "关闭转发会结束当前控制会话并保留授权设置。如需清除授权，请点击撤销控制授权。"));
        tabs.addTab(model.createGroup(label("BiglyBT control","控制 BiglyBT"),
                new Parameter[]{forwarding,note,maximum,mode,timeout,background,controller,revoke}));
        forwarding.addListener(p -> forwardingChanged());
        maximum.addListener(p -> {
            mode.setValue(maximum.getValue());
            changed(true);
        });
        mode.addListener(p -> {
            if (mode.getValue() > maximum.getValue()) mode.setValue(maximum.getValue());
            changed(true);
        });
        background.addListener(p -> changed(false));
        timeout.addListener(p -> changed(false));
        revoke.addListener(p -> revoke());
        c.pi.getUIManager().addUIListener(this);
        refresh();
    }

    private String label(String en,String cn) { return "!" + (zh ? cn : en) + "!"; }
    private int configuredLevel() { return mode == null ? 0 : Math.min(maximum.getValue(),mode.getValue()); }
    private int level() { return forwarding() ? configuredLevel() : 0; }
    private boolean forwarding() { return !closed && forwarding != null && forwarding.getValue(); }
    boolean background() { return background.getValue(); }

    // Navigation and settings can include SWT data without opening a view.
    // Invalidate these responses even across an off/on transition.
    synchronized long forwardingVersion() { return forwarding() ? generation : -1; }

    synchronized void requireForwarding(long version) {
        if (version < 0 || version != forwardingVersion())
            throw new ApiError(403,"SWT forwarding is disabled or has changed");
    }

    private synchronized void forwardingChanged() {
        if (closed) return;
        resetBackend();
        if (forwarding() && attached != null) startBackend();
    }

    private void resetBackend() {
        generation++;
        revision++;
        owner = "";
        Backend previous = backend;
        backend = null;
        if (previous != null) previous.close();
        c.navigation.reset();
    }

    private void startBackend() {
        try {
            backend = new SwtRuntime(c,attached);
        } catch (RuntimeException | LinkageError e) {
            c.log("SWT views unavailable: " + e.getClass().getSimpleName());
        }
    }

    @Override public synchronized void UIAttached(UIInstance instance) {
        if (closed || !UIInstance.UIT_SWT.equals(instance.getUIType()) || instance == attached) return;
        resetBackend();
        attached = instance;
        if (forwarding()) startBackend();
    }

    @Override public synchronized void UIDetached(UIInstance instance) {
        if (attached != instance) return;
        attached = null;
        resetBackend();
    }

    private synchronized void changed(boolean permissions) {
        revision++;
        if (permissions) {
            owner = "";
            if (backend != null) backend.drop(null);
        }
    }

    private synchronized void revoke() {
        maximum.setValue(0);
        mode.setValue(0);
        changed(true);
    }

    synchronized void drop(String session) {
        if (owner.equals(session)) owner = "";
        if (backend != null) backend.drop(session);
    }

    private synchronized void checkOwner() {
        if (!owner.isEmpty() && System.nanoTime() - lastInput >= TimeUnit.SECONDS.toNanos(timeout.getValue()))
            drop(owner);
    }

    synchronized boolean canInput(String session) {
        checkOwner();
        return backend != null && level() >= 2 && !owner.isEmpty() && owner.equals(session);
    }

    synchronized boolean canControl(String session) { return level() == 3 && canInput(session); }

    // Opening a menu must not acquire or renew the control lease. Only an
    // explicit click can acquire it, before the selection callback runs.
    record MenuAccess(UIInstance ui, long generation, boolean busy) {}

    MenuAccess menuAccess(String session) {
        boolean signedIn = c.access.authenticated(session);
        synchronized (this) {
            if (backend == null || !forwarding()) return null;
            checkOwner();
            return new MenuAccess(signedIn && level() == 3 ? attached : null, generation,
                    !owner.isEmpty() && !owner.equals(session));
        }
    }

    synchronized void require(String session, int required, boolean write) {
        if (backend == null || level() < required || (write && !canInput(session)))
            throw new ApiError(403,"BiglyBT desktop access denied");
        if (write) lastInput = System.nanoTime();
    }

    void refresh() {
        checkOwner();
        Backend live = backend;
        if (live != null) live.expire();
        if (controller != null) {
            String message;
            synchronized (this) {
                message = !forwarding() ? (zh ? "SWT 转发已关闭" : "SWT forwarding disabled")
                        : live == null ? (zh ? "未连接 SWT" : "No SWT attached")
                        : owner.isEmpty() ? (zh ? "空闲" : "Idle")
                        : (zh ? "控制中 · " : "Active · ") + ownerName();
            }
            if (!message.equals(controller.getValue())) controller.setValue(message);
        }
    }

    // Never expose even a prefix of the cookie in the settings pane.
    private String ownerName() { return owner.isEmpty() ? "" : Integer.toUnsignedString(owner.hashCode(),16); }

    private synchronized Reply settings(String route,Request r,boolean signedIn) {
        checkOwner();
        switch (route) {
            case "desktop/status" -> {}
            case "desktop/configure" -> {
                if (!signedIn) throw new ApiError(403,"Sign in first");
                if (r.number("revision",-1) != revision) throw new ApiError(409,"Settings changed. Reload before saving.");
                int next = r.integer("level",configuredLevel()), seconds = r.integer("timeout",timeout.getValue());
                if (next < 0 || next > maximum.getValue()) throw new ApiError(403,"Local authorization required");
                if (seconds < 30 || seconds > 3600) throw new ApiError(400,"Invalid timeout");
                boolean allow = r.bool("forwarding",forwarding());
                if (!allow && forwarding()) forwarding.setValue(false);
                if (mode.getValue() != next) mode.setValue(next);
                if (timeout.getValue() != seconds) timeout.setValue(seconds);
                if (r.bool("background",background()) != background()) background.setValue(!background());
                if (allow && !forwarding()) forwarding.setValue(true);
                try { c.pi.getPluginconfig().save(); }
                catch (Exception e) { throw new ApiError(409,"Cannot save desktop preferences"); }
            }
            case "desktop/acquire" -> {
                if (!signedIn) throw new ApiError(403,"Sign in first");
                require(r.session,2,false);
                if (!owner.isEmpty() && !owner.equals(r.session)) throw new ApiError(409,"Another session has control");
                owner = r.session;
                lastInput = System.nanoTime();
            }
            case "desktop/release" -> {
                if (owner.equals(r.session)) drop(owner);
            }
            case "desktop/revoke" -> {
                if (!signedIn) throw new ApiError(403,"Sign in first");
                revoke();
            }
            default -> throw new ApiError(404,"Unknown operation");
        }
        var result = new LinkedHashMap<String,Object>();
        boolean available = forwarding() ? backend != null : attached != null;
        int value = signedIn ? level() : 0;
        result.put("available",available);
        result.put("forwarding",forwarding());
        result.put("configuredLevel",signedIn ? configuredLevel() : 0);
        result.put("signedIn",signedIn);
        result.put("maximum",maximum.getValue());
        result.put("level",value);
        result.put("view",value >= 1);
        result.put("input",value >= 2);
        result.put("control",value == 3);
        result.put("owned",!owner.isEmpty() && owner.equals(r.session));
        result.put("busy",!owner.isEmpty() && !owner.equals(r.session));
        result.put("controller",ownerName());
        result.put("timeout",timeout.getValue());
        result.put("background",background());
        result.put("revision",revision);
        result.put("reason",!signedIn ? "Sign in with a password" : !forwarding() ? "SWT forwarding is disabled"
                : !available ? "No SWT UI attached"
                : value == 0 ? "Enable desktop access in BiglyBT plugin settings" : "");
        return Reply.json(result);
    }

    Reply handle(String route,Request r) {
        boolean signedIn = c.access.authenticated(r.session);
        return switch (route) {
            case "desktop/status","desktop/configure","desktop/acquire","desktop/release","desktop/revoke" ->
                    settings(route,r,signedIn);
            default -> {
                if (!signedIn) throw new ApiError(403,"Password login required");
                Backend live;
                long version;
                synchronized (this) {
                    version = forwardingVersion();
                    requireForwarding(version);
                    live = backend;
                    if (live == null) throw new ApiError(503,"No SWT UI attached");
                    require(r.session,1,false);
                }
                // Do not hold the settings monitor while waiting on the SWT
                // thread, a paint notification, or an encoder.
                Reply reply;
                try { reply = live.handle(route,r); }
                catch (ApiError e) {
                    requireForwarding(version);
                    throw e;
                }
                requireForwarding(version);
                yield reply;
            }
        };
    }

    @Override public synchronized void close() {
        closed = true;
        c.pi.getUIManager().removeUIListener(this);
        if (attached != null) UIDetached(attached);
    }
}
