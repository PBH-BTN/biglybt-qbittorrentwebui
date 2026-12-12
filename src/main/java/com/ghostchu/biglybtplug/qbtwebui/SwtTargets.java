package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.download.Download;
import com.biglybt.ui.swt.pif.UISWTInstance;
import com.biglybt.ui.swt.pif.UISWTView;
import com.biglybt.ui.swt.pif.UISWTViewEvent;
import com.biglybt.pifimpl.local.PluginCoreUtils; //TODO: Internal usage
import com.biglybt.ui.swt.UIFunctionsManagerSWT; //TODO: Internal usage
import com.biglybt.ui.swt.mdi.BaseMdiEntry; //TODO: Internal usage
import com.biglybt.ui.swt.mdi.MdiEntrySWT; //TODO: Internal usage
import com.biglybt.ui.swt.pifimpl.UISWTViewBuilderCore; //TODO: Internal usage
import com.biglybt.ui.swt.pifimpl.UISWTViewEventCancelledException; //TODO: Internal usage
import com.biglybt.ui.swt.pifimpl.UISWTViewImpl; //TODO: Internal usage
import com.biglybt.ui.swt.views.IViewRequiresPeriodicUpdates; //TODO: Internal usage
import com.biglybt.ui.swt.views.stats.StatsView; //TODO: Internal usage
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import java.util.*;
import java.util.function.BooleanSupplier;

/** SWT-thread-only view ownership and selection checks for one authenticated session. */
final class SwtTargets implements AutoCloseable {
    private final Context c;
    private final Display display;
    private final SwtTargetsWindows desktop;
    private final SwtTargetsRegistry registry;
    private final Map<Control, Target> targets = new IdentityHashMap<>();
    private boolean closed;

    private static final class Target {
        final Shell owner;
        final UISWTView view;
        final BooleanSupplier live;
        int references = 1;
        long periodic;

        Target(Shell owner, UISWTView view, BooleanSupplier live) {
            this.owner = owner;
            this.view = view;
            this.live = live;
        }

        boolean valid() {
            try {
                return (owner == null || !owner.isDisposed() && !view.isContentDisposed()) && live.getAsBoolean();
            } catch (RuntimeException | LinkageError e) {
                return false;
            }
        }
    }

    SwtTargets(Context c, Display display) {
        this.c = c;
        this.display = display;
        this.desktop = new SwtTargetsWindows(display);
        this.registry = new SwtTargetsRegistry(c, display, this::retire);
    }

    private Download download(Request r, boolean required) {
        return switch (r.require("scope")) {
            case "download", "file", "peer", "tracker" -> !required && r.get("hash").isEmpty()
                    ? null : Helpers.find(c, r.require("hash"));
            default -> null;
        };
    }

    Object list(Request r) {
        retire();
        String scope = r.require("scope");
        boolean zh = c.settings.string("locale").startsWith("zh");
        List<Map<String, Object>> views = new ArrayList<>();
        for (var choice : registry.discover(scope, download(r, false))) {
            Map<String, Object> description = choice.describe(zh);
            if ((scope.equals("rss") || scope.equals("search")) && !c.desktop.canControl(r.session)) {
                description.put("disabled", true);
                description.put("reason", zh ? "需要控制 BiglyBT 权限" : "Desktop control required");
            }
            if (choice.disabled() && scope.equals("global"))
                description.put("open", registry.isNativeOpen(UISWTInstance.VIEW_MAIN, choice.viewId()));
            views.add(description);
        }
        return views;
    }

    Control open(Request r) {
        if (closed) throw new ApiError(410, "Session closed");
        retire();
        String scope = r.require("scope");
        String id = r.require("id");
        String session = r.session;
        if (scope.equals("navigation")) {
            Object resolved = c.navigation.resolve(session, id);
            if (!(resolved instanceof MdiEntrySWT entry)) throw stale(); //TODO: Internal usage
            return openEntry(entry, session, () -> c.navigation.resolve(session, id) == entry, r); //TODO: Internal usage
        }
        Download download = download(r, true);
        var choice = registry.resolve(scope, download, id);
        if (choice.entry() != null) { //TODO: Internal usage
            return openEntry(choice.entry(), session, () -> //TODO: Internal usage
                    registry.resolve(scope, null, id).entry() == choice.entry(), r); //TODO: Internal usage
        }
        String selection = switch (scope) {
            case "file" -> r.require("index");
            case "peer" -> r.require("peer");
            case "tracker" -> r.require("tracker");
            default -> "";
        };
        Object source = SwtTargetsRegistry.source(download, scope, selection);
        Object identity = PluginCoreUtils.convert(source, true); //TODO: Internal usage
        // TableViewSWT_TabsCommon sends an array even for one row. In
        // particular PeerFilesView clears its model for scalar input.
        Object data = switch (scope) { //TODO: Internal usage
            case "file", "peer", "tracker" -> new Object[]{source};
            default -> source;
        };
        return independent(choice.builder(), data, r, download, () -> { //TODO: Internal usage
            if (registry.resolve(scope, download, id).builder() != choice.builder()) return false; //TODO: Internal usage
            if (download == null) return true;
            if (download.isRemoved() || download.getFlag(Download.FLAG_METADATA_DOWNLOAD)) return false;
            Object current = SwtTargetsRegistry.source(download, scope, selection);
            return current == source || PluginCoreUtils.convert(current, true) == identity; //TODO: Internal usage
        });
    }

    private static ApiError stale() {
        return new ApiError(410, "BiglyBT view or selection is no longer available");
    }

    private Control openEntry(MdiEntrySWT entry, String session, BooleanSupplier live, Request r) { //TODO: Internal usage
        if (!c.desktop.canControl(session)) throw new ApiError(403, "Desktop control required");
        var ui = UIFunctionsManagerSWT.getUIFunctionsSWT(); //TODO: Internal usage
        var mdi = ui == null ? null : ui.getMDISWT(); //TODO: Internal usage
        if (mdi == null || entry.isEntryDisposed() || mdi.getEntry(entry.getViewID()) != entry) throw stale(); //TODO: Internal usage
        var builder = entry.getEventListenerBuilder(); //TODO: Internal usage
        if (builder != null && builder.isListenerCloneable() && entry.getControlType() == UISWTView.CONTROLTYPE_SWT) { //TODO: Internal usage
            return independent(builder, entry.getDataSource(), r, null, //TODO: Internal usage
                    () -> !entry.isEntryDisposed() && entry.getEventListenerBuilder() == builder && live.getAsBoolean()); //TODO: Internal usage
        }
        Shell main = ui.getMainShell(); //TODO: Internal usage
        if (desktop.blocked(main))
            throw new ApiError(409, "A modal dialog is blocking this view");
        // The sidebar defers show() until the next UI tick. Build the exact
        // entry first, so we cannot accidentally bind the previously selected tab.
        if (entry instanceof BaseMdiEntry base) base.build(); //TODO: Internal usage
        mdi.showEntry(entry); //TODO: Internal usage
        Control content = SwtTargetsWindows.entryContent(entry, main); //TODO: Internal usage
        if (content == null || mdi.getSelectedEntry() != entry) throw stale(); //TODO: Internal usage
        return borrow(content, () -> c.desktop.canControl(session) && live.getAsBoolean()
                && mdi.getSelectedEntry() == entry && SwtTargetsWindows.entryContent(entry, main) == content); //TODO: Internal usage
    }

    private Control borrow(Control control, BooleanSupplier live) {
        Target target = targets.get(control);
        if (target != null) {
            if (target.owner != null || !target.valid()) throw stale();
            target.references++;
        } else targets.put(control, new Target(null, null, live));
        return control;
    }

    private static UISWTView parentView(String scope, Download download) {
        if (download == null) return null;
        String viewId = switch (scope) {
            case "file" -> "FilesView";
            case "peer" -> "PeersView";
            case "tracker" -> "TrackerView";
            default -> UISWTInstance.VIEW_TORRENT_DETAILS;
        };
        // In the native MDI a child receives the selected row, but may also
        // read the entire download from its parent. ScrapeInfoView requires
        // this during the first data-source event, inside TYPE_CREATE.
        var parent = new UISWTViewImpl(viewId); //TODO: Internal usage
        parent.setUseCoreDataSource(true); //TODO: Internal usage
        parent.setDatasource(download); //TODO: Internal usage
        return parent;
    }

    private Control independent(UISWTViewBuilderCore builder, Object source, Request r, Download download, BooleanSupplier live) { //TODO: Internal usage
        int width = r.integer("width", 960), height = r.integer("height", 520);
        if (width < 1 || height < 1 || width > 8192 || height > 8192 || (long)width * height > 16777216L)
            throw new ApiError(400, "Invalid view dimensions");
        // BiglyBT's piece map and several graphs skip drawing if isVisible()
        // is false. A transparent, non-focusing tool shell entirely outside
        // the display lets SWT perform layout and paint without a local window.
        Shell shell = new Shell(display, SWT.NO_TRIM | SWT.NO_FOCUS | SWT.TOOL);
        shell.setData(SwtTargetsWindows.OFFSCREEN, Boolean.TRUE);
        UISWTView view = null;
        boolean ready = false;
        try {
            shell.setLayout(new FillLayout());
            shell.setAlpha(0);
            shell.setBounds(display.getBounds().x - width - 128, display.getBounds().y, width, height);
            Composite root = new Composite(shell, SWT.NONE);
            GridLayout layout = new GridLayout(1, false);
            layout.marginWidth = layout.marginHeight = layout.horizontalSpacing = layout.verticalSpacing = 0;
            root.setLayout(layout);
            shell.layout(true, true);
            // Core views expect core objects at CREATE. Do not clone third-party
            // builders, as each clone adds a permanent lifecycle listener to its
            // plugin. The registered factory handles conversion on DS_CHANGED.
            if (source != null && builder.getPluginInterface() == null && builder.getInitialDataSource() == null) { //TODO: Internal usage
                builder = builder.cloneBuilder(); //TODO: Internal usage
                builder.setInitialDatasource(PluginCoreUtils.convert(source, true)); //TODO: Internal usage
            }
            var impl = new UISWTViewImpl(builder, false); //TODO: Internal usage
            view = impl;
            if (download != null) impl.setParentView(parentView(r.get("scope"), download)); //TODO: Internal usage
            impl.create(); //TODO: Internal usage
            if (view.getControlType() != UISWTView.CONTROLTYPE_SWT)
                throw new ApiError(409, "This view requires the native BiglyBT window");
            if (source != null) view.triggerEvent(UISWTViewEvent.TYPE_DATASOURCE_CHANGED, source);
            view.setDestroyOnDeactivate(false);
            root.setData("UISWTView", view); //TODO: Internal usage
            impl.initialize(root); //TODO: Internal usage
            shell.setVisible(true);
            view.triggerEvent(UISWTViewEvent.TYPE_SHOWN, null);
            if (root.isDisposed() || view.isContentDisposed()) throw stale();
            shell.layout(true, true);
            targets.put(root, new Target(shell, view, live));
            root.addDisposeListener(event -> {
                // Plugin unload can dispose a view in its own lifecycle hook.
                // Finish shell cleanup after SWT finishes disposing the root.
                if (targets.containsKey(root) && !display.isDisposed()) display.asyncExec(() -> destroy(root));
            });
            ready = true;
            return root;
        } catch (UISWTViewEventCancelledException e) { //TODO: Internal usage
            throw new ApiError(409, "BiglyBT declined to create this view");
        } finally {
            if (!ready) dispose(shell, view);
        }
    }

    private void dispose(Shell shell, UISWTView view) {
        try {
            if (view != null) {
                view.triggerEvent(UISWTViewEvent.TYPE_HIDDEN, null);
                view.closeView();
            }
        } catch (RuntimeException | LinkageError e) {
            c.log("View close failed: " + e.getClass().getSimpleName());
        } finally {
            if (!shell.isDisposed()) shell.dispose();
        }
    }

    void refresh(Control control, boolean update) {
        if (closed || control == null) throw stale();
        Target target = targets.get(control);
        // A retired navigation binding must never fall back to the current
        // window, even if its previous SWT composite has not been disposed.
        if (target == null) throw stale();
        if (control.isDisposed() || !target.valid()) {
            destroy(control);
            throw stale();
        }
        if (update && target.view != null) {
            long now = System.nanoTime();
            if (target.view.getEventListener() instanceof IViewRequiresPeriodicUpdates //TODO: Internal usage
                    && (target.periodic == 0 || now - target.periodic >= 1_000_000_000L)) {
                target.periodic = now;
                target.view.triggerEvent(StatsView.EVENT_PERIODIC_UPDATE, null); //TODO: Internal usage
            }
            target.view.triggerEvent(UISWTViewEvent.TYPE_REFRESH, null);
            if (control.isDisposed()) throw stale();
            target.owner.layout(false, true);
            control.update();
        }
    }

    private void retire() {
        for (Control control : List.copyOf(targets.keySet())) {
            Target target = targets.get(control);
            if (target != null && (control.isDisposed() || !target.valid())) destroy(control);
        }
    }

    private void destroy(Control control) {
        Target target = targets.remove(control);
        if (target != null && target.owner != null) dispose(target.owner, target.view);
    }

    void release(Control target) {
        Target binding = targets.get(target);
        if (binding != null && --binding.references <= 0) destroy(target);
    }

    List<Shell> windows() { return desktop.windows(); }
    boolean blocked(Control control) { return desktop.blocked(control); }
    Control content(Shell shell) { return desktop.content(shell); }
    Map<String, Object> describe(Shell shell) { return desktop.describe(shell); }
    void window(Shell shell, Request r) { desktop.window(shell, r); }

    @Override public void close() {
        if (closed) return;
        closed = true;
        registry.close();
        for (Control control : List.copyOf(targets.keySet())) destroy(control);
    }
}
