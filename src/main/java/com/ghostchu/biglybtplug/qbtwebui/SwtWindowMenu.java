package com.ghostchu.biglybtplug.qbtwebui;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Shell;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** A Shell's menu bar is outside the printable client area. IDs are local to one session and window. */
final class SwtWindowMenu {
    private static final String ACTIVE = "com.ghostchu.biglybtplug.qbtwebui.activeMenu";
    private final Map<MenuItem,String> keys = new IdentityHashMap<>();
    private SwtMenu popup = new SwtMenu();
    private MenuItem owner;
    private Menu opened;
    private Menu activeBar;
    private boolean main;
    private long since;

    private Menu bar(Shell shell) {
        Menu bar = shell.getMenuBar();
        // On macOS BiglyBT uses the application menu bar on its Display.
        return bar == null && main ? shell.getDisplay().getMenuBar() : bar;
    }

    List<Map<String,Object>> list(Shell shell, boolean main) {
        this.main = main;
        var rows = new ArrayList<Map<String,Object>>();
        Menu bar = bar(shell);
        if (bar == null || bar.isDisposed()) {
            clear();
            return rows;
        }
        keys.keySet().removeIf(i -> i.isDisposed() || i.getParent() != bar);
        if (owner != null && (!keys.containsKey(owner) || owner.getMenu() != opened)) dismiss();
        for (MenuItem item : bar.getItems()) {
            if (item.isDisposed() || (item.getStyle() & SWT.SEPARATOR) != 0) continue;
            String id = keys.computeIfAbsent(item, i -> UUID.randomUUID().toString());
            var row = SwtMenu.describe(item);
            row.put("id",id);
            if ((item.getStyle() & SWT.CASCADE) != 0 && item.getMenu() == null) row.put("enabled",false);
            rows.add(row);
        }
        return rows;
    }

    private static ApiError changed() { return new ApiError(409,"Menu expired or changed"); }

    Map<String,Object> request(Shell shell, Request request, Runnable authorize, Consumer<String> log) {
        String key = request.require("menuId");
        expire(System.nanoTime());
        boolean ordinaryPage = request.bool("mainBar",false);
        boolean closing = request.bool("dismiss",false);
        boolean selecting = request.params.containsKey("choice");
        if (closing && selecting) throw changed();
        Menu bar = bar(shell);
        if (bar != null && !bar.isDisposed()) for (MenuItem item : bar.getItems()) {
            if (item.isDisposed() || !key.equals(keys.get(item))) continue;
            if (closing || selecting) {
                if (owner != item || opened == null || opened != item.getMenu() || opened.isDisposed()) break;
                if ((ordinaryPage || closing || request.params.containsKey("popup"))
                        && !Objects.equals(request.require("popup"),popup.token())) throw changed();
                if (closing) {
                    dismiss();
                    return Map.of("ok",true);
                }
                if (!item.isEnabled()) throw changed();
                String choice = request.require("choice");
                MenuItem command = popup.choice(choice);
                authorize.run();
                if (main) HostMenuSwt.prepare(command);
                SwtMenu selected = popup;
                popup = new SwtMenu();
                owner = null;
                opened = null;
                activeBar = null;
                if (ordinaryPage) return dispatch(shell,item,selected,choice,authorize,log);
                try { selected.select(choice); }
                finally { release(bar,selected); }
                return Map.of();
            }
            if (request.params.containsKey("popup") || !item.isEnabled()) throw changed();
            dismiss();
            if (item.isDisposed() || !item.isEnabled() || item.getParent() != bar(shell)) break;
            Menu submenu = item.getMenu();
            if ((item.getStyle() & SWT.CASCADE) == 0) {
                // Direct push/check/radio items are commands even when the
                // client didn't include a choice. Never activate one on hover.
                authorize.run();
                if (ordinaryPage) return dispatch(shell,item,null,null,authorize,log);
                SwtMenu.activate(item);
                return Map.of();
            }
            if (submenu == null || submenu.isDisposed()) break;
            // Several authorized sessions may browse before any of them
            // acquires control. A native bar has only one open branch. Hide
            // the previous one before Show rebuilds its widgets and invalidate
            // its tokens so a late dismissal cannot hide the new session's.
            if (bar.getData(ACTIVE) instanceof SwtMenu prior) {
                release(bar,prior);
                prior.clear();
            }
            if (bar.isDisposed() || item.isDisposed() || !item.isEnabled() || submenu.isDisposed()
                    || item.getMenu() != submenu || bar != bar(shell) || bar.getData(ACTIVE) != null) break;
            activeBar = bar;
            bar.setData(ACTIVE,popup);
            owner = item;
            opened = submenu;
            since = System.nanoTime();
            try {
                var rows = popup.snapshot(submenu);
                if (owner != item || item.isDisposed() || submenu.isDisposed() || item.getMenu() != submenu)
                    throw changed();
                return Map.of("menu",rows,"popup",popup.token(),"version",0);
            } catch (RuntimeException | LinkageError e) {
                dismiss();
                throw e;
            }
        }
        throw changed();
    }

    // A selection listener can run a nested modal loop. Return the acknowledgement
    // so the WebUI can immediately discover and control its child shell. Recheck
    // the lease and the exact widget on the Display just before the callback.
    private Map<String,Object> dispatch(Shell shell, MenuItem item, SwtMenu selected, String choice,
                                        Runnable authorize, Consumer<String> log) {
        Menu submenu = item.getMenu();
        Menu bar = item.getParent();
        shell.getDisplay().asyncExec(() -> {
            try {
                authorize.run();
                if (shell.isDisposed() || item.isDisposed() || !item.isEnabled()
                        || item.getParent() != bar(shell) || item.getMenu() != submenu) throw changed();
                if (selected != null) selected.select(choice);
                else SwtMenu.activate(item);
            } catch (RuntimeException | LinkageError e) {
                log.accept("Main menu dispatch failed: " + e.getClass().getSimpleName());
            } finally {
                if (selected != null) {
                    release(bar,selected);
                    selected.clear();
                }
            }
        });
        return Map.of("ok",true,"desktop",true);
    }

    Object update(Shell shell, Request r) {
        expire(System.nanoTime());
        if (owner == null || owner.isDisposed() || !owner.isEnabled() || owner.getParent() != bar(shell)
                || owner.getMenu() != opened) throw changed();
        var result = popup.changes(r);
        since = System.nanoTime();
        return result;
    }

    void expire(long now) {
        if (owner != null && now - since > TimeUnit.SECONDS.toNanos(30)) dismiss();
    }

    private static void release(Menu bar, SwtMenu popup) {
        if (bar != null && !bar.isDisposed() && bar.getData(ACTIVE) == popup) bar.setData(ACTIVE,null);
    }

    private void dismiss() {
        release(activeBar,popup);
        activeBar = null;
        owner = null;
        opened = null;
        popup.clear();
    }

    void clear() {
        keys.clear();
        dismiss();
    }
}
