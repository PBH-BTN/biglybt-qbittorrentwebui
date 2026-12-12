# BiglyBT 内部实现使用情况

原则见 [AGENTS.md](../AGENTS.md)。优先用插件接口。非公开 API、配置键和需要版本复核的调用点均以 `//TODO: Internal usage` 标示，随 BiglyBT 升级复查。当前依据为 BiglyBT 4.2.0.0。

| 范围 | 位置 | 使用理由 |
| --- | --- | --- |
| 核心设置 | `HostCoreSection`、`HostSettings` | PIF 只枚举插件配置模型。使用与控制台相同的 29 个核心章节类，保留独立实例和重建通知。用户模式读取宿主配置 |
| 在用插件模型 | `HostSettings.currentModels` | [4.2.0.0 的 UIManagerImpl.destroy](https://github.com/BiglySoftware/BiglyBT/blob/2ac97fea02f128de391fa8456163d9d99a288009/core/src/com/biglybt/pifimpl/local/ui/UIManagerImpl.java#L232) 从章节仓库移除视图后仍在 PIF 列表中保留模型。通过固定字段 `BasicPluginConfigImpl.model_ref` 的弱引用将 PIF 快照与 `ConfigSectionRepository` 按对象身份交叉比对。反射不可用时关闭动态插件章节，仍可使用核心设置。客户端无法指定字段 |
| 桌面偏好 | `DesktopSection` | 部分普通值只在 SWT 页面声明。使用已核对过的宿主键和参数类型，避免加载 SWT |
| 参数属性与校验 | `HostParameterBridge`、`HostParameters`、`HostParameterValues` | 获取分组、联动关系、覆盖值、校验器和文件写入支持，限制系统及脚本参数，只允许已审查的按钮 |
| 语言 | `HostText` | WebUI 语言与宿主不同的时候使用宿主打包的翻译，插件文案回退到 PIF |
| 插件菜单 | `HostMenuPlugins` | PIF 支持注册菜单，枚举和执行需要菜单及表格注册表、菜单实现、填充回调、子菜单和表格上下文。操作的下载、文件、Peer 使用 PIF 对象 |
| 任务详情及组织 | `internal/ViewInternals`、`Groups`、`TorrentView`、`TorrentDetails`、`PeerView`、`Transfer` | 补充任务属性、分类和标签、Peer 详情与统计口径 |
| 传输操作 | `internal/TransferInternals`、`TorrentConnections`、`TorrentOptions` | 处理 Web Seed、特殊优先级、做种和任务标志 |
| 网络与设置 | `internal/NetworkBridge`、`NetworkPrefs`、`internal/CompletionCheck`、`Settings` | 映射 PIF 未公开的网络偏好、宿主选项及完成后校验 |
| 制作种子 | `internal/CreationBackend`、`CreationTasks` | 构造 v1、v2、混合种子并写出元数据 |
| 隔离验证 | `tools/Host.java` | 触发原生“应用”按钮。模拟嵌入程序接收 PIF 关闭请求并停止自己的隔离内核，测试代码不随 JAR 发布 |

更新清单时可以在仓库内使用 `rg -n '//TODO: Internal usage' src/main/java tools` 定位，仍需结合新增 import、非公开配置名及适配层调用人工复核。
