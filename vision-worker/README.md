# vision-worker

JavaCV 视觉识别 Worker：从内部 RTMP 地址拉取各启用摄像头的视频流，按固定采样频率抽帧并调用 Flask 推理服务，按滑动时间窗确认 `NO_HELMET` 事件，生成带检测框的 JPEG 抓拍图，最后通过内部令牌回调后端生成 `AI_NO_HELMET` 报警。

对应需求：`REQUIREMENTS.md` 3.5、4.6、5.3、NFR-07；接口字段：`docs/API_CONTRACT.md` 第 11、12 节。

## 处理流程

```
backend GET /internal/v1/cameras (每 CAMERA_REFRESH_MS 轮询)
  -> 为每台启用摄像头维护一个 CameraWorker 线程
     FFmpegFrameGrabber(pullUrl) 连续读帧（不积压缓冲）
     -> 墙钟门控：最多 SAMPLE_FPS 帧/秒，其间帧直接丢弃
     -> Java2DFrameConverter -> JPEG -> POST INFER_URL (/v1/infer)
     -> 过滤 label == "NO_HELMET" 且 score >= CONFIDENCE_THRESHOLD，取最高分框
     -> HitConfirmer：CONFIRM_WINDOW_MS 窗口内 >= HITS_REQUIRED 次命中，
        且距上次确认 >= COOLDOWN_MS
     -> 生成 UUID eventId，绘制红色 3px 框并写 SNAPSHOT_DIR/<eventId>.jpg
     -> POST {BACKEND_INTERNAL_URL}/internal/v1/vision-events（最多 3 次退避重试，沿用同一 eventId）
```

关键行为：

- **采样与抽帧**：每个摄像头独立线程连续 `grabImage()`，仅用墙钟判断是否处理，不 sleep 阻塞读流，因此 RTMP 缓冲不会膨胀。`CONFIRM_WINDOW_MS` 为滑动窗口，窗口内时间戳 `now - hit <= windowMs` 均计入；确认后清空窗口并记录 `lastConfirmedAt`；冷却期内的命中被忽略，因此冷却结束后需要新的 3 次命中才会再次确认（持续目标不会刷屏）。
- **推理失败处理**：非 2xx、超时、连接失败、响应非 JSON 或缺 `detections` 均只记 WARN 并跳过该帧；连续失败时下次采样间隔按 `sampleInterval * 2^(n-1)` 退避，上限 10 秒，成功一次即复位；连续失败计数与下次允许采样时间均跨断流重连保留。流线程不崩溃，也不会产生任何伪造事件或抓拍。
- **抓拍**：检测框四舍五入并裁剪到图像边界；红色 3px 矩形；标签（`NO_HELMET 0.93`）用内置 5x7 点阵字体绘制为红底白字，不依赖系统字体或 fontconfig，headless 环境与最小镜像下同样可靠；图像过小放不下标签时自动跳过标签、仍绘制矩形。启动时预热一次 Java2D/JPEG 编码，避免首次事件因类初始化产生秒级延迟。JPEG 质量 0.85。先写同目录临时文件并设置 `rw-r--r--`（便于网关/后端容器读取），再原子重命名到 `<eventId>.jpg`；若目标已存在则抛出 `FileAlreadyExistsException`，绝不覆盖已有抓拍。`snapshotUrl = SNAPSHOT_PUBLIC_PREFIX + eventId + ".jpg"`。
- **事件回调**：请求头 `X-Internal-Token`；`Content-Type: application/json`；JSON 字段固定为 `eventId, cameraId, ts, type, confidence, bbox, snapshotUrl`。`ts` 为确认时刻 UTC 毫秒；`bbox` 为整数像素坐标。首次失败后按 500ms、1000ms、2000ms 重试 3 次（共 4 次尝试），每次重发完全相同的载荷与 `eventId`；任意 2xx 视为成功并记录 `result`/`alarmId`（`CREATED`/`DUPLICATE`/`SUPPRESSED`）；全部失败记 ERROR。抓拍写入失败时不提交事件（避免后端校验文件不存在）。确认后的冷却在回调失败时同样生效。
- **断流重连**：`grabImage()` 连续 5 次返回 null 或抛异常时记录日志、停止并释放 grabber，然后按 `RECONNECT_MIN_MS..RECONNECT_MAX_MS` 指数退避（带 0.8~1.2 抖动并裁剪到范围内）重连；RTMP 地址额外设置 `rtmp_live=live` 与 `rw_timeout`（微秒），避免半开连接无限阻塞。
- **摄像头列表轮询**：`GET {BACKEND_INTERNAL_URL}/internal/v1/cameras` 携带 `X-Internal-Token`；新 id 启动 worker，消失/停用的 id 停止并 join，`pullUrl` 变化时重启 worker，仅名称/监测点变化不打断拉流。拉取失败保留全部现有 worker，记 WARN 后按 `RECONNECT_MIN_MS` 起步的指数退避重试（上限 `CAMERA_REFRESH_MS`）；成功后恢复固定周期。
- **`CAMERAS_JSON` 覆盖**：设置后完全跳过后端轮询，直接使用该列表（支持 JSON 数组，或 `{"items":[...]}` 包装，字段同后端 `items`：`id`、`pullUrl`、`name` 等；`pullUrl` 可为本地 MP4 路径便于测试）。必填 `id` 与非空 `pullUrl`，重复 id 直接报配置错误。
- **日志**：UTC 时间戳单行日志，包含 `cameraId`/`eventId`/尝试次数/状态码/耗时相关字段；不回显任何令牌或请求头；URL 查询串在日志中脱敏。FFmpeg 库日志默认压到 ERROR 级别。
- **配置校验**：`INTERNAL_API_TOKEN` 必填；数值越界/格式非法在启动时直接报错退出（退出码 2）。

## 环境变量

| 变量 | 默认值 | 说明 |
|---|---|---:|
| `INTERNAL_API_TOKEN` | **必填** | 内部令牌；后端回调/摄像头列表请求头 `X-Internal-Token`，同时转发给 Flask（若 Flask 配置了校验） |
| `BACKEND_INTERNAL_URL` | `http://platform-server:8080` | 后端内部基地址（末尾 `/` 自动去除） |
| `INFER_URL` | `http://ai-inference:5000/v1/infer` | Flask 推理地址 |
| `SNAPSHOT_DIR` | `/snapshots` | 共享快照卷内目录，不存在时自动创建 |
| `SNAPSHOT_PUBLIC_PREFIX` | `/snapshots/` | 对外快照前缀，自动补全首尾 `/` |
| `SAMPLE_FPS` | `1` | 每路采样帧率（> 0，可为小数） |
| `CONFIDENCE_THRESHOLD` | `0.60` | 命中置信度下限（含等于） |
| `HITS_REQUIRED` | `3` | 窗口内确认所需命中帧数 |
| `CONFIRM_WINDOW_MS` | `5000` | 确认滑动窗口（毫秒） |
| `COOLDOWN_MS` | `30000` | 确认后同摄像头冷却（毫秒） |
| `CAMERA_REFRESH_MS` | `30000` | 摄像头列表轮询周期（毫秒） |
| `INFER_TIMEOUT_MS` | `10000` | 推理 HTTP 请求超时（毫秒） |
| `RECONNECT_MIN_MS` | `1000` | 流重连最小退避（毫秒），也是列表拉取失败退避基数 |
| `RECONNECT_MAX_MS` | `10000` | 流重连最大退避（毫秒） |
| `CAMERAS_JSON` | 未设置 | 测试/本地覆盖摄像头列表；设置后不轮询后端 |
| `BACKEND_TIMEOUT_MS` | `5000` | 扩展项：摄像头列表与事件回调单次 HTTP 超时（毫秒） |
| `RTMP_TIMEOUT_MS` | `5000` | 扩展项：RTMP 网络读写超时（毫秒，传给 FFmpeg `rw_timeout`） |
| `CALLBACK_MAX_RETRIES` | `3` | 扩展项：事件回调额外重试次数（默认共 4 次尝试） |
| `CALLBACK_RETRY_BASE_MS` | `500` | 扩展项：回调退避基数（毫秒），第 n 次重试前等待 `base * 2^n` |

## 本地构建与测试

环境：目标字节码 Java 21；本机使用 `/tmp/tools/jdk`（JDK 25）与 `/tmp/tools/apache-maven-3.9.9/bin/mvn`，Maven 本地仓库固定 `/tmp/m2`。

```bash
cd /home/sherry/dev/class/vision-worker
export JAVA_HOME=/tmp/tools/jdk
export PATH="$JAVA_HOME/bin:$PATH"
MVN=/tmp/tools/apache-maven-3.9.9/bin/mvn

# 运行全部测试（68 个用例，包含 JavaCV + 本地合成 MP4 的端到端测试）
$MVN -B -Dmaven.repo.local=/tmp/m2 test

# 打包：target/vision-worker.jar + target/lib/*（含 linux-x86_64 FFmpeg 原生库）
$MVN -B -Dmaven.repo.local=/tmp/m2 package
```

依赖版本：

- `org.bytedeco:javacv:1.5.14`
- `org.bytedeco:ffmpeg:8.1.2-1.5.14`（classifier `linux-x86_64`）
- `org.bytedeco:javacpp:1.5.14`（classifier `linux-x86_64`）
- `com.fasterxml.jackson.core:jackson-databind:2.21.4`
- `org.junit.jupiter:junit-jupiter:5.12.2`（测试）

未使用 `javacv-platform`，只携带 linux-x86_64 的 FFmpeg 原生库（`target/lib` 约 39 MB）。JavaCPP 默认会解压原生库到 `~/.javacpp`，测试和脚本已通过 `-Dorg.bytedeco.javacpp.cachedir=...` 指到工程 `target/javacpp-cache` 或 `/tmp/javacpp`，避免写入宿主 home 目录。

## 本地运行

`run-local.sh` 使用 `java -jar target/vision-worker.jar`（清单 `Class-Path` 指向同目录 `lib/`），也可以用 `java -cp "target/classes:target/lib/*" com.safety.vision.VisionWorkerMain`。

```bash
# 方式一：设置 CAMERAS_JSON 指向本地测试视频或 RTMP，不依赖后端摄像头列表接口
INTERNAL_API_TOKEN=dev-internal-token \
BACKEND_INTERNAL_URL=http://127.0.0.1:8080 \
INFER_URL=http://127.0.0.1:5000/v1/infer \
SNAPSHOT_DIR=/tmp/vision-snapshots \
CAMERAS_JSON='[{"id":"cam-1","name":"Demo Cam","pullUrl":"/path/to/demo.mp4"}]' \
./run-local.sh

# 方式二：正常轮询后端摄像头列表（compose 部署方式）
JAVA_HOME=/tmp/tools/jdk \
INTERNAL_API_TOKEN=dev-internal-token \
BACKEND_INTERNAL_URL=http://127.0.0.1:8080 \
INFER_URL=http://127.0.0.1:5000/v1/infer \
SNAPSHOT_DIR=/tmp/vision-snapshots \
./run-local.sh
```

真实 RTMP 场景下 `pullUrl` 由后端 `GET /internal/v1/cameras` 给出，形如 `rtmp://rtmp:1935/live/<cameraId>`（不含推流密钥）。`SIGINT`/`SIGTERM` 会触发关闭钩子：停止轮询、停止并 join 所有 worker，清理完成退出。

## Docker 构建与运行

基础镜像使用 `quay.io/fedora/fedora:45`（多阶段构建：builder 安装 `java-25-openjdk-devel` + `maven` 并执行 `mvn package`；runtime 仅安装 `java-25-openjdk-headless` + `fontconfig`，复制 `vision-worker.jar` 与 `lib/`）。标签文字已改为内置点阵字体，fontconfig 仅作为 Java2D 运行环境的基础依赖保留。构建阶段需能访问 Maven Central（或镜像仓库）；运行阶段只访问内部网络。

```bash
cd /home/sherry/dev/class/vision-worker
podman build -t vision-worker:local .        # 或 docker build

podman run --rm \
  -e INTERNAL_API_TOKEN=dev-internal-token \
  -e BACKEND_INTERNAL_URL=http://platform-server:8080 \
  -e INFER_URL=http://ai-inference:5000/v1/infer \
  -v vision-snapshots:/snapshots \
  vision-worker:local
```

Compose 预期接入方式（由 `deploy/` 统一编排）：服务名 `vision-worker`，使用本目录 `build: ./vision-worker`；注入 `INTERNAL_API_TOKEN`、`BACKEND_INTERNAL_URL`、`INFER_URL`、`SNAPSHOT_DIR=/snapshots`、`SNAPSHOT_PUBLIC_PREFIX=/snapshots/`；挂载与后端、网关共享的快照卷到 `/snapshots`；不暴露任何端口；依赖后端/RTMP/推理服务但无需健康检查（不可用时自动退避重试）。

运行镜像内已通过 `JAVA_TOOL_OPTIONS` 设置 `--enable-native-access=ALL-UNNAMED -Djava.awt.headless=true -Dorg.bytedeco.javacpp.cachedir=/tmp/javacpp`；`run-local.sh` 同样传入 `--enable-native-access=ALL-UNNAMED` 以消除 JDK 25 的原生库访问警告。

## 测试说明

| 测试类 | 覆盖内容 |
|---|---|
| `HitConfirmerTest` | 滑动窗口裁剪、窗口边界、阈值、冷却抑制与边界、冷却后需重新累计、注入时钟、重置 |
| `SnapshotWriterTest` | 红色 3px 框绘制、边界裁剪、无效框、JPEG 编码/解码、原子写入且不覆盖已有文件、临时文件清理、前缀规范化、ARGB 输入 |
| `ConfigTest` | 默认值、全部覆盖项、URL/前缀规范化、必填令牌、非法参数报错、`CAMERAS_JSON` 两种形态与校验 |
| `JsonDtoTest` | 事件载荷字段集合/类型/顺序、推理响应/回调响应/摄像头列表解析（忽略未知字段）、宽松列表校验、日志 URL 脱敏 |
| `CameraWorkerLogicTest` | 最高分 `NO_HELMET` 选择、阈值边界、无效/越界框过滤与裁剪、推理失败退避、重连退避范围 |
| `CameraRegistryTest` | 新增/移除/`pullUrl` 变化重启、仅元数据变化不重启、`stopAll`、工厂/启动异常隔离 |
| `CameraPollerTest` | 轮询成功/失败退避上限、失败期间保留现有 worker、恢复后周期复位、中断处理 |
| `BackendClientTest` | 摄像头列表令牌与解析、错误/畸形响应、回调重试复用同一 `eventId` 与载荷、3 次退避后放弃、任意 2xx 成功、中断传播 |
| `InferenceClientTest` | JPEG + 令牌请求头、检测结果解析、非 2xx/畸形 JSON/超时处理、空白令牌不发送头 |
| `CameraWorkerIntegrationTest` | 用 ffmpeg 生成 320x240 合成 MP4，真实 `FFmpegFrameGrabber` + `Java2DFrameConverter` 拉帧，mock Flask/后端 `HttpServer` 验证：至少 3 次推理、最高分框 `[40,30,160,150]`、回调字段与 `eventId`、抓拍文件尺寸/红框、冷却内只回调一次、推理 500 期间无事件且恢复后继续确认、线程干净停止 |

集成测试需要 `/usr/bin/ffmpeg`（或 PATH 中的 ffmpeg）；缺失时该测试会被 JUnit assumption 跳过。

## 已知限制与设计取舍

- 仅打包 `linux-x86_64` 的 FFmpeg/JavaCPP 原生库；其他平台运行需改 classifier 并重新构建。
- 事件回调在所属摄像头线程内同步重试（最坏阻塞约 `BACKEND_TIMEOUT_MS × (1 + CALLBACK_MAX_RETRIES) + 退避`，默认约 23.5 秒）；只影响该路采样节奏，不影响其他摄像头、RTMP 推流或 HLS 直播。
- 事件不落盘队列；若进程在回调重试期间退出，未送达事件可能丢失（原型阶段可接受，后端按 `eventId` 幂等）。
- 冷却期内命中完全忽略（不复用冷却期命中），因此冷却结束后必须重新出现 3 次命中才确认；这符合“冷却后新的 3 次命中再次触发”的口径。
- 事件 `bbox` 与抓拍框一致，均经过取整并裁剪到帧范围；形状非法或完全落在帧外的检测视为非命中；标签匹配区分大小写（固定大写 `NO_HELMET`）。
- 同一 `INTERNAL_API_TOKEN` 同时用于后端内部接口与 Flask；若 Flask 不校验该头，多带该请求头无副作用。
- 抓拍标签使用内置 5x7 点阵字体（覆盖 `NO_HELMET`、数字、小数点和空格），不依赖系统字体；运行镜像保留的 `fontconfig` 不携带额外字体包。`SnapshotWriter.annotate` 若收到非法或完全越界的框则仅返回原图副本、不绘制框。
