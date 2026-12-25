# 接口与协议契约（实现基线）

配套 `REQUIREMENTS.md` v0.2。本文件固定前后端、模拟器、Worker、Flask 之间的字段名与行为，代码和 OpenAPI 不得偏离；未列出的细节以需求文档为准。

## 1. REST 通用约定

- 基础路径 `/api/v1`（内部接口为 `/internal/v1`，不经过公网网关）。
- 除登录外请求头 `Authorization: Bearer <JWT>`。
- 响应统一信封：

```json
{"code": 0, "message": "ok", "data": {}, "requestId": "trace-id"}
```

- 成功 `code=0`，HTTP 2xx；失败 `code` 取 HTTP 状态码（400/401/403/404/409/500），HTTP 状态码相同，`message` 为中文可读原因。
- 列表：`data = {"items":[], "total":0, "page":1, "size":20}`，`page` 默认 1，`size` 默认 20、最大 100。
- 时间字段一律为 UTC 毫秒时间戳（number）；ID 为字符串 UUID（`eventId` 为 Worker 生成，命令 `id` 即协议 `requestId`）。
- JWT 声明：`sub`=用户 ID，`username`，`role`（`ADMIN` | `SAFETY_OPERATOR`），`exp` 默认 8 小时。`ADMIN` 拥有 `SAFETY_OPERATOR` 的全部权限。

## 2. 认证

| 方法与路径 | 权限 | 请求 | 成功 `data` |
|---|---|---|---|
| `POST /api/v1/auth/login` | 公开 | `{"username","password"}` | `{"token","expiresAt","user":{"id","username","role"}}` |
| `GET /api/v1/auth/me` | 登录 | - | `{"id","username","role"}` |

密码错误返回 401；缺失/过期/伪造 JWT 返回 401；角色不足返回 403。

## 3. 监测点

DTO：`{id, name, description, x, y, z, deviceCount, createdAt, updatedAt}`。

| 方法与路径 | 权限 | 说明 |
|---|---|---|
| `GET /api/v1/monitoring-points?page=&size=` | 登录 | 列表，`deviceCount` 为未删除设备数 |
| `POST /api/v1/monitoring-points` | ADMIN | `{name, description?, x, y, z}`；名称唯一，冲突 409 |
| `GET /api/v1/monitoring-points/{id}` | 登录 | 详情 |
| `PATCH /api/v1/monitoring-points/{id}` | ADMIN | 可选 `{name, description, x, y, z}` |
| `DELETE /api/v1/monitoring-points/{id}` | ADMIN | 仍有未删除设备时 409；逻辑删除 |

坐标 `x,y,z` 为有限数字（米），`+Y` 向上；名称非空、最长 100。

## 4. 设备

设备 DTO：

```json
{"id":"...","name":"...","type":"ENV_SENSOR|SPRINKLER|CAMERA","pointId":"...","pointName":"...",
 "enabled":true,"status":"ONLINE|OFFLINE|DISABLED","lastActiveAt":null,
 "actuatorState":"IDLE|SPRAYING|null","actuatorStateAt":null,"createdAt":0,"updatedAt":0}
```

- `status` 对外：`enabled=false` 固定 `DISABLED`；否则为运行状态 `ONLINE`/`OFFLINE`。
- `actuatorState` 仅 `SPRINKLER` 有值，初始为空（尚未上报）。

| 方法与路径 | 权限 | 说明 |
|---|---|---|
| `GET /api/v1/devices?pointId=&type=&enabled=&status=&page=&size=` | 登录 | 未删除设备列表，按创建时间倒序 |
| `POST /api/v1/devices` | ADMIN | `{name, type, pointId, enabled?}`；返回 `{"device": DeviceDTO, "secret": "..."}`（TCP 设备）或 `{"device": DeviceDTO, "streamKey": "..."}`（CAMERA），明文仅此一次 |
| `GET /api/v1/devices/{id}` | 登录 | DeviceDTO |
| `PATCH /api/v1/devices/{id}` | ADMIN | 可选 `{name, pointId, enabled}`；停用时断开连接并置 `DISABLED`，启用后回到 `OFFLINE` 直至重连/推流 |
| `DELETE /api/v1/devices/{id}` | ADMIN | 逻辑删除，断开连接，释放监测点删除约束；历史保留 |
| `POST /api/v1/devices/{id}/credentials/reset` | ADMIN | 生成新凭据并断开现有连接/推流；返回同创建接口的一次性字段 |

设备活跃规则：TCP 设备 `AUTH` 成功即 `ONLINE`，连接断开或 45 秒无合法上行置 `OFFLINE`；摄像头以 RTMP 正在推流为 `ONLINE`（回调 + 后端对账）。后端启动时将所有设备运行状态重置为 `OFFLINE`（摄像头随后由对账恢复）。

## 5. 遥测

- `GET /api/v1/telemetry/latest?pointId=`：`data = {"items":[{"pointId","deviceId","ts","receivedAt","metrics":{"pm10","noise","temperature","humidity","windSpeed"}}]}`；按 `receivedAt` 取各点最近接受的一条；`pointId` 可为空返回所有有点。
- `GET /api/v1/devices/{id}/telemetry?metric=pm10&from=&to=&interval=raw|1m|5m`：`data = {"deviceId","metric","interval","from","to","points":[{"ts","value"}]}`。`metric` 缺省 `pm10`，`interval` 缺省 `raw`，`from/to` 缺省最近 1 小时，跨度最大 7 天；聚合按 `ts` 对齐 UTC 整分钟/5 分钟求平均，空桶省略；`raw` 按 `ts` 升序，最多返回最近 5000 点。

## 6. 报警

Dust `evidence`：
```json
{"threshold":150,"consecutiveCount":2,"pm10":188.0,
 "samples":[{"deviceId":"...","ts":0,"receivedAt":0,"pm10":180.0},{"deviceId":"...","ts":0,"receivedAt":0,"pm10":188.0}],
 "commandIds":["..."]}
```
AI `evidence`：
```json
{"cameraId":"...","type":"NO_HELMET","eventId":"...","confidence":0.91,
 "bbox":[x1,y1,x2,y2],"snapshotUrl":"/snapshots/<eventId>.jpg","eventTs":0}
```

报警 DTO：

```json
{"id":"...","type":"DUST_EXCEEDED|AI_NO_HELMET","source":"ENV_THRESHOLD|AI_VISION",
 "level":"WARNING|CRITICAL","status":"OPEN|ACKNOWLEDGED|RESOLVED",
 "pointId":"...","pointName":"...","deviceId":"...","deviceName":"...",
 "triggeredAt":0,"createdAt":0,
 "acknowledgedAt":null,"acknowledgedBy":null,
 "resolvedAt":null,"resolvedBy":null,"resolveNote":null,
 "evidence":{},"snapshotUrl":null,
 "commands":[]}
```

- `snapshotUrl`：AI 报警取 evidence 中的地址；其余为 null。
- `commands`：仅详情接口返回；扬尘报警返回 `evidence.commandIds` 对应的命令当前状态，AI 报警为空数组。
- `GET /api/v1/alarms?level=&type=&source=&status=&pointId=&from=&to=&page=&size=`：按 `triggeredAt` 倒序，筛选 `from/to` 作用于 `triggeredAt`。
- `GET /api/v1/alarms/{id}`：详情。
- `POST /api/v1/alarms/{id}/acknowledge`：`{note?}`，仅 `OPEN→ACKNOWLEDGED`，否则 409。
- `POST /api/v1/alarms/{id}/resolve`：`{note?}`，`OPEN|ACKNOWLEDGED→RESOLVED`，否则 409；`resolvedBy` 为当前用户名，`resolveNote` 为备注。

## 7. 喷淋命令

命令 DTO：

```json
{"id":"...","deviceId":"...","deviceName":"...","pointId":"...","action":"SPRAY_ON|SPRAY_OFF",
 "durationSec":60,"source":"AUTO|MANUAL","alarmId":null,
 "status":"PENDING|SENT|ACKED|FAILED|TIMEOUT","failureReason":null,
 "createdAt":0,"sentAt":null,"ackedAt":null,"finishedAt":null,"updatedAt":0}
```

| 方法与路径 | 权限 | 说明 |
|---|---|---|
| `POST /api/v1/devices/{deviceId}/commands` | 登录（两角色） | `{action, durationSec?}`；`SPRAY_ON` 缺省 60，范围 1～300；`SPRAY_OFF` 忽略时长；非喷淋器/已删除 404 或 400；停用设备 409 |
| `GET /api/v1/commands/{id}` | 登录 | 命令详情 |
| `GET /api/v1/devices/{id}/commands?page=&size=` | 登录 | 该设备命令历史，按创建时间倒序 |

- 创建即时返回当前命令状态（设备离线时通常已是 `FAILED`）。
- `failureReason` 取值示例：`DEVICE_OFFLINE`、`DEVICE_DISABLED`、`WRITE_FAILED`、`DEVICE_REJECTED`、`ACK_TIMEOUT`，人工拒绝时附设备 `reason`。

## 8. 摄像头与总览

- `GET /api/v1/cameras/{deviceId}/stream`（登录）：`data = {"deviceId","name","pointId","pointName","online","enabled","status","hlsUrl":"/hls/<deviceId>.m3u8","lastActiveAt"}`；非摄像头 404。
- `GET /api/v1/dashboard/overview`（登录）：`data = {"points":[{"id","name","x","y","z","latest":<latest item|null>,"activeAlarmCount","deviceSummary":{"total","online","offline","disabled"}}],"deviceSummary":{...},"activeAlarmCount":0,"recentAlarms":[AlarmDTO],"sprinklers":[{"deviceId","name","pointId","pointName","status","online","actuatorState","actuatorStateAt"}]}`。

## 9. WebSocket

- 地址：`/ws/v1/monitor`（同源，经网关）。
- 连接后 5 秒内客户端发送 `{"type":"AUTH","token":"<JWT>"}`；成功回 `{"type":"AUTH_OK","ts":0,"data":{}}`，失败/超时关闭连接（close code 4001）。
- 服务端事件（不接收其他业务消息）：`{"type":"...","ts":0,"data":{...}}`：
  - `TELEMETRY_UPDATED`：`data = {"deviceId","pointId","ts","receivedAt","metrics":{...}}`
  - `DEVICE_STATUS_CHANGED`：`data = {"deviceId","pointId","name","enabled","status","actuatorState"}`（状态或启用变化；也用于新设备状态广播）
  - `ALARM_CREATED` / `ALARM_UPDATED`：`data = AlarmDTO`（不含 `commands` 或为空数组）
  - `COMMAND_UPDATED`：`data = CommandDTO`
  - `ACTUATOR_STATE_CHANGED`：`data = {"deviceId","pointId","state":"IDLE|SPRAYING","at":0}`
- 客户端断线重连成功后必须重新拉取快照。

## 10. 设备 TCP 协议（端口 9099）

帧：4 字节大端长度 N + N 字节 UTF-8 JSON，N 最大 65536。信封 `{"version":1,"type":"...","requestId":"...","data":{}}`。

信封与行为：

| type | 方向 | data | 响应 |
|---|---|---|---|
| `AUTH` | 设备→后端 | `{"deviceId","secret"}` | `ACK`（`requestId` 对应） |
| `ACK` | 后端→设备 | `{"code","message","data"?}` | - |
| `PING` | 设备→后端 | `{}` | `PONG`，同 `requestId` |
| `PONG` | 后端→设备 | `{}` | - |
| `TELEMETRY` | 设备→后端 | `{"seq","ts","metrics":{"pm10","noise","temperature","humidity","windSpeed"}}` | `ACK` |
| `COMMAND` | 后端→设备 | `{"action":"SPRAY_ON|SPRAY_OFF","durationSec"?}` | 设备回 `COMMAND_ACK`；`requestId` 即命令 ID |
| `COMMAND_ACK` | 设备→后端 | `{"accepted":true|false,"state"?,"reason"?}` | `ACK`；重复回执只回 `ACK` 不重复执行 |
| `STATE` | 设备→后端 | `{"state":"IDLE|SPRAYING"}` | `ACK` |

错误码：`0 OK`、`1001 INVALID_MESSAGE`、`1002 UNAUTHENTICATED`、`1003 UNSUPPORTED`、`1004 INVALID_COMMAND`、`2001 TEMPORARILY_UNAVAILABLE`。具体边界规则见 `REQUIREMENTS.md` 5.1 的 v0.2 边界行为条目。

## 11. 内部接口（不经过网关，`X-Internal-Token`）

- `GET /internal/v1/cameras` → `{"items":[{"id","name","pointId","pointName","pullUrl"}],"total":n}`，仅未删除且启用的摄像头。
- `POST /internal/v1/vision-events` body `{"eventId","cameraId","ts","type","confidence","bbox","snapshotUrl"}` → `{"result":"CREATED|DUPLICATE|SUPPRESSED","alarmId":"...|null"}`；非法字段 400；错误令牌 401；摄像头不存在/停用/非摄像头 400。
- `POST /internal/v1/rtmp/publish`（`application/x-www-form-urlencoded`：`app,name,addr,key`；nginx-rtmp 1.2.2 会把推流 URL 查询参数直接展开为表单字段，同时兼容 `args=key=<streamKey>` 形式）→ 2xx 允许（`{"cameraId":"..."}`），403 拒绝。
- `POST /internal/v1/rtmp/publish-done`（表单 `app,name`）→ 2xx。

## 12. Flask 推理接口

`POST /v1/infer`，请求头 `Content-Type: image/jpeg` 与 `X-Internal-Token`（必须匹配服务端 `INTERNAL_API_TOKEN`；缺失、错误或服务端未配置令牌均返回 401），请求体为 JPEG 字节，成功返回：

```json
{"detections":[{"label":"NO_HELMET","score":0.91,"bbox":[120,80,180,170]}]}
```

`label` 仅为 `HELMET` 或 `NO_HELMET`，`bbox` 为提交帧像素坐标整数。`GET /health` 不校验内部令牌，返回 `{"status":"UP","model":"..."}` 或 503 `DOWN`。

## 13. 模拟器控制接口（默认端口 4100）

- `GET /health` → `{"status":"UP"}`
- `GET /control/status` → `{"devices":[{"id","name","type","pointId","connected","authenticated","lastAckAt","lastAckCode","retries","reconnects","pendingRequestId","simulateDown","scenario":{"pm10Mode":"NORMAL|EXCEEDED"},"actuator":{"state":"IDLE|SPRAYING","stopAt":null}}],"cameras":[{"id","name","pushing","restarts","lastExitCode"}]}`
- `POST /control/devices/{id}/scenario` body `{"pm10Mode":"NORMAL|EXCEEDED"}` → 200
- `POST /control/devices/{id}/connection` body `{"connected":true|false}` → 200（`false` 时断网并暂停重连，`true` 恢复）
- `POST /control/cameras/{id}/push` body `{"enabled":true|false}` → 200
- `GET /` 返回可操作的 HTML 状态页。

模拟器配置（`SIM_CONFIG`，默认 `runtime-config.json`）：

```json
{"tcpHost":"platform-server","tcpPort":9099,
 "devices":[{"id":"...","name":"...","type":"ENV_SENSOR|SPRINKLER","pointId":"...","secret":"..."}],
 "cameras":[{"id":"...","name":"...","pointId":"...","streamKey":"..."}]}
```
