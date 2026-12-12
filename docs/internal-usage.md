# BiglyBT 内部实现使用情况

原则见 [AGENTS.md](../AGENTS.md)。优先用插件接口。非公开 API、配置键和需要版本复核的调用点均以 `//TODO: Internal usage` 标示，随 BiglyBT 升级复查。当前依据为 BiglyBT 4.2.0.0。

下表的 Java 类名相对于 [`src/main/java/com/ghostchu/biglybtplug/qbtwebui`](../src/main/java/com/ghostchu/biglybtplug/qbtwebui/)。链接文字和真实控件命中分开处理，普通帮助文字的 `HostMarkup` 不需要加载 SWT。

| 范围 | 位置 | 使用理由 |
| --- | --- | --- |
| 核心设置 | `HostCoreSection`、`HostSettings` | PIF 只枚举插件配置模型。使用与控制台相同的 29 个核心章节类，保留独立实例和重建通知。用户模式读取宿主配置 |
| 在用插件模型 | `HostSettings.currentModels` | [4.2.0.0 的 UIManagerImpl.destroy](https://github.com/BiglySoftware/BiglyBT/blob/2ac97fea02f128de391fa8456163d9d99a288009/core/src/com/biglybt/pifimpl/local/ui/UIManagerImpl.java#L232) 从章节仓库移除视图后仍在 PIF 列表中保留模型。通过固定字段 `BasicPluginConfigImpl.model_ref` 的弱引用将 PIF 快照与 `ConfigSectionRepository` 按对象身份交叉比对。反射不可用时关闭动态插件章节，仍可使用核心设置。客户端无法指定字段 |
| 导航与状态 | `HostNavigationSwt`、`HostNavigationStatus`、`HostNavigationStats` | 补充 PIF 未公开的 MDI 项、状态栏控件、菜单和全局统计。无界面时使用可用的 PIF 数据 |
| 通知历史 | `HostNavigationStatus.notification`、`HostNavigationSwt` | PIF 提供单条日志提醒。状态栏的未读列表及批量已读语义来自 `Alerts.getUnviewedLogAlerts` 和 `Alerts.markAlertAsViewed`。读取宿主时间、详情和本地化文本，按会话令牌核对当前消息，只有明确标记时才处理当前和此前消息 |
| 导航右键 | `HostNavigationSwt`、`SwtMenu` | 通过 `BaseMDI.fillMenu` 填充导航条目的上下文菜单，状态栏读取控件已有菜单。网页直接呈现命令，刷新时保留原层级。移除菜单时只销毁适配层自己创建的菜单 |
| 主窗口菜单栏 | `SwtWindowMenu`、`SwtRuntime`、`HostMenuSwt.prepare` | 读取宿主 `Shell` 的 SWT 菜单栏，主窗口没有独立菜单栏时检查 `Display`。浏览与执行分开授权。为识别「磁盘」只检查 `MenuBuildUtils` 包装监听器中持有的 PIF 菜单对象，补齐缺失的磁盘视图注册后仍调用原选择监听器 |
| 转发区域中的超链接 | `SwtLinks`、`SwtInput`、`SwtRuntime` | 对标准 `Link`、带目标地址的 `Label` 和 `CLabel` 使用布局命中判断。另适配 `Utils.setTextWithURLs` 的 `StyledText`、`SystemWarningWindow`、`SWTSkinObjectText2`、`MessageBoxShell`，通过固定字段和 `GCStringPrinter.getHitUrl` 核对真实文本位置。通知内部「详情」仍交给宿主处理 |
| 视图和窗口 | `SwtTargets`、`SwtTargetsRegistry`、`SwtTargetsWindows` | 发现动态注册视图、数据源转换、周期更新、窗口登记和主窗口归属。限定 SWT 线程，离屏容器排除在可控制窗口之外 |
| 任务右键 | `SwtMenu` | 通过已验证的 TableViewPainted 实例读取原始菜单，避免打开依赖物理鼠标的悬浮窗口。选择前再次验证所属表格和选中行 |
| 桌面偏好 | `DesktopSection` | 部分普通值只在 SWT 页面声明。使用已核对过的宿主键和参数类型，避免加载 SWT |
| 参数属性与校验 | `HostParameterBridge`、`HostParameters`、`HostParameterValues` | 获取分组、联动关系、覆盖值、校验器和文件写入支持，限制系统及脚本参数，只允许已审查的按钮 |
| 语言 | `HostText` | WebUI 语言与宿主不同的时候使用宿主打包的翻译，插件文案回退到 PIF |
| 回退主菜单的桌面入口 | `HostMenuSwt` | 在 `menus/list?scope=main` 路径按 `MainMDISetup` 的固定资源键定位宿主 MDI。嵌入式宿主未注册磁盘视图时用 `DeviceManagerUI.registerDiskOps` 补齐。图标通过 `UISWTGraphic` 获取 |
| 插件菜单 | `HostMenuPlugins` | PIF 支持注册菜单，枚举和执行需要菜单及表格注册表、菜单实现、填充回调、子菜单和表格上下文。操作的下载、文件、Peer 使用 PIF 对象 |
| 任务详情及组织 | `internal/ViewInternals`、`Groups`、`TorrentView`、`TorrentDetails`、`PeerView`、`Transfer` | 补充任务属性、分类和标签、Peer 详情与统计口径 |
| 传输操作 | `internal/TransferInternals`、`TorrentConnections`、`TorrentOptions` | 处理 Web Seed、特殊优先级、做种和任务标志 |
| 网络与设置 | `internal/NetworkBridge`、`NetworkPrefs`、`internal/CompletionCheck`、`Settings` | 映射 PIF 未公开的网络偏好、宿主选项及完成后校验 |
| 制作种子 | `internal/CreationBackend`、`CreationTasks` | 构造 v1、v2、混合种子并写出元数据 |
| 隔离验证 | `tools/Host.java` | 触发原生“应用”按钮。模拟嵌入程序接收 PIF 关闭请求并停止自己的隔离内核，测试代码不随 JAR 发布 |

## 链接处理的验证边界

`SwtLinks` 只处理能确认目标的已适配控件。有效点击由 `desktop/input` 返回 `url`，同批多个地址另带 `urls`。浏览器负责打开链接。未适配的自绘控件或插件内部自行启动的外部程序无法通用拦截。

`tools/check_swt_links.py` 在 29836 的隔离 SWT 测试子窗口验证同一 `Link` 的两个地址、标签和「关于」样式的链接，以及批次内连续点击后移动、失焦仍保留两条地址。空白区、带凭据地址、右键、拖离和禁用控件没有触发链接，普通按钮仍能收到事件。浏览器拦截测试地址，宿主启动回调记录为零。此测试不代表逐个验证了所有皮肤和第三方控件。

更新清单时可以在仓库内使用 `rg -n '//TODO: Internal usage' src/main/java tools` 定位，仍需结合新增 import、非公开配置名及适配层调用人工复核。
