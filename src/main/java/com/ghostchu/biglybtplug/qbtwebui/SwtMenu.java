package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.ui.swt.views.table.painted.TableViewPainted; //TODO: Internal usage
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import java.util.*;
import java.util.function.BooleanSupplier;

final class SwtMenu {
    private final Map<String,MenuItem> items = new HashMap<>();
    private final Map<MenuItem,String> keys = new IdentityHashMap<>();
    private final List<Menu> opened = new ArrayList<>();
    private String token;
    private Menu root;
    private List<Map<String,Object>> previous;
    private int version;
    private BooleanSupplier validSelection;

    static String label(MenuItem item) {
        String text = item.getText();
        int tab = text.indexOf('\t');
        String name = tab < 0 ? text : text.substring(0,tab);
        name = name.replace("&&","\0").replace("&","").replace('\0','&');
        // BiglyBT normally appends localized shortcuts after a tab. Some
        // plugins only set the native accelerator, notably on Cocoa.
        if (tab >= 0) return name + text.substring(tab);
        String shortcut = shortcut(item.getAccelerator());
        return shortcut == null ? name : name + "\t" + shortcut;
    }

    private static String shortcut(int accelerator) {
        if (accelerator == 0) return null;
        int key = accelerator & SWT.KEY_MASK;
        String name = switch (key) {
            case SWT.INSERT -> "Ins";
            case SWT.BS -> "Backspace";
            case SWT.DEL -> "Del";
            case SWT.ESC -> "Esc";
            case SWT.SPACE -> "Space";
            case SWT.CR, SWT.KEYPAD_CR -> "Enter";
            case SWT.TAB -> "Tab";
            case SWT.PAGE_UP -> "PgUp";
            case SWT.PAGE_DOWN -> "PgDn";
            case SWT.ARROW_UP -> "Up";
            case SWT.ARROW_DOWN -> "Down";
            case SWT.ARROW_LEFT -> "Left";
            case SWT.ARROW_RIGHT -> "Right";
            case SWT.HOME -> "Home";
            case SWT.END -> "End";
            default -> key >= SWT.F1 && key <= SWT.F20 ? "F" + (key - SWT.F1 + 1)
                    : key >= 33 && key < 127 ? String.valueOf(Character.toUpperCase((char)key)) : null;
        };
        if (name == null) return null;
        var parts = new StringJoiner("+");
        if ((accelerator & SWT.CTRL) != 0) parts.add("Ctrl");
        if ((accelerator & SWT.ALT) != 0) parts.add("Alt");
        if ((accelerator & SWT.SHIFT) != 0) parts.add("Shift");
        if ((accelerator & SWT.COMMAND) != 0) parts.add("Cmd");
        return parts.add(name).toString();
    }

    // The library replaces its popup with a Show listener that opens a separate
    // native shell. MenuDetect still populated the original painted-table popup
    // with this row and column. Use that same menu without showing either locally.
    List<Map<String,Object>> snapshot(Control source, Menu attached) {
        if (!(source instanceof Canvas) || !(attached.getData("MenuSource") instanceof Number)) //TODO: Internal usage
            return snapshot(attached);
        clear();
        try {
            for (var parent = source.getParent(); parent != null; parent = parent.getParent()) {
                if (!(parent.getData("ObfuscateImage") instanceof TableViewPainted table) //TODO: Internal usage
                        || table.getComposite() != source) continue; //TODO: Internal usage
                // MyTorrentsView.oldMenu is the original TableViewPainted.menu.
                var field = TableViewPainted.class.getDeclaredField("menu"); //TODO: Internal usage
                if (!field.trySetAccessible() || !(field.get(table) instanceof Menu original) //TODO: Internal usage
                        || original == attached || original.isDisposed() || original.getVisible()
                        || original.getShell() != source.getShell()
                        || original.getData("table-view") != table) break; //TODO: Internal usage
                var selection = table.getSelectedRows(); //TODO: Internal usage
                var rows = snapshot(original);
                validSelection = () -> !source.isDisposed() && source.isEnabled() && !attached.isDisposed()
                        && source.getMenu() == attached && !original.isDisposed() && !original.getVisible()
                        && !table.isDisposed() && Arrays.equals(selection, table.getSelectedRows()); //TODO: Internal usage
                return rows;
            }
        } catch (ReflectiveOperationException | LinkageError | SecurityException ignored) {
            // Never invoke the host's fancy-menu launcher as a fallback.
        }
        throw new ApiError(409,"Torrent table menu unavailable");
    }

    List<Map<String,Object>> snapshot(Menu menu) {
        clear();
        root = menu;
        token = UUID.randomUUID().toString();
        try {
            return previous = read(menu,0,new HashSet<>());
        } catch (RuntimeException e) {
            clear();
            throw e;
        }
    }

    String token() { return token; }

    List<Map<String,Object>> update(String token) {
        if (this.token == null || !this.token.equals(token) || root == null || root.isDisposed()
                || (validSelection != null && !validSelection.getAsBoolean()))
            throw new ApiError(409,"Menu has changed");
        items.clear();
        keys.keySet().removeIf(MenuItem::isDisposed);
        var current = read(root,0,new HashSet<>());
        if (!current.equals(previous)) {
            version++;
            previous = current;
        }
        return current;
    }

    Object changes(Request r) {
        var current = update(r.require("popup"));
        return r.integer("version",-1) == version ? Map.of("version",version)
                : Map.of("version",version,"menu",current);
    }

    static Map<String,Object> describe(MenuItem item) {
        var row = new LinkedHashMap<String,Object>();
        String label = label(item);
        row.put("label",label);
        int tab = label.indexOf('\t');
        if (tab >= 0 && tab + 1 < label.length()) row.put("shortcut",label.substring(tab+1));
        String image = HostNavigationSwt.icon(item.getImage());
        if (image != null) row.put("image",image);
        String tip = item.getToolTipText();
        if (tip != null && !tip.isBlank()) row.put("tip",tip);
        int style = item.getStyle();
        if ((style & (SWT.CHECK | SWT.RADIO)) != 0) {
            row.put("type",(style & SWT.CHECK) != 0 ? "check" : "radio");
            row.put("checked",item.getSelection());
        } else row.put("type",(style & SWT.CASCADE) != 0 ? "submenu" : "action");
        row.put("enabled",item.isEnabled());
        return row;
    }

    private List<Map<String,Object>> read(Menu menu, int depth, Set<Menu> visited) {
        var rows = new ArrayList<Map<String,Object>>();
        if (menu == null || menu.isDisposed() || depth > 6 || !visited.add(menu) || visited.size() > 96)
            return rows;
        // Populate each dynamic branch once per open. Replaying Show on a
        // timer would destroy live items and could retrigger plugin actions.
        if (!opened.contains(menu)) {
            opened.add(menu);
            menu.notifyListeners(SWT.Show,new Event());
        }
        if (menu.isDisposed()) return rows;
        for (MenuItem item : menu.getItems()) {
            if (rows.size() >= 256 || items.size() >= 512) break;
            if (item.isDisposed()) continue;
            int style = item.getStyle();
            if ((style & SWT.SEPARATOR) != 0) {
                rows.add(Map.of("separator",true));
                continue;
            }
            var row = describe(item);
            boolean enabled = item.isEnabled();
            String key = keys.computeIfAbsent(item, ignored -> UUID.randomUUID().toString());
            row.put("key",key);
            if ((style & SWT.CASCADE) != 0) {
                var children = enabled ? read(item.getMenu(),depth+1,visited) : List.of();
                row.put("items",children);
                enabled &= !children.isEmpty();
            } else if (enabled) {
                items.put(key,item);
                row.put("id",key);
            }
            row.put("enabled",enabled);
            rows.add(row);
        }
        return rows;
    }

    private boolean selectable(MenuItem item) {
        while (item != null && !item.isDisposed() && item.isEnabled()) {
            Menu parent = item.getParent();
            if (parent == root) return true;
            item = parent.getParentItem();
            if (item == null || item.isDisposed() || item.getMenu() != parent) return false;
        }
        return false;
    }

    MenuItem choice(String id) {
        MenuItem item = items.get(id);
        if (!selectable(item) || (validSelection != null && !validSelection.getAsBoolean()))
            throw new ApiError(409,"Menu has changed");
        return item;
    }

    static void activate(MenuItem item) {
        if ((item.getStyle() & SWT.CHECK) != 0) item.setSelection(!item.getSelection());
        if ((item.getStyle() & SWT.RADIO) != 0) {
            Menu menu = item.getParent();
            if ((menu.getStyle() & SWT.NO_RADIO_GROUP) != 0) {
                item.setSelection(!item.getSelection());
                item.notifyListeners(SWT.Selection,new Event());
                return;
            }
            int i = menu.indexOf(item);
            for (int step : new int[]{-1,1}) {
                for (int j=i+step; j>=0 && j<menu.getItemCount(); j+=step) {
                    MenuItem other = menu.getItem(j);
                    if ((other.getStyle() & SWT.RADIO) == 0) break;
                    if (other.getSelection()) {
                        other.setSelection(false);
                        other.notifyListeners(SWT.Selection,new Event());
                    }
                }
            }
            item.setSelection(true);
        }
        item.notifyListeners(SWT.Selection,new Event());
    }

    void select(String id) {
        try {
            activate(choice(id));
        } finally {
            clear();
        }
    }

    void clear() {
        validSelection = null;
        root = null;
        token = null;
        version = 0;
        previous = null;
        keys.clear();
        items.clear();
        for (int i=opened.size()-1; i>=0; i--) {
            Menu menu = opened.get(i);
            if (!menu.isDisposed()) menu.notifyListeners(SWT.Hide,new Event());
        }
        opened.clear();
    }
}
