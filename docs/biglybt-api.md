# BiglyBT 扩展 API v1

前缀为 `/api/biglybt/v1/`。与 [qBittorrent API](webapi-coverage.md) 共用会话、Host 校验、反向代理规则和来源检查。可使用登录 Cookie 或现有 API Key。读取用 GET 查询串，写入只接受 POST 的 `application/x-www-form-urlencoded` 请求体，最大 1 MiB。返回 JSON，错误返回纯文本。不要将密钥、密码或配置内容加入 URL。

| 路径 | 方法 | 参数 | 结果 |
| --- | --- | --- | --- |
| `config/sections` | GET | 无 | `mode` 为宿主模式，`sections` 为章节列表 |
| `config/parameters` | GET | `section` | `parameters` 为该章节当前参数 |
| `config/update` | POST | `section`、`changes` | 保存后的参数 |
| `config/action` | POST | `section`、`id`、`confirmed=true` | 操作后的参数 |
| `menus/list` | GET | 选择上下文 | `items` 菜单树 |
| `menus/invoke` | POST | 相同上下文及 `id`，按需提供 `confirmed=true`、`value` | 操作结果 |

## 设置

章节含 `id`、`parent`、`label`、`mode`、`plugin`。顶层的 parent 为空。标有 `client: "preferences"` 的本插件章节跳转到已有 qBittorrent 偏好窗口。章节和参数 ID 必须取自当前列表，不要根据配置名猜测，也不要跨宿主重启持久缓存。

参数按 `group` 分组。按 `type`、`enabled`、`mode`、`requires`、`options`、`min`、`max`、`resettable` 等渲染。选项保留服务端值的 JSON 类型。颜色值形如 `#3388cc`。密码不回显。客户端筛选级别不修改宿主的用户模式。

`changes` 为经表单编码的 JSON 数组，一次提交同一章节的 1 到 256 项改动。常规编辑传 `[{"id":"…","old":false,"value":true}]`，重置传 `[{"id":"…","old":true,"reset":true}]`。只写密码不需要提交旧密码。旧值冲突应重新读取并由用户决定。原生监听器可能改变相关参数，保存后按服务端最新结果更新页面。多个 PIF 设置器不承诺事务回滚。

## 菜单

`scope` 取 `main`、`download`、`file` 或 `peer`。任务用 `hashes`，文件用任务哈希及 `indexes`，Peer 用任务哈希及 `peers`，多个选择用 `|` 分隔。使用列表返回的 `id` 调用可用操作，子项在 `children` 中。带 `client` 的命令交由浏览器处理。出现 `confirm` 时先向用户展示文案，出现 `input` 时按类型收集输入。过期、取消或选择已改变时重新加载菜单。

## 错误处理

常见响应包括 400 输入无效、401 来源或身份校验失败、403 无权访问、404 章节或端点不存在、405 方法错误、409 状态冲突或不可执行、413 请求过大。单独的 BiglyBT 端点不加入 qBittorrent 的 132 个动作清单。
