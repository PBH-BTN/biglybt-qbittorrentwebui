package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.disk.DiskManagerFileInfo;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.download.DownloadTypeComplete;
import com.biglybt.pif.download.DownloadTypeIncomplete;
import com.biglybt.pif.peers.Peer;
import com.biglybt.pif.ui.tables.TableManager;
import com.biglybt.ui.swt.pif.UISWTInstance;
import com.biglybt.ui.swt.pif.UISWTView;
import com.biglybt.core.config.COConfigurationManager; //TODO: Internal usage
import com.biglybt.core.tracker.TrackerPeerSource; //TODO: Internal usage
import com.biglybt.pifimpl.local.PluginCoreUtils; //TODO: Internal usage
import com.biglybt.ui.mdi.MultipleDocumentInterface; //TODO: Internal usage
import com.biglybt.ui.swt.UIFunctionsManagerSWT; //TODO: Internal usage
import com.biglybt.ui.swt.mdi.MdiEntrySWT; //TODO: Internal usage
import com.biglybt.ui.swt.pifimpl.BasicPluginViewImpl; //TODO: Internal usage
import com.biglybt.ui.swt.pifimpl.UISWTInstanceImpl.SWTViewListener; //TODO: Internal usage
import com.biglybt.ui.swt.pifimpl.UISWTViewBuilderCore; //TODO: Internal usage
import com.biglybt.ui.swt.subscriptions.SubscriptionsView; //TODO: Internal usage
import com.biglybt.ui.swt.views.FilesView; //TODO: Internal usage
import com.biglybt.ui.swt.views.LoggerView; //TODO: Internal usage
import com.biglybt.ui.swt.views.MyTorrentsView; //TODO: Internal usage
import com.biglybt.ui.swt.views.PeersViewBase; //TODO: Internal usage
import com.biglybt.ui.swt.views.TrackerView; //TODO: Internal usage
import com.biglybt.ui.swt.views.ViewManagerSWT; //TODO: Internal usage
import com.biglybt.ui.swt.views.stats.StatsView; //TODO: Internal usage
import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** A registry snapshot is never authoritative for the next request. */
final class SwtTargetsRegistry implements SWTViewListener, AutoCloseable { //TODO: Internal usage
    private final Context context;
    private final Display display;
    private final Runnable invalidate;
    private final AtomicBoolean queued = new AtomicBoolean();
    private final ViewManagerSWT manager = ViewManagerSWT.getInstance(); //TODO: Internal usage
    private final Map<Object, String> versions = new WeakHashMap<>();
    private final UISWTViewBuilderCore console = //TODO: Internal usage
            new UISWTViewBuilderCore(LoggerView.MSGID_PREFIX, null, LoggerView.class); //TODO: Internal usage
    private final UISWTViewBuilderCore subscriptions = new UISWTViewBuilderCore( //TODO: Internal usage
            MultipleDocumentInterface.SIDEBAR_SECTION_SUBSCRIPTIONS, null, SubscriptionsView.class); //TODO: Internal usage
    private volatile boolean closed;

    SwtTargetsRegistry(Context c, Display display, Runnable invalidate) {
        this.context = c;
        this.display = display;
        this.invalidate = invalidate;
        manager.addSWTViewListener(this); //TODO: Internal usage
    }

    @Override public void setViewRegistered(Object parent, UISWTViewBuilderCore builder) { //TODO: Internal usage
        changed();
    }

    @Override public void setViewDeregistered(Object parent, UISWTViewBuilderCore builder) { //TODO: Internal usage
        changed();
    }

    private void changed() {
        // Registrations may be made by a plugin worker. A registration can also
        // replace a builder of the same name without a deregistration callback.
        if (closed || display.isDisposed() || !queued.compareAndSet(false, true)) return;
        try {
            display.asyncExec(() -> {
                queued.set(false);
                if (!closed) invalidate.run();
            });
        } catch (SWTException e) {
            queued.set(false);
            if (e.code != SWT.ERROR_DEVICE_DISPOSED) throw e;
        }
    }

    @Override public void close() {
        closed = true;
        manager.removeSWTViewListener(this); //TODO: Internal usage
        versions.clear();
    }

    record Choice(String id, String viewId, String label, boolean hidden, boolean disabled,
                  UISWTViewBuilderCore builder, MdiEntrySWT entry) { //TODO: Internal usage
        Map<String, Object> describe(boolean zh) {
            var result = new LinkedHashMap<String, Object>();
            result.put("id", id);
            result.put("viewId", viewId);
            result.put("label", label);
            if (hidden) result.put("hidden", true);
            if (disabled) {
                result.put("disabled", true);
                result.put("reason", zh ? "此视图只能在 BiglyBT 主窗口打开" :
                        "Open this single-instance view in the BiglyBT window");
            }
            return result;
        }
    }

    private String token(Object owner, String name) {
        return versions.computeIfAbsent(owner, key -> name + "~" + UUID.randomUUID());
    }

    private String title(String viewId, String fallback) {
        var locale = context.pi.getUtilities().getLocaleUtilities();
        // A few built-ins only supply their real title during TYPE_CREATE.
        // Resolve those same resource keys without instantiating a live view.
        String key = switch (viewId) { //TODO: Internal usage
            case "PieceMapView", "PeerPieceMapView" -> "PeersView.BlockView.title";
            case "RemotePieceDistributionView" -> "PiecesView.DistributionView.title";
            case "FileInfoView" -> "FileView.BlockView.title";
            case "TaggingView" -> "label.tags";
            case "PrivacyView" -> "label.privacy";
            case "LoggerView" -> "ConsoleView.title.full";
            case "DHTView.6", "DHTOpsView.6", "VivaldiView.6" -> viewId.substring(0, viewId.length() - 2) + ".title.full_v6";
            case "DHTView.biglybt", "VivaldiView.biglybt" -> viewId.replace(".biglybt", ".title.biglybt");
            default -> viewId + ".title.full";
        };
        String label = locale.localise(key);
        if (label == null || label.isBlank()) label = locale.localise(viewId + ".title");
        if (label == null || label.isBlank()) label = fallback;
        return label == null || label.isBlank() ? viewId : label;
    }

    // Match TabbedMDI's preference keys. PIF only exposes a plugin's own
    // map/list parameters. Never change the user's native tab preferences.
    private static void layout(Map<String, Choice> views, String prefix) {
        Map<?, ?> closed = COConfigurationManager.getMapParameter(prefix + ".closedtabs", Map.of()); //TODO: Internal usage
        Map<?, ?> opened = COConfigurationManager.getMapParameter(prefix + ".openedtabs", Map.of()); //TODO: Internal usage
        List<String> order = COConfigurationManager.getStringListParameter(prefix + ".tabOrder"); //TODO: Internal usage
        ArrayList<Choice> sorted = new ArrayList<>();
        for (Choice choice : views.values()) {
            boolean hidden = closed.containsKey(choice.viewId) || (choice.hidden && !opened.containsKey(choice.viewId));
            if (hidden != choice.hidden) choice = new Choice(choice.id, choice.viewId, choice.label, hidden,
                    choice.disabled, choice.builder, choice.entry); //TODO: Internal usage
            String after = choice.builder.getPreferredAfterID(); //TODO: Internal usage
            int index = -1;
            if (after != null) {
                boolean before = after.startsWith("~");
                String key = before ? after.substring(1) : after;
                if (key.isEmpty()) index = 0;
                else for (int i = 0; i < sorted.size(); i++) {
                    if (key.equals(sorted.get(i).viewId)) {
                        index = before ? i : i + 1;
                        break;
                    }
                }
            }
            int rank = order.indexOf(choice.viewId);
            if (index < 0 && rank >= 0) {
                int previous = -1, next = order.size();
                for (int i = 0; i < sorted.size(); i++) {
                    int pos = order.indexOf(sorted.get(i).viewId);
                    if (pos < 0) continue;
                    if (pos < rank && pos > previous) {
                        previous = pos;
                        index = i + 1;
                    } else if (previous < 0 && pos > rank && pos < next) {
                        next = pos;
                        index = i;
                    }
                }
            }
            sorted.add(index < 0 ? sorted.size() : index, choice);
        }
        views.clear();
        for (var choice : sorted) views.put(choice.id, choice);
    }

    // Some built-in tabs are lazily registered only when their parent view is
    // first opened. Use the host's fixed registration hooks, never arbitrary
    // names from a request, and leave an already-initialized registry alone.
    private void initialize(Class<?> parent, Object source) {
        if (manager.areCoreViewsRegistered(source)) return; //TODO: Internal usage
        try {
            var method = parent.getDeclaredMethod("registerPluginViews"); //TODO: Internal usage
            if (method.trySetAccessible()) method.invoke(null); //TODO: Internal usage
        } catch (ReflectiveOperationException | RuntimeException e) {
            context.log("Cannot initialize built-in view registrations: " + parent.getSimpleName()); //TODO: Internal usage
        }
    }

    private void add(Map<String, Choice> views, UISWTViewBuilderCore builder) { //TODO: Internal usage
        try {
            String viewId = builder.getViewID(); //TODO: Internal usage
            String key = token(builder, viewId);
            String label = title(viewId, builder.getInitialTitle()); //TODO: Internal usage
            if (builder == subscriptions) {
                var name = context.pi.getUtilities().getLocaleUtilities().localise("subscriptions.view.title");
                if (name != null && !name.isBlank()) label = name;
            }
            views.putIfAbsent(key, new Choice(key, viewId, label, !builder.getDefaultVisibility(), //TODO: Internal usage
                    !builder.isListenerCloneable(), builder, null)); //TODO: Internal usage
        } catch (RuntimeException | LinkageError e) {
            // An unloading plugin must not hide registrations belonging to others.
            context.log("Skipping unavailable SWT view: " + e.getClass().getSimpleName());
        }
    }

    private void entries(Map<String, Choice> result, boolean search) {
        var ui = UIFunctionsManagerSWT.getUIFunctionsSWT(); //TODO: Internal usage
        var mdi = ui == null ? null : ui.getMDISWT(); //TODO: Internal usage
        if (mdi == null) return;
        for (var entry : mdi.getEntries()) { //TODO: Internal usage
            if (entry == null || entry.isEntryDisposed()) continue; //TODO: Internal usage
            String name = entry.getViewID(); //TODO: Internal usage
            if (search ? !name.startsWith(MultipleDocumentInterface.SIDEBAR_SECTION_SEARCH + ".") //TODO: Internal usage
                    : !name.startsWith("Subscription_")) continue; //TODO: Internal usage
            String key = token(entry, name);
            result.put(key, new Choice(key, name, entry.getFullTitle(), false, false, null, entry)); //TODO: Internal usage
        }
    }

    List<Choice> discover(String scope, Download download) {
        return discover(scope, download, true);
    }

    private List<Choice> discover(String scope, Download download, boolean includeLayout) {
        Map<String, Choice> result = new LinkedHashMap<>();
        switch (scope) {
            case "download" -> {
                MyTorrentsView.registerPluginViews(); //TODO: Internal usage
                Class<?> kind = download == null ? Download.class
                        : download.isComplete(false) ? DownloadTypeComplete.class : DownloadTypeIncomplete.class;
                for (var b : manager.getBuilders(UISWTInstance.VIEW_TORRENT_DETAILS, kind)) add(result, b); //TODO: Internal usage
                if (includeLayout) layout(result, "detailsview"); //TODO: Internal usage
            }
            case "file" -> {
                initialize(FilesView.class, DiskManagerFileInfo.class); //TODO: Internal usage
                for (var b : manager.getBuilders(TableManager.TABLE_TORRENT_FILES, DiskManagerFileInfo.class)) add(result, b); //TODO: Internal usage
                if (includeLayout) layout(result, TableManager.TABLE_TORRENT_FILES + ".FilesView"); //TODO: Internal usage
            }
            case "peer" -> {
                initialize(PeersViewBase.class, Peer.class); //TODO: Internal usage
                for (var b : manager.getBuilders(TableManager.TABLE_TORRENT_PEERS, Peer.class)) add(result, b); //TODO: Internal usage
                if (includeLayout) layout(result, TableManager.TABLE_TORRENT_PEERS + ".PeersView"); //TODO: Internal usage
            }
            case "tracker" -> {
                initialize(TrackerView.class, TrackerPeerSource.class); //TODO: Internal usage
                for (var b : manager.getBuilders(TableManager.TABLE_TORRENT_TRACKERS, TrackerPeerSource.class)) add(result, b); //TODO: Internal usage
                if (includeLayout) layout(result, TableManager.TABLE_TORRENT_TRACKERS + ".TrackerView"); //TODO: Internal usage
            }
            case "global", "log" -> {
                boolean logs = scope.equals("log");
                if (logs) add(result, console);
                else {
                    initialize(StatsView.class, UISWTInstance.VIEW_STATISTICS); //TODO: Internal usage
                    for (var b : manager.getBuilders(UISWTInstance.VIEW_STATISTICS)) add(result, b); //TODO: Internal usage
                    if (includeLayout) layout(result, UISWTInstance.VIEW_STATISTICS);
                }
                for (var b : manager.getBuilders(UISWTInstance.VIEW_MAIN)) { //TODO: Internal usage
                    if (b.isListenerOfClass(BasicPluginViewImpl.class) == logs) add(result, b); //TODO: Internal usage
                }
                if (!logs) {
                    for (String parent : List.of(UISWTInstance.VIEW_TOPBAR, UISWTInstance.VIEW_RIGHTBAR))
                        for (var b : manager.getBuilders(parent)) add(result, b); //TODO: Internal usage
                }
            }
            case "rss" -> {
                add(result, subscriptions);
                entries(result, false);
            }
            case "search" -> entries(result, true);
            case "navigation", "custom" -> { /* These ids are issued by HostNavigation. */ }
            default -> throw new ApiError(400, "Unknown BiglyBT view scope");
        }
        return List.copyOf(result.values());
    }

    Choice resolve(String scope, Download download, String id) {
        for (Choice choice : discover(scope, download, false)) {
            if (!choice.id.equals(id)) continue;
            if (choice.disabled) throw new ApiError(409, "This view cannot be opened twice. Use the BiglyBT window.");
            return choice;
        }
        throw new ApiError(410, "View registration changed");
    }

    // PIF exposes open views but not the universe of builders. A plugin's
    // existing view is never reused as an independent off-screen instance.
    boolean isNativeOpen(String parent, String id) {
        for (var ui : context.pi.getUIManager().getUIInstances()) {
            if (ui instanceof UISWTInstance swt && swt.getDisplay() == display) {
                UISWTView[] open = swt.getOpenViews(parent);
                if (open != null) for (UISWTView view : open)
                    if (view != null && id.equals(view.getViewID()) && !view.isContentDisposed()) return true;
            }
        }
        return false;
    }

    static Object source(Download d, String scope, String value) {
        if (d == null) return null;
        if (d.isRemoved()) throw new ApiError(410, "Torrent removed");
        switch (scope) {
            case "file" -> {
                int index;
                try { index = Integer.parseInt(value); }
                catch (NumberFormatException e) { throw new ApiError(400, "Invalid file index"); }
                var files = d.getDiskManagerFileInfo();
                if (index < 0 || index >= files.length || files[index].getIndex() != index)
                    throw new ApiError(404, "File no longer available");
                return files[index];
            }
            case "peer" -> {
                var manager = d.getPeerManager();
                if (manager == null) throw new ApiError(410, "Peer manager stopped");
                Peer selected = null;
                for (Peer peer : manager.getPeers()) {
                    String ip = peer.getIp();
                    if (peer.isMyPeer() || ip == null || ip.isEmpty()) continue;
                    String id = ip.endsWith(".i2p") ? ip : (ip.contains(":") ? "[" + ip + "]" : ip) + ":" + peer.getPort();
                    if (!id.equals(value)) continue;
                    if (selected != null) throw new ApiError(409, "Ambiguous peer");
                    selected = peer;
                }
                if (selected == null) throw new ApiError(410, "Peer disconnected");
                return selected;
            }
            case "tracker" -> {
                TrackerPeerSource selected = null; //TODO: Internal usage
                for (var tracker : PluginCoreUtils.unwrap(d).getTrackerPeerSources()) { //TODO: Internal usage
                    var url = tracker.getURL(); //TODO: Internal usage
                    if (url == null || !url.toExternalForm().equals(value)) continue;
                    if (selected != null) throw new ApiError(409, "Ambiguous tracker");
                    selected = tracker;
                }
                if (selected == null) throw new ApiError(410, "Tracker no longer available");
                return selected;
            }
            default -> { return d; }
        }
    }
}
