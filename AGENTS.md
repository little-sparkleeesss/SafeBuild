# AGENTS.md — 建筑安全智能监控平台

本项目是本科实验原型：单工地、模拟设备、Web 演示平台。先读 `REQUIREMENTS.md`、`MILESTONES.md` 和 `docs/API_CONTRACT.md`；接口字段以 `docs/API_CONTRACT.md` 为准。

## 目录

| 目录 | 内容 | 技术 |
|---|---|---|
| `platform-server/` | 业务后端（REST、WebSocket、Netty TCP 接入） | Java 25、Spring Boot 3.5、MyBatis-Plus、MySQL 8.4、Redis 7、Flyway |
| `web/` | 前端单页应用 | Vue 3、Vite、TypeScript、ECharts、Three.js、hls.js |
| `device-simulator/` | 环境传感器/喷淋器 TCP 模拟器与摄像头 FFmpeg 推流 | Node 22+、TypeScript、Express 5、原生 `net` |
| `ai-inference/` | 安全帽识别推理服务 | Python 3.12、Flask、ModelScope、PyTorch CPU |
| `vision-worker/` | 拉 RTMP、抽帧、确认事件、抓拍、回调后端 | Java 25、JavaCV、Jackson |
| `deploy/` | Docker Compose、Nginx 网关、Nginx-rtmp、脚本与媒体 | Podman/Docker Compose |
| `docs/` | 课程文档、契约、AI Coding 留痕 | Markdown |

## 常用命令

```bash
# 后端单元测试（容器内执行）
podman run --rm --security-opt label=disable -v "$PWD/platform-server:/src" -w /src quay.io/fedora/fedora:45 \
  sh -c 'dnf -q install -y java-25-openjdk-devel maven && mvn -q test'
# 或本机已安装 Maven/JDK 时直接：cd platform-server && mvn -q test

# 前端
cd web && npm install && npm run type-check && npm run build

# 模拟器
cd device-simulator && npm install && npm run build

# AI 推理服务（容器内 Python 3.12）
# 见 ai-inference/README.md

# 视觉 Worker（容器内执行）
podman run --rm --security-opt label=disable -v "$PWD/vision-worker:/src" -w /src quay.io/fedora/fedora:45 \
  sh -c 'dnf -q install -y java-25-openjdk-devel maven && mvn -q test package'

# 启动（本机 Podman 需 rootless socket）
systemctl --user start podman.socket
cd deploy && docker compose --env-file ../.env up -d --build
```

## Git 约定

- 默认分支 `main`；功能与修复在本地完成并通过测试后再整理提交。
- 提交信息使用中文简述变更，推荐 `feat: ...`、`fix: ...`、`docs: ...`、`test: ...` 前缀，一次提交聚焦一个主题。
- 提交前检查 `git status`，禁止提交 `.env`、真实口令/密钥、模型缓存、抓拍图、模拟器运行时配置与构建产物。
- 仅在用户明确要求时提交或推送；不向未确认的远端推送。

## 约定

- 只用 rootless 容器（本机 `docker` 是 Podman 别名）；不要尝试 rootful。
- 宿主机不保证预装 Maven/javac；编译与测试可借助 `quay.io/fedora/fedora:45` 容器完成（`dnf install java-25-openjdk-devel maven`）。
- 不提交任何真实口令、密钥、模型权重、运行时配置；`.env.example` 只放占位符。
- 设备凭据只存 BCrypt 哈希，明文只返回一次；日志不得打印明文凭据或完整 JWT。
- 业务状态枚举与字段名不得偏离 `docs/API_CONTRACT.md`。
- 格式化：Java 4 空格、TS/前端 2 空格；UTF-8；不要写入装饰性 emoji。
