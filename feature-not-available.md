# 暂缓实现的功能

[六阶段计划](PLAN.md) · [WebAPI 清单](docs/webapi-coverage.md)

只有在 BiglyBT 的公开 PIF 和内部实现均未找到等价能力、插件独立补齐代价又很高时，才先在此登记，再跳过对应部分。单纯缺少 PIF 方法时继续调查内部实现。每项写明影响范围、源码依据、当前行为和第 6 阶段的尝试及结果。解决后保留记录并更新清单。

## 001 · 每个种子的 SSL 证书、私钥和 DH 参数

**状态**　最终对齐时重新检查了 PIF、Peer 和网络传输层。BiglyBT 4.2.0.0 的网络管理器中的 X.509 处理用于测速等场景，未找到把每个种子的凭据传入 Peer 握手的接口。真实隔离宿主已验证读写两个操作都返回 HTTP 501。未验证这种握手。

**影响**　涉及 `torrents/SSLParameters`、`torrents/setSSLParameters`，以及添加和展示 SSL 种子时相关的参数与字段。普通种子、WebUI 的 HTTPS 和 HTTPS Tracker 分开处理，不受此项限制。

**依据**　qBittorrent [读取和写入参数](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2228) 后由 [TorrentImpl](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/base/bittorrent/torrentimpl.cpp#L2654) 将凭据交给 libtorrent 的 `set_ssl_certificate_buffer`。在 BiglyBT 4.2.0.0 的 `pif/torrent`、`pif/peers`、`core/torrent`、`core/peer` 和 `core/peermanager` 中暂未找到按种子向 Peer 连接提供证书的入口。实现等价行为可能需要调整底层传输。

**暂缓期间**　保留路由和鉴权。明确表明能力不可用，不对未生效的配置返回成功，不存储或记录私钥。WebUI 的 HTTPS 已单独验证。

**后续条件**　需要宿主或传输插件支持按种子配置客户端与服务端证书后，再做双端握手及无效证书测试。

## HOST-01 · 依赖桌面窗口的行为

关闭 SWT 转发或未附着图形界面时，自绘控件、独立视图及复杂窗口不可用。SWT 专属菜单、带桌面监听器的按钮、桌面解锁密码设置不能仅凭标题或已注册的回调推断可在无头服务执行。详见[视图范围](docs/biglybt-views-coverage.md)。

**已复核。** [本分支](SWT-RENDERING-PLAN.md)已实现交互式离屏 WebP、宿主子选项卡和完整窗口控制。普通页侧边栏与状态栏用[原生 WebUI](docs/biglybt-native-navigation.md)呈现，无法原生绘制的独立项目允许逐项转发。

## HOST-03 · 自绘视图及宿主窗口

SWT 的打印接口和事件通知不能保证复现系统浏览器、GPU 画布、平台原生弹窗、系统保留快捷键及每种控件的默认行为。单实例视图无法安全复制时，优先在 BiglyBT 窗口中打开。只操作能确定归属的宿主内容。不得通过截取用户桌面、系统键鼠注入或获取任意窗口代替。无图形环境时保留 PIF 数据与网页操作。

透明 WebP 根据对应控件背景和边界识别可移除区域。原生表格、文本编辑器、独立图片以及被前景完全封闭的背景色区域会保留。自绘控件若自行绘制渐变或纹理，不能仅根据最终像素可靠判断哪些内容是背景。隔离控件实测覆盖两种背景设置，第三方控件需按实际绘制方式复核。

**复核结果**　已独立映射 7 个桌面偏好章节的普通值，包含启动、显示、表格、颜色、提醒等。支持主菜单以及下载、文件、Peer 上下文，确认框、文本与数值输入、服务器路径选择和动态插件子菜单均已实测。独立网页表单未开放任意插件按钮、脚本执行设置及原生密码解锁。完整控制模式具有额外的宿主操作权限。第三方 PIF 回调只能确认分派，无法统一确认第三方异步结果。详见[菜单清单](docs/biglybt-menus-coverage.md)。

## HOST-02 · 嵌入式无头宿主退出

`app/shutdown` 按 PIF 发出关闭请求。4.2.0.0 的 [CoreImpl.requestStop](https://github.com/BiglySoftware/BiglyBT/blob/2ac97fea02f128de391fa8456163d9d99a288009/core/src/com/biglybt/core/impl/CoreImpl.java#L2149) 在监听器接受请求后由监听器负责实际退出。空 UI 嵌入实例可能没有负责退出的所有者。首次测试只返回了 HTTP 200，端口仍在监听。补齐测试宿主的生命周期处理后确认了请求送达、端口关闭及进程退出。正式插件没有强制终止进程的后备路径，宿主可以拒绝或延迟退出。

## SEARCH-01 · Nova Python 搜索引擎

**影响**　`search/installPlugin`、`updatePlugins`、`uninstallPlugin` 及引擎专用下载逻辑。qBittorrent 使用 `src/searchengine/nova3` 运行独立 Python 模块。BiglyBT 的 `pif/utils/search/SearchInitiator` 和 `core/metasearch` 提供原生引擎和搜索模板，缺少 Nova 运行时和脚本安装机制。

**第 6 阶段复核**　qBittorrent 5.3.1 的 [nova2.py](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/searchengine/nova3/nova2.py#L213) 从命令行获取引擎、分类和关键词，动态导入引擎模块，再通过 [novaprinter.py](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/searchengine/nova3/novaprinter.py#L47) 输出结果。[nova2dl.py](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/searchengine/nova3/nova2dl.py#L46) 还会调用所选模块的下载逻辑。未发现原生 HTTP 服务接口。BiglyBT 的 [SearchInitiator](https://github.com/BiglySoftware/BiglyBT/blob/2ac97fea02f128de391fa8456163d9d99a288009/core/src/com/biglybt/pif/utils/search/SearchInitiator.java) 可以枚举已注册的提供方、发起搜索，无法导入 Nova 模块。当前保留这个限制，提交 Python 脚本地址会返回 HTTP 409，不执行远程脚本。

**可用的接入方式**　BiglyBT 设置页与 WebUI 共享搜索提供方、模板和任务列表。除原生提供方外，也可以填写已有的 OpenSearch 描述文件地址，或带 `{searchTerms}` 的 HTTP(S) RSS/Atom 模板。管理员已部署本机搜索网关时，可使用形如 `http://127.0.0.1:9696/feed?q={searchTerms}` 的模板。此处仅示例地址，插件不会自行启动网关。结果需要提供直接可用的磁力链接或种子 URL。依赖 Python 引擎专用下载逻辑、分类或升级流程的部分仍有差异。

**验证**　`tools/test_extras.py` 已通过隔离的本机 OpenSearch/RSS 服务验证安装、更新、启停、搜索、分页、取消、下载和卸载流程。未运行第三方 Nova 代码。
