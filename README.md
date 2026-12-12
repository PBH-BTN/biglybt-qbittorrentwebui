# BiglyBT qBittorrent WebUI

一个 BiglyBT 插件，将 qBittorrent v5 的 WebUI 带到 BiglyBT。

使用其它 BT 工具总是念念不忘 qBittorrent 流畅和易用的 WebUI？或者 BiglyBT 只有 GUI 没有 WebUI 导致出门在外手机很难操作？那么这个插件就是你需要的了！

## 特性

* 实现了大部分 qBittorrent 的 WebAPI，在大部分第三方软件都可以作为 qBittorrent 下载器添加
* 移植了 qBitorrent 简单易用的 WebUI，并在此基础上集成了 BiglyBT 的独特菜单/设置项，甚至是 SWT 组件转发
* 通过 WebUI 直接控制 BiglyBT 的 GUI，而无需费劲连接 VNC

## 截图

<img width="2559" height="1403" alt="4c89a2851a49eeb5ab1ad611a6f72188" src="https://github.com/user-attachments/assets/6475c95a-aeb2-4376-8d97-6e9f326b578b" />

<img width="2557" height="1395" alt="47ea4fce07020c2bb81aa6322962b9cc" src="https://github.com/user-attachments/assets/89599bfa-84c8-473a-b448-18949594d2f0" />

<img width="2208" height="1327" alt="d8b7f20a895be8cb416e11d7040ae4d6" src="https://github.com/user-attachments/assets/3fc014c5-caa1-46d7-8c01-df6dfa140306" />

<img width="2555" height="1251" alt="7f0a0dbcfbc480fc93a2273b684ccf0c" src="https://github.com/user-attachments/assets/e0a92dd7-e615-4b91-aa8d-034711b2e99f" />

<img width="1739" height="1164" alt="2d6790bd91c06f631922aa576f519397" src="https://github.com/user-attachments/assets/452dd925-48ad-467d-a9e3-9034c8fff53f" />

<img width="2560" height="1407" alt="69f57c28e6287784d052aab33dd5259b" src="https://github.com/user-attachments/assets/cc89c18f-246c-495e-b472-a039b4263e32" />

<img width="628" height="372" alt="f440968478abac2759a451d374ab7e25" src="https://github.com/user-attachments/assets/0c59e27e-2a49-47ef-8d98-3af31ebb22c0" />

## 下载

https://github.com/PBH-BTN/biglybt-qbittorrentwebui/releases

使用此插件时，需要 Java 17 或者更高版本的 Java 运行时启动 BiglyBT。

---

原始 README：

把 qBittorrent 5.3.1 的 WebUI 和 WebAPI 兼容层运行在 BiglyBT 中。种子、文件、速度和连接由当前 BiglyBT 实例管理，无需同时启动 qBittorrent。目标宿主为 BiglyBT 4.2.0.0，Java 17 及以上。

## 界面预览

[登录页](docs/images/login-zh.png)与[关于页](docs/images/about-zh.png)使用 BiglyBT 名称和图标。关于页展示真实的 BiglyBT 版本，并注明本 WebUI 基于 qBittorrent WebUI 修改而来。兼容 API 报告的版本仍为 qBittorrent 目标版本。

在 **帮助 → 关于 BiglyBT** 中，[作者](docs/images/credits-zh.png)按插件、BiglyBT 和原版 WebUI 列出贡献者。[使用的软件](docs/images/runtime-zh.png)展示运行环境及随插件打包的主要依赖版本。[许可证](docs/images/license-zh.png)分别说明 BiglyBT 核心和上游 WebUI 的许可，可离线展开 GPL 全文及上游例外条款。

在完整窗口控制权限下，顶部 **BiglyBT** 显示当前主窗口的真实菜单。网页还在分隔线后提供 **BiglyBT 设置**、**窗口控制与渲染设置** 和 **WebUI 首选项**。

![中文 WebUI 的 BiglyBT 菜单](docs/images/menu-zh.png)

在左侧选择章节，右侧可以搜索、修改和重置设置。下图展示了传输限速和上传槽位。

![BiglyBT 传输设置与章节树](docs/images/host-settings-zh_CN.png)

普通传输页保留原有筛选器、页签和状态栏，BiglyBT 导航与任务视图排在原版功能之后。

![普通页的原版筛选器与 BiglyBT 任务视图](docs/images/swt-details-zh.png)

进入 **控制 BiglyBT** 时，WebUI 临时收起四周栏位，显示完整主窗口和其他 BiglyBT 窗口。右上角 **退出控制** 返回原页面，不会关闭宿主。

![完整 BiglyBT 主窗口](docs/images/swt-main-zh.png)

![在主窗口之上打开的关于对话框](docs/images/swt-dialog-zh.png)

任务右键菜单使用 BiglyBT 提供的图标。菜单展开期间，每 500 毫秒检查可用性、图标、复选、单选和子菜单的变化。禁用项灰显，提交操作时宿主会再次核对当前状态。

![任务右键菜单中的图标和禁用项](docs/images/swt-context-zh.png)

在本次测试的 BiglyBT 窗口中，**BiglyBT → 查看** 可以打开标签概览、下载历史、全部 Tracker 和磁盘活动。菜单随宿主布局、语言与插件动态变化。侧栏和底栏的右键菜单直接列出宿主命令，保留原有子菜单和网页动作。底栏右对齐，原版功能排在前面。

![状态栏](docs/images/footer-zh.png)

单击右下角通知计数即可翻页、展开详情或标记当前及之前的通知为已读。关闭小窗保留未读状态。右键选择「在 BiglyBT 中打开」仍能使用[原生通知窗口](docs/images/notification-zh.png)。

![右下角通知与详情](docs/images/notification-details-zh.png)

[进度报告](docs/images/progress-zh.png) · [聊天右键菜单](docs/images/inline-menu-zh.png) · [好友配置帮助链接](docs/images/friends-zh.png) · [访问模式](docs/images/desktop-defaults-zh.png)

![WebUI 插件菜单](docs/images/plugins-main-zh.png)

## 安装

在 [GitHub Actions 的 CI 页面](https://github.com/PBH-BTN/biglybt-qbittorrentwebui/actions/workflows/ci.yml) 打开对应提交的成功运行记录，从 **Artifacts** 下载 `qbtwebui-<提交 SHA>`。解压后可用 `sha256sum -c SHA256SUMS` 核对 JAR，在 Windows 上可用 `Get-FileHash .\qbtwebui_*.jar` 对照校验文件。

1. 从 BiglyBT 的插件安装向导选择最新的 `qbtwebui_<版本>.jar`，保留原文件名。也可完全退出 BiglyBT 后，在用户配置目录的 `plugins/qbtwebui` 下手动替换 JAR。升级时保留原有的 `state` 目录。若之前覆盖同名 JAR 后提示无法读取 `plugin.properties`，请先完全退出 BiglyBT 再安装新版。
2. 启动 BiglyBT，在 **工具 → 选项 → 插件 → qBittorrent WebUI** 查看监听状态和本次临时密码。无头实例可查看 qBittorrent WebUI 日志。默认用户为 `admin`，首次未设置密码时临时密码随启动生成。
3. 访问 [本机 WebUI](http://127.0.0.1:18080/)。通过插件设置输入新密码并应用，或在 WebUI 的选项中修改密码。如有端口冲突，从本机插件设置调整。
4. 如需远程管理，先配置长期密码，再设置 HTTPS、允许的主机名和监听地址。仅信任实际使用的反向代理。API Key、会话以及可绕过登录的地址都能访问宿主管理功能。保持登录验证、来源校验和点击劫持防护开启。请保护包含配置和 Cookie 的用户目录。

## 使用

- 顶部 **BiglyBT → BiglyBT 设置** 打开原生设置。未连接图形界面或无法使用宿主菜单时，入口在 **BiglyBT → 工具** 下。通过章节树和搜索定位选项。窗口中的用户模式仅改变显示范围，真正的宿主用户模式在对应章节修改。
- 编辑后在当前章节应用，可逐项恢复已覆盖的默认值。正在编辑时其他客户端修改同一设置，会提示冲突。请核对双方的值后再决定。原生监听器可能联动调整相关设置。
- 右击任务、文件或 Peer，选择 BiglyBT 查看相应操作。目录选择器列出 **BiglyBT 所在机器** 上的路径。安装的插件可注册自己的菜单，执行前请核实动作及目标。
- 原版的 **工具 → 选项** 继续负责 qBittorrent 偏好。高级标签页保留适用的 10 项。原生菜单、插件参数的可用性随系统、用户模式和已安装插件变化。无法用表单表达的自绘项目可按授权使用 SWT。
- 兼容接口使用 `/api/v2/`。新的 [BiglyBT API](docs/biglybt-api.md) 使用 `/api/biglybt/v1/`，共用登录。自定义替代 WebUI 需自行接入扩展接口。

### SWT 转发与访问控制

- 在 **工具 → 选项 → 插件 → qBittorrent WebUI → 控制 BiglyBT** 设置本机授权上限。**本机授权上限和 WebUI 访问模式均默认使用完整窗口控制**。未保存过这两项的安装也会采用新默认值。已有明确设置和已撤销的授权会保留。密码登录用户可操作真实 BiglyBT 窗口，请仅向可信用户开放。可以在本机改为交互式视图、只读视图或关闭。
- 在 WebUI 的 **BiglyBT → 窗口控制与渲染设置** 打开[同一组设置](docs/images/swt-settings-zh.png)。**允许 SWT 转发** 默认开启。关闭后撤销正在使用的控制权并清空画面，隐藏转发入口，保留普通网页和设置。重新开启沿用已保存的权限和模式。要取消本机授权，使用 **撤销控制授权**。
- **转发 SWT 时包含背景** 默认关闭。透明模式保留图标、表格和文本等内容。宿主控制台、地图等视图按当前选择与宿主实际注册情况出现。点击画面后可用鼠标、[右键](docs/images/swt-context-zh.png)、滚轮和键盘，按 Shift+Esc 退出输入。
- 可见画面每 5 秒兜底刷新，指针悬浮时可点击右上角按钮手动刷新。输入与重绘立即触发更新，单张画面最多每秒 5 帧。局部变化用无损 WebP 矩形传递，画面不变时省略图片。
- 纯无头 BiglyBT 可使用 WebAPI、网页表单及 PIF 数据。SWT 视图需要宿主已加载 SWT 并连接图形环境。离屏渲染仍需要 Display。没有物理显示器的 Linux 主机可使用虚拟显示环境，见 [SWT Display](https://help.eclipse.org/latest/topic/org.eclipse.platform.doc.isv/reference/api/org/eclipse/swt/widgets/Display.html) 和 [Eclipse 的 Xvfb 说明](https://eclipse.dev/escet/development/index-single-page.html)。

## 构建

[CI 工作流](.github/workflows/ci.yml) 在推送、拉取请求及手动触发时运行。它会检查前端资源与导入脚本使用的文件是否一致，校验 BiglyBT 4.2.0.0 发行包的 SHA-256，用 Gradle 构建插件，并在隔离的无头实例中测试 WebAPI 和宿主设置。通过后上传插件 JAR 与 `SHA256SUMS`。SWT 窗口交互仍需在图形环境中单独验证。

项目使用 Gradle Wrapper 9.2.1 和 JDK 17+。准备 BiglyBT 4.2.0.0 的 `BiglyBT.jar` 与 `swt.jar` 后，在项目根目录执行以下 PowerShell 命令。

```powershell
New-Item -ItemType Directory -Force .deps
Copy-Item -LiteralPath 'C:\Program Files\BiglyBT\BiglyBT.jar' -Destination .deps/host.jar
Copy-Item -LiteralPath 'C:\Program Files\BiglyBT\swt.jar' -Destination .deps/swt.jar
.\gradlew.bat clean build
```

在 Linux 或 macOS 上使用 `./gradlew clean build`。也可用 `-Pbiglybt.jar=<路径>` 和 `-Pswt.jar=<路径>` 指定编译依赖。安装包输出到 `build/libs/qbtwebui_<版本>.jar`。Gradle 将 UTC 构建时间追加到基础版本号，格式为 `0.1.1.yyyyMMdd.HHmmss`，同时写入文件名和包内 `plugin.properties`。这样升级时宿主会使用新的 JAR 路径。构建会检查插件入口、语言包、WebUI 资源和依赖隔离。集成测试单独运行，见[验证记录](docs/verification.md)。

Gradle 的 `group` 与 Java 包名均为 `com.ghostchu.biglybtplug.qbtwebui`。插件 ID 仍为 `qbtwebui`。宿主和 SWT 仅在编译时使用，Gson 随插件重定位。构建使用仓库内的 WebUI 资源，无需克隆上游。

WebUI 资源已随源代码提供。更新扩展前端时修改 `tools/biglybt/` 后运行 `py -3 tools/patch-biglybt.py`。完整重新导入时，将 qBittorrent 固定在 [5.3.1 对应提交](https://github.com/qbittorrent/qBittorrent/tree/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0)，运行 `py -3 tools/import-webui.py <源码目录>`，自动应用设置和菜单两组补丁。脚本要求 Python 3.10+。

## 兼容性及维护

- **迭代中** · [交互式 SWT 视图与控制 BiglyBT](SWT-RENDERING-PLAN.md) · [WebUI 原生侧边栏与状态栏](docs/biglybt-native-navigation.md)
- [BiglyBT 扩展计划](BIGLYBT-WEBUI-PLAN.md) · [设置覆盖](docs/biglybt-settings-coverage.md) · [菜单覆盖](docs/biglybt-menus-coverage.md) · [界面范围](docs/biglybt-views-coverage.md)
- [qBittorrent 移植计划](PLAN.md) · [WebAPI 逐项清单](docs/webapi-coverage.md) · [偏好映射](docs/settings.md)
- [限制与复核](feature-not-available.md) · [内部调用](docs/internal-usage.md) · [开发约定](AGENTS.md)

上游 WebUI 的作者、版权及许可保留在 [META-INF](src/main/resources/META-INF) 和对应资源头部。参见 [qBittorrent 的许可说明](src/main/resources/META-INF/qBittorrent-COPYING) 及 [GPLv3](src/main/resources/META-INF/COPYING.GPLv3)。HTTP 和 HTTPS 服务均使用 [Javalin](https://javalin.io/documentation) 和 Jetty。Javalin、Gson、Jakarta Mail 和 Activation 等依赖版本及重定位配置见 [build.gradle](build.gradle)。
