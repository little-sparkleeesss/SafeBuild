# AI 推理服务 ai-inference

建筑安全智能监控平台的安全帽识别推理服务：Flask + ModelScope，PyTorch CPU 推理。
只负责把一帧 JPEG 转成统一检测结构，不写业务库、不落盘图片，由 `vision-worker` 拉取 RTMP 抽帧后调用。

- 接口基线：`docs/API_CONTRACT.md` 第 12 节、`REQUIREMENTS.md` 第 3.5 / 4.6 / 5.3 节
- 非功能约束：NFR-07 无 GPU 时 CPU 推理可用；推理不可用只影响 AI 报警，不影响直播和主后端
- 技术栈：Python 3.12、Flask、gunicorn、ModelScope 1.40.3、PyTorch 2.16 CPU

## 模型

| 项目 | 内容 |
|---|---|
| ModelScope 模型 ID | `iic/cv_tinynas_object-detection_damoyolo_safety-helmet` |
| 结构 | DAMO-YOLO-S（TinyNAS L25-S） |
| 许可证 | Apache-2.0 |
| 原始类别 | `safety hat`、`no safety hat` |
| 归一化标签 | `safety hat` -> `HELMET`，`no safety hat` -> `NO_HELMET`，其他类别忽略 |
| 权重文件 | `damoyolo_tinynasL25_S_safetyhelmet.pt`（约 131 MB） |
| 固定快照版本 | ModelScope 提交 `013e3f401e6aaf81dc03f8048515e33b78a09052` |
| 完整性校验 | `model-files.sha256` 列出 5 个必需文件的 SHA-256；推理服务加载前校验 |

模型权重不进入 Git 仓库，也不打包进镜像；由 `prepare_model.py` 按固定提交版本预先下载到
`deploy/model-cache`，运行时以只读卷挂载到容器 `/models`。模型快照包含自定义结构代码
`damoyolo.py`，加载时需要 `trust_remote_code=True`，因此先通过 SHA-256 校验才允许执行模型代码；
校验失败时服务拒绝加载并保持 `/health` 503。

默认本地快照路径：

```
/models/models/iic--cv_tinynas_object-detection_damoyolo_safety-helmet/snapshots/013e3f401e6aaf81dc03f8048515e33b78a09052
```

## 接口

服务仅部署在内部网络（Compose 内部端口 5000，不经过公网网关）。

### `GET /health`

模型加载成功返回 HTTP 200；模型加载失败返回 HTTP 503，`status` 为 `DOWN`。
该接口不校验内部令牌。

```json
{"status": "UP", "model": "iic/cv_tinynas_object-detection_damoyolo_safety-helmet"}
```

```json
{"status": "DOWN", "model": "iic/cv_tinynas_object-detection_damoyolo_safety-helmet"}
```

### `POST /v1/infer`

请求：

- 请求头：`Content-Type: image/jpeg` 与 `X-Internal-Token`（必须匹配服务端 `INTERNAL_API_TOKEN`）
- 请求体：原始 JPEG 字节（不解析 multipart，不保存图片）

成功响应 HTTP 200：

```json
{"detections": [{"label": "NO_HELMET", "score": 0.801, "bbox": [70, 127, 143, 210]}]}
```

处理规则：

- 使用 PIL 解码并转 RGB，空请求体或无法解码返回 HTTP 400 `{"error": "..."}`
- `label` 固定为 `HELMET` / `NO_HELMET`；`score` 为 0~1 浮点数，保留 4 位小数
- `bbox` 为提交帧原始像素坐标 `[x1, y1, x2, y2]`（整数）；越界坐标夹紧到图像范围，
  夹紧后 `x1 >= x2` 或 `y1 >= y2` 的非法框丢弃
- 默认丢弃原始分数低于 `SCORE_FLOOR`（默认 0.05，可配置）的检测；0.60 置信度阈值由 Worker 执行
- 检测结果按 `score` 降序返回；未识别的模型类别忽略
- 推理调用加了进程内锁，多线程请求串行进入 PyTorch 模型；解码在锁外执行
- 服务不写文件、不持久化图片，日志不记录请求体

错误响应（JSON `{"error": "..."}`）：

| HTTP | 场景 |
|---|---|
| 400 | 空请求体、非图片/损坏/截断的 JPEG |
| 401 | 服务端未配置 `INTERNAL_API_TOKEN`（默认拒绝），或缺少/错误的 `X-Internal-Token` |
| 503 | 模型未能加载（启动时加载失败或目录缺失） |
| 500 | 推理过程异常 |

## 环境变量

| 变量 | 默认值 | 说明 |
|---|---|---|
| `PORT` | `5000` | 服务监听端口（gunicorn 与开发服务器均使用） |
| `MODEL_DIR` | `/models/models/iic--cv_tinynas_object-detection_damoyolo_safety-helmet/snapshots/013e3f401e6aaf81dc03f8048515e33b78a09052` | 本地模型快照目录（必须已存在且 SHA-256 校验通过，离线可加载） |
| `MODEL_ID` | `iic/cv_tinynas_object-detection_damoyolo_safety-helmet` | 上报给 `/health` 的模型 ID |
| `TORCH_THREADS` | 未设置（PyTorch 默认） | 设置 `torch.set_num_threads`，限制推理线程数 |
| `INTERNAL_API_TOKEN` | 空 | 必填；`/v1/infer` 校验 `X-Internal-Token`，未配置时拒绝所有推理请求（401）；`/health` 仍公开。Compose 会设置该值 |
| `SCORE_FLOOR` | `0.05` | 返回检测的最低原始置信度（Worker 仍按 0.60 过滤） |
| `LOG_LEVEL` | `INFO` | 服务自身日志级别；第三方日志固定压到 `ERROR` |
| `MODELSCOPE_LOG_LEVEL` | `40`（`ERROR`） | 未显式设置时由应用默认设为 40，避免 ModelScope/timm 噪声 |

## 文件

| 文件 | 说明 |
|---|---|
| `app.py` | Flask 应用，模块级 `app`；启动时加载一次模型；`python app.py` 可起开发服务器 |
| `requirements.txt` | 固定版本的直接与传递依赖（含 PyTorch CPU 索引与清华 PyPI 镜像配置） |
| `Dockerfile` | 基于 `quay.io/sclorg/python-312-c9s:latest`，uid 1001 非 root 运行 |
| `prepare_model.py` | 按固定 revision 下载/校验 ModelScope 模型快照到 `MODELSCOPE_CACHE` |
| `model-files.sha256` | 固定快照必需文件的 SHA-256 清单（准备阶段与推理启动时共用） |
| `tests/test_app.py` | `unittest` 测试：健康检查、真实图片推理、非法输入、令牌、异常加载、后处理边界 |
| `tests/test_prepare_model.py` | `unittest` 测试：固定 revision、SHA-256 校验、缺失/篡改快照拒绝 |
| `README.md` | 本文档 |

## 模型缓存准备

`prepare_model.py` 从 `MODELSCOPE_CACHE` 读取缓存根目录（未设置时默认 `<仓库>/deploy/model-cache`），
调用 `modelscope.hub.snapshot_download.snapshot_download` 生成如下布局：

```
deploy/model-cache/
└── models/
    ├── iic--cv_tinynas_object-detection_damoyolo_safety-helmet/
    │   └── snapshots/013e3f401e6aaf81dc03f8048515e33b78a09052/{configuration.json,damoyolo.py,*.pt,label_map.pkl,tinynas_L25_k1kx.txt,...}
    └── iic/cv_tinynas_object-detection_damoyolo_safety-helmet -> ../iic--.../snapshots/013e3f401e6aaf81dc03f8048515e33b78a09052
```

脚本是幂等的：快照完整且 5 个必需文件 SHA-256 与 `model-files.sha256` 一致时直接成功退出，不访问网络；
已有快照校验不通过时拒绝继续（需人工检查或删除后重跑）；`--force` 强制重新走 `snapshot_download`；
`--offline` 只从本地缓存解析；`--model-id` / `--revision` 可覆盖，但下载后仍必须通过同一份 SHA-256 清单校验。
默认固定 revision 为提交 `013e3f401e6aaf81dc03f8048515e33b78a09052`，避免 `master` 漂移。

`deploy/scripts/prepare-models.sh` 会在 Compose 启动前调用本脚本，并把 `MODELSCOPE_CACHE`
设为 `deploy/model-cache` 的绝对路径。手动执行示例（在仓库根目录）：

```bash
# 方式一：使用已构建的推理镜像联网下载到 deploy/model-cache
podman run --rm --network=host --security-opt label=disable -u 0 \
  -v "$PWD/deploy/model-cache:/models" \
  -e MODELSCOPE_CACHE=/models \
  ai-inference:local /opt/app-root/bin/python3 /app/prepare_model.py

# 方式二：使用本地已装好依赖的 Python 环境
MODELSCOPE_CACHE="$PWD/deploy/model-cache" python ai-inference/prepare_model.py

# 已有缓存、仅离线校验（不联网）
MODELSCOPE_CACHE="$PWD/deploy/model-cache" python ai-inference/prepare_model.py --offline
```

`MODEL_DIR` 默认值对应缓存根目录挂载到 `/models` 时的快照路径；如果缓存放在其他位置，
覆盖 `MODEL_DIR` 或保持 `/models` 挂载约定。模型权重禁止提交到 Git（`.gitignore` 已忽略
`deploy/model-cache/`）。

## 运行

### 容器内测试（离线验证）

测试使用 Flask test client，默认从 `/data` 读取 `000505.jpg`、`part2_002012.jpg`
（可用 `TEST_IMAGE_DIR` 覆盖），模型从 `MODEL_DIR`（默认 `/models/...`）加载。
使用仓库外已安装依赖的环境和缓存时，`--network=none` 可证明完全离线可用：

```bash
# 在仓库根目录执行
podman run --rm --network=none --security-opt label=disable -u 0 \
  -v /tmp/ai-venv:/venv:ro \
  -v /tmp/ms-cache:/models:ro \
  -v /tmp/demo_imgs:/data:ro \
  -v "$PWD/ai-inference:/app:ro" -w /app \
  -e PYTHONDONTWRITEBYTECODE=1 \
  quay.io/sclorg/python-312-c9s:latest \
  /venv/bin/python -m unittest discover -s tests -v
```

预期覆盖：

- `/health` 返回 200 UP 与锁定模型 ID
- `000505.jpg` 返回 `NO_HELMET` 高置信度检测（最高分 > 0.60），框为合法整数像素坐标
- `part2_002012.jpg` 返回 `HELMET` 高置信度检测，越界框被夹紧
- 空请求体、垃圾字节、截断 JPEG 返回 400 JSON
- 配置/未配置 `INTERNAL_API_TOKEN` 时缺少、错误、正确令牌的行为（未配置时默认拒绝并返回 401，正确令牌返回 200），`/health` 不受保护
- 模型目录不可用、快照文件缺失或 SHA-256 校验失败时 `/health` 返回 503 DOWN、`/v1/infer` 返回 503；恢复后重新加载为 UP
- 后处理对 numpy 数组/标量标签、未知类别、NaN、越界框、退化框、低分框的容错
- `prepare_model.py` 的固定 revision、SHA-256 清单校验，以及缺失/空文件/篡改文件被拒绝

### 本地开发服务器

```bash
PORT=5000 INTERNAL_API_TOKEN=change-me MODEL_DIR="$PWD/deploy/model-cache/models/iic--cv_tinynas_object-detection_damoyolo_safety-helmet/snapshots/013e3f401e6aaf81dc03f8048515e33b78a09052" \
  python app.py
```

### gunicorn（镜像内使用）

```bash
gunicorn -w 1 --threads 4 -b 0.0.0.0:${PORT:-5000} --timeout 120 --access-logfile - --error-logfile - app:app
```

单进程（模型只加载一次）加 4 线程；`app.py` 内部用锁串行化模型前向，避免 PyTorch CPU 并发问题。
`--timeout 120` 给模型首次加载与排队请求留足余量，Worker 侧默认 10 秒请求超时。

### 镜像构建与运行

```bash
# 在 ai-inference 目录构建（--format docker 让 Dockerfile 的 HEALTHCHECK 生效；
# Podman 默认 OCI 格式会忽略 HEALTHCHECK，此时由 Compose 服务声明等效健康检查）
podman build --format docker -t ai-inference:local .

# 运行（模型缓存只读挂载；--network=none 证明离线可运行）
podman run --rm --network=none --security-opt label=disable \
  -p 127.0.0.1:5000:5000 \
  -v "$PWD/../deploy/model-cache:/models:ro" \
  -e INTERNAL_API_TOKEN=change-me \
  ai-inference:local

# 健康检查与一次推理
curl -s http://127.0.0.1:5000/health
curl -s -X POST \
  -H 'Content-Type: image/jpeg' \
  -H 'X-Internal-Token: change-me' \
  --data-binary @../deploy/media/000505.jpg \
  http://127.0.0.1:5000/v1/infer
```

镜像特点：

- 基础镜像 `quay.io/sclorg/python-312-c9s:latest`（Python 3.12）；构建阶段以 root 安装依赖，运行时切换为
  镜像默认非 root 用户 uid 1001
- `torch==2.16.0+cpu` / `torchvision==0.29.2+cpu` 来自 PyTorch 官方 CPU 索引，其余依赖来自清华 PyPI 镜像
- 自带 `HEALTHCHECK` 调用 `/health`；`EXPOSE 5000`
- 不包含模型权重；容器通过 `/models:ro` 读取缓存
- Compose 中建议：内部网络暴露 5000（不映射公网），挂载 `./deploy/model-cache:/models:ro`，
  通过 `.env` 注入 `INTERNAL_API_TOKEN`（不得写入仓库），Worker 与 Web 后端共享同一令牌

## 性能与降级（实测参考）

在 6 核 CPU、模型缓存本地挂载、`--network=none` 离线容器中的观测值（供测试报告引用，随硬件变化）：

| 阶段 | 耗时 |
|---|---|
| Python 进程导入依赖（含 torch/ModelScope） | 约 5 秒 |
| 模型加载一次（`pipeline(...)`） | 约 2 秒（空闲机器）；高负载下实测 7 ~ 19 秒 |
| 单帧推理（预热后，450×318 ~ 640×340） | 约 0.13 ~ 0.28 秒；高负载实测约 0.36 ~ 0.53 秒 |
| 单帧首次推理（含预热） | 约 0.5 秒 |

其中模型加载时间受磁盘缓存和机器负载影响较大；`Dockerfile` 的 `HEALTHCHECK` 预留 60 秒启动期，
gunicorn 启动超时 120 秒，可覆盖较慢的冷启动。4 路并发请求在进程内锁下串行完成，实测均返回 200。

降级行为：

- 模型目录缺失或加载失败时不崩溃循环：服务保持运行，`/health` 返回 503 DOWN，`/v1/infer` 返回 503，
  由 Worker 超时/退避处理；视频直播和主后端不受影响
- 推理异常返回 500 JSON，不写文件、不影响后续请求
- 无 GPU 时固定 `device="cpu"`；可通过 `TORCH_THREADS` 限制线程数，必要时 Worker 可降低采样频率
- `/v1/infer` 强制校验 `X-Internal-Token`（未配置 `INTERNAL_API_TOKEN` 时拒绝所有推理请求，返回 401），令牌只从环境变量读取，日志不打印令牌

## 已知限制

- 只做单帧目标检测，不做跨帧跟踪、人脸识别或身份绑定（范围外）
- `bbox` 为模型输出浮点框按四舍五入转整数并夹紧后的结果，不做额外平滑
- 仅返回 `SCORE_FLOOR` 以上的检测，低分结果可能被截断；Worker 需按 0.60 阈值自行判断
- 模型类别、快照 revision 与权重哈希当前锁定为上述模型；更换模型需同步更新 `MODEL_ID`、`MODEL_DIR`、`prepare_model.py` 的 `DEFAULT_REVISION` 与 `model-files.sha256`，并验证 `LABEL_MAP`
- 推理串行执行以保证 CPU 线程安全；多摄像头高帧率并发时延迟会线性增加，演示负载下够用

## 许可

模型来源：ModelScope 模型 `iic/cv_tinynas_object-detection_damoyolo_safety-helmet`，许可证 Apache-2.0。
本服务代码用于课程实验原型。模型权重版权归原作者所有，不在本仓库分发。
