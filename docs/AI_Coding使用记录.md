# AI Coding 使用记录

| 项目 | 内容 |
|---|---|
| 使用工具 | Claude Code（Anthropic）与配套子代理，在项目工作区内辅助完成需求审查、设计、编码、测试与文档整理 |
| 记录日期 | 2026-12-24 |
| 记录原则 | 如实记录 AI 参与范围、人工审查与验证方式，不包含任何真实密钥、口令或令牌 |

## 1. 使用范围

| 阶段 | AI 参与内容 | 人工/自动验证 |
|---|---|---|
| 需求审查 | 审查 `REQUIREMENTS.md` v0.1 与 `MILESTONES.md`，识别推流/HLS 命名冲突、设备状态模型歧义、扬尘计数与冷却边界、TCP 边界帧、命令状态机、AI 事件契约、种子账号与密钥入库冲突、里程碑缺项等 | 逐条讨论后形成需求 v0.2 与澄清记录，修正文档链接与验收项 |
| 架构与契约 | 起草 `docs/API_CONTRACT.md`、概要设计与详细设计，统一字段、枚举、错误码与内部接口 | 契约与需求逐项对照；实现与测试按契约断言 |
| 模型技术验证 | 在 ModelScope 上筛选安全帽检测模型，确认 `iic/cv_tinynas_object-detection_damoyolo_safety-helmet`（Apache-2.0）下载与 CPU 推理依赖；用官方示例图片验证标签与耗时 | 在无网络容器内离线加载本地快照实测：单帧约 0.18～0.76 秒，`no safety hat` 高置信度检出 |
| 后端实现 | 生成 Spring Boot 工程、Flyway 表结构、JWT/RBAC、设备凭据、Netty 协议处理、遥测事务与扬尘规则、命令状态机、内部接口、WebSocket、启动对账及单元测试 | 编译、25 项单元测试、Compose 实机接口验证与故障场景验证（见测试报告） |
| 前端实现 | 生成 Vue 3 看板/报警/三维/视频/设备/监测点页面、ECharts 图表、Three.js 场景、hls.js 播放器与 WebSocket 重连逻辑 | `vue-tsc`、`vite build`、无头浏览器登录页截图与联调 |
| 设备模拟器 | 生成 TypeScript 模拟器、控制接口与 provisioning 脚本及测试 | 29 项自动化测试；容器内构建与 mock 联调；实机全链路验证 |
| AI 推理与 Worker | 生成 Flask 推理服务、JavaCV Worker 抓拍/确认/回调逻辑及测试 | 16 项推理服务测试、68 项 Worker 单元/集成测试、实机 RTMP→AI 链路验证 |
| 部署与文档 | 起草 Compose、Nginx/RTMP 配置、脚本、README 与课程文档 | 干净环境启动、健康检查、幂等/故障演练与文档核对 |

## 2. 发现与修正记录（节选）

1. **需求冲突**：推流地址直接把 `streamKey` 作为流名，与“播放地址不含密钥”冲突 → 改为 `<cameraId>` 流名、`key` 放在 `args`，并增加 rtmp 内部回调与 `/stat` 对账。
2. **模型依赖**：ModelScope 1.40 拆分 extras，`pipeline` 还依赖 `opencv`、`matplotlib`、`thop`、`timm`、`easydict` 等；PyPI 网络不稳定时改用清华镜像，版本在 `requirements.txt` 锁定。
3. **Nginx 编译**：Nginx 1.26.3 在较新 OpenSSL 下开启 `http_ssl_module` 编译告警升级为错误 → 内部 rtmp 服务本不需要 HTTPS，改用 Nginx 1.30.9、去掉 SSL 模块并加入源码 SHA-256 校验与 `--with-cc-opt="-Wno-error"`。
4. **证书/密钥**：需求与里程碑原先把种子账号写入迁移脚本，与“密码不入 Git”冲突 → 改为环境变量注入 + BCrypt 哈希，仓库仅保留 `.env.example` 占位符。
5. **告警计数口径**：明确“冷却期从创建时间起算、活动期间不累计、关闭后重新累计”，并抽取纯函数 `DustRuleEvaluator` 以单元测试锁定行为。
6. **PONG 帧格式**：实机联调发现 `PONG` 的 `data` 为 `null`，模拟器按协议拒绝并反复重连 → `DeviceFrames.pong` 改为输出空对象 `{}`，联调连接稳定。
7. **越权错误码**：安全员写接口被 Spring Security 拒绝后，被通用异常处理器捕获成 500 → 增加 `AccessDeniedException` 专用处理器返回 403 与中文原因。
8. **内部接口信封**：Worker 解析 `/internal/v1/cameras` 报缺少 `items`，原因是内部接口沿用了 REST 统一信封，而契约要求裸对象 → 内部接口改为返回 `{items,total}` / `{result,alarmId}` 裸 JSON，并补充 `total`。
9. **RTMP 回调参数**：nginx-rtmp 1.2.2 并不传递 `args=key=...`，而是把推流 URL 查询参数直接展开成表单字段 `key=...`，导致有效密钥被拒 403 → 后端同时兼容 `args=key=...` 与直接 `key` 字段，并更新契约说明。
10. **推流编码兜底**：容器内 `ffmpeg-free` 无 `libx264`，首次推流失败后模拟器永久切到 `libx264` 导致无法恢复 → 检测 “Unknown encoder / Encoder not found” 后标记不可用并恢复 `copy` 重试，补充单元测试。
11. **摄像头对账**：凭据重置断开推流后，Worker 的播放客户端仍出现在 `/stat` 中，旧解析把任意流都判为在线 → 仅统计包含 `<publishing/>` 的流；同时把 Nginx-rtmp 改为单 worker 进程以正确共享流状态。
12. **容器重启 DNS 缓存**：Podman 重启容器会更换 IP，Nginx 静态 `proxy_pass` 与 JVM DNS 缓存导致重启后 502/超时 → 网关与 rtmp 入口脚本注入容器 DNS 解析器并使用变量式 `proxy_pass`，Java 服务设置 `sun.net.inetaddr.ttl=5`。
13. **模型快照供应链固定**：安全审查指出 `trust_remote_code=True` 配合默认 `master` 版本存在模型代码漂移/替换风险 → 将 `prepare_model.py` 的默认 revision 固定到提交 `013e3f401e6aaf81dc03f8048515e33b78a09052`，新增 `model-files.sha256` 锁定 5 个必需文件哈希；准备脚本与 `app.py` 加载前均校验，篡改/缺失时拒绝加载，并补充 5 项校验测试（推理服务共 15 项）。
14. **推理接口鉴权失败关闭**：安全审查指出 `INTERNAL_API_TOKEN` 未配置时 `_is_authorized()` 放行 `/v1/infer` → 改为未配置令牌一律拒绝（401），启动时输出告警，`/health` 保持公开；同步更新契约、需求、测试与文档，补充默认拒绝测试（推理服务共 16 项）。

## 3. 人工审查与验证要求

- AI 生成的代码均需通过编译/类型检查、自动化测试与联调验证后才能勾选里程碑。
- 涉及安全与密钥的内容由脚本生成或环境变量注入；不把真实 `.env`、模型权重、模拟器配置、快照提交到仓库。
- 关键业务规则（报警、命令、幂等、AI 确认）以需求与契约文档为准，不以 AI 记忆为准。
- 验证证据（测试输出、接口响应、页面截图/记录）汇总在 `docs/测试报告.md` 与 `MILESTONES.md` 勾选备注中。
