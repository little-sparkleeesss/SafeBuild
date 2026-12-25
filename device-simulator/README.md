# 设备模拟器 device-simulator

建筑安全智能监控平台的环境传感器、喷淋器 TCP 模拟器与摄像头 FFmpeg RTMP 推流器。

- 技术栈: Node.js 22+, TypeScript, Express 5, 原生 `net` 与 `node:child_process`
- 协议与接口基线: 仓库根目录 `docs/API_CONTRACT.md` 第 10、13 节, `REQUIREMENTS.md` 第 3、4 节
- 运行时只读取 `runtime-config.json` 或 `SIM_CONFIG` 指定的配置文件, 不访问数据库

## 快速开始

```bash
cd device-simulator
npm install
npm run build
npm test
```

### 1. 生成模拟器配置

先按 `deploy/` 启动后端并确认管理员账号已初始化, 然后执行 provision:

```bash
ADMIN_USERNAME='<admin-username>' \
ADMIN_PASSWORD='<admin-password>' \
API_BASE_URL='http://localhost:8080/api/v1' \
npm run provision
```

脚本会:

1. 调用 `POST /api/v1/auth/login` 获取 JWT。
2. 按名称确保三个监测点存在: `材料堆场 (0,0,0)`、`主入口 (12,0,6)`、`脚手架作业区 (-8,0,10)`。
3. 为每个监测点确保环境传感器 `环境传感器-<监测点>` 与喷淋器 `喷淋器-<监测点>`, 并在主入口确保摄像头 `摄像头-主入口`。
4. 缺少的设备通过 `POST /api/v1/devices` 创建; 已存在的设备调用 `POST /api/v1/devices/{id}/credentials/reset` 获取新凭据。
5. 将配置写入 `SIM_CONFIG`(默认当前目录 `runtime-config.json`), 权限固定为 `0600`。

脚本输出只包含设备名称、ID 与统计信息, 不会打印密码、JWT、设备 secret 或摄像头 streamKey。重复执行 provision 会重置凭据并使旧配置失效, 因此重置后需要重启模拟器。已有监测点不会改写坐标, 已停用的设备不会被自动启用。

### 2. 启动模拟器

```bash
npm start
# 或开发模式
npm run dev
```

启动后可访问:

- 控制台页面: `http://localhost:4100/`
- 健康检查: `http://localhost:4100/health`
- 状态接口: `http://localhost:4100/control/status`

## 环境变量

| 变量 | 默认值 | 说明 |
|---|---|---|
| `SIM_CONFIG` | `runtime-config.json` | 模拟器配置文件路径, 相对当前工作目录解析 |
| `TCP_HOST` | 配置文件 `tcpHost`, 否则 `platform-server` | 后端 TCP 地址 |
| `TCP_PORT` | 配置文件 `tcpPort`, 否则 `9099` | 后端 TCP 端口 |
| `RTMP_BASE_URL` | `rtmp://rtmp:1935/live` | 推流基础地址, 实际地址为 `<base>/<cameraId>?key=<streamKey>` |
| `TEST_VIDEO` | `/media/no-helmet-demo.mp4` | 摄像头循环推送的测试视频 |
| `CONTROL_PORT` | `4100` | Express 控制服务端口, 监听 `0.0.0.0` |
| `LOG_LEVEL` | `info` | `debug` / `info` / `warn` / `error` |
| `FFMPEG_PATH` | `ffmpeg` | ffmpeg 可执行文件路径 |
| `API_BASE_URL` | `http://localhost:8080/api/v1` | 仅 provision 使用 |
| `ADMIN_USERNAME` | 无, 必填 | 仅 provision 使用 |
| `ADMIN_PASSWORD` | 无, 必填 | 仅 provision 使用 |

配置文件结构:

```json
{
  "tcpHost": "platform-server",
  "tcpPort": 9099,
  "devices": [
    {
      "id": "<device-id>",
      "name": "环境传感器-材料堆场",
      "type": "ENV_SENSOR",
      "pointId": "<point-id>",
      "secret": "<device-secret>"
    },
    {
      "id": "<device-id>",
      "name": "喷淋器-材料堆场",
      "type": "SPRINKLER",
      "pointId": "<point-id>",
      "secret": "<device-secret>"
    }
  ],
  "cameras": [
    {
      "id": "<camera-id>",
      "name": "摄像头-主入口",
      "pointId": "<point-id>",
      "streamKey": "<stream-key>"
    }
  ]
}
```

配置缺失、JSON 非法、字段类型错误或端口非法时, 启动进程会输出明确错误并以非零退出码结束, 不会循环崩溃重启。`runtime-config.json` 已在 `.gitignore` 中忽略, 不要提交真实凭据。

## 运行行为

### TCP 协议与重连

- 帧格式: 4 字节大端长度 N + N 字节 UTF-8 JSON, 单帧最大 64 KiB; 支持半包、粘包重组。
- 连接后首帧发送 `AUTH {deviceId, secret}` 并等待匹配 `requestId` 的 `ACK`; 认证超时默认 5 秒。
- 认证成功后每 15 秒发送 `PING`, 按 `requestId` 匹配 `PONG`; PONG 超时默认 10 秒会触发重连。
- 连接失败或断开后按 `1, 2, 4, 8, 16, 30` 秒做指数退避并附加 0-20% 抖动, 重连后重新认证。
- 每个设备独立维护状态: `connected`, `authenticated`, `lastAckAt`, `lastAckCode`, `retries`, `reconnects`, `pendingRequestId`, `simulateDown`。

### 环境传感器 `ENV_SENSOR`

- 认证成功后立即产生首条遥测, 之后每 1000 ms 生成一条; 同一时刻只保留一条待确认样本。
- 指标范围: 正常 `pm10 60-100`, 超限注入 `pm10 160-200`; `noise 55-70`, `temperature 20-28`, `humidity 40-70`, `windSpeed 0-6`, 均保留两位小数。
- `seq` 在生成样本时递增, `ts` 取样本创建时的 UTC 毫秒时间戳, `requestId` 为 UUID。
- 收到 `ACK code=0` 后才生成下一条样本。
- `ACK code=2001` 或 3 秒 ACK 超时时, 使用原 `requestId` 与原样本数据重试, 间隔为 `1, 2, 4, 8, 10` 秒, 并累计 `retries`。
- 其他非零业务错误记录日志后丢弃该样本, 下一个采样周期生成新样本。
- 断网或断线时保留未确认样本, 重连认证后用原 `requestId` 重发。

### 喷淋器 `SPRINKLER`

- 认证成功(含重连)后立即上报当前 `STATE`, 之后每 15 秒周期上报; 每次状态变化也上报并回 ACK。
- 收到 `COMMAND` 时按 `requestId` 去重, 进程内保留最近 256 个已执行命令 ID。
- 新 `SPRAY_ON`: 缺省时长 60 秒, 数值钳制到 1-300 秒; 进入 `SPRAYING` 并设定 `stopAt`, 先回 `COMMAND_ACK {accepted:true,state:"SPRAYING"}`, 再上报 `STATE`。新的 `requestId` 会重置计时。
- 新 `SPRAY_OFF`: 立即进入 `IDLE`、清除计时, 回 `COMMAND_ACK {accepted:true,state:"IDLE"}` 并上报 `STATE`。
- 重复 `requestId`: 只回 `COMMAND_ACK {accepted:true,state:"IDLE|SPRAYING",reason:"DUPLICATE"}`, 不重置计时、不重复执行、不重发 `STATE`。
- 非法动作回 `accepted:false, reason:"INVALID_COMMAND"`。
- 到时自动停止由本地定时器驱动, 即使 TCP 已断开也会切换为 `IDLE`; 重连认证后会立即上报当前 `STATE`。

### 摄像头 `CAMERA`

- 每路摄像头启动一个 ffmpeg 进程, 参数为:
  `-hide_banner -loglevel warning -re -stream_loop -1 -i <TEST_VIDEO> -an -c:v copy -f flv <RTMP_BASE_URL>/<cameraId>?key=<streamKey>`
- 若 `-c:v copy` 快速失败, 自动切换为兜底编码参数:
  `-c:v libx264 -preset ultrafast -tune zerolatency -pix_fmt yuv420p -g 25`
- 进程意外退出后按 `1, 2, 4, 8, 10` 秒退避自动重启并累计 `restarts`; 通过控制接口停止后不再重启。
- stderr 仅保留末尾片段并脱敏后写入日志; 日志不会输出完整推流 URL 或 streamKey。
- 状态字段: `pushing`, `restarts`, `lastExitCode`。

## 控制接口(默认端口 4100)

完整字段定义见 `docs/API_CONTRACT.md` 第 13 节。所有错误响应均为 JSON。

```bash
# 健康检查
curl -s http://localhost:4100/health
# {"status":"UP"}

# 查看所有设备与摄像头状态
curl -s http://localhost:4100/control/status

# 环境传感器切换 PM10 场景: NORMAL | EXCEEDED
curl -s -X POST http://localhost:4100/control/devices/<deviceId>/scenario \
  -H 'Content-Type: application/json' \
  -d '{"pm10Mode":"EXCEEDED"}'

# 按设备模拟断网 / 恢复: connected=false | true
curl -s -X POST http://localhost:4100/control/devices/<deviceId>/connection \
  -H 'Content-Type: application/json' \
  -d '{"connected":false}'
curl -s -X POST http://localhost:4100/control/devices/<deviceId>/connection \
  -H 'Content-Type: application/json' \
  -d '{"connected":true}'

# 摄像头推流开关: enabled=false | true
curl -s -X POST http://localhost:4100/control/cameras/<cameraId>/push \
  -H 'Content-Type: application/json' \
  -d '{"enabled":false}'
```

`GET /control/status` 示例:

```json
{
  "devices": [
    {
      "id": "<device-id>",
      "name": "环境传感器-材料堆场",
      "type": "ENV_SENSOR",
      "pointId": "<point-id>",
      "connected": true,
      "authenticated": true,
      "lastAckAt": 1766550000000,
      "lastAckCode": 0,
      "retries": 0,
      "reconnects": 0,
      "pendingRequestId": null,
      "simulateDown": false,
      "scenario": { "pm10Mode": "NORMAL" },
      "actuator": null
    },
    {
      "id": "<device-id>",
      "name": "喷淋器-材料堆场",
      "type": "SPRINKLER",
      "pointId": "<point-id>",
      "connected": true,
      "authenticated": true,
      "lastAckAt": 1766550000000,
      "lastAckCode": 0,
      "retries": 0,
      "reconnects": 0,
      "pendingRequestId": null,
      "simulateDown": false,
      "scenario": null,
      "actuator": { "state": "IDLE", "stopAt": null }
    }
  ],
  "cameras": [
    {
      "id": "<camera-id>",
      "name": "摄像头-主入口",
      "pushing": true,
      "restarts": 0,
      "lastExitCode": null
    }
  ]
}
```

说明: `scenario` 仅环境传感器非空, `actuator` 仅喷淋器非空, 不适用时为 `null`。`retries` 为累计遥测重发次数, `reconnects` 为首次认证成功后的累计重连认证次数。`GET /` 提供无外部 CDN 依赖的中文状态与操作页面, 每 2 秒轮询 `/control/status`。

错误约定:

- 未知设备/摄像头: `404` `{"error":"DEVICE_NOT_FOUND"|"CAMERA_NOT_FOUND","message":"..."}`
- 请求体字段错误: `400` `{"error":"INVALID_BODY"|"INVALID_SCENARIO"|"NOT_ENV_SENSOR","message":"..."}`
- 非法 JSON: `400` `{"error":"INVALID_JSON","message":"..."}`
- 未知路由: `404` `{"error":"NOT_FOUND","message":"..."}`

## Docker

`Dockerfile` 只使用 quay.io 公共镜像, 不依赖 Docker Hub:

```bash
cd device-simulator
podman build -t device-simulator .
podman run --rm -p 4100:4100 \
  -v "$PWD/runtime-config.json:/app/runtime-config.json:ro" \
  -v "/path/to/media:/media:ro" \
  -e TCP_HOST=platform-server \
  -e RTMP_BASE_URL=rtmp://rtmp:1935/live \
  device-simulator
```

镜像基于 `quay.io/fedora/fedora:45`, 通过 dnf 安装 `nodejs`、`npm`、`ffmpeg-free`, 在构建阶段执行 `npm ci`、`npm run build` 并移除开发依赖。Compose 服务名约定为 `device-simulator`, 控制端口映射 `4100:4100`。运行时需要挂载 `runtime-config.json` 与测试视频素材目录 `/media`。

## 测试

```bash
npm run typecheck
npm test
npm run build
```

测试使用 `node:test` + `tsx`, 不依赖真实后端、数据库或 ffmpeg:

- `test/protocol.test.ts`: 帧编码/解码, 半包/粘包, 0 长度、超长、非法 UTF-8/JSON/信封校验。
- `test/backoff.test.ts`: 退避序列与抖动上限, 256 条请求 ID 去重缓存, 日志脱敏。
- `test/config.test.ts`: 配置默认值、环境变量覆盖与非法配置校验。
- `test/sensor-device.test.ts`: 认证, 心跳, 2001 与超时同 `requestId` 重试, ACK 前不生成新样本, 业务错误后切换新样本, 场景切换, 模拟断网与重连重发。
- `test/sprinkler-device.test.ts`: 认证后立即上报 `STATE`, 命令回执顺序, 重复命令不重置计时, 自动停止, 默认/上限时长, 断网期间自动停止, 重连上报 `STATE` 与去重表保留。
- `test/camera-pusher.test.ts`: ffmpeg 参数、copy 失败后 libx264 兜底、自动重启退避、停止/恢复、日志脱敏。
- `test/control-server.test.ts`: `/health`, `/control/status`, 场景/连接/推流接口, JSON 错误处理, HTML 页面。
- `test/provision.test.ts`: 模拟 REST 后端验证登录、监测点/设备/摄像头创建与重置、0600 配置、日志不含密钥。

## 已知边界

- 摄像头推流优先使用 `-c:v copy`; 任意快速失败都会切换到 libx264 兜底并保持, 包括 RTMP 服务暂时不可用的情况。
- provision 不修改已有监测点坐标, 也不自动重新启用停用设备; 遇到已停用设备只输出提示, 模拟器认证会被后端拒绝。
- 喷淋器定时器、命令去重表与遥测未确认样本都在进程内存中; 进程重启后从 `IDLE` 开始且去重表清空。
- 控制接口无鉴权, 依赖可信演示网络; 生产部署应置于受控网络或反向代理之后。
