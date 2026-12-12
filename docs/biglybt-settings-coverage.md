# BiglyBT 设置覆盖

[扩展计划](../BIGLYBT-WEBUI-PLAN.md) · [界面实测](images/host-settings-zh_CN.png) · [接口](biglybt-api.md) · [验证条件](verification.md)

## 入口与帮助链接

普通顶栏的「BiglyBT」优先显示主窗口的[真实菜单](biglybt-menus-coverage.md)。分隔线后保留「BiglyBT 设置」「窗口控制与渲染设置」「WebUI 首选项」。无图形界面或转发不可用时，从回退菜单的「工具」组进入设置。

[好友设置](images/friends-zh.png)中的帮助链接直接显示在说明文字中。参数标签、后缀和只读信息可包含多个链接，独立超链接也可使用。链接在 WebUI 浏览器的新标签页中打开，不触发所在参数的编辑或保存。参数因依赖条件被禁用时，链接也不可操作。

服务端保留用于搜索的纯文本，并按需返回 `labelParts`、`suffixParts` 或 `valueParts`。只把通过校验的 HTTP(S) 地址转换为可点击链接。说明中的换行会保留，`<none>` 等普通文本按字面显示。可编辑的文本即使含有链接标记也保持原值。字段结构见[帮助文字与链接](biglybt-api.md#帮助文字与链接)。

`tools/check_settings_links.py` 在 29831 隔离宿主上分别通过中文、英文检查，每种语言扫描 52 个章节、785 个字段。验证涉及好友资料、网络帮助、同一标签内的多个链接、禁用联动、无效地址和可编辑的字面值。浏览器在本地拦截 Wiki 请求，核对新标签页地址和来源窗口隔离。该扫描包含测试模型和跳转项，与下方早期统计口径不同。

## 统计口径

BiglyBT 4.2.0.0 隔离宿主的实际快照，读取时间为 2026-12-12。排除 `qbt.fixture` 测试模型及跳转到原有偏好窗口的 `qbtwebui` 入口。其余 **50 个章节** 包含 29 个核心章节、7 个桌面偏好章节和 14 个 PIF 插件章节。核心章节来自 [ConsoleConfigSections](https://github.com/BiglySoftware/BiglyBT/blob/2ac97fea02f128de391fa8456163d9d99a288009/uis/src/com/biglybt/ui/console/ConsoleConfigSections.java)。桌面偏好按 [ConfigView](https://github.com/BiglySoftware/BiglyBT/blob/2ac97fea02f128de391fa8456163d9d99a288009/uis/src/com/biglybt/ui/swt/views/ConfigView.java) 注册的普通值手工映射，只包含已选定的选项。

插件的本机设置和网页“窗口控制与渲染设置”共用转发总开关、访问模式、空闲超时、背景、控制会话和撤销动作。上限仅可在本机提升。下述数量沿用先前的宿主配置快照，不计插件独立的转发设置。

总计 **770 条控件描述**，其中 **570 个值控件** 在该快照中具备基础写入条件，另有 **4 个可触发按钮**。总数包括说明文字、链接、只读值和禁用控件。可写计数未扣除前端用户模式筛选与复选框的进一步约束。已逐章读取并对代表性控件进行写入验证，没有逐个改动全部宿主配置。宿主模式、操作系统、插件列表与当前状态都会影响计数。

## 宿主快照

插件 ID 列已去除每次注册时产生的随机前缀。调用时必须使用返回的完整章节 ID。根节点 `tracker` 用于展示子章节。

| 章节 | 标题 | 来源 | 总数 | 值可写 | 按钮可用 |
| --- | --- | --- | ---: | ---: | ---: |
| `mode` | Mode | 核心 | 4 | 1 | 0 |
| `startstop` | Startup & Shutdown | 核心 | 15 | 4 | 0 |
| `backuprestore` | Backup & Restore | 核心 | 14 | 4 | 0 |
| `server` | Connection | 核心 | 9 | 8 | 0 |
| `proxy` | Proxy | 核心 | 30 | 28 | 0 |
| `connection.advanced` | Advanced Network Settings | 核心 | 34 | 28 | 0 |
| `connection.encryption` | Transport Encryption | 核心 | 8 | 1 | 0 |
| `DNS` | DNS | 核心 | 4 | 2 | 0 |
| `transfer` | Transfer | 核心 | 36 | 35 | 0 |
| `transfer.select` | Auto-Speed | 核心 | 14 | 8 | 0 |
| `transfer.autospeed` | Auto-Speed (classic) | 核心 | 12 | 9 | 0 |
| `transfer.select.v2` | Auto-Speed (beta) | 核心 | 6 | 4 | 0 |
| `transfer.lan` | LAN | 核心 | 3 | 3 | 0 |
| `files` | Files | 核心 | 68 | 63 | 0 |
| `files.move` | Completion Moving | 核心 | 18 | 18 | 0 |
| `torrents` | Torrents | 核心 | 16 | 15 | 1 |
| `torrent.decoding` | Decoding Character Sets | 核心 | 4 | 4 | 0 |
| `file.perf` | Performance Options | 核心 | 19 | 17 | 0 |
| `style` | Interface | 桌面偏好 | 9 | 9 | 0 |
| `language` | Language | 核心 | 2 | 2 | 0 |
| `start` | Start | 桌面偏好 | 9 | 9 | 0 |
| `display` | Display | 桌面偏好 | 31 | 31 | 0 |
| `style.tags` | Tags | 核心 | 10 | 8 | 1 |
| `tables` | Tables | 桌面偏好 | 14 | 14 | 0 |
| `color` | Color Scheme | 桌面偏好 | 4 | 4 | 0 |
| `interface.alerts` | Alerts | 桌面偏好 | 11 | 11 | 0 |
| `interface.legacy` | Legacy | 桌面偏好 | 3 | 3 | 0 |
| `ipfilter` | IP Filters | 核心 | 17 | 14 | 0 |
| `plugins` | Plugins | 核心 | 4 | 0 | 0 |
| `stats` | Statistics | 核心 | 16 | 12 | 2 |
| `tracker` | Tracker | 核心 | 0 | 0 | 0 |
| `tracker.client` | Client | 核心 | 25 | 22 | 0 |
| `tracker.server` | Server | 核心 | 45 | 40 | 0 |
| `security` | Security | 核心 | 10 | 0 | 0 |
| `sharing` | Sharing | 核心 | 14 | 12 | 0 |
| `logging` | Logging | 核心 | 63 | 43 | 0 |
| `!Net Test!` | Net Test | PIF 插件 | 3 | 0 | 0 |
| `download.removerules.name` | Removal Rules | PIF 插件 | 6 | 4 | 0 |
| `Pairing` | Pairing | PIF 插件 | 22 | 10 | 0 |
| `plugins.azintsimpleapi` | Simple API | PIF 插件 | 17 | 1 | 0 |
| `plugins.magnetplugin` | Magnet URI Handler | PIF 插件 | 17 | 15 | 0 |
| `queue` | Queue | PIF 插件 | 16 | 16 | 0 |
| `queue.downloading` | Downloading | PIF 插件 | 10 | 3 | 0 |
| `queue.seeding` | Seeding | PIF 插件 | 15 | 13 | 0 |
| `queue.seeding.autoStarting` | Auto Starting | PIF 插件 | 5 | 4 | 0 |
| `queue.seeding.firstPriority` | First Priority | PIF 插件 | 11 | 8 | 0 |
| `queue.seeding.ignore` | Ignore Rules | PIF 插件 | 8 | 6 | 0 |
| `rss` | Local RSS etc. | PIF 插件 | 20 | 1 | 0 |
| `Views.plugins.azbuddy.title` | Friends | PIF 插件 | 17 | 2 | 0 |
| `Views.plugins.aznetstatus.title` | Network Status | PIF 插件 | 2 | 1 | 0 |

## 读写行为

- 枚举时使用 PIF 的 `BasicPluginConfigModel`。校验在用模型的原因见[内部接口说明](internal-usage.md)。原生字段通过宿主 getter、setter、默认值和监听器同步，独立核心章节按需创建，空闲超过两分钟后释放。
- 支持布尔、整数、浮点、日期时间数值、文本、多行文本、列表、颜色、密码、文件、文件夹、标签、链接和说明。按分组、标签页、最小用户模式、可见性和依赖关系渲染。密码为只写，通过带密钥的版本值检测冲突。
- 监控目录新增、自动标签新增、统计标记设置及清除使用核对过的按钮。脚本、启动命令、未审查按钮和需要 SWT 的交互可能只读、禁用或过滤。桌面外观选项只影响桌面客户端，有些需要重启。
- 插件只读信息和自带语言文本有时使用宿主语言。WebUI 的语言切换不会更改 BiglyBT 桌面语言。切换筛选级别也不会写入宿主。某些连接参数由宿主在高级模式才创建，须在模式章节实际修改后刷新。
- 通过 `tools/check_host_config.py` 可以重新生成 `.verification/host/sections.json`。该统计只保留章节和计数，不保存参数值或密码。
