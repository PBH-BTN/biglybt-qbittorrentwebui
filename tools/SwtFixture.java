import com.biglybt.pif.PluginInterface;
import com.biglybt.pif.ui.UIInstance;
import com.biglybt.pif.ui.menus.MenuManager;
import com.biglybt.core.logging.LogAlert; //TODO: Internal usage
import com.biglybt.ui.swt.Alerts; //TODO: Internal usage
import com.biglybt.ui.UIFunctionsManager; //TODO: Internal usage
import com.biglybt.ui.swt.UIFunctionsSWT; //TODO: Internal usage
import com.biglybt.ui.swt.mainwindow.MainStatusBar; //TODO: Internal usage
import com.biglybt.ui.swt.mdi.MdiEntrySWT; //TODO: Internal usage
import com.biglybt.ui.swt.mdi.MultipleDocumentInterfaceSWT; //TODO: Internal usage
import com.biglybt.ui.swt.pif.UISWTParameterContext;
import com.biglybt.ui.swt.pifimpl.UISWTInstanceImpl; //TODO: Internal usage
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.*;

/** Real SWT controls on the isolated core. Substitute a small MDI for the normal startup wizard. */
public final class SwtFixture {
    private final Path root;
    private final Display display = Display.getCurrent();
    private final Shell main = new Shell(display,SWT.SHELL_TRIM|SWT.NO_FOCUS);
    private final Composite content = new Composite(main, SWT.NONE);
    private final Composite bar = new Composite(main,SWT.NONE);
    private final MainStatusBar status = new MainStatusBar(); //TODO: Internal usage
    private final java.util.Map<String,MdiEntrySWT> items = new java.util.LinkedHashMap<>(); //TODO: Internal usage
    private MultipleDocumentInterfaceSWT mdi; //TODO: Internal usage
    private Label extra;
    private Shell linkTest;
    private final Canvas indicator = new Canvas(content, SWT.NONE);
    private int paintVersion, paintedVersion = -1;
    private int menuVersion;
    private Image blueIcon, redIcon;
    private MenuItem liveAction, liveCheck, firstChoice, secondChoice;
    private boolean blocked, checked, second;

    private static <T> T stub(Class<T> cls,InvocationHandler handler) {
        return cls.cast(Proxy.newProxyInstance(cls.getClassLoader(),new Class<?>[]{cls},
                (p,m,a) -> {
                    if (m.getName().equals("hashCode")) return System.identityHashCode(p);
                    if (m.getName().equals("equals")) return p == a[0];
                    if (m.getName().equals("toString")) return "Fixture " + cls.getSimpleName();
                    Object value = handler.invoke(p,m,a);
                    if (value == null && m.getReturnType().isPrimitive() && m.getReturnType()!=void.class)
                        return Array.get(Array.newInstance(m.getReturnType(),1),0);
                    return value;
                }));
    }
    private void add(String key,String name) {
        items.put(key,stub(MdiEntrySWT.class,(p,m,a) -> switch (m.getName()) { //TODO: Internal usage
            case "getViewID" -> key;
            case "getParentID" -> key.startsWith("header") ? "" : "header.transfers";
            case "getTitle","getFullTitle" -> name;
            case "getComposite" -> content;
            case "getMDI" -> mdi;
            case "getVitalityImages" -> List.of();
            case "isSelectable" -> !key.startsWith("header");
            default -> null;
        }));
    }
    private void shell(Shell s,String title,int w,int h) {
        s.setAlpha(0);
        s.setText(title);
        s.setBounds(display.getBounds().x-w-160,80,w,h);
        s.setVisible(true);
    }
    private void controls(Composite parent) {
        Button button = new Button(parent,SWT.PUSH);
        button.setText("Apply");
        button.setBounds(20,20,96,36);
        button.addListener(SWT.Selection,e -> Host.writeResult(root.resolve("button"),"clicked"));
        Text text = new Text(parent,SWT.BORDER);
        text.setBounds(132,20,170,36);
        text.addListener(SWT.Modify,e -> Host.writeResult(root.resolve("text"),text.getText()));
        Canvas canvas = new Canvas(parent,SWT.NONE);
        canvas.setBounds(18,65,280,65);
        canvas.addPaintListener(e -> {
            e.gc.setBackground(display.getSystemColor(SWT.COLOR_BLUE));
            e.gc.fillRectangle(10,10,90,35);
            e.gc.drawText("SWT",120,14,true);
        });
        canvas.addListener(SWT.MouseDown,e -> Host.writeResult(root.resolve("down"),e.x+","+e.y));
        Menu menu = new Menu(canvas);
        MenuItem item = new MenuItem(menu,SWT.CHECK);
        item.setText("Mark");
        item.addListener(SWT.Selection,e -> Host.writeResult(root.resolve("menu"),item.getSelection()));
        canvas.setMenu(menu);
    }
    private void child(String title) {
        Shell s = new Shell(main,SWT.SHELL_TRIM|SWT.NO_FOCUS);
        controls(s);
        shell(s,title,420,240);
    }
    // Only the opt-in 29836 test. No listener here ever launches a host browser.
    private void linkTest() {
        if (!root.getFileName().toString().equals("swt")) return;
        if (linkTest != null && !linkTest.isDisposed()) linkTest.dispose();
        linkTest = new Shell(main,SWT.DIALOG_TRIM | SWT.NO_FOCUS);
        Listener attempted = e -> Host.writeResult(root.resolve("link-host-attempt"),"called");
        Link link = new Link(linkTest,SWT.NONE);
        link.setText("<a href=\"https://links.invalid/first\">First test link</a>"
                + "         plain text         <a href=\"https://links.invalid/second\">Second test link</a>");
        link.setBounds(20,20,445,28);
        link.addListener(SWT.Selection,attempted);
        Label label = new Label(linkTest,SWT.NONE);
        label.setText("Test label");
        label.setBounds(20,58,445,28);
        label.setData("https://links.invalid/label");
        org.eclipse.swt.custom.CLabel about = new org.eclipse.swt.custom.CLabel(linkTest,SWT.NONE);
        about.setText("About website");
        about.setBounds(20,96,445,28);
        about.setData("https://links.invalid/about");
        for (Control c : List.of(label,about)) {
            c.setCursor(display.getSystemCursor(SWT.CURSOR_HAND));
            c.setForeground(display.getSystemColor(SWT.COLOR_LINK_FOREGROUND));
            c.addListener(SWT.MouseUp,attempted);
            c.addListener(SWT.MouseDoubleClick,attempted);
        }
        Link blocked = new Link(linkTest,SWT.NONE);
        blocked.setText("<a href=\"https://test:invalid@links.invalid/unsafe\">Unsafe URL</a>");
        blocked.setBounds(20,134,445,28);
        blocked.addListener(SWT.Selection,attempted);
        Link disabled = new Link(linkTest,SWT.NONE);
        disabled.setText("<a href=\"https://links.invalid/disabled\">Disabled link</a>");
        disabled.setBounds(20,172,445,28);
        disabled.addListener(SWT.Selection,attempted);
        disabled.setEnabled(false);
        Button button = new Button(linkTest,SWT.PUSH);
        button.setText("Local button");
        button.setBounds(20,208,110,31);
        button.addListener(SWT.Selection,e -> Host.writeResult(root.resolve("link-button"),"clicked"));
        shell(linkTest,"Link fixture",500,305);
    }
    private Image icon(int color) {
        Image image = new Image(display,16,16);
        GC gc = new GC(image);
        try {
            gc.setBackground(display.getSystemColor(color));
            gc.fillRectangle(0,0,16,16);
        } finally { gc.dispose(); }
        return image;
    }
    private void updateMenu() {
        if (liveAction == null || liveAction.isDisposed()) return;
        liveAction.setImage(blocked ? redIcon : blueIcon);
        liveAction.setEnabled(!blocked);
        liveCheck.setSelection(checked);
        firstChoice.setSelection(!second);
        secondChoice.setSelection(second);
    }
    private void menuBar() {
        blueIcon = icon(SWT.COLOR_BLUE);
        redIcon = icon(SWT.COLOR_RED);
        main.addListener(SWT.Dispose, e -> {
            blueIcon.dispose();
            redIcon.dispose();
        });
        Menu menus = new Menu(main, SWT.BAR);
        main.setMenuBar(menus);
        MenuItem group = new MenuItem(menus, SWT.CASCADE);
        group.setText("&Fixture");
        group.setImage(blueIcon);
        Menu popup = new Menu(menus);
        group.setMenu(popup);
        popup.addListener(SWT.Show, e -> {
            for (MenuItem old : popup.getItems()) old.dispose();
            MenuItem item = new MenuItem(popup, SWT.PUSH);
            String label = "Dynamic " + ++menuVersion;
            item.setText(label);
            item.addListener(SWT.Selection, event -> Host.writeResult(root.resolve("top-menu"), label));
            MenuItem disabled = new MenuItem(popup, SWT.PUSH);
            disabled.setText("Unavailable");
            disabled.setEnabled(false);
            liveAction = new MenuItem(popup, SWT.PUSH);
            liveAction.setText("Live action");
            liveAction.addListener(SWT.Selection, event -> Host.writeResult(root.resolve("live-menu"),"action"));
            liveCheck = new MenuItem(popup, SWT.CHECK);
            liveCheck.setText("Live check");
            liveCheck.addListener(SWT.Selection, event -> {
                checked = liveCheck.getSelection();
                Host.writeResult(root.resolve("live-menu"),"check:" + checked);
            });
            firstChoice = new MenuItem(popup, SWT.RADIO);
            firstChoice.setText("Live first");
            secondChoice = new MenuItem(popup, SWT.RADIO);
            secondChoice.setText("Live second");
            for (MenuItem choice : List.of(firstChoice,secondChoice)) {
                choice.addListener(SWT.Selection, event -> {
                    if (!choice.getSelection()) return;
                    second = choice == secondChoice;
                    Host.writeResult(root.resolve("live-menu"),second ? "second" : "first");
                });
            }
            updateMenu();
        });
    }
    private SwtFixture(PluginInterface owner,Path root) throws Exception {
        this.root = root;
        content.setBounds(0,0,620,350);
        bar.setBounds(0,351,620,26);
        controls(content);
        indicator.setBounds(310, 65, 260, 56);
        indicator.addPaintListener(e -> {
            e.gc.setBackground(display.getSystemColor((paintVersion & 1) == 0 ? SWT.COLOR_BLUE : SWT.COLOR_RED));
            e.gc.setForeground(display.getSystemColor(SWT.COLOR_WHITE));
            e.gc.fillRectangle(indicator.getClientArea());
            e.gc.drawText("Main repaint " + paintVersion, 32, 14, true);
            if (paintedVersion != paintVersion) {
                paintedVersion = paintVersion;
                Host.writeResult(root.resolve("painted"), paintedVersion);
            }
        });
        Label label = new Label(bar,SWT.NONE);
        label.setText("Status fixture");
        label.setBounds(0,0,120,20);
        Field field = MainStatusBar.class.getDeclaredField("statusBar"); //TODO: Internal usage
        field.setAccessible(true); //TODO: Internal usage
        field.set(status,bar); //TODO: Internal usage
        add("header.transfers","My Torrents");
        add("Library","Library");
        mdi = stub(MultipleDocumentInterfaceSWT.class,(p,m,a) -> switch (m.getName()) { //TODO: Internal usage
            case "getEntries" -> items.values().toArray(MdiEntrySWT[]::new); //TODO: Internal usage
            case "getSelectedEntry" -> items.get("Library");
            case "getEntry" -> items.get(a[0]);
            default -> null;
        });
        var ui = stub(UIFunctionsSWT.class,(p,m,a) -> switch (m.getName()) { //TODO: Internal usage
            case "getMainShell" -> main;
            case "getMainStatusBar" -> status;
            case "getUIUpdater" -> com.biglybt.ui.swt.uiupdater.UIUpdaterSWT.getInstance(); //TODO: Internal usage
            case "getMDISWT","getMDI" -> mdi;
            default -> null;
        });
        UIFunctionsManager.setUIFunctions(ui); //TODO: Internal usage
        // Native table tabs need a skin root even when the main MDI is a stub.
        Composite skinRoot = new Composite(main, SWT.NONE);
        skinRoot.setVisible(false);
        com.biglybt.ui.swt.skin.SWTSkinFactory.getInstance().initialize(skinRoot, "fixture.empty"); //TODO: Internal usage
        menuBar();
        shell(main,"Isolated BiglyBT",660,440);
        child("Existing child");
        shell(new Shell(display,SWT.NO_FOCUS|SWT.TOOL),"Unrelated window",230,110);
        var swt = new UISWTInstanceImpl() { //TODO: Internal usage
            @Override public Display getDisplay() { return display; }
        };
        owner.getUIManager().attachUI(swt);
        // A real PIF command with SWT lifetime, sharing the menu-block/reset
        // controls with the native menu, but reached from the WebUI top bar.
        var menus = owner.getUIManager().getMenuManager();
        var action = menus.addMenuItem(MenuManager.MENU_MENUBAR, "fixture.swt.action");
        action.setDisposeWithUIDetach(UIInstance.UIT_SWT);
        action.setMinUserMode(0);
        action.setText("SWT fixture action");
        action.setStyle(com.biglybt.pif.ui.menus.MenuItem.STYLE_CHECK);
        action.addFillListener((entry, ignored) -> {
            entry.setEnabled(!blocked && Display.getCurrent() == display);
            entry.setData(checked);
            entry.setGraphic(swt.createGraphic(blocked ? redIcon : blueIcon));
        });
        action.addListener((entry, target) -> {
            checked = entry.isSelected();
            Host.writeResult(root.resolve("swt-plugin-click"),
                    (Display.getCurrent() == display && target == null) + ":" + checked);
        });
        var section = owner.getUIManager().createBasicPluginConfigModel("swt.fixture");
        section.addUIParameter2((UISWTParameterContext)panel -> {
            panel.setLayout(null);
            controls(panel);
        },"!SWT custom setting!");
    }
    private void poll() {
        Path file = root.resolve("swt-cmd");
        try {
            if (Files.exists(file)) {
                String action = Files.readString(file).strip();
                Files.delete(file);
                switch (action) {
                    case "add" -> {
                        if (extra != null && !extra.isDisposed()) extra.dispose();
                        add("dynamic","New view");
                        extra = new Label(bar,SWT.NONE);
                        extra.setText("Live status");
                        extra.setBounds(130,0,120,20);
                    }
                    case "remove" -> {
                        items.remove("dynamic");
                        if (extra != null && !extra.isDisposed()) extra.dispose();
                    }
                    case "child" -> child("New child");
                    case "link-fixture" -> linkTest();
                    case "link-done" -> {
                        if (linkTest != null && !linkTest.isDisposed()) linkTest.dispose();
                    }
                    case "menu-block", "menu-reset" -> {
                        blocked = checked = second = action.equals("menu-block");
                        updateMenu();
                        Host.writeResult(root.resolve("live-state"),action);
                    }
                    case "repaint" -> {
                        paintVersion++;
                        indicator.redraw();
                        indicator.update();
                    }
                    case "modal" -> {
                        Shell modal = new Shell(main, SWT.DIALOG_TRIM | SWT.APPLICATION_MODAL | SWT.NO_FOCUS);
                        controls(modal);
                        shell(modal, "Fixture modal", 410, 210);
                    }
                }
            }
        } catch (Exception e) { e.printStackTrace(); }
        display.timerExec(100,this::poll);
    }
    public static void start(PluginInterface owner,Path root) throws Exception {
        var started = new CompletableFuture<Boolean>();
        boolean studio = root.getFileName().toString().equals("studio");
        Thread t = new Thread(() -> {
            try {
                if (studio) {
                    // The embedded launcher skips BiglyBT's InitialisationFunctions.
                    com.biglybt.core.content.RelatedContentManager.preInitialise( //TODO: Internal usage
                            com.biglybt.core.CoreFactory.getSingleton()); //TODO: Internal usage
                    com.biglybt.core.config.COConfigurationManager.setParameter("ui","az3"); //TODO: Internal usage
                    com.biglybt.core.config.COConfigurationManager.setParameter("SpeedTest Completed",true); //TODO: Internal usage
                    com.biglybt.core.config.COConfigurationManager.setParameter("Enable System Tray",false); //TODO: Internal usage
                    com.biglybt.core.config.COConfigurationManager.setParameter("Show Splash",false); //TODO: Internal usage
                    com.biglybt.core.config.COConfigurationManager.setParameter("Show Welcome",false); //TODO: Internal usage
                    com.biglybt.core.config.COConfigurationManager.setParameter("v3.StartTab","Library"); //TODO: Internal usage
                }
                var init = com.biglybt.ui.swt.Utils.class.getDeclaredMethod("initStatic",com.biglybt.core.Core.class); //TODO: Internal usage
                init.setAccessible(true); //TODO: Internal usage
                init.invoke(null,com.biglybt.core.CoreFactory.getSingleton()); //TODO: Internal usage
                Display d = new Display();
                d.asyncExec(() -> {
                    try {
                        com.biglybt.ui.swt.mainwindow.Colors.getInstance(); //TODO: Internal usage
                        if (studio) {
                            com.biglybt.ui.swt.shells.main.MainWindowFactory.create( //TODO: Internal usage
                                    com.biglybt.core.CoreFactory.getSingleton(),d,null); //TODO: Internal usage
                            // Local history only. Browser tests intercept both links offline.
                            var alert = Alerts.class.getDeclaredMethod("showAlert",LogAlert.class); //TODO: Internal usage
                            alert.setAccessible(true); //TODO: Internal usage
                            var first = new LogAlert(true,LogAlert.AT_INFORMATION, //TODO: Internal usage
                                    "已完成本地任务检查。所有测试文件均已验证。WebUI-A\n"
                                    + "<a href=\"https://wiki.biglybt.com/w/FAQ\">查看常见问题</a>");
                            first.details = "本地测试任务已通过校验。<A HREF=\"https://wiki.biglybt.com/w/Friends\">好友帮助</A>"; //TODO: Internal usage
                            alert.invoke(null,first); //TODO: Internal usage
                            alert.invoke(null,new LogAlert(true,LogAlert.AT_WARNING, //TODO: Internal usage
                                    "请检查隔离实例的任务设置。WebUI-B"));
                        } else {
                            var instance = new SwtFixture(owner,root);
                            instance.poll();
                        }
                        started.complete(true);
                    } catch (Throwable e) { started.completeExceptionally(e); }
                });
                com.biglybt.ui.swt.mainwindow.SWTThread.createInstance(null); //TODO: Internal usage
            } catch (Throwable e) { started.completeExceptionally(e); }
        },"Isolated SWT");
        t.setDaemon(true);
        t.start();
        started.get(30,TimeUnit.SECONDS);
    }
}
