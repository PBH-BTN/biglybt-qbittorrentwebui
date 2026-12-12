# WebAPI 移植清单

[返回六阶段计划](../PLAN.md) · [暂缓项](../feature-not-available.md)

以 qBittorrent 5.3.1 的 [控制器注册](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/webapplication.cpp#L912) 和各控制器的 `*Action()` 实现为准，另含单独处理的 `auth`。共 10 组、132 个动作。每个链接指向对应动作的 C++ 实现。统一前缀为 `/api/v2/`，路径区分大小写。

- 按[请求方法表](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/webapplication.h#L153)和[默认分派逻辑](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/webapplication.cpp#L343)，85 个动作仅允许 POST，47 个允许 GET、POST、HEAD。方法通过后仍需处理认证、参数和业务限制。
- 扩展的设置与菜单接口见[独立清单](biglybt-api.md)。固定路径列表示上游页面中是否直接引用这个路径，共 102 个，动态地址及外部客户端调用仍然计入范围。
- 逐行列出主要证据脚本，位于 `tools/`。脚本名表示已发出请求并检查相应场景，不能推断所有参数都与原版等价。132 项路由、鉴权与 85 项 POST 限制另由 `check_alignment.py` 验证。具体环境与边界见[验证记录](verification.md)。
- 主要差异包括宿主统计口径、构建信息、设置映射、日志来源与搜索引擎。部分任务选项由插件保存或模拟。添加磁力链接时元数据可能异步完成。按种子配置 SSL 的两个端点明确返回 501。参见[偏好清单](settings.md)和[限制](../feature-not-available.md)。

## 2.1 会话、认证与 API Key（4）

第 2 阶段实现，第 4 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`app/rotateAPIKey`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L1424) | POST | 有 | 已实现 | `check_primary.py` |
| [`app/deleteAPIKey`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L1435) | POST | 有 | 已实现 | `check_primary.py` |
| [`auth/login`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/authcontroller.cpp#L43) | POST | 有 | 已实现 | `check_primary.py` |
| [`auth/logout`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/authcontroller.cpp#L62) | POST | 有 | 已实现 | `check_primary.py` |

## 2.2 启动信息、核心偏好和 WebUI 状态（8）

第 2 阶段实现，第 4 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`app/webapiVersion`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L90) | GET / POST / HEAD | — | 已实现 | `check_primary.py` |
| [`app/version`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L95) | GET / POST / HEAD | 有 | 已实现 | `check_primary.py` |
| [`app/buildInfo`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L100) | GET / POST / HEAD | 有 | 部分 | `check_primary.py` |
| [`app/preferences`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L147) | GET / POST / HEAD | 有 | 部分 | `check_primary.py` |
| [`app/setPreferences`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L544) | POST | 有 | 部分 | `check_primary.py` |
| [`app/defaultSavePath`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L1282) | GET / POST / HEAD | — | 已实现 | `check_primary.py` |
| [`clientdata/load`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/clientdatacontroller.cpp#L47) | GET / POST / HEAD | 有 | 已实现 | `check_primary.py` |
| [`clientdata/store`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/clientdatacontroller.cpp#L75) | POST | 有 | 已实现 | `check_primary.py` |

## 2.3 任务列表、详情与增量同步（11）

第 2 阶段实现，第 4 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`sync/maindata`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/synccontroller.cpp#L492) | GET / POST / HEAD | 有 | 部分 | `check_primary.py` |
| [`sync/torrentPeers`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/synccontroller.cpp#L805) | GET / POST / HEAD | 有 | 已实现 | `test_advanced.py` |
| [`torrents/count`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L627) | GET / POST / HEAD | — | 已实现 | `test_torrents.py` |
| [`torrents/info`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L665) | GET / POST / HEAD | — | 部分 | `check_settings.py` |
| [`torrents/properties`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L807) | GET / POST / HEAD | 有 | 部分 | `test_torrents.py` |
| [`torrents/trackers`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L890) | GET / POST / HEAD | 有 | 已实现 | `test_advanced.py` |
| [`torrents/webseeds`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L912) | GET / POST / HEAD | 有 | 已实现 | `test_advanced.py` |
| [`torrents/files`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1028) | GET / POST / HEAD | 有 | 已实现 | `test_advanced.py` |
| [`torrents/pieceHashes`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1071) | GET / POST / HEAD | — | 已实现 | `test_torrents.py` |
| [`torrents/pieceStates`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1096) | GET / POST / HEAD | 有 | 已实现 | `test_torrents.py` |
| [`torrents/pieceAvailability`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1122) | GET / POST / HEAD | 有 | 已实现 | `test_torrents.py` |

## 2.4 目录、元数据、添加和导出（7）

第 2 阶段实现，第 4 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`app/getDirectoryContent`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L1293) | GET / POST / HEAD | 有 | 已实现 | `check_primary.py` |
| [`app/getFreeSpaceAtPath`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L1357) | GET / POST / HEAD | 有 | 已实现 | `check_primary.py` |
| [`torrents/add`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1139) | POST | 有 | 部分 | `test_advanced.py` |
| [`torrents/export`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2207) | GET / POST / HEAD | 有 | 已实现 | `test_torrents.py` |
| [`torrents/fetchMetadata`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2270) | POST | 有 | 已实现 | `test_torrents.py` |
| [`torrents/parseMetadata`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2359) | POST | 有 | 已实现 | `test_torrents.py` |
| [`torrents/saveMetadata`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2384) | GET / POST / HEAD | 有 | 已实现 | `test_torrents.py` |

## 2.5 启停、队列、删除与数据管理（13）

第 2 阶段实现，第 4 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`torrents/stop`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1501) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/start`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1511) | POST | 有 | 已实现 | `test_torrents.py` |
| [`torrents/filePrio`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1521) | POST | 有 | 已实现 | `test_torrents.py` |
| [`torrents/setForceStart`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1680) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/delete`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1694) | POST | 有 | 已实现 | `check_settings.py` |
| [`torrents/increasePrio`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1709) | POST | — | 已实现 | `test_torrents.py` |
| [`torrents/decreasePrio`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1722) | POST | — | 已实现 | `test_torrents.py` |
| [`torrents/topPrio`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1735) | POST | — | 已实现 | `test_torrents.py` |
| [`torrents/bottomPrio`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1748) | POST | — | 已实现 | `test_torrents.py` |
| [`torrents/setLocation`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1761) | POST | 有 | 已实现 | `test_torrents.py` |
| [`torrents/rename`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1840) | POST | 有 | 已实现 | `test_torrents.py` |
| [`torrents/recheck`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1888) | POST | 有 | 已实现 | `test_torrents.py` |
| [`torrents/reannounce`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1898) | POST | 有 | 已实现 | `test_torrents.py` |

## 2.6 分类与标签（11）

第 2 阶段实现，第 4 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`torrents/setCategory`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1932) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/createCategory`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1948) | POST | 有 | 已实现 | `check_primary.py` |
| [`torrents/editCategory`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1986) | POST | 有 | 已实现 | `check_primary.py` |
| [`torrents/removeCategories`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2025) | POST | 有 | 已实现 | `check_primary.py` |
| [`torrents/categories`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2036) | GET / POST / HEAD | 有 | 已实现 | `check_primary.py` |
| [`torrents/addTags`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2055) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/setTags`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2073) | POST | — | 已实现 | `test_advanced.py` |
| [`torrents/removeTags`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2094) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/createTags`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2120) | POST | 有 | 已实现 | `check_primary.py` |
| [`torrents/deleteTags`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2132) | POST | 有 | 已实现 | `check_primary.py` |
| [`torrents/tags`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2143) | GET / POST / HEAD | — | 已实现 | `check_primary.py` |

## 2.7 传输状态、限速与全局暂停（16）

第 2 阶段实现，第 4 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`torrents/uploadLimit`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1563) | GET / POST / HEAD | — | 已实现 | `test_torrents.py` |
| [`torrents/downloadLimit`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1581) | GET / POST / HEAD | — | 已实现 | `test_torrents.py` |
| [`torrents/setUploadLimit`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1599) | POST | — | 已实现 | `test_torrents.py` |
| [`torrents/setDownloadLimit`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1613) | POST | — | 已实现 | `test_torrents.py` |
| [`transfer/info`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L70) | GET / POST / HEAD | — | 部分 | `check_primary.py` |
| [`transfer/uploadLimit`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L94) | GET / POST / HEAD | — | 已实现 | `check_primary.py` |
| [`transfer/downloadLimit`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L99) | GET / POST / HEAD | — | 已实现 | `check_primary.py` |
| [`transfer/setUploadLimit`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L104) | POST | — | 已实现 | `check_primary.py` |
| [`transfer/setDownloadLimit`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L115) | POST | — | 已实现 | `check_primary.py` |
| [`transfer/getSpeedLimits`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L126) | GET / POST / HEAD | 有 | 已实现 | `check_primary.py` |
| [`transfer/setSpeedLimits`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L140) | POST | 有 | 已实现 | `check_primary.py` |
| [`transfer/toggleSpeedLimitsMode`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L152) | POST | 有 | 已实现 | `check_primary.py` |
| [`transfer/speedLimitsMode`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L160) | GET / POST / HEAD | — | 已实现 | `check_primary.py` |
| [`transfer/setSpeedLimitsMode`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L165) | POST | — | 已实现 | `check_primary.py` |
| [`transfer/pauseSession`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L194) | POST | 有 | 已实现 | `check_primary.py` |
| [`transfer/resumeSession`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L199) | POST | 有 | 已实现 | `check_primary.py` |

## 3.1 高级任务选项、文件与路径（11）

第 3 阶段实现，第 5 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`torrents/setShareLimits`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1627) | POST | 有 | 部分 | `test_advanced.py` |
| [`torrents/toggleSequentialDownload`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1649) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/toggleFirstLastPiecePrio`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1659) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/setSuperSeeding`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1669) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/setSavePath`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1786) | POST | — | 已实现 | `test_advanced.py` |
| [`torrents/setDownloadPath`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1813) | POST | — | 已实现 | `test_advanced.py` |
| [`torrents/setComment`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1860) | POST | — | 已实现 | `test_advanced.py` |
| [`torrents/setAutoManagement`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1873) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/renameFile`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2151) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/renameFolder`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2179) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/downloadFile`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2415) | GET / POST / HEAD | 有 | 已实现 | `test_advanced.py` |

## 3.2 Tracker、Web Seed 和 Peer 管理（8）

第 3 阶段实现，第 5 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`torrents/addWebSeeds`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L933) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/editWebSeed`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L958) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/removeWebSeeds`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L992) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/addTrackers`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1356) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/editTracker`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1365) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/removeTrackers`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1445) | POST | 有 | 已实现 | `test_advanced.py` |
| [`torrents/addPeers`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L1463) | POST | 有 | 已实现 | `test_advanced.py` 拒绝路径 |
| [`transfer/banPeers`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/transfercontroller.cpp#L179) | POST | 有 | 已实现 | `test_advanced.py` |

## 3.3 应用管理、网络、Cookie、日志及其余偏好（9）

第 3 阶段实现，第 5 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`app/processInfo`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L126) | GET / POST / HEAD | — | 部分 | `check_app.py` |
| [`app/shutdown`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L135) | POST | 有 | 部分 | `check_alignment.py --shutdown` 由测试宿主响应关闭请求 |
| [`app/sendTestEmail`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L1287) | POST | 有 | 已实现 | `check_app.py` |
| [`app/cookies`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L1365) | GET / POST / HEAD | 有 | 已实现 | `check_app.py` |
| [`app/setCookies`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L1383) | POST | 有 | 已实现 | `check_app.py` |
| [`app/networkInterfaceList`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L1442) | GET / POST / HEAD | 有 | 已实现 | `check_app.py` |
| [`app/networkInterfaceAddressList`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/appcontroller.cpp#L1460) | GET / POST / HEAD | 有 | 已实现 | `check_app.py` |
| [`log/main`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/logcontroller.cpp#L60) | GET / POST / HEAD | 有 | 部分 | `check_app.py` |
| [`log/peers`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/logcontroller.cpp#L107) | GET / POST / HEAD | 有 | 部分 | `check_app.py` |

## 3.4 RSS 订阅与规则（17）

第 3 阶段实现，第 5 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`rss/addFolder`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L48) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/addFeed`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L60) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/setFeedURL`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L74) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/setFeedRefreshInterval`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L87) | POST | — | 已实现 | `test_extras.py` |
| [`rss/removeItem`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L104) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/moveItem`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L116) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/items`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L129) | GET / POST / HEAD | 有 | 已实现 | `test_extras.py` |
| [`rss/markAsRead`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L137) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/refreshItem`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L166) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/setRule`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L178) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/exportRules`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L191) | GET / POST / HEAD | 有 | 已实现 | `test_extras.py` |
| [`rss/importRules`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L198) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/renameRule`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L214) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/cloneRule`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L226) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/removeRule`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L238) | POST | 有 | 已实现 | `test_extras.py` |
| [`rss/rules`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L248) | GET / POST / HEAD | 有 | 已实现 | `test_extras.py` |
| [`rss/matchingArticles`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/rsscontroller.cpp#L258) | GET / POST / HEAD | 有 | 已实现 | `test_extras.py` |

## 3.5 搜索与引擎管理（11）

第 3 阶段实现，第 5 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`search/start`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/searchcontroller.cpp#L100) | POST | 有 | 部分 | `test_extras.py` |
| [`search/stop`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/searchcontroller.cpp#L135) | POST | 有 | 部分 | `test_extras.py` |
| [`search/status`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/searchcontroller.cpp#L147) | GET / POST / HEAD | 有 | 部分 | `test_extras.py` |
| [`search/results`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/searchcontroller.cpp#L169) | GET / POST / HEAD | 有 | 部分 | `test_extras.py` |
| [`search/delete`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/searchcontroller.cpp#L201) | POST | 有 | 部分 | `test_extras.py` |
| [`search/downloadTorrent`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/searchcontroller.cpp#L213) | POST | — | 部分 | `test_extras.py` |
| [`search/plugins`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/searchcontroller.cpp#L238) | GET / POST / HEAD | 有 | 部分 | `test_extras.py` |
| [`search/installPlugin`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/searchcontroller.cpp#L244) | POST | 有 | 部分 | `test_extras.py` |
| [`search/uninstallPlugin`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/searchcontroller.cpp#L255) | POST | 有 | 部分 | `test_extras.py` |
| [`search/enablePlugin`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/searchcontroller.cpp#L266) | POST | 有 | 部分 | `test_extras.py` |
| [`search/updatePlugins`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/searchcontroller.cpp#L279) | POST | 有 | 部分 | `test_extras.py` |

## 3.6 制作种子（4）

第 3 阶段实现，第 5 阶段验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`torrentcreator/addTask`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentcreatorcontroller.cpp#L129) | POST | 有 | 已实现 | `test_extras.py` |
| [`torrentcreator/status`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentcreatorcontroller.cpp#L161) | GET / POST / HEAD | 有 | 已实现 | `test_extras.py` |
| [`torrentcreator/torrentFile`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentcreatorcontroller.cpp#L234) | GET / POST / HEAD | 有 | 已实现 | `test_extras.py` |
| [`torrentcreator/deleteTask`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentcreatorcontroller.cpp#L261) | POST | 有 | 已实现 | `test_extras.py` |

## 6.1 按种子设置 SSL 证书（2）

第 6 阶段重新评估、尝试实现并验证。

| 动作与上游实现 | HTTP 方法 | 固定路径 | 实现 | 验证 |
| --- | --- | :---: | --- | --- |
| [`torrents/SSLParameters`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2228) | GET / POST / HEAD | — | 不可用 | `check_alignment.py` 501 |
| [`torrents/setSSLParameters`](https://github.com/qbittorrent/qBittorrent/blob/f3cfbccd42dc07e7aa174b525f6d6dfd2d0595a0/src/webui/api/torrentscontroller.cpp#L2247) | POST | — | 不可用 | `check_alignment.py` 501 |
