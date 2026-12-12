# 验证记录

2026-12-13，Windows、JDK 21（编译目标 Java 17）、Gradle Wrapper 9.2.1、BiglyBT 4.2.0.0、Python 3.15、Playwright Chromium。使用本地独立配置和生成的测试数据。所有下载和变更都限定在测试宿主。未在用户日常实例安装或修改设置。

## Gradle 构建、窗口菜单与超链接

`gradlew.bat clean build` 与缓存依赖后的 `gradlew.bat --offline clean build` 生成相同 JAR。Gradle 的 `group` 为 `com.ghostchu.biglybtplug.qbtwebui`，入口类为 `com.ghostchu.biglybtplug.qbtwebui.WebPlugin`，插件 ID 为 `qbtwebui`。`verifyPlugin` 检查语言包、入口类、WebUI、Javalin 和 Gson 重定位，并排除宿主类。host、primary、browser、swt、studio、defaults 六个隔离实例实际加载的 SHA-256 均为 `b5bf27f547ead157a8a62bfd433c6389b96b92cb9e0b729463a5721e9339f04d`。

| 脚本 | 结果和范围 |
| --- | --- |
| `check_settings_links.py` | 简体中文与英文各扫描 52 个章节入口及 785 个字段，包含测试模型及偏好跳转入口。核对[好友](images/friends-zh.png)的公共和匿名链接、[高级连接](images/network-help-zh.png)中的两条链接、禁用联动、多链接、换行、后缀、筛选、代理占位符和输入值。匿名配置在此宿主不可用，测试核对了禁用状态 |
| `check_window_menubar.py`、`check_plugin_views.py` | 真实 [SWT 主菜单](images/menu-zh.png)逐层对照，浏览未取得控制权，打开并关闭宿主关于窗口后可继续用菜单。通过[查看菜单](images/plugins-main-zh.png)依次进入 11 个宿主视图，确认实际选中项和返回，包含[磁盘活动](images/plugins-disk-zh.png)。种群发现仅验证进入视图和首次引导 |
| `check_inline_menu.py` | [聊天右键](images/inline-menu-zh.png)、媒体库和标签直接显示宿主命令，复核普通轮询和完整刷新后的层级、禁用项、焦点和 WebUI 动作 |
| `check_status_windows.py --mark-fixture` | [通知小窗](images/notification-details-zh.png)可翻页、展开和收起，两条测试链接均被浏览器本地拦截。关闭保留未读，右键可进[宿主窗口](images/notification-zh.png)。核对两条本地消息后标记已读，未处理其他通知 |
| `check_swt_links.py` | [独立测试窗](images/swt-links-fixture.png)使用真实 Link、Label、CLabel。4 次点击在浏览器打开并被本地拦截，9 个负例未产生链接，两个链接的输入批次结果保留。未声称覆盖任意第三方自绘区域或所有字体的边界 |
| 其他回归 | `check_branding.py`、`check_host_config.py`、`check_host_settings_ui.py`、`check_host_menus.py`、`check_navigation.py`、`check_plugin_menu_state.py`、`check_swt_menu_state.py`、`check_swt_forwarding.py`、`check_desktop_defaults.py`、`check_swt_delta.py` 和 `check_desktop_browser.py` 通过。最后一项包括真实无头会话与模拟窗口场景 |

以下保留迁移前的历史实测数据。当前构建步骤见 [README](../README.md#构建)。

## 关于 BiglyBT 的三个页签

当时的构建成功。构建输出和 primary 隔离实例加载的 JAR 的 SHA-256 均为 `2494494f884cf1532bbbf4e1ab0a3ffdcea89d8544a2e9230b16077a910a4d55`。本轮复测登录页和关于页，其他功能的验证对应下方各自的构建。

`py -3 tools/check_branding.py` 用 Chromium 在英文和简体中文界面登录，通过帮助菜单打开关于窗口，依次切换六个页签，检查横向溢出和脚本错误。测试后已还原原来的语言。

| 页签 | 验证内容 |
| --- | --- |
| [作者](images/credits-zh.png) | 核对插件、BiglyBT 和原始 WebUI 署名，展开的上游名单与 `META-INF/AUTHORS` 一致 |
| [使用的软件](images/runtime-zh.png) | 对照宿主版本、平台、Java、插件清单、打包的 Javalin、Jetty、Gson、Angus Mail 和 Activation 元数据以及浏览器加载的 MooTools 版本。无 Qt、libtorrent 和上游数据库说明 |
| [许可证](images/license-zh.png) | 分别展开和收起两个 GPL 全文及上游许可声明，与 `COPYING.GPLv2`、`COPYING.GPLv3` 和 `qBittorrent-COPYING` 逐份比对 |

另在临时目录用固定版本的 qBittorrent 全新导入，再重复执行 `patch-branding.py`。两次生成的 15 个相关文件均与工作区逐字节一致。

## 前一版顶栏、状态窗口、访问模式与登录页

该版 `qbtwebui_0.1.0.jar`、构建输出与 studio、swt、defaults、primary、browser 五个测试实例加载的 SHA-256 均为 `2ed354a9e22d0b470e39df3553c3aa9e247f49aeb00decfd37ff88c664c33d22`。当时构建成功，有重复依赖元数据提示。仅使用隔离配置和本机回环端口。

| 范围 | 实测结果 |
| --- | --- |
| 顶栏 | `check_plugin_views.py` 在 旧版的 BiglyBT 插件菜单 逐个点击 11 项。10 个内置入口及种群发现全部选中对应宿主视图，核对了实际选中项、画面、退出和下一次点击。[磁盘活动](images/plugins-disk-zh.png)通过。隔离实例仅复制 aercm 1.4.4 和 azmsgsync 1.0 的程序包与插件清单。种群发现首次引导通过标题栏关闭，未确认 Tracker 来源或服务许可 |
| 状态栏 | `check_status_windows.py --require-alert` 验证[底栏](images/footer-zh.png)在 1560 像素宽页面上距右侧 4 像素。[进度窗口](images/progress-zh.png)和[通知](images/notification-zh.png)均可打开、关闭及返回。通知使用隔离宿主的真实提醒窗口和本地测试消息。另核对了正文像素，防止只显示底部按钮。附加点击核对无未读时打开聊天概览，DHT 选中统计下的分布式数据库，遥控连接打开选项窗口 |
| 授权 | `check_desktop_defaults.py` 在 29838 的 defaults 配置读取 [PIF 与网页默认值](images/desktop-defaults-zh.png)。本机上限和 WebUI 模式均为 3，未自动占用控制权。改为只读、停用转发、撤销授权之后分别重载插件，三个设置均生效。另运行 `check_plugin_menu_state.py` 验证菜单打开期间图标、勾选、禁用切换，过期动作、未确认与跨会话拒绝，以及在 SWT 线程分派 |
| 品牌 | `check_branding.py` 在 1366 和 375 像素宽页面验证中英文[登录页](images/login-zh.png)。点击帮助菜单打开[关于页](images/about-zh.png)，检查真实版本、修改说明和六个子页签。重新导入和重复运行品牌脚本的相关资源一致 |
| 回归 | `check_swt_menu_state.py`、`check_swt_forwarding.py`、`check_host_menus.py`、`check_desktop_browser.py` 和 `check_navigation.py` 通过，包含 94 个菜单请求、动态状态、开关、原版筛选器、控制页退出恢复及窄屏检查 |

## 上一版完整验证

上版 `qbtwebui_0.1.0.jar` 及 host、swt、studio 隔离宿主加载的 SHA-256 均为 `a7422ea5d21dcecb7befc6fce114d069b2682d4b8d9187f82a94f36c3819f939`。当时构建成功，有重复依赖元数据提示。下列集成检查单独运行。

## 窗口、转发与 Javalin 实测

| 范围 | 结果 |
| --- | --- |
| 真实桌面 | 隔离 Windows 桌面上的 BiglyBT 4.2.0.0 可显示[完整主窗口](images/swt-main-zh.png)和[关于子窗口](images/swt-dialog-zh.png)。选中 Open-Data-Maps 后右键，确认 [10 个宿主图标与 5 个禁用项](images/swt-menu-zh.png)。通过帮助菜单打开、关闭子窗口，退出后回到[原任务与视图](images/swt-details-zh.png) |
| 转发开关 | `check_swt_forwarding.py` 验证本机和网页两端关闭、恢复、已打开窗口退出、关闭后的冷启动、在途及新增请求被拒绝，原版筛选与 PIF 信息保留。单独验证关闭转发和包含背景两个值在插件重载后仍然保留 |
| 控件、菜单和窗口 | `check_swt_controls.py` 使用真实 SWT 测试窗口，覆盖按钮、右键、中文、失焦、透明背景、动态导航、窗口移动及缩放、最小化与还原、模态阻塞、归属过滤。`check_swt_menu_state.py` 在同一菜单保持展开时改变图标、禁用、复选及单选，三次观测耗时 433、524、537 毫秒。强行提交已禁用动作返回 409，未执行选择回调 |
| 视图 | `check_swt_views.py` 在隔离 SWT 容器中检查 38 个视图，含真实回环 Peer、文件、Tracker、统计和日志，保留 81 张 WebP。覆盖任务切换、删除及断连后旧目标失效 |
| 实时重绘 | `check_live_paint.py` 在真实双窗口 SWT 测试容器中连续改变主窗的绘制内容。10 次显示，最小间隔 200.2 毫秒，未出现空白帧，静止子窗没有额外换图，最后颜色与宿主匹配。网络到达时间受操作系统调度影响，另按请求起止区间核对采集限速 |
| 增量传输 | `check_swt_delta.py` 用另一个会话的完整帧逐像素核对 5 次局部重绘。无损 WebP 响应体共 9,496 字节，完整帧共 36,278 字节。本次样本减少 73.82%，不计 HTTP 头。验证 204、失效参考帧恢复及会话隔离 |
| 浏览器与无头 | `check_navigation.py` 通过 6 组导航和共存检查。另在真实桌面的网页侧栏打开媒体库宿主菜单，两次轮询版本稳定，关闭后正常撤销。模拟浏览器帧测试使用独立的 `check_desktop_browser.py`、`check_desktop_delta.py`，用于延迟解码、透明矩形、错误基线与损坏数据恢复 |
| Javalin 7.3.0 | `check_primary.py`、`check_tls.py`、`check_app.py`、`check_settings.py`、`check_client.py`、`check_alignment.py` 验证 HTTP 与 HTTPS 同端口切换、会话、认证、请求来源、第三方客户端、并发及插件重载。核对了 132 个上游动作和 85 个 POST 限制。另在迁移后单独运行 `test_torrents.py`，34 条任务路由共 93 次请求 |

`tools/start-host.ps1 -Name swt` 使用端口 29836，提供测试窗口。需本机授权为完整控制，脚本使用的本机配置键为 `desktop.maximum`。每次只运行一份改变窗口的脚本。`-Name studio` 在 Windows 单独的桌面启动真实 BiglyBT 界面，端口 29837。测试资料放在 `.verification` 各自的目录中，截图精选保存在 `docs/images`。图像验证依赖 Pillow，浏览器测试使用 Playwright Chromium。

## 早期版本的设置与菜单回归

| 范围 | 通过的检查 | 证据 |
| --- | --- | --- |
| 设置模型 | 36 个固定章节和 14 个动态章节，排除测试模型及本插件的跳转项。逐章读取，检查控件唯一性、密码遮蔽和链接类型 | [统计及限制](biglybt-settings-coverage.md)、`tools/check_host_config.py` |
| 设置写入 | 真实 PIF 模型的布尔、范围、列表、密码、依赖、默认值、失效 ID、只读字段、批量校验、旧值冲突。调整宿主模式后连接字段集变化，宿主与 qBittorrent 限速互相读回，重载后桌面设置保留 | `tools/check_host_config.py` |
| 设置浏览器操作 | [中文](images/host-settings-zh_CN.png)与[英文](images/host-settings-en.png)打开设置、章节与参数搜索、模式筛选、编辑应用、原生修改自动回显、冲突时保留草稿、获取服务器值、恢复默认值 | `tools/check_host_settings_ui.py` |
| 菜单接口 | 主菜单、下载、文件、Peer 四组，含 PIF 动态构造及表格回调、失效选择、确认、重放、跨会话拒绝、回环 Peer | [菜单覆盖](biglybt-menus-coverage.md)、`tools/check_host_menus.py` |
| 菜单浏览器操作 | [主菜单](images/menu-zh.png)、[下载右键](images/menu-download.png)、文件和 Peer 菜单。8 次提交、3 次取消，检查重命名、限速、目录选择与移动、文件优先级、真实本地 Peer、动态插件勾选与回调。未见浏览器错误 | `tools/check_host_browser.py` |
| 资源再生成 | 从固定提交导入上游资源并重放补丁，528 个资源文件的内容哈希与导入前相同。再次应用菜单补丁仍相同 | `tools/import-webui.py`、`tools/patch-biglybt.py` |
| 干净安装 | 新建独立宿主，经插件设置保存初始密码及下载目录。生成、添加、启停、移动并删除临时种子，覆盖 34 条路由 | `tools/start-host.ps1 -Name fresh`、`tools/test_torrents.py --root .verification/fresh --port 29835` |

动态插件生命周期测试的首次失败揭示 PIF 仍列出销毁后的模型。修正后，在移除和同名重建两个时点，旧 ID 均返回 404，新模型正常工作。浏览器测试宿主首次出现独立的传入 Peer 端口冲突，改用空闲端口并重启后，重新通过完整浏览器菜单检查。所有测试宿主都已停止。

## 原版兼容层回归

- `check_primary.py`、`check_client.py`、`check_app.py`、`check_settings.py`、`check_tls.py` 通过。覆盖第三方 qbittorrent-api 2026.11.0、登录与 API Key、同步、PIF 双向偏好、监控目录、日志、本地 SMTP、HTTP 与 HTTPS 同端口切换。
- `test_torrents.py`、`test_torrents.py --peer-only`、`test_advanced.py` 通过。覆盖 v1、v2、混合种子、队列、文件操作、Tracker、Web Seed、真实回环传输 32 KiB 及两种删除方式。前期另在完成时执行停止的竞态场景通过 8 轮。
- `test_extras.py` 通过 32 条路由，覆盖本地 RSS、规则、OpenSearch 及制种。`check_browser.py zh_CN`、`check_browser.py en` 和 `check_ui_task.py` 通过原版浏览器偏好与上传、预览、添加、启停流程。
- `check_alignment.py` 对比固定 qBittorrent 源码的控制器和请求方法，校验 132 个动作的鉴权入口、85 个 POST 限制、两条明确返回 501 的种子级 SSL 操作、并发读取及插件重载。逐项脚本索引见 [WebAPI 覆盖](webapi-coverage.md)。
- `check_alignment.py --shutdown` 只在隔离宿主最后运行。没有退出处理者的嵌入程序最初仍保持监听。测试宿主实现接收 PIF 请求的生命周期回调后，已验证同一成品发出关闭请求、断开监听、进程退出。插件不强行终止宿主。

## 复现

先按 [README](../README.md) 构建，准备 Python、Playwright、Chromium、qbittorrent-api 及 OpenSSL。建议使用空测试目录。测试依赖宿主自带的 `commons-cli.jar`。按需将 `-BiglyBT` 指向安装目录。各组独占其配置目录和端口，同组顺序运行。不要指向生产实例。

```powershell
py -3 -m pip install playwright qbittorrent-api
py -3 -m playwright install chromium
./tools/start-host.ps1 -Name host
```

在另一个终端等待 `.verification/host/session.log` 中出现 `Fixture ready` 后执行。其他实例也按相同方式启动。

| 参数 | WebUI 端口 | 要从项目根目录运行的脚本 |
| --- | ---: | --- |
| host | 29831 | `py -3 tools/check_host_config.py`、`py -3 tools/check_host_settings_ui.py` 和上述应用层检查 |
| primary | 29832 | `py -3 tools/check_host_menus.py` 和上述任务、传输检查 |
| browser | 29834 | `py -3 tools/check_host_browser.py` |
| fresh | 29835 | 上述干净安装流程 |
| swt | 29836 | `py -3 tools/check_plugin_menu_state.py` 及转发检查 |
| studio | 29837 | `py -3 tools/check_plugin_views.py`、`py -3 tools/check_status_windows.py --require-alert`。额外插件的启动提示需先关闭，不确认任何服务协议 |
| defaults | 29838 | `py -3 tools/check_desktop_defaults.py`，仅适用于独立默认配置 |

TLS 测试需在 host 目录生成一次性本地证书。对齐检查读取 `.upstream/qBittorrent` 的发布源码，如尚未获取可运行下列命令。测试结束可用最后一条命令关闭对应测试程序，按需替换 `host`。执行过关闭接口且宿主已退出时无需再写命令文件。

```powershell
openssl req -x509 -newkey rsa:2048 -keyout .verification/host/server.key -out .verification/host/server.pem -sha256 -days 1 -nodes -subj "/CN=localhost" -addext "subjectAltName=DNS:localhost,IP:127.0.0.1"
git clone --branch release-5.3.1 --depth 1 https://github.com/qbittorrent/qBittorrent.git .upstream/qBittorrent
Set-Content -LiteralPath .verification/host/cmd -Value stop
```

## 验证边界

本轮在隔离的 Windows 图形环境验证了真实主窗口、任务右键和子窗口。Linux、macOS、纯无显示环境下的 SWT 渲染、外部程序、操作系统原生对话框均未纳入。菜单及设置没有穷举所有插件和每个环境相关的组合。安全限制、动态注册边界及暂缓协议见 [限制清单](../feature-not-available.md)。早期尝试启动隔离 qBittorrent 时曾被自动审批拒绝，用户后来授权仅限隔离对照。本轮聚焦宿主集成和传输层，未完成与上游进程的逐响应回放。对照依据是固定源码、原版 WebUI、第三方客户端与真实 BiglyBT 的结果。
