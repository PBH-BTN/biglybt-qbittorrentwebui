# BiglyBT 菜单覆盖

[扩展计划](../BIGLYBT-WEBUI-PLAN.md) · [界面范围](biglybt-views-coverage.md) · [扩展接口](biglybt-api.md) · [验证记录](verification.md)

WebUI 在 BiglyBT 主入口以及任务、文件、Peer 的右键菜单中请求当前菜单。每次打开都重新读取宿主状态。内置操作使用 PIF 或本项目已有的 WebAPI 处理器，安装的插件则由宿主注册表动态发现。内置文案按 WebUI 的中英文切换，插件文案保留宿主返回的语言。

## 上游源码对照

以下位置相对于 BiglyBT 4.2.0.0 的 `uis/src/com/biglybt/ui/swt/`。原生菜单由 SWT 在打开时构造，PIF 仅暴露插件提供的部分。能在服务端独立执行的内置操作由 `HostMenuBuiltins` 映射。

| 入口 | 上游代码 | WebUI 可用操作 |
| --- | --- | --- |
| 主菜单 | `shells/main/MainMenuV3.java`、`mainwindow/PluginsMenuHelper.java` 的 `buildToolsMenu` 和 `buildViewMenu` | 打开种子文件或链接，全部开始、停止、暂停和恢复，切换备用速度及修改当前限速，打开 BiglyBT 设置、WebUI 首选项、统计和关于窗口 |
| 下载任务 | `mainwindow/MenuFactory.java` 的种子菜单和 `TorrentUtil.fillTorrentMenu` | 开始、暂停与恢复、停止、强制开始、队列位置、每个任务的上下行限速、分类、标签、显示名称、更改保存目录、更新 Tracker、强制校验、确认移除并保留下载数据 |
| 文件 | `views/FilesViewMenuUtil.java` 的 `changePriority`、`changePriorityManual` 和 `changePriorityAuto` | 最高、高、普通、低、跳过、数字优先级和按选择顺序排列优先级，确认后在原目录重命名单个文件 |
| Peer | `views/PeersViewBase.java` 和 `views/PeersView.java` | 优先连接、做种时阻止上传、每个 Peer 的上下行限速、确认断开或在宿主全局封禁所选 IP 地址 |

数值限速使用 KiB/s，0 表示不限速。自动文件优先级按选中顺序递减，最低一项高于未选中且未跳过的文件。原版 qBittorrent 的优先级列只有四档，负值和其他自定义数值可在 BiglyBT 菜单的数字输入框中查看。分类和手动标签各展示前 256 个，带逗号或首尾空白的标签无法由现有 WebAPI 无损地单独修改，因而省略。

更改保存目录要求选择宿主机的绝对路径并确认。操作沿用 `torrents/setLocation` 的逻辑，关闭所选任务的自动管理。使用临时下载目录的未完成任务会在完成后移入新路径。

## PIF 插件菜单

`HostMenuPlugins` 对照 `MenuBuildUtils.java` 和 `views/table/impl/TableViewSWT_Common.java` 处理可见性、用户模式、启用状态、普通项、复选项、单选项、分隔符及多级子菜单。插件给出的图标、桌面快捷键和专用部件不随菜单传输。

| scope | 普通 PIF 菜单及填充目标 | 表格目标 |
| --- | --- | --- |
| `main` | `mainmenu`、`tools`，目标为 null | 无 |
| `download` | `torrentmenu`、`download_context`，目标为选中任务的 `Download[]` | `MyLibrary.small`、`MyLibrary.big`，全部已完成或全部未完成时再查询对应的 `MySeeders` 或 `MyTorrents` 及其大图标版本 |
| `file` | `file_context`，目标为 `DiskManagerFileInfo[]` | `Files` |
| `peer` | 全局菜单，目标为 `TableRow[]` | `Peers`、`AllPeers` |

宿主注册表会同时返回全局项，同一实例只展示一次。表格插件收到 `TableRow[]`，每行提供表 ID、选区内的序号、选中状态、临时属性和实际 PIF 数据对象。没有桌面表格视图、单元格和鼠标事件。明确绑定本机 UI 或现有桌面表格的菜单会禁用。没有有效勾选状态、未知样式、构建失败或没有可用子项时也显示原因。单次展开最多处理 384 个插件项目和六级子菜单。

在上游 `core/src/com/biglybt/` 中，`pif/ui/menus/MenuManager.java` 只能按给定菜单和资源键查找。枚举需要 `ui/common/util/MenuItemManager` 和 `ui/common/table/impl/TableContextMenuManager`。填充、取得子菜单构建器、多选与逐项分派依赖 `pifimpl/local/ui/menus/MenuItemImpl`。动态子菜单在临时父项下构造，表格菜单用 `TableContextMenuItemImpl`，避免清空正在使用的桌面子菜单。依赖原父项对象身份或原生窗口的构建器可能无法提供子项。

PIF 不声明每个监听器的界面依赖。填充和构建使用安装在宿主内的插件代码，选择回调必须在 WebUI 明确确认后才分派。BiglyBT 的 `invokeListenersMulti` 先分派多选，再按对象逐个分派，宿主内部捕获监听器异常。因此响应只确认已将操作发送给插件。插件内部的弹窗、异步处理及最终效果无法通用验证。

## 选区和调用保护

- `HostMenuSelection` 按当前宿主列表解析任务哈希，排除元数据占位任务。禁止 `all`、重复目标、混用不同上下文及空选区。单次最多选择 1024 项。文件和 Peer 限定在同一个任务，Peer 键沿用同步接口，包括带方括号的 IPv6 和 I2P 地址。已断开、重连或无法唯一识别的连接不能沿用旧菜单。
- `HostMenus` 为每项生成随机编号。只有当前可执行的服务端动作才登记。编号绑定会话、菜单快照、选区顺序和对象，两分钟内有效，最多保留 96 组。每个动作编号只消费一次，提交失败后可重新打开菜单。
- 调用时重新解析活动对象和文件链接路径，重建对应动作并复查父级、文字、勾选状态、输入约束及确认要求。插件卸载或替换后，同名新插件无法取得先前的动作。服务端不接受客户端指定的类名、方法名或调用路径。
- 批量操作遵循宿主逐项执行的行为，个别项失败时，先前成功的操作可能已经生效。打开资源管理器、启动本地程序等需要桌面的操作显示禁用原因。独立视图、任意原生对话框、托盘、窗口管理和桌面绘制不在本轮范围内。

## 隔离宿主验证

2026-12-12 在 BiglyBT 4.2.0.0 无头宿主 `.verification/primary` 的本机 29832 端口执行 `python tools/check_host_menus.py`。四组检查均通过。主会话报告 `.verification/primary/host-menus.json` 记录 94 个 HTTP 请求，另一个会话单独验证越权拒绝。测试使用随机命名的私有种子、回环 Tracker 与本地做种端，结束后移除测试任务。

| 检查组 | 验证结果 |
| --- | --- |
| `main_menu` | 检查六个浏览器入口。通过真实 PIF 动态子菜单切换并恢复 `Fixture toggle`，核对回调写出的值。拒绝错误 HTTP 方法、任意资源名、其他会话、缺少确认、重复提交与旧勾选状态 |
| `download_menu` | 修改显示名称和上传限速，经确认更换宿主机保存目录，读取 WebAPI 核对结果。拒绝重复哈希、跨选区调用、过期名称、负限速、相对路径、未确认的移除以及已移除任务的旧操作 |
| `file_menu` | 表格插件收到的首个文件索引随选区变换。验证高优先级、负数优先级、自动排列和同级文件重命名，拒绝无效索引、交换选区顺序、批量重命名、路径穿越和过期文件操作 |
| `peer_menu` | 在真实回环连接上修改上传限速及优先连接并重新读取。验证断开需确认、封禁显示提示和任务停止后的旧动作失效 |

检查没有执行全局开始或停止、永久 IP 封禁，也没有使宿主桌面打开外部程序。第三方插件依赖原生窗口时的具体交互仍由该插件决定。
