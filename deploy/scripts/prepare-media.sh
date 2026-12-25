#!/usr/bin/env bash
# 从模型快照的官方示例图现场生成演示素材（不入库，按需重建）。
# 依据：deploy/media/README.md；输出 3 张 JPG 与 15 秒 H.264 测试视频 no-helmet-demo.mp4。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CACHE_DIR="${MODEL_CACHE_DIR:-$ROOT/deploy/model-cache}"
MEDIA_DIR="${MEDIA_DIR:-$ROOT/deploy/media}"
DEMO_DIR="$CACHE_DIR/models/iic--cv_tinynas_object-detection_damoyolo_safety-helmet/snapshots/013e3f401e6aaf81dc03f8048515e33b78a09052/assets/demo"

if [ ! -d "$DEMO_DIR" ]; then
  echo "未找到模型示例图目录: $DEMO_DIR；请先运行 deploy/scripts/prepare-models.sh" >&2
  exit 1
fi
if ! command -v ffmpeg >/dev/null 2>&1; then
  echo "未找到 ffmpeg（需要 libx264 编码器）" >&2
  exit 1
fi
ENCODERS="$(ffmpeg -hide_banner -encoders 2>/dev/null || true)"
case "$ENCODERS" in
  *libx264*) ;;
  *)
    echo "当前 ffmpeg 不支持 libx264，无法生成测试视频" >&2
    exit 1
    ;;
esac

mkdir -p "$MEDIA_DIR"
for f in 000505.jpg PartB_00579.jpg part2_002012.jpg; do
  if [ -f "$DEMO_DIR/$f" ]; then
    cp -f "$DEMO_DIR/$f" "$MEDIA_DIR/$f"
    chmod 0644 "$MEDIA_DIR/$f"
  else
    echo "缺少示例图: $DEMO_DIR/$f" >&2
    exit 1
  fi
done

TMP_OUT="$(mktemp "$MEDIA_DIR/.no-helmet-demo.XXXXXX.mp4")"
trap 'rm -f "$TMP_OUT"' EXIT
ffmpeg -hide_banner -loglevel error -y \
  -loop 1 -t 10 -framerate 25 -i "$MEDIA_DIR/PartB_00579.jpg" \
  -loop 1 -t 5 -framerate 25 -i "$MEDIA_DIR/000505.jpg" \
  -filter_complex "[0:v]scale=640:340:force_original_aspect_ratio=decrease,pad=640:340:(ow-iw)/2:(oh-ih)/2,setsar=1,fps=25,format=yuv420p[a];[1:v]scale=640:340:force_original_aspect_ratio=decrease,pad=640:340:(ow-iw)/2:(oh-ih)/2,setsar=1,fps=25,format=yuv420p[b];[a][b]concat=n=2:v=1:a=0[out]" \
  -map "[out]" -c:v libx264 -preset veryfast -crf 24 -movflags +faststart -an "$TMP_OUT"
chmod 0644 "$TMP_OUT"
mv -f "$TMP_OUT" "$MEDIA_DIR/no-helmet-demo.mp4"
trap - EXIT

echo "演示素材已生成: $MEDIA_DIR（3 张 JPG + no-helmet-demo.mp4）"
sha256sum "$MEDIA_DIR/000505.jpg" "$MEDIA_DIR/PartB_00579.jpg" "$MEDIA_DIR/part2_002012.jpg" "$MEDIA_DIR/no-helmet-demo.mp4"
