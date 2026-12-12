package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.UIInstance;
import com.biglybt.ui.common.viewtitleinfo.ViewTitleInfo; //TODO: Internal usage
import com.biglybt.ui.mdi.MdiEntry; //TODO: Internal usage
import com.biglybt.ui.swt.UIFunctionsManagerSWT; //TODO: Internal usage
import com.biglybt.ui.swt.mdi.BaseMDI; //TODO: Internal usage
import com.biglybt.ui.swt.mdi.BaseMdiEntry; //TODO: Internal usage
import com.biglybt.ui.swt.mdi.MdiEntryVitalityImageSWT; //TODO: Internal usage
import com.biglybt.ui.swt.pif.UISWTInstance; //TODO: Internal usage
import com.biglybt.ui.swt.views.skin.sidebar.SideBarEntrySWT; //TODO: Internal usage
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;

import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.List;

import static com.ghostchu.biglybtplug.qbtwebui.HostNavigation.*;

/** Optional bridge. All reads and mutations of host controls run on their SWT display. */
final class HostNavigationSwt {
    private static final Map<Image, String> icons = new WeakHashMap<>();
    private static final Map<Session, Popup> popups = new IdentityHashMap<>();
    private static final Map<Object, Map<String, String>> closed = new WeakHashMap<>();
    private static final Set<String> restorable = Set.of("LibraryDL", "LibraryCD", "LibraryUnopened",
            "Activity", "DiskOps", "Subscriptions", "ArchivedDownloads", "DownloadHistory", "TagsOverview",
            "AllPeersView", "AllPiecesView", "AllTrackers", "MySharesView", "MyTrackerView", "Welcome");
    private static volatile Display lastDisplay;

    private HostNavigationSwt() {}

    private static Display display(UIInstance instance) {
        if (!(instance instanceof UISWTInstance swt)) throw stale(); //TODO: Internal usage
        return swt.getDisplay(); //TODO: Internal usage
    }

    static boolean fill(Context c, long version, UIInstance ui, Frame f) {
        Display display = display(ui);
        lastDisplay = display;
        return SwtThread.call(display, () -> {
            c.desktop.requireForwarding(version);
            var functions = UIFunctionsManagerSWT.getUIFunctionsSWT(); //TODO: Internal usage
            if (functions == null) return false;
            var mdi = functions.getMDISWT(); //TODO: Internal usage
            if (mdi != null) {
                Map<TreeItem, MdiEntry> tree = new IdentityHashMap<>(); //TODO: Internal usage
                var other = new ArrayList<MdiEntry>(); //TODO: Internal usage
                var roots = new LinkedHashSet<Tree>();
                for (var item : mdi.getEntries()) { //TODO: Internal usage
                    if (item == null || item.isEntryDisposed()) continue; //TODO: Internal usage
                    if (item instanceof SideBarEntrySWT side) { //TODO: Internal usage
                        TreeItem node = side.getTreeItem(); //TODO: Internal usage
                        if (node == null || node.isDisposed()) continue;
                        tree.put(node, item);
                        roots.add(node.getParent());
                    } else other.add(item);
                }
                var selected = mdi.getSelectedEntry(); //TODO: Internal usage
                for (var root : roots) visit(f, root.getItems(), tree, "", selected, 0);
                for (var item : other) {
                    String parent = "mdi/" + item.getParentID(); //TODO: Internal usage
                    read(f, item, parent, selected, true);
                }
                var hidden = closed.get(mdi);
                if (hidden != null) {
                    hidden.keySet().removeIf(key -> mdi.getEntry(key) != null); //TODO: Internal usage
                    if (!hidden.isEmpty()) {
                        f.tree("hidden", mdi, f.tr("Closed views", "已关闭的视图"), "folder", "")
                                .put("group", true).put("expanded", false);
                        hidden.forEach((key, label) -> f.tree("restore/" + key, mdi, label, "restore", "hidden")
                                .action("restore", f.tr("Reopen", "重新打开"), "restore"));
                    }
                }
            }
            boolean hasEntries = !f.byId.isEmpty();
            try { HostNavigationStatus.fill(f, functions.getMainStatusBar()); } //TODO: Internal usage
            catch (RuntimeException | LinkageError ignored) {}
            return hasEntries;
        });
    }

    private static void visit(Frame f, TreeItem[] nodes, Map<TreeItem, MdiEntry> tree, //TODO: Internal usage
                              String parent, Object selected, int depth) {
        if (depth > 32) return;
        for (TreeItem node : nodes) {
            if (node.isDisposed()) continue;
            var item = tree.get(node);
            String next = parent;
            if (item != null) {
                read(f, item, parent, selected, node.getExpanded());
                next = "mdi/" + item.getViewID(); //TODO: Internal usage
            }
            if (!node.isDisposed()) visit(f, node.getItems(), tree, next, selected, depth + 1);
        }
    }

    private static void read(Frame f, MdiEntry host, String parent, Object selected, boolean expanded) { //TODO: Internal usage
        String key = host.getViewID(); //TODO: Internal usage
        String title = key;
        try { title = Objects.toString(host.getTitle(), key); } //TODO: Internal usage
        catch (RuntimeException | LinkageError ignored) {}
        String fallback = switch (key) {
            case "Library" -> "library";
            case "LibraryDL" -> "down";
            case "LibraryCD" -> "complete";
            case "LibraryUnopened" -> "unopened";
            case "Activity" -> "info";
            case "Subscriptions" -> "rss";
            case "DiskOps" -> "disk";
            case "Devices", "header.devices" -> "device";
            default -> key.startsWith("header.") ? "folder" : "plugin";
        };
        boolean open = host.isSelectable(); //TODO: Internal usage
        Item item = f.tree("mdi/" + key, host, title, fallback, parent)
                .put("expanded", expanded).put("selected", selected == host)
                .put("group", !open || key.startsWith("header.")).put("open", open);
        var info = host.getViewTitleInfo(); //TODO: Internal usage
        if (info != null) {
            item.put("badge", title(info, ViewTitleInfo.TITLE_INDICATOR_TEXT)); //TODO: Internal usage
            String tip = title(info, ViewTitleInfo.TITLE_INDICATOR_TEXT_TOOLTIP); //TODO: Internal usage
            if (tip == null) tip = title(info, ViewTitleInfo.TITLE_IMAGE_TOOLTIP); //TODO: Internal usage
            item.put("tip", tip);
            try {
                Object state = info.getTitleInfoProperty(ViewTitleInfo.TITLE_ACTIVE_STATE); //TODO: Internal usage
                if (state instanceof Number number && number.intValue() > 0)
                    item.put("level", number.intValue() == 1 ? "good" : "bad");
                Object color = info.getTitleInfoProperty(ViewTitleInfo.TITLE_INDICATOR_COLOR); //TODO: Internal usage
                if (color instanceof int[] rgb && rgb.length >= 3)
                    item.put("color", List.of(rgb[0] & 255, rgb[1] & 255, rgb[2] & 255));
            } catch (RuntimeException | LinkageError ignored) {}
        }
        if (host instanceof BaseMdiEntry entry) { //TODO: Internal usage
            try { item.put("image", icon(entry.getImageLeft(null))); } //TODO: Internal usage
            catch (RuntimeException | LinkageError ignored) {}
            finally { entry.releaseImageLeft(null); } //TODO: Internal usage
        }
        if ("Library".equals(key) && !item.view.containsKey("tip"))
            item.put("tip", f.tr("Simple view / all torrents", "简单列表 / 全部任务"));
        if (host.getMDI() instanceof BaseMDI) //TODO: Internal usage
            item.action("menu", f.tr("Host menu", "宿主菜单"), "menu");
        for (var image : host.getVitalityImages()) { //TODO: Internal usage
            if (!(image instanceof MdiEntryVitalityImageSWT extra) || !extra.isVisible()) continue; //TODO: Internal usage
            String id = Objects.toString(extra.getImageID(), ""); //TODO: Internal usage
            String label = extra.getToolTip(); //TODO: Internal usage
            String kind = switch (id) {
                case "image.sidebar.subs.add" -> "add";
                case "image.sidebar.turnon" -> "enable";
                default -> "extra";
            };
            if (label == null || label.isBlank()) label = switch (kind) {
                case "add" -> f.tr("Add", "添加");
                case "enable" -> f.tr("Turn On", "启用");
                default -> id;
            };
            String source = icon(extra.getImage()); //TODO: Internal usage
            if (extra.hasListeners()) { //TODO: Internal usage
                item.action("extra", extra, label, kind, source == null ? Map.of() : Map.of("image", source));
            } else if (source != null) {
                item.put("indicator", source).put("indicatorTip", label);
            }
        }
        if (host.isCloseable()) //TODO: Internal usage
            item.action("close", host, f.tr("Close view", "关闭视图"), "close",
                    Map.of("confirm", f.tr("Close this view in BiglyBT?", "关闭 BiglyBT 中的这个视图？")));
    }

    private static String title(ViewTitleInfo provider, int property) { //TODO: Internal usage
        try {
            Object value = provider.getTitleInfoProperty(property); //TODO: Internal usage
            return value == null ? null : value.toString();
        } catch (LinkageError | RuntimeException e) { return null; }
    }

    /** Only a provider's original icon. Never paint or crop a control to create navigation. */
    static String icon(Image image) {
        if (image == null || image.isDisposed()) return null;
        if (icons.containsKey(image)) return icons.get(image);
        try {
            var rect = image.getBounds();
            if (rect.width < 2 || rect.height < 2 || rect.width > 128 || rect.height > 128) return null;
            ImageLoader loader = new ImageLoader();
            loader.data = new ImageData[]{image.getImageData()};
            var bytes = new ByteArrayOutputStream();
            loader.save(bytes, SWT.IMAGE_PNG);
            if (bytes.size() > 32768) return null;
            String source = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray());
            if (icons.size() >= 512) icons.clear();
            icons.put(image, source);
            return source;
        } catch (RuntimeException e) { return null; }
    }

    static MdiEntry entry(Item item) { //TODO: Internal usage
        var functions = UIFunctionsManagerSWT.getUIFunctionsSWT(); //TODO: Internal usage
        if (functions == null || !(item.owner.get() instanceof MdiEntry host) || host.isEntryDisposed()) throw stale(); //TODO: Internal usage
        var mdi = functions.getMDISWT(); //TODO: Internal usage
        if (mdi == null || mdi != host.getMDI() || mdi.getEntry(host.getViewID()) != host) throw stale(); //TODO: Internal usage
        return host;
    }

    static Control control(Item item) {
        if (!(item.owner.get() instanceof Control control) || control.isDisposed() || !control.getVisible()) throw stale();
        var functions = UIFunctionsManagerSWT.getUIFunctionsSWT(); //TODO: Internal usage
        if (functions == null || !HostNavigationStatus.contains(functions.getMainStatusBar(), control)) throw stale(); //TODO: Internal usage
        return control;
    }

    static Reply invoke(Context c, long version, UIInstance ui, Session session, Item item, Command cmd, Request r) {
        Display display = display(ui);
        return SwtThread.call(display, () -> {
            c.desktop.requireForwarding(version);
            boolean current = cmd.op.equals("menu") && (!r.get("popup").isEmpty() || !r.get("choice").isEmpty());
            if (r.bool("dismiss", false) && (!current || r.get("popup").isEmpty())) throw stale();
            if (current && r.get("choice").isEmpty()) {
                // Polling an open menu must not renew the controller's idle lease.
                if (!c.desktop.canControl(r.session)) throw new ApiError(403, "Desktop control required");
            } else c.desktop.require(r.session, 3, true);
            if (cmd.op.equals("restore")) {
                String key = item.key.substring("restore/".length());
                var host = UIFunctionsManagerSWT.getUIFunctionsSWT(); //TODO: Internal usage
                if (host == null) throw stale();
                var mdi = host.getMDISWT(); //TODO: Internal usage
                if (mdi == null || item.owner.get() != mdi || !closed.getOrDefault(mdi, Map.of()).containsKey(key)
                        || mdi.getEntry(key) != null || !mdi.loadEntryByID(key, false)) throw stale(); //TODO: Internal usage
                closed.get(mdi).remove(key);
                return Reply.json(Map.of("ok", true));
            }
            if (item.key.startsWith("mdi/")) {
                var entry = entry(item); //TODO: Internal usage
                var mdi = entry.getMDI(); //TODO: Internal usage
                switch (cmd.op) {
                    case "close" -> {
                        String key = entry.getViewID(); //TODO: Internal usage
                        if (!entry.isCloseable() || mdi.closeEntry(entry, true) == null) throw stale(); //TODO: Internal usage
                        if (restorable.contains(key)) closed.computeIfAbsent(mdi, k -> new LinkedHashMap<>())
                                .put(key, (String)item.view.get("label"));
                    }
                    case "extra" -> {
                        if (!(cmd.target.get() instanceof MdiEntryVitalityImageSWT image) || !image.hasListeners() //TODO: Internal usage
                                || !image.isVisible() || !entry.getVitalityImages().contains(image)) throw stale(); //TODO: Internal usage
                        image.triggerClickedListeners(0, 0); //TODO: Internal usage
                    }
                    case "menu" -> {
                        if (!(mdi instanceof BaseMDI base)) throw stale(); //TODO: Internal usage
                        if (current) return existing(session, item, null, r);
                        var functions = UIFunctionsManagerSWT.getUIFunctionsSWT(); //TODO: Internal usage
                        Menu menu = new Menu(functions.getMainShell(), SWT.POP_UP); //TODO: Internal usage
                        try {
                            base.fillMenu(menu, entry, "sidebar"); //TODO: Internal usage
                            return popup(session, item, menu, true);
                        } catch (RuntimeException | LinkageError e) {
                            if (!menu.isDisposed()) menu.dispose();
                            throw e;
                        }
                    }
                    default -> throw stale();
                }
            } else {
                Control target = control(item);
                if (cmd.op.equals("menu")) {
                    Menu menu = target.getMenu();
                    if (!target.isEnabled() || menu == null || menu.isDisposed() || menu != cmd.target.get()) throw stale();
                    if (current) return existing(session, item, menu, r);
                    return popup(session, item, menu, false);
                }
                if (new SwtTargetsWindows(display).blocked(target))
                    throw new ApiError(409, "A modal dialog is blocking the status bar");
                if (!r.get("notification").isEmpty()) {
                    if (!"statusWarnings".equals(item.key) || !"up".equals(cmd.op) || !target.isEnabled() //TODO: Internal usage
                            || cmd.target.get() != target) throw stale();
                    return HostNavigationStatus.notification(session, r);
                }
                HostNavigationStatus.activate(target, cmd, "statusWarnings".equals(item.key), c); //TODO: Internal usage
                return Reply.json(Map.of("ok", true, "desktop", true));
            }
            return Reply.json(Map.of("ok", true));
        });
    }

    private record Popup(String id, SwtMenu actions, Menu menu, boolean owned) {
        void clear() {
            try { actions.clear(); }
            finally { if (owned && !menu.isDisposed()) menu.dispose(); }
        }
    }

    private static Reply popup(Session session, Item item, Menu menu, boolean owned) {
        var old = popups.remove(session);
        if (old != null) old.clear();
        var popup = new Popup(item.id, new SwtMenu(), menu, owned);
        List<Map<String,Object>> items = popup.actions.snapshot(menu);
        popups.put(session, popup);
        menu.getDisplay().timerExec(45000, () -> {
            if (popups.remove(session, popup)) popup.clear();
        });
        return Reply.json(Map.of("ok", true, "menu", items, "popup", popup.actions.token(), "version", 0));
    }

    private static Reply existing(Session session, Item item, Menu attached, Request request) {
        var popup = popups.get(session);
        String token = request.get("popup");
        if (popup == null || !popup.id.equals(item.id) || popup.menu.isDisposed()
                || (!popup.owned && popup.menu != attached)
                || (!token.isEmpty() && !token.equals(popup.actions.token()))) throw stale();
        boolean dismiss = request.bool("dismiss", false);
        if (!dismiss && request.get("choice").isEmpty()) {
            return Reply.json(popup.actions.changes(request));
        }
        popups.remove(session);
        try {
            if (!dismiss) popup.actions.select(request.require("choice"));
        } finally { popup.clear(); }
        return Reply.json(Map.of("ok", true, "desktop", !dismiss && "status".equals(item.view.get("zone"))));
    }

    static void close() {
        Display d = lastDisplay;
        if (d != null && !d.isDisposed()) d.asyncExec(() -> {
            popups.values().forEach(Popup::clear);
            popups.clear();
            icons.clear();
            closed.clear();
        });
    }
}
