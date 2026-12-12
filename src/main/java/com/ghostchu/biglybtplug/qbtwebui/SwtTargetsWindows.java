package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.ui.swt.UIFunctionsManagerSWT; //TODO: Internal usage
import com.biglybt.ui.swt.components.shell.ShellManager; //TODO: Internal usage
import com.biglybt.ui.swt.mdi.MdiEntrySWT; //TODO: Internal usage
import com.biglybt.ui.swt.skin.SWTSkinObject; //TODO: Internal usage
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Only handles BiglyBT-managed shells. All methods are SWT-thread confined. */
final class SwtTargetsWindows {
    static final String OFFSCREEN = "com.ghostchu.biglybtplug.qbtwebui.offscreen";
    static final String ALERT = "com.ghostchu.biglybtplug.qbtwebui.alert";
    private static final int MODAL = SWT.APPLICATION_MODAL | SWT.SYSTEM_MODAL | SWT.PRIMARY_MODAL;
    private final Display display;

    SwtTargetsWindows(Display display) {
        this.display = display;
    }

    private Shell main() {
        var ui = UIFunctionsManagerSWT.getUIFunctionsSWT(); //TODO: Internal usage
        Shell main = ui == null ? null : ui.getMainShell(); //TODO: Internal usage
        return main != null && !main.isDisposed() && main.getDisplay() == display ? main : null;
    }

    static Shell parent(Shell shell) {
        return shell.getParent() instanceof Shell owner ? owner : null;
    }

    private static boolean belongsTo(Shell shell, Shell owner) {
        for (Shell node = shell; node != null && !node.isDisposed(); node = parent(node)) {
            if (node == owner) return true;
        }
        return false;
    }

    List<Shell> windows() {
        // The Display need not belong exclusively to BiglyBT. Unparented shells
        // require a positive match in its registry, never just a title match.
        Shell main = main();
        LinkedHashSet<Shell> roots = new LinkedHashSet<>();
        if (main != null) roots.add(main);
        ShellManager.sharedManager().getWindows().forEachRemaining(roots::add); //TODO: Internal usage
        ArrayList<Shell> result = new ArrayList<>();
        if (main != null) result.add(main);
        for (Shell shell : display.getShells()) {
            if (shell == main || shell.isDisposed() || (!shell.getVisible() && !shell.getMinimized())) continue;
            boolean owned = false;
            for (Shell node = shell; node != null && !node.isDisposed(); node = parent(node)) {
                if (node.getData(OFFSCREEN) != null) {
                    // The transparent rendering shell itself is private. A
                    // separate dialog opened by its BiglyBT view is real.
                    owned = node != shell;
                    break;
                }
                if (roots.contains(node)) owned = true;
            }
            if (owned) result.add(shell);
        }
        return result;
    }

    private List<Shell> verify(Shell shell) {
        List<Shell> shells = windows();
        if (shell == null || shell.isDisposed() || !shells.contains(shell))
            throw new ApiError(410, "BiglyBT window is no longer available");
        return shells;
    }

    private static boolean usable(Control control, Shell shell) {
        return control != null && !control.isDisposed() && control.getShell() == shell && control != shell;
    }

    static Control entryContent(MdiEntrySWT entry, Shell shell) { //TODO: Internal usage
        if (entry == null || entry.isEntryDisposed()) return null; //TODO: Internal usage
        Control content = entry.getComposite(); //TODO: Internal usage
        if (usable(content, shell)) return content;
        var skinObject = entry.getPluginSkinObject(); //TODO: Internal usage
        if (skinObject instanceof SWTSkinObject skin) { //TODO: Internal usage
            Control control = skin.getControl(); //TODO: Internal usage
            if (usable(control, shell)) return control;
        }
        return null;
    }

    Control content(Shell shell) {
        verify(shell);
        return shell;
    }

    boolean blocked(Control control) {
        if (control == null || control.isDisposed() || control.getDisplay() != display) return true;
        Shell shell = control.getShell();
        List<Shell> shells = windows();
        if (!shells.contains(shell) && shell.getData(OFFSCREEN) == null) return true;
        return blocked(shell, shells);
    }

    private boolean blocked(Shell shell, List<Shell> shells) {
        if (!shell.getEnabled()) return true;
        Shell active = display.getActiveShell();
        for (int i = shells.size() - 1; i >= 0; i--) {
            Shell modal = shells.get(i);
            int kind = modal.getStyle() & MODAL;
            if (kind == 0 || !modal.getVisible()) continue;
            if (belongsTo(shell, modal)) continue;
            if (kind == SWT.PRIMARY_MODAL && !belongsTo(shell, parent(modal))) continue;
            // Overlapping application-modal dialogs are ordered by activation,
            // then ancestry, then SWT's creation order if no shell is active.
            if ((shell.getStyle() & MODAL) != 0 && !belongsTo(modal, shell)
                    && (belongsTo(active, shell) || (!belongsTo(active, modal) && shells.indexOf(shell) > i))) continue;
            return true;
        }
        return false;
    }

    Map<String, Object> describe(Shell shell) {
        var shells = verify(shell);
        var result = new LinkedHashMap<String, Object>();
        Rectangle bounds = shell.getBounds();
        int style = shell.getStyle();
        result.put("title", shell.getData(ALERT) instanceof String label ? label : shell.getText());
        result.put("x", bounds.x);
        result.put("y", bounds.y);
        result.put("width", bounds.width);
        result.put("height", bounds.height);
        result.put("main", shell == main());
        result.put("active", shell == display.getActiveShell());
        result.put("modal", (style & MODAL) != 0);
        result.put("minimized", shell.getMinimized() || !shell.getVisible());
        result.put("maximized", shell.getMaximized());
        result.put("resizable", (style & SWT.RESIZE) != 0);
        result.put("closable", (style & SWT.CLOSE) != 0 || shell.getData(ALERT) != null);
        result.put("minimizable", (style & SWT.MIN) != 0);
        result.put("maximizable", (style & SWT.MAX) != 0);
        result.put("blocked", blocked(shell, shells));
        return result;
    }

    private static int integer(Request r, String name) {
        try { return Integer.parseInt(r.require(name)); }
        catch (NumberFormatException e) { throw new ApiError(400, "Invalid " + name); }
    }

    private static void require(Shell shell, int style) {
        if ((shell.getStyle() & style) == 0) throw new ApiError(409, "Window does not support this operation");
    }

    private void move(Shell shell, int x, int y) {
        // Preserve negative monitor coordinates while keeping part of the
        // window's title bar reachable on a real monitor.
        Rectangle area = shell.getMonitor().getClientArea();
        for (var monitor : display.getMonitors()) {
            if (monitor.getClientArea().contains(x, y)) {
                area = monitor.getClientArea();
                break;
            }
        }
        int left = Math.max(area.x - shell.getSize().x + 48, Math.min(x, area.x + area.width - 48));
        int top = Math.max(area.y, Math.min(y, area.y + area.height - 28));
        shell.setLocation(left, top);
    }

    void window(Shell shell, Request r) {
        if (blocked(shell, verify(shell))) throw new ApiError(409, "A modal dialog is blocking this window");
        switch (r.require("action")) {
            case "move" -> move(shell, integer(r, "x"), integer(r, "y"));
            case "resize" -> {
                require(shell, SWT.RESIZE);
                int width = integer(r, "width"), height = integer(r, "height");
                if (width < 80 || height < 48 || width > 8192 || height > 8192 || (long)width * height > 16777216L)
                    throw new ApiError(400, "Invalid window size");
                boolean relocate = r.params.containsKey("x") || r.params.containsKey("y");
                int x = relocate ? integer(r, "x") : 0, y = relocate ? integer(r, "y") : 0;
                shell.setSize(width, height);
                if (relocate) move(shell, x, y);
            }
            case "minimize" -> {
                require(shell, SWT.MIN);
                shell.setMinimized(true);
            }
            case "maximize" -> {
                require(shell, SWT.MAX);
                if (!shell.getVisible()) shell.setVisible(true);
                shell.setMinimized(false);
                shell.setMaximized(true);
            }
            case "restore", "activate" -> {
                if (!shell.getVisible()) shell.setVisible(true);
                if (shell.getMinimized()) shell.setMinimized(false);
                else if ("restore".equals(r.get("action"))) shell.setMaximized(false);
                shell.setActive();
            }
            case "close" -> {
                if (shell.getData(ALERT) == null) require(shell, SWT.CLOSE);
                // Respect BiglyBT's Close listeners and vetoes.
                shell.close();
            }
            default -> throw new ApiError(400, "Unknown window action");
        }
    }
}
