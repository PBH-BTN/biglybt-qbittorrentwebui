package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.disk.DiskManagerFileInfo;
import com.biglybt.pif.download.Download;
import com.biglybt.pif.peers.Peer;
import com.biglybt.pif.ui.UIInstance;
import com.biglybt.pif.ui.menus.MenuItem;
import com.biglybt.pif.ui.menus.MenuManager;
import com.biglybt.pif.ui.tables.*;
import com.biglybt.pifimpl.local.ui.menus.MenuItemImpl; //TODO: Internal usage
import com.biglybt.pifimpl.local.ui.tables.TableContextMenuItemImpl; //TODO: Internal usage
import com.biglybt.ui.common.table.TableView; //TODO: Internal usage
import com.biglybt.ui.common.table.impl.TableContextMenuManager; //TODO: Internal usage
import com.biglybt.ui.common.util.MenuItemManager; //TODO: Internal usage

import java.util.*;

import static com.ghostchu.biglybtplug.qbtwebui.HostMenuItem.*;

/**
 * PIF exposes registration but no enumeration, fill or dispatch API. Keep the
 * host-specific part here. SWT-bound main menus run on their owning Display.
 */
final class HostMenuPlugins {
    private final Context c;
    private final boolean chinese;
    private final int userMode;
    private final Set<MenuItem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<HostMenuItem> groups = new ArrayList<>();
    private final MenuItem requestedRoot;
    private final Desktop.MenuAccess access;
    private final String blocked;
    private int budget = 384;
    private boolean offeredSettings;

    HostMenuPlugins(Context c, boolean chinese, MenuItem requestedRoot, Desktop.MenuAccess access) {
        this.c = c;
        this.chinese = chinese;
        this.requestedRoot = requestedRoot;
        this.access = access;
        blocked = access == null || access.ui() == null ? null
                : access.busy() ? t("Another session has control", "其他会话正在控制")
                : HostMenuSwt.blocked() ? t("Close the blocking dialog first", "请先关闭阻塞的对话框") : null;
        userMode = c.pi.getPluginconfig().getUnsafeIntParameter("User Mode", 0); //TODO: Internal usage
    }

    private String t(String en, String zh) { return chinese ? zh : en; }

    List<HostMenuItem> items(HostMenuSelection s) {
        switch (s.scope()) {
            case "main" -> {
                general(MenuManager.MENU_MENUBAR, t("Plugins", "插件"), null);
                general(MenuManager.MENU_MENUBAR_TOOLS, t("Plugin tools", "插件工具"), null);
            }
            case "download" -> {
                Download[] downloads = s.downloads().toArray(Download[]::new);
                general(MenuManager.MENU_TORRENT_MENU, t("Torrent plugins", "种子插件"), downloads);
                general(MenuManager.MENU_DOWNLOAD_CONTEXT, t("Download plugins", "下载插件"), downloads);
                table(TableManager.TABLE_MYTORRENTS_ALL_SMALL, downloads);
                table(TableManager.TABLE_MYTORRENTS_ALL_BIG, downloads);
                if (s.downloads().stream().allMatch(d -> d.isComplete(false))) {
                    table(TableManager.TABLE_MYTORRENTS_COMPLETE, downloads);
                    table(TableManager.TABLE_MYTORRENTS_COMPLETE_BIG, downloads);
                } else if (s.downloads().stream().noneMatch(d -> d.isComplete(false))) {
                    table(TableManager.TABLE_MYTORRENTS_INCOMPLETE, downloads);
                    table(TableManager.TABLE_MYTORRENTS_INCOMPLETE_BIG, downloads);
                }
            }
            case "file" -> {
                var files = s.files().toArray(DiskManagerFileInfo[]::new);
                general(MenuManager.MENU_FILE_CONTEXT, t("File plugins", "文件插件"), files);
                table(TableManager.TABLE_TORRENT_FILES, files);
            }
            case "peer" -> {
                var peers = s.connections().toArray(Peer[]::new);
                general(null, t("Peer plugins", "用户插件"), rows(TableManager.TABLE_TORRENT_PEERS, peers));
                table(TableManager.TABLE_TORRENT_PEERS, peers);
                table(TableManager.TABLE_ALL_PEERS, peers);
            }
        }
        return groups;
    }

    private void general(String id, String label, Object[] data) {
        try {
            MenuItem[] entries = MenuItemManager.getInstance().getAllAsArray(id); //TODO: Internal usage
            collect(id, label, entries, data);
        } catch (RuntimeException | LinkageError e) { unavailable(id, label); }
    }

    private void table(String id, Object[] data) {
        String label = t("Table plugins", "表格插件") + " · " + id;
        try {
            var entries = TableContextMenuManager.getInstance().getAllAsArray(id); //TODO: Internal usage
            if (entries.length == 0) return;
            collect(id, label, entries, rows(id, data));
        } catch (RuntimeException | LinkageError e) { unavailable(id, label); }
    }

    private TableRow[] rows(String id, Object[] data) {
        var rows = new TableRow[data.length];
        for (int i = 0; i < rows.length; i++) rows[i] = new Row(data[i], id, i);
        return rows;
    }

    private void unavailable(String id, String label) {
        groups.add(group("pif/" + id, label).disable(t("Host menu registry unavailable", "宿主菜单注册表不可用")));
    }

    private void collect(String id, String label, MenuItem[] entries, Object[] data) {
        HostMenuItem group = group("pif/" + id, label);
        offeredSettings = false;
        for (MenuItem entry : entries) {
            if (budget <= 0) break;
            if (entry == null || !seen.add(entry) || requestedRoot != null && requestedRoot != entry) continue;
            var item = render(entry, entry, entries, data, 0, 0, false);
            if (item != null) group.children.add(item);
        }
        if (!group.children.isEmpty()) groups.add(group);
    }

    private static String text(MenuItem item) {
        String text = Objects.toString(item.getText(), "").replace("&&", "\u0000")
                .replace("&", "").replace('\u0000', '&').strip();
        if (text.isEmpty()) text = Objects.toString(item.getResourceKey(), "");
        return text.length() > 512 ? text.substring(0, 512) : text;
    }

    private static boolean desktop(MenuItem item) {
        String ui = item.getDisposeWithUIDetach();
        // A TableContextMenuItem may still reference a desktop table after a local popup.
        return ui != null && !ui.isEmpty() || item instanceof TableContextMenuItem table && table.getTable() != null; //TODO: Internal usage
    }

    private HostMenuItem decorate(HostMenuItem descriptor, MenuItem item, boolean swt) {
        if (swt) {
            descriptor.view.put("swt", true);
            String image = HostMenuSwt.icon(item);
            if (image != null) descriptor.view.put("image", image);
            if (blocked != null) descriptor.disable(blocked);
        }
        return descriptor;
    }

    private HostMenuItem render(MenuItem root, MenuItem item, MenuItem[] siblings, Object[] data,
                                int depth, int slot, boolean parentSwt) {
        budget--;
        try {
            if (item.getMinUserMode() > userMode) return null;
            String key = slot + "/" + item.getResourceKey();
            boolean bound = UIInstance.UIT_SWT.equals(item.getDisposeWithUIDetach());
            if (bound && c.desktop.forwardingVersion() < 0) return null;
            boolean swt = parentSwt || (bound && data == null && !(item instanceof TableContextMenuItem));
            if (swt && (access == null || access.ui() == null)) {
                if (access == null || !item.isVisible() || offeredSettings) return null;
                offeredSettings = true;
                return client("desktop", t("Desktop views · set up full control…", "桌面视图 · 设置完整窗口控制…"));
            }
            if ((desktop(item) && !(swt && bound)) || !(item instanceof MenuItemImpl impl)) { //TODO: Internal usage
                return item.isVisible() ? new HostMenuItem(key, text(item), null)
                        .disable(t("Requires a native UI context", "需要原生界面上下文")) : null;
            }
            impl.invokeMenuWillBeShownListeners(copy(data)); //TODO: Internal usage
            if (!item.isVisible() || item.getMinUserMode() > userMode ||
                    bound != UIInstance.UIT_SWT.equals(item.getDisposeWithUIDetach())) return null;
            String label = text(item);
            String disabled = t("Disabled by the host plugin", "宿主插件已禁用此操作");
            if (item.getStyle() == MenuItem.STYLE_SEPARATOR) return separator();
            if (item.getStyle() == MenuItem.STYLE_MENU) {
                HostMenuItem group = decorate(group(key, label), item, swt);
                if (!item.isEnabled()) return group.disable(disabled);
                if (swt && blocked != null) return group;
                if (depth >= 6 || budget <= 0) return group.disable(t("Menu limit reached", "超出菜单限制"));
                var builder = impl.getSubmenuBuilder(); //TODO: Internal usage
                MenuItem container = item;
                if (builder != null) {
                    // Build on a detached container so this request never clears the desktop's child list.
                    if (item instanceof TableContextMenuItem table)
                        container = new TableContextMenuItemImpl(c.pi, table.getTableID(), item.getResourceKey()); //TODO: Internal usage
                    else container = new MenuItemImpl(c.pi, item.getMenuID(), item.getResourceKey()); //TODO: Internal usage
                    container.setStyle(MenuItem.STYLE_MENU);
                    container.setData(item.getData());
                    container.setText(item.getText());
                    builder.buildSubmenu(container, copy(data));
                }
                if (!container.isVisible()) return null;
                if (!container.isEnabled()) return group.disable(disabled);
                MenuItem[] children = container.getItems();
                if (children != null) for (int i = 0; i < children.length && budget > 0; i++) {
                    if (children[i] == null) continue;
                    HostMenuItem child = render(root, children[i], children, data, depth + 1, i, swt);
                    if (child != null) group.children.add(child);
                }
                return group.when(!group.children.isEmpty(), t("No applicable commands", "没有可用的操作"));
            }
            boolean selected = Boolean.TRUE.equals(item.getData());
            int style = item.getStyle();
            String destination = swt && root == item ? HostMenuSwt.destination(root) : null;
            HostMenuItem result = new HostMenuItem(key, label, v -> {
                if (!item.isEnabled() || !item.isVisible() || (!swt && desktop(item)) || item.getStyle() != style)
                    throw new ApiError(409, "Menu state changed");
                if (destination != null) {
                    HostMenuSwt.open(destination);
                    return;
                }
                if (style == MenuItem.STYLE_CHECK || style == MenuItem.STYLE_RADIO) {
                    if (!Objects.equals(item.getData(), selected)) throw new ApiError(409, "Menu state changed");
                    if (style == MenuItem.STYLE_RADIO) clearGroup(siblings, item, swt);
                    item.setData(style == MenuItem.STYLE_RADIO || !selected);
                }
                impl.invokeListenersMulti(copy(data)); //TODO: Internal usage
            });
            result.owner = root;
            decorate(result, item, swt);
            if (style == MenuItem.STYLE_RADIO || style == MenuItem.STYLE_CHECK) {
                result.check(selected).type(style == MenuItem.STYLE_RADIO ? "radio" : "check");
                if (!(item.getData() instanceof Boolean)) return result.disable(t("Missing selection state", "缺少选择状态"));
            } else if (style != MenuItem.STYLE_PUSH) {
                return result.disable(t("Unsupported menu style", "不支持的菜单类型"));
            }
            result.when(item.isEnabled() && (swt || !desktop(item)) && !label.isBlank(), disabled);
            if (destination != null) return result;
            return result.confirm(chinese ? "调用已安装插件的「" + label + "」？该插件可能更改本机数据或打开桌面窗口。"
                            : "Run “" + label + "” in the installed plugin? It may change local data or open a desktop window.");
        } catch (RuntimeException | LinkageError e) {
            return new HostMenuItem("failed", t("Plugin command", "插件操作"), null)
                    .disable(t("The plugin could not build this menu", "插件无法生成此菜单"));
        }
    }

    private static Object[] copy(Object[] data) { return data == null ? null : data.clone(); }

    private static void clearGroup(MenuItem[] siblings, MenuItem item, boolean swt) {
        int index = Arrays.asList(siblings).indexOf(item);
        if (index < 0) return;
        for (int direction : new int[]{-1, 1}) {
            for (int i = index + direction; i >= 0 && i < siblings.length; i += direction) {
                MenuItem sibling = siblings[i];
                if (sibling == null || sibling.getStyle() != MenuItem.STYLE_RADIO ||
                        (desktop(sibling) && !(swt && UIInstance.UIT_SWT.equals(sibling.getDisposeWithUIDetach())))) break;
                sibling.setData(false);
            }
        }
    }

    /** A selected PIF data row. There is deliberately no SWT widget, view, cell or mouse. */
    private static final class Row implements TableRow {
        private final Object data;
        private final String table;
        private final int index;
        private final Map<String, Object> attributes = new HashMap<>();

        Row(Object data, String table, int index) {
            this.data = data;
            this.table = table;
            this.index = index;
        }

        @Override public Object getDataSource() { return data; }
        @Override public String getTableID() { return table; }
        @Override public TableView<?> getView() { return null; } //TODO: Internal usage
        @Override public int getIndex() { return index; }
        @Override public boolean isValid() { return true; }
        @Override public boolean isSelected() { return true; }
        @Override public TableCell getTableCell(String name) { return null; }
        @Override public TableCell getTableCell(TableColumn column) { return null; }
        @Override public void addMouseListener(TableRowMouseListener listener) {}
        @Override public void removeMouseListener(TableRowMouseListener listener) {}
        @Override public Object getData(String key) { return attributes.get(key); }
        @Override public void setData(String key, Object value) {
            if (value == null) attributes.remove(key);
            else attributes.put(key, value);
        }
    }
}
