# 验证记录

2026-12-12，Windows、JDK 21（编译目标 Java 17）、Maven 3.9.9、BiglyBT 4.2.0.0、Python 3.15、Playwright Chromium。使用本地独立配置和生成的测试数据。所有下载和变更都限定在测试宿主。未在用户日常实例安装或修改设置。

成品 `qbtwebui_0.1.0.jar` 与实际加载的测试 JAR 的 SHA-256 均为 `61bf6e3c1852645f01602b3650b6dcfa88e773694509e707ba854656340ea892`。执行 Maven clean package 成功。Shade 有重复元数据警告。Maven 不会自动运行下列集成检查。

## 本轮实测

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

TLS 测试需在 host 目录生成一次性本地证书。对齐检查读取 `.upstream/qBittorrent` 的发布源码，如尚未获取可运行下列命令。测试结束可用最后一条命令关闭对应测试程序，按需替换 `host`。执行过关闭接口且宿主已退出时无需再写命令文件。

```powershell
openssl req -x509 -newkey rsa:2048 -keyout .verification/host/server.key -out .verification/host/server.pem -sha256 -days 1 -nodes -subj "/CN=localhost" -addext "subjectAltName=DNS:localhost,IP:127.0.0.1"
git clone --branch release-5.3.1 --depth 1 https://github.com/qbittorrent/qBittorrent.git .upstream/qBittorrent
Set-Content -LiteralPath .verification/host/cmd -Value stop
```

## 验证边界

测试运行真实 BiglyBT 内核和 PIF 配置模型，未操作真实 SWT 桌面窗口。菜单及设置没有穷举所有插件和每个环境相关的组合。安全限制、动态注册边界及暂缓协议见 [限制清单](../feature-not-available.md)。本机自动审批以策略限制为由拒绝了带首次文件共享提示确认参数的 qBittorrent 隔离启动命令，因此没有运行两端逐响应回放。对照依据是固定源码、原版 WebUI、第三方客户端与真实 BiglyBT 的结果。
