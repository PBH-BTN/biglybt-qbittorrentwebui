package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.ui.menus.MenuItem;
import com.biglybt.pif.ui.menus.MenuManager;
import com.biglybt.ui.swt.pif.UISWTGraphic;
import com.biglybt.ui.swt.pif.UISWTInstance;
import com.biglybt.ui.mdi.MultipleDocumentInterface; //TODO: Internal usage
import com.biglybt.ui.swt.UIFunctionsManagerSWT; //TODO: Internal usage
import com.biglybt.ui.swt.devices.DeviceManagerUI; //TODO: Internal usage
import com.biglybt.ui.swt.MenuBuildUtils; //TODO: Internal usage
import com.biglybt.ui.swt.mdi.BaseMDI; //TODO: Internal usage
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;

import java.util.concurrent.Callable;

/** Resolved only when the attached UI and session allow main-window actions. */
final class HostMenuSwt {
    private HostMenuSwt() {}

    static <T> T call(Context c, Desktop.MenuAccess access, String session, boolean write, Callable<T> work) {
        var display = ((UISWTInstance) access.ui()).getDisplay();
        return SwtThread.call(display, () -> {
            c.desktop.requireForwarding(access.generation());
            c.desktop.require(session, 3, write);
            if (write && blocked()) throw new ApiError(409, "Close the blocking BiglyBT dialog first");
            return work.call();
        });
    }

    static boolean blocked() {
        var ui = UIFunctionsManagerSWT.getUIFunctionsSWT(); //TODO: Internal usage
        var main = ui == null ? null : ui.getMainShell(); //TODO: Internal usage
        return new SwtTargetsWindows(Display.getCurrent()).blocked(main);
    }

    static String icon(MenuItem item) {
        return item.getGraphic() instanceof UISWTGraphic graphic ? HostNavigationSwt.icon(graphic.getImage()) : null;
    }

    // MainMDISetup registers these view shortcuts as PIF push items. Use
    // exactly its fixed destinations. Never run a third-party callback without
    // confirmation, even if it reused a built-in view's resource key.
    static String destination(MenuItem root) {
        if (root.getStyle() != MenuItem.STYLE_PUSH || !MenuManager.MENU_MENUBAR.equals(root.getMenuID())) return null;
        return switch (root.getResourceKey()) { //TODO: Internal usage
            case "tags.view.heading" -> MultipleDocumentInterface.SIDEBAR_SECTION_TAGS; //TODO: Internal usage
            case "tag.discovery.view.heading" -> MultipleDocumentInterface.SIDEBAR_SECTION_TAG_DISCOVERY; //TODO: Internal usage
            case "chats.view.heading" -> MultipleDocumentInterface.SIDEBAR_SECTION_CHAT; //TODO: Internal usage
            case "archivedlsview.view.heading" -> MultipleDocumentInterface.SIDEBAR_SECTION_ARCHIVED_DOWNLOADS; //TODO: Internal usage
            case "downloadhistoryview.view.heading" -> MultipleDocumentInterface.SIDEBAR_SECTION_DOWNLOAD_HISTORY; //TODO: Internal usage
            case "alltrackersview.view.heading" -> MultipleDocumentInterface.SIDEBAR_SECTION_ALL_TRACKERS; //TODO: Internal usage
            case "MainWindow.menu.view.allpeers" -> MultipleDocumentInterface.SIDEBAR_SECTION_ALLPEERS; //TODO: Internal usage
            case "MainWindow.menu.view.allpieces" -> MultipleDocumentInterface.SIDEBAR_SECTION_ALLPIECES; //TODO: Internal usage
            case "MainWindow.menu.view.allblocks" -> MultipleDocumentInterface.SIDEBAR_SECTION_ALLBLOCKS; //TODO: Internal usage
            case "diskops.view.heading" -> MultipleDocumentInterface.SIDEBAR_SECTION_DISK_OPS; //TODO: Internal usage
            default -> null;
        };
    }

    // MenuBuildUtils wraps the PIF item in a listener without exposing its
    // resource key on the SWT item. Inspect only that wrapper, never match a
    // translated caption or replace the original Selection listener.
    static void prepare(org.eclipse.swt.widgets.MenuItem selected) {
        for (var listener : selected.getListeners(SWT.Selection)) {
            var type = listener.getClass();
            if (type.getEnclosingClass() != MenuBuildUtils.class) continue; //TODO: Internal usage
            for (var field : type.getDeclaredFields()) { //TODO: Internal usage
                if (!MenuItem.class.isAssignableFrom(field.getType())) continue;
                try {
                    if (!field.trySetAccessible() || !(field.get(listener) instanceof MenuItem root)) continue; //TODO: Internal usage
                    if (MultipleDocumentInterface.SIDEBAR_SECTION_DISK_OPS.equals(destination(root))) { //TODO: Internal usage
                        prepareDiskView();
                        return;
                    }
                } catch (IllegalAccessException | RuntimeException | LinkageError ignored) {
                    // Other host versions may not need this registration.
                }
            }
        }
    }

    private static void prepareDiskView() {
        var ui = UIFunctionsManagerSWT.getUIFunctionsSWT(); //TODO: Internal usage
        var mdi = ui == null ? null : ui.getMDISWT(); //TODO: Internal usage
        String destination = MultipleDocumentInterface.SIDEBAR_SECTION_DISK_OPS; //TODO: Internal usage
        // An embedded BiglyBT may have MainMDISetup but no device manager
        // initializer. Use the host's own registration for this layout.
        if (mdi instanceof BaseMDI base && mdi.getEntry(destination) == null //TODO: Internal usage
                && !base.canShowEntryByID(destination)) //TODO: Internal usage
            DeviceManagerUI.registerDiskOps(mdi, MultipleDocumentInterface.SIDEBAR_HEADER_TRANSFERS, true); //TODO: Internal usage
    }

    static void open(String destination) {
        var ui = UIFunctionsManagerSWT.getUIFunctionsSWT(); //TODO: Internal usage
        var mdi = ui == null ? null : ui.getMDISWT(); //TODO: Internal usage
        if (MultipleDocumentInterface.SIDEBAR_SECTION_DISK_OPS.equals(destination)) prepareDiskView(); //TODO: Internal usage
        if (mdi == null || !mdi.showEntryByID(destination)) //TODO: Internal usage
            throw new ApiError(409, "BiglyBT could not open this view");
    }
}
