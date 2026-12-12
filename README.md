# BiglyBT qBittorrent WebUI

把 qBittorrent 5.3.1 的 WebUI 和 WebAPI 兼容层运行在 BiglyBT 中。种子、文件、速度和连接由当前 BiglyBT 实例管理，无需同时启动 qBittorrent。目标宿主为 BiglyBT 4.2.0.0，Java 17 及以上。

## 界面预览

通过顶部的 **BiglyBT → 工具 → BiglyBT 设置** 打开宿主配置。

![中文 WebUI 的 BiglyBT 菜单](docs/images/menu-zh.png)

在左侧选择章节，右侧可以搜索、修改和重置设置。下图展示了传输限速和上传槽位。

![BiglyBT 传输设置与章节树](docs/images/host-settings-zh_CN.png)

## 安装

1. 关闭要安装插件的 BiglyBT 实例。在用户配置目录的 `plugins` 下创建 `qbtwebui` 文件夹，将发行文件 `qbtwebui_0.1.0.jar` 放入。升级时保留原有的 `state` 目录并更换插件 JAR，避免同时保留多个版本。
2. 启动 BiglyBT，在 **工具 → 选项 → 插件 → qBittorrent WebUI** 查看监听状态和本次临时密码。无头实例可查看 qBittorrent WebUI 日志。默认用户为 `admin`，首次未设置密码时临时密码随启动生成。
3. 访问 [本机 WebUI](http://127.0.0.1:18080/)。通过插件设置输入新密码并应用，或在 WebUI 的选项中修改密码。如有端口冲突，从本机插件设置调整。
4. 如需远程管理，先配置长期密码，再设置 HTTPS、允许的主机名和监听地址。仅信任实际使用的反向代理。API Key、会话以及可绕过登录的地址都能访问宿主管理功能。保持登录验证、来源校验和点击劫持防护开启。请保护包含配置和 Cookie 的用户目录。

## 使用

- 顶部 **BiglyBT → 工具 → BiglyBT 设置** 打开原生设置。通过章节树和搜索定位选项。窗口中的用户模式仅改变显示范围，真正的宿主用户模式在对应章节修改。
- 编辑后在当前章节应用，可逐项恢复已覆盖的默认值。正在编辑时其他客户端修改同一设置，会提示冲突。请核对双方的值后再决定。原生监听器可能联动调整相关设置。
- 右击任务、文件或 Peer，选择 BiglyBT 查看相应操作。目录选择器列出 **BiglyBT 所在机器** 上的路径。安装的插件可注册自己的菜单，执行前请核实动作及目标。
- 原版的 **工具 → 选项** 继续负责 qBittorrent 偏好。高级标签页保留适用的 10 项。原生菜单、插件参数的可用性随系统、用户模式和已安装插件变化。无法自动转换自绘 SWT 页面。
- 兼容接口使用 `/api/v2/`。新的 [BiglyBT API](docs/biglybt-api.md) 使用 `/api/biglybt/v1/`，共用登录。自定义替代 WebUI 需自行接入扩展接口。

## 构建

需要 JDK 17+、Maven 3.9 和 BiglyBT 4.2.0.0 的 `BiglyBT.jar`。在项目根目录执行以下 PowerShell 命令。

```powershell
New-Item -ItemType Directory -Force .deps
Copy-Item -LiteralPath 'C:\Program Files\BiglyBT\BiglyBT.jar' -Destination .deps/host.jar
mvn -B clean package
New-Item -ItemType Directory -Force dist
Copy-Item target/biglybt-qbtwebui-0.1.0.jar dist/qbtwebui_0.1.0.jar
```

也可通过 Maven 属性 `-Dbiglybt.jar=<绝对路径>` 指定宿主 JAR。仅使用带依赖的成品，勿安装 `original-*.jar`。构建不需要克隆上游，宿主类不会打入成品。集成测试独立于 Maven，见[验证记录](docs/verification.md)。

WebUI 资源已随源代码提供。更新扩展前端时修改 `tools/biglybt/` 后运行 `py -3 tools/patch-biglybt.py`。完整重新导入时，将 qBittorrent 固定在 [5.3.1 对应提交](https://github.com/qbittorrent/qBittorrent/tree/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0)，运行 `py -3 tools/import-webui.py <源码目录>`，自动应用设置和菜单两组补丁。脚本要求 Python 3.10+。

## 兼容性及维护

- [BiglyBT 扩展计划](BIGLYBT-WEBUI-PLAN.md) · [设置覆盖](docs/biglybt-settings-coverage.md) · [菜单覆盖](docs/biglybt-menus-coverage.md) · [界面范围](docs/biglybt-views-coverage.md)
- [qBittorrent 移植计划](PLAN.md) · [WebAPI 逐项清单](docs/webapi-coverage.md) · [偏好映射](docs/settings.md)
- [限制与复核](feature-not-available.md) · [内部调用](docs/internal-usage.md) · [开发约定](AGENTS.md)

上游 WebUI 的作者、版权及许可保留在 [META-INF](src/main/resources/META-INF) 和对应资源头部。参见 [qBittorrent 的许可说明](src/main/resources/META-INF/qBittorrent-COPYING) 及 [GPLv3](src/main/resources/META-INF/COPYING.GPLv3)。插件打包的 Gson、Jakarta Mail 和 Activation 依赖版本及重定位配置见 [pom.xml](pom.xml)。
