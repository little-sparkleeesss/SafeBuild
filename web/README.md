# 建筑安全智能监控平台 · Web 前端

单工地安全监测原型的前端单页应用（Vue 3 + Vite + TypeScript）。覆盖登录鉴权、实时监控看板、报警中心、三维现场、视频监控、设备管理与监测点管理。

## 技术栈

- Vue 3.5、Vue Router 4.6、TypeScript 5.9、Vite 8
- Axios（REST 信封解包与 401 统一处理）、原生 WebSocket（JWT 鉴权、指数退避重连）
- ECharts 6（遥测趋势与历史曲线）、Three.js 0.188（三维现场）、hls.js（HLS 直播）
- 手写 CSS 设计令牌与组件样式；IBM Plex Sans / Mono 通过 Fontsource 本地打包，无外部 CDN 或在线字体

## 开发与构建

```bash
cd web
npm install
npm run dev          # 开发服务器，默认 http://localhost:5173
npm run type-check   # vue-tsc --noEmit
npm run build        # vite build，产物输出到 dist/
npm run preview      # 预览构建产物
```

开发代理在 `vite.config.ts` 中配置，默认转发到 `http://127.0.0.1:8080`：

| 路径 | 目标 | 说明 |
|---|---|---|
| `/api` | 后端 REST `/api/v1` | 含登录、业务接口 |
| `/ws` | 后端 WebSocket `/ws/v1/monitor` | `ws: true` |
| `/snapshots` | 快照只读目录 | AI 报警抓拍图 |
| `/hls` | 网关 HLS 输出 | 浏览器直播播放 |

如需修改代理目标，复制 `.env.example` 为 `.env.local` 并设置 `VITE_PROXY_TARGET`（默认 `http://127.0.0.1:8080`）。生产构建由网关同源提供静态资源、`/api`、`/ws`、`/snapshots` 与 `/hls`。

## 页面与路由

| 路由 | 页面 | 主要能力 |
|---|---|---|
| `/login` | 登录 | 用户名/密码登录、错误提示、失效会话提示、登录态路由守卫 |
| `/dashboard` | 监控看板 | 设备在线/离线/停用与活动报警概览、PM10 等指标趋势（点位/设备/指标/粒度/时间范围）、最近报警、喷淋执行器实时状态、监测点卡片 |
| `/alarms` | 报警中心 | 级别/类型/状态/点位/时间筛选与分页、详情抽屉（固定证据、AI 抓拍图与占位、关联喷淋命令实时状态/执行器状态/预计结束时间）、确认与关闭（可选备注、409 冲突提示） |
| `/scene` | 三维现场 | Three.js 场地基准面/网格、按坐标摆放的监测点与设备标记、在线/离线/停用状态色、活动报警脉冲环、喷淋水流、点击标记/标签查看详情面板 |
| `/video` | 视频监控 | 摄像头在线/离线/停用列表、按需获取 HLS 地址并用 hls.js 播放、加载/离线/停用/错误/不支持状态与重试、离线自动刷新 |
| `/devices` | 设备管理 | 类型/状态/点位筛选与分页、详情抽屉（最新遥测、历史曲线、喷淋手动启停与命令历史）；管理员可新增、编辑、启停用、删除、重置凭据（一次性密钥弹窗与复制） |
| `/points` | 监测点管理 | 点位列表与坐标/绑定设备数；管理员可新增、编辑、删除（绑定设备时展示服务端 409 冲突原因） |

两个角色（`ADMIN` / `SAFETY_OPERATOR`）都可访问所有只读页面并处理报警、下发喷淋命令；设备与监测点的维护控件仅对管理员显示，权限最终由后端强制校验。

## 实时同步模型

- `src/composables/useMonitorSocket.ts`：同源连接 `ws(s)://location.host/ws/v1/monitor`，连接后 5 秒内发送 `AUTH`；处理 `AUTH_OK` 及 `TELEMETRY_UPDATED`、`DEVICE_STATUS_CHANGED`、`ALARM_CREATED`、`ALARM_UPDATED`、`COMMAND_UPDATED`、`ACTUATOR_STATE_CHANGED`。
- 断线后按 1s → 2s → 4s → 8s → 15s（加抖动）退避重连；浏览器离线/恢复上线自动暂停与重连；重连鉴权成功后通过 `useResync` 通知当前页面重新拉取 REST 快照。
- 顶栏“同步”按钮触发同一套快照重同步；实时连接状态、重连次数与离线状态在顶栏显示。
- 看板、设备详情、三维现场与视频页同时根据 WebSocket 事件做增量更新，并在重连后以 REST 快照兜底。

## 目录结构

```text
src/
  api/            # 类型、Axios 实例、信封处理与各业务接口
  components/     # 图表、报警/设备/点位组件与通用 UI（Modal、Drawer、Toast 等）
  composables/    # useAuth、useMonitorSocket、useSync、useToast、useNow
  layouts/        # AppShell（侧边栏、顶栏、实时/离线指示、用户与退出）
  router/         # 路由与登录守卫
  styles/         # 设计令牌、基础样式、通用组件样式
  three/          # SiteScene：Three.js 场景、标记、射线拾取、动画与释放
  utils/          # 时间/指标/状态格式化、会话存储、剪贴板、焦点与滚动锁
  views/          # 登录、看板、报警、三维、视频、设备、监测点页面
```

## 接口约定与实现说明

- REST 响应按 `{code, message, data, requestId}` 解包；失败时展示后端 `message`（网络错误/超时提供可读兜底），401 清理本地会话并跳转登录。
- 设备凭据只在创建/重置成功的响应中短暂展示于一次性弹窗，不写入全局状态、列表或日志；关闭后立即清除。
- 直播地址仅允许同源路径；抓拍图仅加载同源 `/snapshots/...`，缺失或加载失败时展示占位与原因。
- 后端命令 DTO 未提供 `expectedEndAt`：对 `ACKED` 的 `SPRAY_ON`，前端按 `ackedAt`（次选 `sentAt` / `createdAt`）+ `durationSec` 估算预计结束时间，并明确标注为按回执时间估算；实际喷淋状态始终以设备上报的执行器状态为准。
- 遥测最新值接口按“点位”返回最近一条，没有按设备的 latest 接口：设备详情中仅当该条上报来自当前设备时展示为“最新遥测”，否则提示该点位最新数据来自其他设备。
- `ALARM_UPDATED` WebSocket 事件可能不含 `commands`，报警详情抽屉会保留已加载的关联命令并以 `COMMAND_UPDATED` 增量更新。
- 监测点与设备删除等非实时推送的变更通过进入页面、手动同步或 WebSocket 重连后的快照同步刷新。
