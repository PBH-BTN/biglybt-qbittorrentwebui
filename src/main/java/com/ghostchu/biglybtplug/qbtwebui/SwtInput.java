package com.ghostchu.biglybtplug.qbtwebui;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.*;
import java.util.List;
import java.util.*;

/** Logical focus and pointer capture for one view. Never posts to the OS event queue. */
final class SwtInput {
    private final SwtMenu menu = new SwtMenu();
    private final Map<Integer,Event> keys = new HashMap<>();
    private Control focus, capture, hover;
    private SwtLinks.Hit pressedLink;
    private int pressed;
    private long menuTime;

    private static boolean live(Control c) { return c != null && !c.isDisposed() && c.isEnabled(); }

    private static void emit(Control c,int type,Event e) {
        if (c != null && !c.isDisposed()) c.notifyListeners(type,e);
    }

    void resetButtons() {
        if (live(capture) && pressed != 0 && pressedLink == null
                && SwtLinks.hit(capture,new Point(-1,-1)) == null) {
            Event up = new Event();
            up.button = pressed;
            up.x = up.y = -1;
            up.doit = false;
            emit(capture,SWT.MouseUp,up);
        }
        capture = null;
        pressedLink = null;
        pressed = 0;
        if (live(focus)) for (Event key : keys.values()) emit(focus,SWT.KeyUp,key);
        keys.clear();
    }

    void blur() {
        resetButtons();
        emit(focus,SWT.FocusOut,new Event());
        emit(hover,SWT.MouseExit,new Event());
        hover = focus = null;
    }

    void clear() { blur(); menu.clear(); }

    private void focus(Control next) {
        if (next == focus) return;
        emit(focus,SWT.FocusOut,new Event());
        focus = next;
        emit(focus,SWT.FocusIn,new Event());
    }

    private static int modifiers(Request r) {
        int flags = (r.bool("ctrl",false) ? SWT.CTRL : 0) | (r.bool("shift",false) ? SWT.SHIFT : 0)
                | (r.bool("meta",false) ? SWT.COMMAND : 0) | (r.bool("alt",false) ? SWT.ALT : 0);
        int buttons = r.integer("buttons",0);
        return flags | ((buttons&1)!=0 ? SWT.BUTTON1 : 0) | ((buttons&2)!=0 ? SWT.BUTTON3 : 0)
                | ((buttons&4)!=0 ? SWT.BUTTON2 : 0);
    }

    private static Control hit(Control root,Point point) {
        if (root instanceof Composite composite && !(root instanceof Table || root instanceof Tree
                || root instanceof StyledText || root instanceof Combo || root instanceof Spinner)) {
            for (Control child : composite.getChildren()) {
                if (!child.getVisible() || !child.getBounds().contains(point)) continue;
                return hit(child,root.getDisplay().map(root,child,point));
            }
        }
        return root;
    }

    Object send(Control root,Request r) {
        String type = r.require("type");
        if (type.equals("menu")) {
            if (System.currentTimeMillis()-menuTime > 30000) throw new ApiError(409,"Menu expired");
            menu.select(r.require("item"));
            return Map.of();
        }
        if (type.equals("focus")) {
            if (!live(focus)) focus(root);
            return Map.of();
        }
        if (!live(focus)) throw new ApiError(409,"Control lost focus");
        if (type.equals("text") || type.equals("keydown") || type.equals("keyup")) {
            keyboard(root,r,type);
            return Map.of();
        }
        Point p = new Point(r.integer("x",-1),r.integer("y",-1));
        Point size = SwtFrame.size(root);
        if (p.x < 0 || p.y < 0 || p.x >= size.x || p.y >= size.y) throw new ApiError(400,"Invalid coordinates");
        Control under = hit(root,p);
        Control widget = live(capture) && ("move".equals(type) || "up".equals(type)) ? capture : under;
        if (!live(widget) || SwtFrame.sensitive(widget)) throw new ApiError(403,"Control unavailable");
        Point local = root.getDisplay().map(root,widget,p);
        Event e = new Event();
        e.x = local.x;
        e.y = local.y;
        e.stateMask = modifiers(r);
        e.button = switch (r.integer("button",-1)) { case 0 -> 1; case 1 -> 2; case 2 -> 3; default -> 0; };
        e.count = 1;
        switch (type) {
            case "down" -> {
                menu.clear();
                focus(widget);
                capture = widget;
                pressed = e.button;
                pressedLink = SwtLinks.hit(widget,local);
                if (pressedLink != null) return Map.of();
                emit(widget,SWT.MouseDown,e);
                if (live(widget) && e.doit && (e.button == 1 || e.button == 3))
                    selectAt(widget,local,e);
            }
            case "move" -> {
                if (hover != widget) {
                    emit(hover,SWT.MouseExit,new Event());
                    hover = widget;
                    emit(widget,SWT.MouseEnter,e);
                }
                emit(widget,SWT.MouseMove,e);
                if (capture == null) emit(widget,SWT.MouseHover,e);
            }
            case "up" -> {
                boolean activate = widget == capture && under == widget && pressed == 1 && e.button == 1;
                var from = pressedLink;
                pressedLink = null;
                pressed = 0;
                capture = null;
                var to = SwtLinks.hit(widget,local);
                // The original listener would launch a browser on the host,
                // even for a synthetic release during capture cancellation.
                if (from != null || to != null) {
                    if (activate && to != null && to.url() != null && to.equals(from))
                        return Map.of("url",to.url());
                    return Map.of();
                }
                emit(widget,SWT.MouseUp,e);
                if (activate && live(widget) && e.doit && widget instanceof Button b) click(b);
            }
            case "double" -> {
                if (SwtLinks.hit(widget,local) != null) return Map.of();
                e.count = 2;
                emit(widget,SWT.MouseDoubleClick,e);
                if (e.doit && live(widget) && (widget instanceof Table || widget instanceof Tree
                        || widget instanceof org.eclipse.swt.widgets.List)) {
                    e.item = widget instanceof Table t ? t.getItem(local) : widget instanceof Tree tree ? tree.getItem(local) : null;
                    emit(widget,SWT.DefaultSelection,e);
                }
            }
            case "wheel" -> wheel(widget,r,e);
            case "context" -> {
                Point screen = widget.toDisplay(local);
                e.x = screen.x;
                e.y = screen.y;
                // A painted table uses the physical pointer for MENU_MOUSE. Use
                // its focused row, selected by the preceding remote MouseDown.
                e.detail = widget instanceof Canvas ? SWT.MENU_KEYBOARD : SWT.MENU_MOUSE;
                emit(widget,SWT.MenuDetect,e);
                if (e.doit && live(widget)) {
                    for (Control parent = widget; parent != null; parent=parent.getParent()) {
                        Menu current = parent.getMenu();
                        if (current != null && !current.isDisposed()) {
                            var entries = menu.snapshot(parent,current);
                            menuTime = System.currentTimeMillis();
                            return Map.of("menu",entries,"popup",menu.token());
                        }
                        if (parent == root) break;
                    }
                }
            }
            default -> throw new ApiError(400,"Unknown input type");
        }
        return Map.of();
    }

    Object updateMenu(Request r) {
        if (System.currentTimeMillis()-menuTime > 30000) throw new ApiError(409,"Menu expired");
        return menu.changes(r);
    }

    private static void click(Button button) {
        int style = button.getStyle();
        if ((style & (SWT.CHECK | SWT.TOGGLE)) != 0) button.setSelection(!button.getSelection());
        if ((style & SWT.RADIO) != 0) {
            if ((button.getParent().getStyle() & SWT.NO_RADIO_GROUP) == 0)
                for (Control child : button.getParent().getChildren())
                    if (child != button && child instanceof Button other && (other.getStyle() & SWT.RADIO) != 0
                            && other.getSelection()) {
                        other.setSelection(false);
                        emit(other,SWT.Selection,new Event());
                    }
            button.setSelection(true);
        }
        emit(button,SWT.Selection,new Event());
    }

    private static void selectAt(Control widget,Point p,Event source) {
        Event selected = new Event();
        selected.stateMask = source.stateMask;
        selected.x = p.x;
        selected.y = p.y;
        boolean ctrl = (source.stateMask & SWT.MOD1) != 0;
        if (widget instanceof Table table) {
            TableItem item = table.getItem(p);
            if (item == null) return;
            int i = table.indexOf(item);
            if (source.button == 3 && table.isSelected(i)) return;
            if (ctrl && table.isSelected(i)) table.deselect(i);
            else if (ctrl) table.select(i);
            else if ((source.stateMask & SWT.SHIFT) != 0 && table.getSelectionIndex() >= 0)
                table.setSelection(Math.min(i,table.getSelectionIndex()),Math.max(i,table.getSelectionIndex()));
            else table.setSelection(i);
            selected.item = item;
        } else if (widget instanceof Tree tree) {
            TreeItem item = tree.getItem(p);
            if (item == null) return;
            tree.setSelection(item);
            selected.item = item;
        } else if (widget instanceof TabFolder folder) {
            TabItem item = folder.getItem(p);
            if (item == null) return;
            folder.setSelection(item);
            selected.item = item;
        } else if (widget instanceof CTabFolder folder) {
            var item = folder.getItem(p);
            if (item == null || folder.getSelection() == item) return;
            folder.setSelection(item);
            selected.item = item;
        } else if (widget instanceof org.eclipse.swt.widgets.List list) {
            int i = list.getTopIndex() + p.y/Math.max(1,list.getItemHeight());
            if (i >= list.getItemCount()) return;
            list.setSelection(i);
        } else if (widget instanceof StyledText text) {
            int offset = text.getOffsetAtPoint(p);
            if (offset >= 0) text.setSelection(offset);
            return;
        } else return;
        emit(widget,SWT.Selection,selected);
    }

    private static void wheel(Control widget,Request r,Event e) {
        int dx = r.integer("deltaX",0), dy = r.integer("deltaY",0);
        boolean horizontal = Math.abs(dx) > Math.abs(dy);
        int pixels = horizontal ? dx : dy;
        if (pixels == 0) return;
        e.detail = SWT.SCROLL_LINE;
        e.count = -Integer.signum(pixels) * Math.max(1,Math.min(30,Math.abs(pixels)/36));
        int event = horizontal ? SWT.MouseHorizontalWheel : SWT.MouseVerticalWheel;
        boolean handled = widget.isListening(event);
        emit(widget,event,e);
        if (!e.doit || handled || !live(widget)) return;
        if (!horizontal && widget instanceof Table table) table.setTopIndex(Math.max(0,table.getTopIndex()-e.count));
        else if (!horizontal && widget instanceof StyledText text) text.setTopIndex(Math.max(0,text.getTopIndex()-e.count));
        else if (!horizontal && widget instanceof org.eclipse.swt.widgets.List list)
            list.setTopIndex(Math.max(0,list.getTopIndex()-e.count));
        else if (widget instanceof Scrollable scroller) {
            ScrollBar bar = horizontal ? scroller.getHorizontalBar() : scroller.getVerticalBar();
            if (bar != null && bar.isEnabled()) {
                bar.setSelection(bar.getSelection() - e.count * bar.getIncrement());
                bar.notifyListeners(SWT.Selection,new Event());
            }
        }
    }

    private static int code(String key) {
        if (key.length() == 1) return Character.toLowerCase(key.charAt(0));
        if (key.matches("F([1-9]|1[0-9]|20)")) return SWT.F1 + Integer.parseInt(key.substring(1))-1;
        return switch (key) {
            case "Enter" -> SWT.CR;
            case "Escape" -> SWT.ESC;
            case "Tab" -> SWT.TAB;
            case "Backspace" -> SWT.BS;
            case "Delete" -> SWT.DEL;
            case "Insert" -> SWT.INSERT;
            case "ArrowLeft" -> SWT.ARROW_LEFT;
            case "ArrowRight" -> SWT.ARROW_RIGHT;
            case "ArrowUp" -> SWT.ARROW_UP;
            case "ArrowDown" -> SWT.ARROW_DOWN;
            case "PageUp" -> SWT.PAGE_UP;
            case "PageDown" -> SWT.PAGE_DOWN;
            case "Home" -> SWT.HOME;
            case "End" -> SWT.END;
            case "Control" -> SWT.CTRL;
            case "Shift" -> SWT.SHIFT;
            case "Alt" -> SWT.ALT;
            case "Meta" -> SWT.COMMAND;
            default -> 0;
        };
    }

    private void keyboard(Control root,Request r,String type) {
        if (SwtFrame.sensitive(focus)) throw new ApiError(403,"Protected input");
        if (type.equals("text")) {
            String value = r.require("text");
            if (value.isEmpty() || value.length() > 4096 || value.indexOf('\0') >= 0)
                throw new ApiError(400,"Invalid text");
            if (focus instanceof Text || focus instanceof StyledText || focus instanceof Combo)
                replace(value,0);
            else for (char ch : value.toCharArray()) {
                Event e = new Event();
                e.keyCode = Character.toLowerCase(ch);
                e.character = ch;
                emit(focus,SWT.KeyDown,e);
                if (ch == ' ' && e.doit && focus instanceof Button b && live(b)) click(b);
                emit(focus,SWT.KeyUp,e);
            }
            return;
        }
        Event e = new Event();
        e.keyCode = code(r.require("key"));
        if (e.keyCode == 0) return;
        e.character = e.keyCode < 128 ? (char)e.keyCode : 0;
        e.stateMask = modifiers(r);
        if (type.equals("keyup")) {
            keys.remove(e.keyCode);
            emit(focus,SWT.KeyUp,e);
            return;
        }
        keys.put(e.keyCode,e);
        // Local clipboard is not part of a remote keyboard session.
        if ((e.stateMask & (SWT.CTRL | SWT.COMMAND)) != 0 && "xcv".indexOf(e.keyCode) >= 0) return;
        emit(focus,SWT.KeyDown,e);
        if (!live(focus) || !e.doit) return;
        if (e.keyCode == SWT.TAB) {
            var order = new ArrayList<Control>();
            collect(root,order);
            if (!order.isEmpty()) {
                int step = (e.stateMask & SWT.SHIFT) != 0 ? -1 : 1;
                focus(order.get(Math.floorMod(order.indexOf(focus)+step,order.size())));
            }
        } else if (e.keyCode == SWT.CR) {
            if (focus instanceof Button b) click(b);
            else if (focus instanceof Text && (focus.getStyle() & SWT.MULTI) != 0) replace("\n",0);
            else emit(focus,SWT.DefaultSelection,new Event());
        } else if ((e.stateMask & (SWT.CTRL | SWT.COMMAND)) != 0 && e.keyCode == 'a') {
            if (focus instanceof Text t) t.selectAll();
            if (focus instanceof StyledText t) t.selectAll();
            if (focus instanceof Table t) t.selectAll();
        } else if (e.keyCode == SWT.BS || e.keyCode == SWT.DEL) replace("",e.keyCode);
        else if (focus instanceof Text t) {
            int pos = t.getCaretPosition();
            switch (e.keyCode) {
                case SWT.ARROW_LEFT -> t.setSelection(Math.max(0,pos-1));
                case SWT.ARROW_RIGHT -> t.setSelection(Math.min(t.getCharCount(),pos+1));
                case SWT.HOME -> t.setSelection(0);
                case SWT.END -> t.setSelection(t.getCharCount());
            }
        } else if (focus instanceof Table table && (e.keyCode == SWT.ARROW_UP || e.keyCode == SWT.ARROW_DOWN)) {
            int pos = table.getSelectionIndex() + (e.keyCode == SWT.ARROW_UP ? -1 : 1);
            if (pos >= 0 && pos < table.getItemCount()) {
                table.setSelection(pos);
                table.showSelection();
                Event event = new Event();
                event.item = table.getItem(pos);
                emit(table,SWT.Selection,event);
            }
        }
    }

    private void replace(String value,int deletion) {
        if (focus instanceof Text t && t.getEditable()) {
            Point p = t.getSelection();
            selection(t.getText(),p,deletion);
            t.setSelection(p);
            t.insert(value);
        } else if (focus instanceof StyledText t && t.getEditable()) {
            Point p = t.getSelection();
            selection(t.getText(),p,deletion);
            t.replaceTextRange(p.x,p.y-p.x,value);
            t.setSelection(p.x+value.length());
        } else if (focus instanceof Combo box && (box.getStyle() & SWT.READ_ONLY) == 0) {
            Point p = box.getSelection();
            String old = box.getText();
            selection(old,p,deletion);
            box.setText(old.substring(0,p.x)+value+old.substring(p.y));
            box.setSelection(new Point(p.x+value.length(),p.x+value.length()));
        }
    }

    private static void selection(String text,Point p,int deletion) {
        if (p.x != p.y) return;
        if (deletion == SWT.BS && p.x > 0) p.x = text.offsetByCodePoints(p.x,-1);
        if (deletion == SWT.DEL && p.y < text.length()) p.y = text.offsetByCodePoints(p.y,1);
    }

    private static void collect(Control c,List<Control> controls) {
        if (!live(c) || !c.getVisible() || SwtFrame.sensitive(c)) return;
        if (c instanceof Composite group && !(c instanceof Table || c instanceof Tree || c instanceof Combo
                || c instanceof StyledText || c instanceof Spinner)) {
            for (Control child : group.getTabList()) collect(child,controls);
        } else if (!(c instanceof Label) && (c.getStyle() & SWT.NO_FOCUS) == 0) controls.add(c);
    }
}
