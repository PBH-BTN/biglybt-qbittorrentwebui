# BiglyBT 扩展 API v1

[原生导航、视图、WebP、输入与窗口控制](../SWT-RENDERING-PLAN.md)沿用相同前缀。HTTP 与 HTTPS 均由 Javalin 处理。桌面内容和控制操作要求密码登录会话，单独的 API Key 不能取得控制权。转发能力还受独立开关和本机授权限制。

前缀为 `/api/biglybt/v1/`。与 [qBittorrent API](webapi-coverage.md) 共用会话、Host 校验、反向代理规则和来源检查。可使用登录 Cookie 或现有 API Key。读取用 GET 查询串，写入只接受 POST 的 `application/x-www-form-urlencoded` 请求体，最大 1 MiB。除图像与空响应外返回 JSON，错误返回纯文本。不要将密钥、密码或配置内容加入 URL。

| 路径 | 方法 | 参数 | 结果 |
| --- | --- | --- | --- |
| `config/sections` | GET | 无 | `mode` 为宿主模式，`sections` 为章节列表 |
| `config/parameters` | GET | `section` | `parameters` 为该章节当前参数 |
| `config/update` | POST | `section`、`changes` | 保存后的参数 |
| `config/action` | POST | `section`、`id`、`confirmed=true` | 操作后的参数 |
| `menus/list` | GET | 选择上下文 | `items` 菜单树。`scope=main` 提供顶栏回退菜单 |
| `menus/invoke` | POST | 相同上下文及 `id`，按需提供 `confirmed=true`、`value` | 操作结果 |

## 设置

章节含 `id`、`parent`、`label`、`mode`、`plugin`。顶层的 parent 为空。标有 `client: "preferences"` 的本插件章节跳转到已有 qBittorrent 偏好窗口。章节和参数 ID 必须取自当前列表，不要根据配置名猜测，也不要跨宿主重启持久缓存。

参数按 `group` 分组。按 `type`、`enabled`、`mode`、`requires`、`options`、`min`、`max`、`resettable` 等渲染。选项保留服务端值的 JSON 类型。颜色值形如 `#3388cc`。密码不回显。客户端筛选级别不修改宿主的用户模式。

`changes` 为经表单编码的 JSON 数组，一次提交同一章节的 1 到 256 项改动。常规编辑传 `[{"id":"…","old":false,"value":true}]`，重置传 `[{"id":"…","old":true,"reset":true}]`。只写密码不需要提交旧密码。旧值冲突应重新读取并由用户决定。原生监听器可能改变相关参数，保存后按服务端最新结果更新页面。多个 PIF 设置器不承诺事务回滚。

### 帮助文字与链接

`label`、`suffix`、只读信息的 `value` 保留纯文本。含可用链接时，响应可另带同名加 `Parts` 的数组，如 `labelParts`。数组按显示顺序包含字符串或 `{"text":"查看帮助","url":"https://wiki.biglybt.com/"}`。同一行可有多个链接。独立超链接参数使用 `url` 与 `button`。编辑框的值按原样读写，不能按标记解析。

设置和通知共用这套表示。客户端用文本节点和链接元素拼接，禁用状态也适用于链接。仅允许具有主机名、无用户凭据且通过敏感内容检查的 HTTP(S) 地址。在网页新标签打开时使用 `target="_blank"` 和 `rel="noopener noreferrer"`。缺少 `Parts` 时直接显示纯文本。

## 普通顶栏的真实主菜单

完整授权的密码会话在 `forwarding`、`available`、`control` 为真且 `busy` 为假时读取主窗口菜单。浏览不申请输入租约，执行命令需要控制权。主窗口被模态窗口阻塞时，网页禁用宿主命令，保留设置入口。

1. `GET desktop/windows` 取 `main=true` 的窗口及其 `menus`。保存窗口 `id` 与所选第一层菜单项的 `id`，后者作为 `menuId`。仅 `type=submenu` 可以悬浮展开。
2. `POST desktop/window` 传 `id`、`action=menu`、`mainBar=true` 和 `menuId` 展开，得到 `menu`、`popup`、`version`。级联项在 `items` 内。`key` 用于匹配同一控件，真正执行时使用可用叶项的 `id`。`label` 可带制表符分隔的快捷键，优先显示单独的 `shortcut` 字段。
3. 展开期间每 500 毫秒调用 `GET desktop/menu`，传 `id`、`bar=true`、`mainBar=true`、`popup` 和 `version`。仅版本变化时更新菜单树。关闭时向第二步的请求追加 `popup` 和 `dismiss=true`。同一宿主菜单栏只能同时展开一个分支，其他会话打开新分支会使旧令牌失效。
4. 选择前 `POST desktop/acquire` 并核对 `owned` 和 `control`。向第二步的请求追加 `popup` 及 `choice=叶项ID`。第一层直接命令同样先取得租约，再以第二步的参数提交，省略 `popup` 和 `choice`。`{"ok":true,"desktop":true}` 表示宿主已安排回调，网页随即进入控制页，读取主窗口和子窗口的实际结果。退出时释放控制权。

## 回退菜单与表格选区

`scope` 取 `main`、`download`、`file` 或 `peer`。任务用 `hashes`，文件用任务哈希及 `indexes`，Peer 用任务哈希及 `peers`，多个选择用 `|` 分隔。使用列表返回的 `id` 调用可用操作，子项在 `children` 中。带 `client` 的命令交由浏览器处理。出现 `confirm` 时先向用户展示文案，出现 `input` 时按类型收集输入。过期、取消或选择已改变时重新加载菜单。

宿主无图形界面、关闭转发、缺少完整授权、其他会话持有控制权或主菜单不可用时，顶栏改读 `menus/list?scope=main`。该列表由内置操作和插件注册项组合，使用 `menus/invoke` 执行。若返回 `swt: true`，先完成必要确认和 `desktop/acquire`，收到 `desktop: true` 后切换到完整窗口。关闭转发会使原有 SWT 编号失效。

## 导航、交互式视图和窗口

| 路径 | 方法 | 参数与行为 |
| --- | --- | --- |
| `navigation/list` | GET | 首次返回 `items` 和 `order`。后续传 `version`，按 `full` 全量替换或合并变更，移除不再出现在顺序表中的项 |
| `navigation/invoke` | POST | `id`、`action`，按提示提供 `confirmed` 和所需参数。宿主 SWT 动作要求完整授权和控制权，状态栏动作返回 `desktop: true` 时显示控制页及子窗口 |
| `desktop/status` | GET | `forwarding` 总开关、`available` 宿主、`signedIn` 密码登录、`maximum` 本机上限、`configuredLevel` 保存模式、`level` 实际权限、`background` 背景、`timeout` 空闲秒数、`revision` 版本。`control` 表示完整控制权限，`owned` 表示持有租约，`busy` 表示其他会话持有租约 |
| `desktop/configure` | POST | `revision` 必填。可更新 `forwarding`、`level`、`timeout`、`background`。旧版本返回 409，不能提升本机授权上限 |
| `desktop/acquire`、`desktop/release`、`desktop/revoke` | POST | 获取唯一输入权、释放本会话或撤销全部授权。撤销后需在本机重新授权 |
| `desktop/views` | GET | `scope` 指定 download、file、tracker、peer、global、log、rss 或 search，任务视图按需传 `hash` |
| `desktop/open`、`desktop/close` | POST | 打开传 `scope`、`id` 及选择上下文，可传 `width`、`height`。自绘参数用 parameter 和 `section`，导航用 navigation。关闭传会话内目标 `id` |
| `desktop/windows` | GET | 完整授权下枚举主窗口和其他已确认归属的窗口，含父子关系、标题、位置、阻塞状态、能力与 `menus` |
| `desktop/window` | POST | 目标 `id` 与 `action`。支持 activate、move、resize、maximize、minimize、restore、close。关闭主窗口需 `confirmed=true`。menu 动作传 `menuId`，选择项另传 `choice` |
| `desktop/menu` | GET | `id`、`popup`、`bar` 和 `version`。右键及窗口菜单打开后每 500 毫秒检查一次。版本未变只返回 `version`，有变化时另传 `menu`。图片来自原菜单的 `image`，`enabled`、`type`、`checked`、`tip` 与 `items` 对应当前宿主状态。关闭或失效后停止检查 |
| `desktop/frame` | GET | 目标 `id`，按需指定 `base`。图像数据为无损 WebP，像素未变时可返回 204 |
| `desktop/changes` | GET | `since` 按 `目标ID:绘制版本` 以逗号分开，单次至多 64 项。发生重绘或等待 1.2 秒后返回已变化的 `ids` |
| `desktop/input` | POST | `id`、`frame`、递增 `seq`、`type` 和事件参数。支持聚焦、按键、文字、指针、滚轮和菜单。若帧响应声明 `X-Input-Batch`，同一目标的连续事件可用 `batch` JSON 数组按序提交，最多 16 条 |

### 导航与状态栏右键

`navigation/list` 中 `actions` 的 `kind=menu` 表示可读取宿主菜单。向 `navigation/invoke` 提交条目 `id` 与动作 `action`，返回 `menu`、`popup`、`version`。浏览这类 SWT 菜单需要完整控制权。普通页把宿主项目直接放入右键菜单，保留真实子级，网页附加动作使用各自的动作编号。

轮询仍用 `POST navigation/invoke`，保留原 `id`、`action`，附加 `popup`、`version`。选择时传 `popup` 和 `choice`，关闭时传 `popup` 和 `dismiss=true`。宿主菜单或目标已替换时，丢弃旧令牌并重读导航。

### 底栏未读通知

取得完整控制权后，针对 `zone=status`、`icon=warning` 条目的 `activate` 动作提交 `POST navigation/invoke`。每次保留条目 `id` 和动作 `action`。以下操作仅适用于该图标。

| `notification` | 其他字段 | 结果 |
| --- | --- | --- |
| `open` | 无 | 首条未读消息 |
| `previous`、`next` | `current` 为当前 `alert.token` | 相邻消息及新令牌 |
| `mark` | `current` 为当前 `alert.token` | 将当前及以前的未读消息标为已读，返回 `{"ok":true}`。关闭小窗并刷新状态栏 |
| 省略 | 无 | 执行原生点击，返回 `desktop: true` 并在控制页显示宿主窗口 |

读取结果中的 `alert` 包含 `token`、`level`（`info`、`warning` 或 `error`）、毫秒时间戳 `when`、从 0 开始的 `index`、总数 `count` 与 `text`，可选 `details`、`textParts`、`detailsParts`。令牌绑定本会话当前消息。关闭网页小窗不发送 `mark`。未读列表变化导致目标失效时重新打开，不按旧序号重试标记。

### SWT 输入命中的链接

`desktop/input` 按当前帧、控件和逻辑坐标判断鼠标点击。左键在同一有效链接上按下并释放时，结果可包含 `url`。同一批次命中多个链接时，`urls` 按事件顺序包含全部地址，`url` 等于首项。客户端使用 `urls` 或单项 `url`，避免重复打开第一项。后续的移动或失焦不会抹掉批次内先前命中的链接。

地址由宿主控件提供，客户端只提交输入事件。识别到的外部链接交给 WebUI 浏览器处理。单个链接在浏览器仍允许用户激活时尝试打开，页面也提供可点击的链接，便于弹窗被拦截或有多个地址时手动选择。此机制只适用于[已适配控件](internal-usage.md)，不能推断任意插件绘制的文字或截获外部程序。

### WebP 与增量更新

不传 `base` 固定返回完整 WebP。传 `base=0` 获取完整图并初始化参考帧。后续使用上次成功显示的 `X-Frame` 作为 `base`。每次响应的 `X-Width`、`X-Height` 均表示完整画面尺寸。`X-Paint` 用于订阅重绘。

- `X-Base: 0` 表示完整帧。参考失效、尺寸变化、缓存淘汰或差异范围过大时自动走此路径。
- 其他正数必须匹配当前画面的帧号。按 `X-Left`、`X-Top` 用解码后的 WebP 矩形覆盖对应区域，透明像素也覆盖旧像素。解码或边界检查失败时保留旧画面，下一次取完整帧。
- HTTP 204 保留画面，只更新 `X-Frame`、`X-Paint`。每个目标独立限速至 5 帧每秒。会话结束、关闭视图或关闭转发后原目标失效。

## 错误处理

常见响应包括 400 输入无效、401 来源或身份校验失败、403 无权访问、404 章节或端点不存在、405 方法错误、409 状态冲突或不可执行、410 视图已失效、413 请求过大、503 尚未连接 SWT 界面。单独的 BiglyBT 端点不加入 qBittorrent 的 132 个动作清单。
