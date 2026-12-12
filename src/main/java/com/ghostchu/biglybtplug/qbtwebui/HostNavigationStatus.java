package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.pif.logging.LogAlert;
import com.biglybt.core.internat.MessageText; //TODO: Internal usage
import com.biglybt.ui.swt.Alerts; //TODO: Internal usage
import com.google.gson.JsonObject;
import java.lang.ref.WeakReference;
import com.biglybt.ui.swt.AZProgressBar; //TODO: Internal usage
import com.biglybt.ui.swt.mainwindow.MainStatusBar; //TODO: Internal usage
import com.biglybt.ui.swt.pifimpl.UISWTStatusEntryImpl; //TODO: Internal usage
import com.biglybt.ui.swt.plugin.net.buddy.swt.BuddyPluginView; //TODO: Internal usage
import com.biglybt.ui.mdi.MultipleDocumentInterface; //TODO: Internal usage
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CLabel;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

import java.util.*;

import static com.ghostchu.biglybtplug.qbtwebui.HostNavigation.*;

/** PIF permits adding a status entry, but does not expose the host's live list of entries. */
final class HostNavigationStatus {
    private static final List<String> KNOWN = List.of("statusText", "progressBar", "progressViewerImageLabel",
            "statusWarnings", "srStatus", "niStatus", "natStatus", "ipBlocked", "dhtStatus",
            "statusDown", "statusUp", "plugin_label_composite"); //TODO: Internal usage

    private HostNavigationStatus() {}

    // Names are fixed by the adapter, never supplied by a remote request.
    private static Object read(Object owner, String name) {
        if (owner == null) return null;
        try {
            var field = owner.getClass().getDeclaredField(name); //TODO: Internal usage
            if (field.trySetAccessible()) return field.get(owner); //TODO: Internal usage
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        return null;
    }

    static boolean contains(Object bar, Control control) {
        if (control.isDisposed()) return false;
        var root = read(bar, "statusBar"); //TODO: Internal usage
        var parent = control.getParent();
        return root != null && (root == parent || (parent == read(bar, "plugin_label_composite") //TODO: Internal usage
                && parent.getParent() == root && parent.getVisible()));
    }

    static void fill(Frame f, Object bar) {
        if (!(read(bar, "statusBar") instanceof Composite root) || root.isDisposed()) return; //TODO: Internal usage
        Map<Object,String> names = new IdentityHashMap<>();
        for (String key : KNOWN) names.put(read(bar, key), key); //TODO: Internal usage
        for (Control child : root.getChildren()) {
            if (child.isDisposed() || !child.getVisible()) continue;
            try {
                String key = names.get(child);
                if ("plugin_label_composite".equals(key) && child instanceof Composite plugins) { //TODO: Internal usage
                    for (Control entry : plugins.getChildren()) {
                        if (!entry.isDisposed() && entry.getVisible()) readEntry(f, bar, entry, null);
                    }
                } else readEntry(f, bar, child, key);
            } catch (LinkageError | RuntimeException ignored) {}
        }
        f.nativeStatus = true;
    }

    private static void readEntry(Frame f, Object bar, Control child, String key) {
        String tip = child.getToolTipText();
        String text = "";
        Image image = null;
        boolean custom = false;
        if (child instanceof MainStatusBar.CLabelPadding padded) { //TODO: Internal usage
            text = padded.getText(); //TODO: Internal usage
            image = padded.getImage(); //TODO: Internal usage
        } else if (child instanceof CLabel label) {
            text = label.getText();
            image = label.getImage();
        } else if (child instanceof Label label) {
            text = label.getText();
            image = label.getImage();
        } else if (child instanceof AZProgressBar progress) { //TODO: Internal usage
            int step = progress.getSelection() - progress.getMinimum(); //TODO: Internal usage
            int max = progress.getMaximum() - progress.getMinimum(); //TODO: Internal usage
            text = progress.isIndeterminate() || max <= 0 ? "…" : (100L * step / max) + "%"; //TODO: Internal usage
        } else custom = true;
        if (key == null) key = "provider/" + Integer.toHexString(System.identityHashCode(child));
        String role = switch (key) {
            case "srStatus" -> "ratio";
            case "natStatus", "niStatus" -> "network";
            case "ipBlocked" -> "shield";
            case "statusDown" -> "down";
            case "statusUp" -> "up";
            case "statusWarnings" -> "warning";
            case "dhtStatus" -> "globe";
            case "progressViewerImageLabel", "progressBar" -> "activity";
            case "statusText" -> "info";
            default -> "plugin";
        };
        text = Objects.toString(text, "").strip();
        if (text.isEmpty() && "statusText".equals(key) && image == null) return; //TODO: Internal usage
        String source = HostNavigationSwt.icon(image);
        var item = f.status(key, child, text, role).put("image", source).put("custom", custom);
        if (tip != null && !tip.isBlank()) item.put("tip", tip);
        if (custom) item.put("label", tip == null || tip.isBlank() ? f.tr("Plugin status", "插件状态") : tip);
        if (!child.isEnabled()) return;
        if (child.getMenu() != null && !child.getMenu().isDisposed())
            item.action("menu", child.getMenu(), f.tr("Host menu", "宿主菜单"), "menu", Map.of());
        if (custom) return;
        if ("statusText".equals(key) && read(bar, "clickListener") == null && read(bar, "updateWindow") == null) return; //TODO: Internal usage
        Object provider = read(child, "updater"); //TODO: Internal usage
        if (provider instanceof UISWTStatusEntryImpl) { //TODO: Internal usage
            Object listener = read(provider, "listener"); //TODO: Internal usage
            if (listener != null && child.isListening(SWT.MouseDoubleClick))
                item.action("plugin", listener, f.tr("Open plugin", "打开插件"), "double", Map.of());
            return;
        }
        if ("statusWarnings".equals(key)) { //TODO: Internal usage
            item.action("up", f.tr("Show alerts", "查看提醒"), "activate");
        } else if ("progressViewerImageLabel".equals(key)) { //TODO: Internal usage
            item.action("down", f.tr("Show active tasks", "查看后台任务"), "activate");
        } else if (child.isListening(SWT.MouseDoubleClick)) {
            item.action("double", f.tr("Open details", "打开详情"), "double");
        } else if (child.isListening(SWT.MouseUp)) {
            item.action("up", f.tr("Open", "打开"), "activate");
        } else if (child.isListening(SWT.MouseDown)) {
            item.action("down", f.tr("Open", "打开"), "activate");
        }
    }

    // PIF exposes individual log alerts, but only the SWT history exposes the
    // unread list shared with the status bar and its dismiss operation.
    static Reply notification(Session session, Request r) {
        var alerts = Alerts.getUnviewedLogAlerts(); //TODO: Internal usage
        if (alerts.isEmpty()) throw stale();
        String op = r.require("notification");
        int index = 0;
        if (!op.equals("open")) {
            if (!r.require("current").equals(session.alertToken)) throw stale();
            index = alerts.indexOf(session.alert.get());
            if (index < 0) throw stale();
            switch (op) {
                case "previous" -> index--;
                case "next" -> index++;
                case "mark" -> {
                    session.alertToken = null;
                    session.alert.clear();
                    // Match SystemWarningWindow: dismiss up to the item on screen.
                    for (int i = 0; i <= index; i++) Alerts.markAlertAsViewed(alerts.get(i)); //TODO: Internal usage
                    return Reply.json(Map.of("ok", true));
                }
                default -> throw new ApiError(400, "Unknown notification action");
            }
            if (index < 0 || index >= alerts.size()) throw stale();
        }
        var entry = alerts.get(index); //TODO: Internal usage
        LogAlert alert = entry;
        String text = Objects.toString(alert.getText(), "");
        if (text.startsWith("{")) text = MessageText.expandValue(text); //TODO: Internal usage
        if (alert.getError() != null && alert.getError().getMessage() != null)
            text += "\n" + alert.getError().getMessage();
        JsonObject out = new JsonObject();
        session.alert = new WeakReference<>(alert);
        session.alertToken = UUID.randomUUID().toString();
        out.addProperty("token", session.alertToken);
        out.addProperty("index", index);
        out.addProperty("count", alerts.size());
        out.addProperty("when", entry.when); //TODO: Internal usage
        out.addProperty("level", switch (alert.getType()) {
            case LogAlert.LT_ERROR -> "error";
            case LogAlert.LT_WARNING -> "warning";
            default -> "info";
        });
        HostMarkup.displayText(out, "text", text);
        String details = entry.details; //TODO: Internal usage
        if (details != null && !details.isBlank()) HostMarkup.displayText(out, "details", details);
        return Reply.json(Map.of("alert", out));
    }

    static void activate(Control child, Command cmd, boolean notifications, Context c) {
        if (!child.isEnabled()) throw stale();
        int type = switch (cmd.op) {
            case "plugin" -> {
                var provider = read(child, "updater"); //TODO: Internal usage
                Object listener = read(provider, "listener"); //TODO: Internal usage
                if (listener == null || cmd.target.get() != listener) throw stale();
                yield SWT.MouseDoubleClick;
            }
            case "double" -> SWT.MouseDoubleClick;
            case "up" -> SWT.MouseUp;
            case "down" -> SWT.MouseDown;
            default -> throw stale();
        };
        if (!child.isListening(type)) throw stale();
        Event event = new Event();
        event.button = 1;
        event.count = type == SWT.MouseDoubleClick ? 2 : 1;
        if (!notifications) {
            // The native chat listener opens only unread conversations. With
            // none pending, the status button is a shortcut to Chat Overview.
            Object listener = cmd.target.get();
            if ("plugin".equals(cmd.op) && listener != null
                    && listener.getClass().getEnclosingClass() == BuddyPluginView.class //TODO: Internal usage
                    && Objects.toString(child.getToolTipText(), "").lines().findFirst().orElse("")
                        .equals(c.pi.getUtilities().getLocaleUtilities().localise("label.no.messages"))) { //TODO: Internal usage
                HostMenuSwt.open(MultipleDocumentInterface.SIDEBAR_SECTION_CHAT); //TODO: Internal usage
                return;
            }
            child.notifyListeners(type, event);
            return;
        }
        // SystemWarningWindow creates an untitled SWT.TOOL child synchronously.
        // Only its own freshly created child gets the WebUI close affordance.
        Shell parent = child.getShell();
        var previous = Arrays.asList(parent.getShells());
        child.notifyListeners(type, event);
        if (parent.isDisposed()) return;
        for (Shell popup : parent.getShells()) {
            if (previous.contains(popup) || popup.isDisposed() || popup.getParent() != parent
                    || (popup.getStyle() & SWT.TOOL) == 0 || !popup.getText().isEmpty()) continue;
            popup.setData(SwtTargetsWindows.ALERT, c.settings.string("locale").startsWith("zh") ? "通知" : "Notifications");
        }
    }
}
