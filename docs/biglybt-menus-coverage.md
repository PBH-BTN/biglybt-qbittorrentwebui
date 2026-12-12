# BiglyBT 菜单覆盖

[扩展计划](../BIGLYBT-WEBUI-PLAN.md) · [界面范围](biglybt-views-coverage.md) · [扩展接口](biglybt-api.md) · [验证记录](verification.md)

[完整窗口中的右键菜单](images/swt-context-zh.png)和原生导航调用的宿主菜单使用实际 SWT 菜单项提供的图标。打开期间每 500 毫秒检查变动，收到新版本后同步勾选、单选、子项及禁用状态。原先没有图标的项目留空。当前菜单所属窗口或任务已失效时拒绝执行。

## 普通顶栏的 BiglyBT 入口

qBittorrent 原有的「文件、编辑、视图、工具、帮助」仍在前面。其后的「BiglyBT」在有完整授权的图形宿主上读取[真实主窗口菜单栏](images/menu-zh.png)，按宿主当前顺序、语言和注册状态展示。网页用按钮和级联菜单呈现宿主的文字、快捷键提示、图标、勾选、单选与可用性。分隔线后保留 BiglyBT 设置、窗口控制与渲染设置、WebUI 首选项。

| 操作 | 调用与权限 |
| --- | --- |
| 浏览主菜单 | `desktop/windows` 提供主窗口的 `menus`。`desktop/window` 以 `action=menu`、`mainBar=true` 展开指定分支。悬浮、展开和 `desktop/menu` 轮询均不申请输入租约 |
| 选择命令 | 包括第一层直接动作在内，都要先取得控制权。服务端核对真实菜单项、启用状态、窗口和控制会话，再向 SWT 线程投递选择事件。返回 `desktop: true` 后进入控制页，显示对应视图或子窗口。退出后回到原页 |
| 关闭菜单 | 传 `popup` 和 `dismiss=true`。旧分支、过期令牌和被替换的对象不能用于下一次选择。同一菜单栏的新分支会撤销原分支 |
| 回退 | 无 SWT、关闭转发、缺少完整权限、其他会话正在控制或没有可用主菜单时，读取 `menus/list?scope=main`。保留内置网页操作、可用的 PIF 命令和设置入口 |

主窗口最小化时仍可读取菜单。被模态窗口阻塞时，宿主项禁用，网页设置入口继续可用。快捷键提示保留宿主文字，普通网页不全局接管浏览器或 qBittorrent 的快捷键。详细字段见[主菜单协议](biglybt-api.md#普通顶栏的真实主菜单)。

侧栏和状态栏右键直接列出[宿主命令](images/inline-menu-zh.png)，保留已有级联与分隔线后的网页附加操作。省去的是「宿主菜单」中间层。读取这类宿主上下文菜单需要控制权，详见[导航与状态栏](biglybt-native-navigation.md#导航树和底栏右键)。

## 上游源码对照

以下位置相对于 BiglyBT 4.2.0.0 的 `uis/src/com/biglybt/ui/swt/`。原生菜单由 SWT 在打开时构造，PIF 仅暴露插件提供的部分。能在服务端独立执行的内置操作由 `HostMenuBuiltins` 映射。

| 入口 | 上游代码 | WebUI 可用操作 |
| --- | --- | --- |
| 真实主菜单 | `shells/main/MainMenuV3.java`、`mainwindow/PluginsMenuHelper.java` | 从宿主读取完整菜单栏。隔离宿主显示文件、查看、社区、工具、帮助。主窗口实际注册情况决定插件入口及其他可用项 |
| 回退主菜单 | 插件的 `HostMenuBuiltins`、`HostMenuPlugins` | 打开种子文件或链接，全部开始、停止、暂停和恢复，切换备用速度及修改当前限速，打开设置、统计和关于窗口，补充动态插件项 |
| 下载任务 | `mainwindow/MenuFactory.java` 的种子菜单和 `TorrentUtil.fillTorrentMenu` | 开始、暂停与恢复、停止、强制开始、队列位置、每个任务的上下行限速、分类、标签、显示名称、更改保存目录、更新 Tracker、强制校验、确认移除并保留下载数据 |
| 文件 | `views/FilesViewMenuUtil.java` 的 `changePriority`、`changePriorityManual` 和 `changePriorityAuto` | 最高、高、普通、低、跳过、数字优先级和按选择顺序排列优先级，确认后在原目录重命名单个文件 |
| Peer | `views/PeersViewBase.java` 和 `views/PeersView.java` | 优先连接、做种时阻止上传、每个 Peer 的上下行限速、确认断开或在宿主全局封禁所选 IP 地址 |

数值限速使用 KiB/s，0 表示不限速。自动文件优先级按选中顺序递减，最低一项高于未选中且未跳过的文件。原版 qBittorrent 的优先级列只有四档，负值和其他自定义数值可在 BiglyBT 菜单的数字输入框中查看。分类和手动标签各展示前 256 个，带逗号或首尾空白的标签无法由现有 WebAPI 无损地单独修改，因而省略。

更改保存目录要求选择宿主机的绝对路径并确认。操作沿用 `torrents/setLocation` 的逻辑，关闭所选任务的自动管理。使用临时下载目录的未完成任务会在完成后移入新路径。

## 「查看」中的插件视图

在已加载相应插件的 BiglyBT 4.2.0.0 图形宿主中，下面 11 个入口位于「BiglyBT → 查看」。逐项调用实际菜单监听器，核对宿主选中项或新窗口与可见画面，退出控制后立即选择下一项。`tools/check_plugin_views.py` 在隔离宿主 29837 上全部通过。

| 菜单项 | 宿主结果 |
| --- | --- |
| 标签概览、标签探索、聊天概览 | 打开各自的概览或探索视图 |
| 已存档的下载、下载历史、全部 Tracker | 宿主选中各自的列表 |
| 全部节点、全部区块、所有分块 | 分别选中 `AllPeersView`、`AllPiecesView`、`AllBlocksView` |
| 磁盘 | 选中「磁盘活动」`DiskOps` |
| 种群发现 | 显示宿主欢迎窗口，验证止于此处，未接受协议或启用服务 |

聊天与种群发现等可选入口取决于插件注册情况。真实主菜单遵循宿主自己的确认和交互流程。「插件」「插件工具」这两个合成分组仅属于 `scope=main` 回退路径。该路径按 `setDisposeWithUIDetach(UIT_SWT)` 区分桌面依赖，关闭转发后隐藏 SWT 操作。已知 `MainMDISetup` 视图入口可直接定位到固定目标，其他插件回调保留确认步骤。

## 回退主菜单与表格中的 PIF 插件项

`HostMenuPlugins` 对照 `MenuBuildUtils.java` 和 `views/table/impl/TableViewSWT_Common.java` 处理可见性、用户模式、启用状态、普通项、复选项、单选项、分隔符及多级子菜单。这组普通 PIF 菜单不要求桌面环境。SWT 菜单的图标和快捷键提示由单独的窗口与导航接口提供。

| scope | 普通 PIF 菜单及填充目标 | 表格目标 |
| --- | --- | --- |
| `main` | `mainmenu`、`tools`，目标为 null | 无 |
| `download` | `torrentmenu`、`download_context`，目标为选中任务的 `Download[]` | `MyLibrary.small`、`MyLibrary.big`，全部已完成或全部未完成时再查询对应的 `MySeeders` 或 `MyTorrents` 及其大图标版本 |
| `file` | `file_context`，目标为 `DiskManagerFileInfo[]` | `Files` |
| `peer` | 全局菜单，目标为 `TableRow[]` | `Peers`、`AllPeers` |

宿主注册表会同时返回全局项，同一实例只展示一次。表格插件收到 `TableRow[]`，每行提供表 ID、选区内的序号、选中状态、临时属性和实际 PIF 数据对象。没有桌面表格视图、单元格和鼠标事件。依赖特定桌面表格或其他非 SWT 界面的操作仍需要对应原生上下文。没有有效勾选状态、未知样式、构建失败或没有可用子项时也显示原因。单次展开最多处理 384 个插件项目和六级子菜单。

在上游 `core/src/com/biglybt/` 中，`pif/ui/menus/MenuManager.java` 只能按给定菜单和资源键查找。枚举需要 `ui/common/util/MenuItemManager` 和 `ui/common/table/impl/TableContextMenuManager`。填充、取得子菜单构建器、多选与逐项分派依赖 `pifimpl/local/ui/menus/MenuItemImpl`。动态子菜单在临时父项下构造，表格菜单用 `TableContextMenuItemImpl`，避免清空正在使用的桌面子菜单。依赖原父项对象身份或原生窗口的构建器可能无法提供子项。

PIF 不声明每个监听器的界面依赖。填充和构建使用安装在宿主内的插件代码，选择回调必须在 WebUI 明确确认后才分派。BiglyBT 的 `invokeListenersMulti` 先分派多选，再按对象逐个分派，宿主内部捕获监听器异常。因此响应只确认已将操作发送给插件。插件内部的弹窗、异步处理及最终效果无法通用验证。

## `menus/list` 与 `menus/invoke` 的选区和调用保护

- `HostMenuSelection` 按当前宿主列表解析任务哈希，排除元数据占位任务。禁止 `all`、重复目标、混用不同上下文及空选区。单次最多选择 1024 项。文件和 Peer 限定在同一个任务，Peer 键沿用同步接口，包括带方括号的 IPv6 和 I2P 地址。已断开、重连或无法唯一识别的连接不能沿用旧菜单。
- `HostMenus` 为每项生成随机编号。只有当前可执行的服务端动作才登记。编号绑定会话、菜单快照、选区顺序和对象，两分钟内有效，最多保留 96 组。每个动作编号只消费一次，提交失败后可重新打开菜单。
- 调用时重新解析活动对象和文件链接路径，重建对应动作并复查父级、文字、勾选状态、输入约束及确认要求。插件卸载或替换后，同名新插件无法取得先前的动作。服务端不接受客户端指定的类名、方法名或调用路径。
- 批量操作遵循宿主逐项执行的行为，个别项失败时，先前成功的操作可能已经生效。打开资源管理器、启动本地程序等需要桌面的操作显示禁用原因。另行授权的[完整窗口模式](../SWT-RENDERING-PLAN.md)通过宿主菜单栏和窗口内的右键菜单执行实际操作。已在真实 BiglyBT 媒体库打开任务菜单，通过帮助菜单打开和关闭“关于”子窗口。操作系统托盘、外部程序和系统选择器不转发。

## 隔离宿主验证

图形宿主 29837 的 `tools/check_window_menubar.py` 已逐层比对「文件 → 打开」及其子项、查看菜单勾选和帮助菜单。检查包括展开期间不持有租约、定时刷新、Esc 关闭后旧令牌返回 409，以及点击「关于 BiglyBT」后真实子窗口可见、关闭并退出。`tools/check_inline_menu.py` 另验证聊天、媒体库和标签菜单在刷新后保留展开层级与焦点。以上检查与下述无头回退路径分开执行。

2026-12-12 在 BiglyBT 4.2.0.0 无头宿主 `.verification/primary` 的本机 29832 端口执行 `python tools/check_host_menus.py`。四组检查均通过。主会话报告 `.verification/primary/host-menus.json` 记录 94 个 HTTP 请求，另一个会话单独验证越权拒绝。测试使用随机命名的私有种子、回环 Tracker 与本地做种端，结束后移除测试任务。

| 检查组 | 验证结果 |
| --- | --- |
| `main_menu` | 检查六个浏览器入口。通过真实 PIF 动态子菜单切换并恢复 `Fixture toggle`，核对回调写出的值。拒绝错误 HTTP 方法、任意资源名、其他会话、缺少确认、重复提交与旧勾选状态 |
| `download_menu` | 修改显示名称和上传限速，经确认更换宿主机保存目录，读取 WebAPI 核对结果。拒绝重复哈希、跨选区调用、过期名称、负限速、相对路径、未确认的移除以及已移除任务的旧操作 |
| `file_menu` | 表格插件收到的首个文件索引随选区变换。验证高优先级、负数优先级、自动排列和同级文件重命名，拒绝无效索引、交换选区顺序、批量重命名、路径穿越和过期文件操作 |
| `peer_menu` | 在真实回环连接上修改上传限速及优先连接并重新读取。验证断开需确认、封禁显示提示和任务停止后的旧动作失效 |

检查没有执行全局开始或停止、永久 IP 封禁，也没有使宿主桌面打开外部程序。第三方插件依赖原生窗口时的具体交互仍由该插件决定。
