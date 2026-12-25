#!/usr/bin/env bash
# 预下载 ModelScope 安全帽检测模型到 deploy/model-cache（Compose 只读挂载为 /models），
# 并从模型快照的官方示例图生成 deploy/media 演示素材（均不入库）。
# 演示环境应提前执行一次；ai-inference 服务运行时离线加载本地快照，不再联网下载。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CACHE_DIR="${MODEL_CACHE_DIR:-$ROOT/deploy/model-cache}"
MODEL_ID="iic/cv_tinynas_object-detection_damoyolo_safety-helmet"
MODEL_REVISION="013e3f401e6aaf81dc03f8048515e33b78a09052"
SNAPSHOT="$CACHE_DIR/models/iic--cv_tinynas_object-detection_damoyolo_safety-helmet/snapshots/$MODEL_REVISION"
CHECKSUMS="$ROOT/ai-inference/model-files.sha256"

if [ -d "$SNAPSHOT" ] && (cd "$SNAPSHOT" && sha256sum --quiet -c "$CHECKSUMS" >/dev/null 2>&1); then
  echo "模型缓存已存在且完整性校验通过: $SNAPSHOT"
else
  if [ -d "$SNAPSHOT" ]; then
    echo "模型缓存目录存在但完整性校验未通过: $SNAPSHOT" >&2
    echo "请检查文件，或删除该快照目录后重新运行本脚本以下载固定版本 $MODEL_REVISION" >&2
    exit 1
  fi
  echo "模型缓存不存在，构建 ai-inference 镜像并执行 prepare_model.py 下载 $MODEL_ID@$MODEL_REVISION ..."
  mkdir -p "$CACHE_DIR"
  IMAGE="${AI_IMAGE:-localhost/safety-ai-inference:prepare}"
  podman build -t "$IMAGE" "$ROOT/ai-inference"
  podman run --rm --network=host --security-opt label=disable \
    -v "$CACHE_DIR:/models" \
    -e MODELSCOPE_CACHE=/models \
    -e MODEL_ID="$MODEL_ID" \
    -e MODEL_REVISION="$MODEL_REVISION" \
    -w /app \
    --entrypoint python "$IMAGE" prepare_model.py
  echo "模型缓存准备完成: $SNAPSHOT"
fi

"$ROOT/deploy/scripts/prepare-media.sh"
