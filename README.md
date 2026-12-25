# 建筑安全智能监控平台

本科实验原型：单工地场景下的安全监控平台，以模拟设备和模拟视频演示两条闭环：

- 环境监测 → 扬尘超限报警 → 自动/人工喷淋 → 报警处置
- 摄像头 RTMP 推流 → AI 未戴安全帽识别 → 抓拍留证 → 报警处置

完整需求见 `REQUIREMENTS.md`，实施清单见 `MILESTONES.md`，接口契约见 `docs/API_CONTRACT.md`，课程文档见 `docs/`。

## 文档地图

| 分类 | 文档 | 内容与用途 |
|---|---|---|
| 入门与协作 | `README.md` | 本文件：环境准备、启动步骤、演示路径、测试命令与安全约定 |
| | `AGENTS.md` | 面向编码协作工具：目录职责、测试命令、格式化与 Git 约定 |
| 需求与契约基线 | `REQUIREMENTS.md` | 需求规格 v0.2：首版范围、数据口径、功能/非功能需求、验收与交付物 |
| | `MILESTONES.md` | 实施清单：里程碑完成标准、勾选证据与进度记录 |
| | `docs/API_CONTRACT.md` | REST、WebSocket、设备 TCP、内部接口与模拟器控制接口字段及错误码 |
| 课程归档文档 | `docs/项目开发计划.md` | 项目目标、工作分解、分工、技术路线、风险、质量保证与交付物 |
| | `docs/需求分析说明书.md` | 需求摘要（归档用）；完整规则以 `REQUIREMENTS.md` 为准 |
| | `docs/概要设计说明书.md` | 总体架构、技术选型、模块划分、关键流程、数据与部署拓扑 |
| | `docs/详细设计说明书.md` | 表结构、鉴权、TCP 接入、遥测/报警/命令状态机、各模块与运维 |
| | `docs/源程序说明.md` | 仓库结构、各模块源码入口、构建运行方式与阅读顺序 |
| | `docs/测试计划.md` | 测试目标、环境、策略、用例、准入退出准则与风险 |
| | `docs/测试报告.md` | 自动化测试、全链路验收、故障演练、负载数据、已知限制与结论 |
| | `docs/小组会议记录.md` | 需求评审与集成验收两次会议的结论、行动项与遗留问题 |
| 留痕记录 | `docs/AI_Coding使用记录.md` | AI 参与范围、发现与修正记录、人工审查与验证要求 |
| | `docs/ai-coding/README.md` | AI Coding 留痕目录索引 |
| 组件与素材说明 | `web/README.md` | 前端技术栈、构建、路由、实时同步与目录结构 |
| | `device-simulator/README.md` | 模拟器配置、运行行为、环境变量、控制接口与测试 |
| | `ai-inference/README.md` | 模型说明、推理接口、模型缓存准备、容器运行与性能参考 |
| | `vision-worker/README.md` | 处理流程、环境变量、构建测试、限制与设计取舍 |
| | `deploy/media/README.md` | 演示素材生成方式、来源许可、校验值与不入库说明 |

建议阅读顺序：`REQUIREMENTS.md` → `MILESTONES.md` → `docs/API_CONTRACT.md` → `docs/概要设计说明书.md` / `docs/详细设计说明书.md` → 需要运行或排查时查根 `README.md` 与对应组件 `README.md` → 验收数据看 `docs/测试报告.md`。

## 架构与目录

```
浏览器 ──> gateway (Nginx :8080) ──> platform-server (:8080 REST / :9099 TCP)
              │  /ws /hls /snapshots       │  MySQL 8.4 + Redis 7
              └──> rtmp (Nginx-rtmp) <────┘
                         ▲          ▲
       device-simulator ─┘          └─ vision-worker ──> ai-inference (Flask)
       （传感器/喷淋器 TCP、摄像头 FFmpeg 推流、控制 API :4100）
```

| 目录 | 说明 | 技术 |
|---|---|---|
| `platform-server/` | 业务后端：REST、WebSocket、Netty TCP 设备接入 | Java 25、Spring Boot 3.5、MyBatis-Plus、Flyway |
| `web/` | 前端单页应用：看板、报警、三维现场、视频、设备与点位管理 | Vue 3、Vite、TypeScript、ECharts、Three.js、hls.js |
| `device-simulator/` | 环境传感器/喷淋器 TCP 模拟器、摄像头推流、provision 脚本 | Node 22+、TypeScript、Express 5、FFmpeg |
| `ai-inference/` | 安全帽检测推理服务（ModelScope DAMO-YOLO，CPU） | Python 3.12、Flask、Gunicorn、PyTorch |
| `vision-worker/` | 拉 RTMP、1 fps 抽帧、防抖确认、抓拍、内部回调 | Java 25、JavaCV 1.5.14 |
| `deploy/` | Compose 编排、网关、Nginx-rtmp、模型准备脚本与演示素材 | Podman / Docker Compose |
| `docs/` | 需求分析、概要/详细设计、测试计划与报告、会议记录、AI Coding 记录 | Markdown |

## 前置条件

- Linux，rootless Podman（本机 `docker` 为 Podman 包装），先执行 `systemctl --user start podman.socket`
- 可访问 `quay.io`（基础镜像）与 Maven/npm/PyPI 镜像；Docker Hub 不可达时不影响启动
- 建议可用内存 8 GiB 以上；首次构建需要编译 Nginx、下载依赖
- 宿主机需有 FFmpeg（支持 libx264），用于首次准备阶段从模型示例图生成演示视频
- 端口：`8080`（网关）、`4100`（模拟器控制 API）、`13306`/`16379`（MySQL/Redis，仅本机监听）

## 快速开始

```bash
# 1. 准备环境变量（.env 已被 gitignore，不提交）
cp .env.example .env
# 编辑 .env，将口令/密钥改为随机值

# 2. 准备模型缓存与演示素材（模型约 130 MB 写入 deploy/model-cache；演示素材由脚本现场生成到 deploy/media，均不入库）
deploy/scripts/prepare-models.sh

# 3. 启动核心服务（MySQL、Redis、后端、Nginx-rtmp、AI 推理、视觉 Worker、网关）
#    首次构建需编译 Nginx 并下载 Maven/npm/PyPI 依赖，耗时取决于网络
cd deploy
docker compose --env-file ../.env up -d --build

# 4. 初始化演示点位与设备，生成模拟器配置
docker compose --env-file ../.env --profile demo run --rm provision

# 5. 启动设备模拟器与摄像头推流
docker compose --env-file ../.env --profile demo up -d device-simulator

# 6. 打开平台
# http://127.0.0.1:8080  （账号见 .env：SEED_ADMIN_USERNAME / SEED_OPERATOR_USERNAME）
# 模拟器状态页 http://127.0.0.1:4100/
```

说明：

- `provision` 可重复执行；每次执行会重置设备凭据，执行后需重启 `device-simulator` 使其读取新配置。
- 停止服务：`cd deploy && docker compose --env-file ../.env down`（加 `-v` 会清空 MySQL/Redis 数据卷）。
- 可选端口变量：`GATEWAY_PORT`、`SIM_CONTROL_PORT`、`MYSQL_HOST_PORT`、`REDIS_HOST_PORT`。

## 演示路径

1. 登录后进入实时看板：查看各监测点在线状态、PM10 曲线；模拟器默认 1 Hz 上报，PM10 连续超限后触发报警并自动喷淋约 60 秒。
2. 报警中心：安全员可确认/关闭报警；管理员可人工下发喷淋命令（`SPRAY_ON`/`SPRAY_OFF`）。
3. 视频页：摄像头推流经 RTMP 转 HLS 播放；未戴安全帽达到确认条件后生成 CRITICAL 报警并附带抓拍图（`/snapshots/<eventId>.jpg`）。
4. 三维现场：展示监测点、设备、最新值、活动报警与喷淋执行器状态。
5. 设备/点位管理（管理员）：设备凭据仅创建/重置时返回一次；禁用或删除设备会导致连接断开。

## 测试

```bash
# 后端单元测试（宿主机无 Maven 时可在容器内执行，首次需下载依赖）
cd platform-server
podman run --rm --security-opt label=disable -v "$PWD:/src" -w /src quay.io/fedora/fedora:45 \
  sh -c 'dnf -q install -y java-25-openjdk-devel maven && mvn -q test'

# 前端类型检查与构建
cd web && npm ci && npm run type-check && npm run build

# 模拟器测试
cd device-simulator && npm ci && npm test

# AI 推理服务测试（需先执行 prepare-models.sh 生成模型缓存与示例图片）
cd ..
podman run --rm --security-opt label=disable \
  -v "$PWD/deploy/model-cache:/models:ro" -v "$PWD/deploy/media:/data:ro" \
  --entrypoint /opt/app-root/bin/python3 localhost/safety-ai-inference:latest \
  -m unittest discover -s tests

# 视觉 Worker 测试（容器内执行）
cd vision-worker
podman run --rm --security-opt label=disable -v "$PWD:/src" -w /src quay.io/fedora/fedora:45 \
  sh -c 'dnf -q install -y java-25-openjdk-devel maven && mvn -q test'
```

前端、模拟器、AI 推理与 Worker 的运行说明见各自目录下的 `README.md`；后端与部署细节见 `docs/源程序说明.md` 与 `docs/详细设计说明书.md`；测试结果与故障演练记录见 `docs/测试报告.md`。

CI：`.github/workflows/build-images.yml` 通过 `workflow_dispatch` 手动触发，并行构建并推送 6 个镜像到 `ghcr.io/<owner>/safety-<name>:<tag>`：在分支上触发时标签为 `nightly`，选择 Git tag 触发时使用该 tag 作为镜像标签（`platform-server`、`vision-worker`、`ai-inference`、`device-simulator`、`gateway`、`rtmp`）。

## 安全与约定

- 仅使用 rootless 容器，不启动 rootful 容器。
- 不提交任何真实口令、密钥、模型权重、抓拍图与运行时配置；`.env`、`deploy/model-cache/`、`deploy/snapshots/`、`deploy/runtime/` 已忽略。
- `deploy/media/` 的演示素材（约 180 KiB）由 `deploy/scripts/prepare-media.sh` 从模型快照示例图现场生成，仅 `deploy/media/README.md` 入库；AI 抓拍图等运行时图片不入库。
- 设备凭据只保存 BCrypt 哈希，明文仅在创建/重置响应中返回一次；日志不打印明文凭据或完整 JWT。
- AI 模型快照固定到 ModelScope 提交 `013e3f401e6aaf81dc03f8048515e33b78a09052`；`ai-inference/model-files.sha256` 校验必需文件，准备脚本与推理服务启动时都会检查，校验失败拒绝加载模型代码。
- 推理接口 `/v1/infer` 强制校验 `X-Internal-Token`；`INTERNAL_API_TOKEN` 未配置时拒绝全部推理请求（401），`/health` 仅返回健康状态。
- 内部接口 `/internal/v1/**` 需 `X-Internal-Token`，网关拒绝外部访问该路径前缀。

## 许可

本项目自有源代码采用 [MIT License](LICENSE)（Copyright (c) 2026 little-sparkleeesss）。

第三方依赖、模型权重与外部服务镜像不适用 MIT，各自保留原许可证；本项目未修改其源码，主要评估结论如下：

| 范围 | 主要许可证 | 需要留意的组件 |
|---|---|---|
| `platform-server` | Apache-2.0、BSD、MIT | MySQL Connector/J 为 GPLv2 + FOSS Exception；Logback 为 EPL-2.0 / LGPL-2.1；H2、JUnit 等测试依赖不进入运行时 |
| `vision-worker` | Apache-2.0、BSD、MIT | JavaCV 为 Apache-2.0（JavaCPP 另列 GPLv2+CPE 选项）；其自带 FFmpeg 原生库为 LGPL-3.0-or-later（使用的是标准产物，未使用 GPL 变体） |
| `ai-inference` | Apache-2.0、MIT、BSD、PSF | `easydict` 为 LGPL-3.0-only；`certifi`、`tqdm` 为 MPL-2.0；模型权重与示例素材为 Apache-2.0（不随仓库分发） |
| `web` / `device-simulator` | MIT、Apache-2.0、ISC、BSD | `@fontsource` 字体为 OFL-1.1；`lightningcss` 为 MPL-2.0（构建期依赖） |
| 部署镜像 | Nginx、nginx-rtmp-module 为 BSD-2-Clause | MySQL、Redis 7 与 Fedora 基础镜像等按各自上游许可单独使用/分发 |

LGPL、MPL、EPL 等弱 copyleft 组件及 OFL 字体均为未修改的独立依赖，不要求本项目源码改用相同许可证；公开分发源码或镜像时，请保留对应组件的许可证与版权通知。模型权重与演示素材来源分别见 `ai-inference/README.md` 与 `deploy/media/README.md`。
