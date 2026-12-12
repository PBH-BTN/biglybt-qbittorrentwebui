import com.biglybt.pif.*;
import com.biglybt.pif.ui.config.*;
import com.biglybt.pif.ui.model.*;
import com.biglybt.pif.ui.menus.*;
import com.biglybt.pif.ui.tables.*;
import com.biglybt.pif.disk.DiskManagerFileInfo;
import com.biglybt.core.Core; //TODO: Internal usage - test harness only
import com.biglybt.core.CoreFactory; //TODO: Internal usage
import com.biglybt.core.CoreLifecycleAdapter; //TODO: Internal usage
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import com.biglybt.pifimpl.local.ui.config.ParameterImpl; //TODO: Internal usage - simulate a native Apply button click in a headless host

/** Integration harness. Only runs in an isolated directory holding a local test installation. */
public final class Host {
    private static final Set<BasicPluginConfigModel> retired = Collections.newSetFromMap(new IdentityHashMap<>());
    private static BasicPluginConfigModel fixture;
    private static void registerFixture(PluginInterface pi, Path root) {
        var ui=pi.getUIManager();
        fixture=ui.createBasicPluginConfigModel(ConfigSection.SECTION_PLUGINS,"qbt.fixture");
        fixture.setLocalizedName("Fixture options");
        var enabled=fixture.addBooleanParameter2("fixture.enabled","!Fixture enabled!",false);
        var count=fixture.addIntParameter2("fixture.count","!Item count!",3,1,20);
        enabled.addEnabledOnSelection(count);
        var title=fixture.addStringParameter2("fixture.title","!Window name!","original");
        title.setTextLimit(25);
        fixture.createGroup("!Fixture group!",enabled,count,title);
        fixture.addIntListParameter2("fixture.list","!Option number!",new int[]{1,2},new String[]{"!One!","!Two!"},1);
        fixture.addPasswordParameter2("fixture.password","!Fixture password!",PasswordParameter.ET_PLAIN,"no-value-in-json".getBytes());
        fixture.addStringParameter2("fixture.token","!Service token!","do-not-export-this");
        fixture.addDirectoryParameter2("fixture.folder","!Fixture folder!",root.toString());
        fixture.addFileParameter2("fixture.file","!Fixture path!",root.resolve("isolated").toString());
        fixture.addStringParameter2("fixture.script","!Script!","never-execute");
        fixture.addBooleanParameter2("fixture.hidden","!Never visible!",true).setVisible(false);
        fixture.addBooleanParameter2("fixture.expert","!Advanced only!",true).setMinimumRequiredUserMode(2);
        fixture.addActionParameter2("!Unsupported fixture!","!Unlisted button!");
        var help=fixture.addStringParameter2("fixture.help","!Help field!","<a href='https://example.org/'>literal input</a>");
        help.setSuffixLabelText("<A HREF='https://example.org/suffix'>Units</a>");
        help.setHintText("See <a href='https://example.org/hint'>example</a>");
        enabled.addEnabledOnSelection(help);
        fixture.addLabelParameter2("!First <A HREF=\"https://example.org/?a=1&amp;b=2\" target=\"_blank\">A &amp; B</A>"
                + "<br>also <a href='https://example.org/#help'>help</a> and <none>!");
        fixture.addInfoParameter2("!Plain description!", "<a href='file:///example'>local</a> "
                + "<a href='relative'>relative</a> <a href='javascript:void(0)'>unsupported</a>");
    }
    private static void registerMenus(PluginInterface pi, Path root) {
        var ui=pi.getUIManager();
        var menus=ui.getMenuManager();
        var rootMenu=menus.addMenuItem(MenuManager.MENU_MENUBAR,"fixture.tools");
        rootMenu.setText("Fixture tools");
        rootMenu.setMinUserMode(0);
        rootMenu.setStyle(MenuItem.STYLE_MENU);
        rootMenu.setSubmenuBuilder((parent,ignored)->{
            var check=menus.addMenuItem(parent,"fixture.toggle");
            check.setText("Fixture toggle");
            check.setMinUserMode(0);
            check.setStyle(MenuItem.STYLE_CHECK);
            check.setData(pi.getPluginconfig().getPluginBooleanParameter("fixture.checked",false));
            check.addListener((item,target)->{
                pi.getPluginconfig().setPluginParameter("fixture.checked",(Boolean)item.getData());
                writeResult(root.resolve("menu-click"),item.getData());
            });
        });
        var file=ui.getTableManager().addContextMenuItem(TableManager.TABLE_TORRENT_FILES,"fixture.file");
        file.setText("Fixture file");
        file.setMinUserMode(0);
        file.addMultiListener((item,targets)->{
            var first=(TableRow)((Object[])targets)[0];
            writeResult(root.resolve("file-click"),((DiskManagerFileInfo)first.getDataSource()).getIndex());
        });
    }
    static void writeResult(Path p,Object data) {
        try { Files.writeString(p,String.valueOf(data)); }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }
    static BasicPluginConfigModel model(PluginInterface pi) {
        for (var m : pi.getUIManager().getPluginConfigModels())
            if (m instanceof BasicPluginConfigModel basic && !retired.contains(basic)
                    && "qbtwebui".equals(basic.getSection())) return basic;
        return null;
    }
    static Parameter field(BasicPluginConfigModel model,String k) {
        return Arrays.stream(model.getParameters()).filter(p -> p.getConfigKeyName()!=null && p.getConfigKeyName().endsWith(k))
                .findFirst().orElseThrow(()->new IllegalStateException("Missing: " + k));
    }
    static void apply(BasicPluginConfigModel model) {
        for (Parameter p:model.getParameters()) if(p instanceof ActionParameter) {
            ((ParameterImpl)p).fireParameterChanged(); //TODO: Internal usage - PIF has no UI action trigger
            return;
        }
        throw new IllegalStateException("No Apply action");
    }
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toRealPath();
        if (!root.startsWith(Path.of(".verification").toRealPath()) || !Files.isRegularFile(root.resolve("isolated")))
            throw new IllegalStateException("Expected an isolated test directory");
        if (root.getFileName().toString().equals("studio")) {
            var log = new java.io.PrintStream(Files.newOutputStream(root.resolve("studio.log")),true,"UTF-8");
            System.setOut(log);
            System.setErr(log);
        }
        Properties config = new Properties();
        config.put(PluginManager.PR_APP_DIRECTORY,root.resolve("app").toString());
        config.put(PluginManager.PR_USER_DIRECTORY,root.resolve("profile").toString());
        config.put(PluginManager.PR_DOC_DIRECTORY,root.resolve("docs").toString());
        config.put(PluginManager.PR_DISABLE_NATIVE_SUPPORT,"true");
        config.put(PluginManager.PR_MULTI_INSTANCE,"true");
        CompletableFuture<PluginManager> result = new CompletableFuture<>();
        for (String id : List.of(PluginManagerDefaults.PID_UPNP, PluginManagerDefaults.PID_DHT,
                PluginManagerDefaults.PID_DHT_TRACKER, PluginManagerDefaults.PID_CORE_UPDATE_CHECKER,
                PluginManagerDefaults.PID_PLUGIN_UPDATE_CHECKER, PluginManagerDefaults.PID_LOCAL_TRACKER))
            PluginManager.getDefaults().setDefaultPluginEnabled(id,false);
        PluginManager.startClient(null,config,result::complete);
        var manager = result.get(90,TimeUnit.SECONDS);
        // A null-UI embedding has no Initializer to honor the PIF shutdown request.
        // Act as its owner only here, in the isolated test JVM.
        var stopping = new CompletableFuture<Boolean>();
        CoreFactory.getSingleton().addLifecycleListener(new CoreLifecycleAdapter() { //TODO: Internal usage
            @Override public boolean stopRequested(Core core) { //TODO: Internal usage
                System.out.println("Test owner accepted PIF shutdown");
                stopping.complete(true);
                return true;
            }
        });
        var plugin = manager.getPluginInterfaceByID("qbtwebui",false);
        if (plugin==null) throw new IllegalStateException("Plugin not discovered");
        System.out.println("PLUGIN TEST " + plugin.getApplicationVersion() + " " + plugin.getPluginDirectoryName());
        BasicPluginConfigModel m = null;
        for(int i=0;i<80;i++){
            m = model(plugin);
            if(m!=null && m.getParameters().length>120) break;
            Thread.sleep(250);
        }
        if (m==null) throw new IllegalStateException("No settings model");
        System.out.println("PIF controls " + m.getParameters().length);
        Thread.sleep(1200);
        if (!Files.exists(root.resolve("configured"))) {
            ((PasswordParameter)field(m,"gui.new_password")).setValue(Files.readString(root.resolve("pass")).strip());
            ((DirectoryParameter)field(m,"gui.pref.save_path")).setValue(root.resolve("downloads").toString());
            apply(m);
            for (int i=0;!root.resolve("downloads").equals(Path.of(plugin.getPluginconfig()
                    .getCoreStringParameter(PluginConfig.CORE_PARAM_STRING_DEFAULT_SAVE_PATH)));i++) {
                if (i>=100) throw new IllegalStateException("Isolated settings not applied");
                Thread.sleep(100);
            }
            Files.writeString(root.resolve("configured"),"");
        }
        var owner=manager.getDefaultPluginInterface();
        registerFixture(owner,root);
        registerMenus(owner,root);
        if (Set.of("swt","studio","defaults").contains(root.getFileName().toString())) {
            Class.forName("SwtFixture").getMethod("start",PluginInterface.class,Path.class)
                    .invoke(null,owner,root); //TODO: Internal usage - optional isolated SWT harness
        }
        System.out.println("Fixture ready");
        Path cmd = root.resolve("cmd");
        for(int i=0; i<18000; i++) {
            Thread.sleep(100);
            if (stopping.isDone()) break;
            if (!Files.exists(cmd)) continue;
            String action=Files.readString(cmd).trim();
            Files.delete(cmd);
            if(action.equals("stop")) break;
            if (action.equals("desktop-defaults") && root.getFileName().toString().equals("defaults")) {
                for (String key : List.of("desktop.maximum", "desktop.mode", "desktop.forwarding"))
                    field(m, key).resetToDefault();
                plugin.getPluginconfig().save();
                writeResult(root.resolve("result"),"ok");
            }
            if(action.startsWith("fixture ")) {
                String op = action.substring(8);
                if (op.equals("remove")) { fixture.destroy(); fixture=null; }
                else if(op.equals("add")) registerFixture(owner,root);
                else if(op.startsWith("set ")) ((StringParameter)field(fixture,"fixture.title")).setValue(op.substring(4));
                else if(op.startsWith("get ")) { writeResult(root.resolve("result"),field(fixture,"fixture."+op.substring(4)).getValueObject()); continue; }
                writeResult(root.resolve("result"),"ok");
            }
            if(action.equals("reload")) {
                retired.add(m);
                plugin.getPluginState().reload();
                Thread.sleep(1800);
                plugin = manager.getPluginInterfaceByID("qbtwebui",true);
                m = model(plugin);
            }
            if(action.startsWith("set ")) {
                var pair=action.split(" ",3);
                Parameter p=field(m,pair[1]);
                if(p instanceof IntParameter n) n.setValue(Integer.parseInt(pair[2]));
                else if(p instanceof IntListParameter n) n.setValue(Integer.parseInt(pair[2]));
                else if(p instanceof BooleanParameter b) b.setValue(Boolean.parseBoolean(pair[2]));
                else if(p instanceof StringParameter s) s.setValue(pair[2]);
                apply(m);
            }
            if(action.startsWith("get ")) {
                var p=field(m,action.substring(4));
                Files.writeString(root.resolve("result"),String.valueOf(p.getValueObject()));
            }
            if (action.equals("snapshot")) {
                var list=new StringBuilder();
                for(var d:plugin.getDownloadManager().getDownloads())
                    list.append(d.getName()).append(" ").append(d.getState()).append(" ").append(d.getSavePath()).append("\n");
                Files.writeString(root.resolve("result"),list.toString());
            }
            if (action.equals("listener")) {
                for (Parameter p : m.getParameters()) if(p instanceof InfoParameter info) {
                    Files.writeString(root.resolve("result"),info.getValue());
                    break;
                }
            }
        }
        CoreFactory.getSingleton().stop(); //TODO: Internal usage - only the owner of this test JVM stops its core
        System.exit(0);
    }
}
