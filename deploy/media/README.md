# 演示素材说明（按需生成，不入库）

本目录只有本说明文件纳入版本管理；3 张 JPG 和 15 秒测试视频由脚本从模型快照自带的官方示例图**现场生成**，已加入 `.gitignore`，克隆仓库后执行一次即可得到。

```bash
# 会先确保模型缓存存在，再自动调用 prepare-media.sh
deploy/scripts/prepare-models.sh

# 模型缓存已在本地时，也可只生成演示素材（需要本机 ffmpeg 且支持 libx264）
deploy/scripts/prepare-media.sh
```

## 生成内容

| 文件 | 大小 | 来源 | 用途 |
|---|---:|---|---|
| `000505.jpg` | 28 KiB | 模型快照 `assets/demo/000505.jpg`（`iic/cv_tinynas_object-detection_damoyolo_safety-helmet`，Apache-2.0） | 推理测试：包含未戴安全帽目标 |
| `PartB_00579.jpg` | 28 KiB | 同上 | 推理测试示例图 |
| `part2_002012.jpg` | 62 KiB | 同上 | 推理测试：包含佩戴安全帽目标 |
| `no-helmet-demo.mp4` | 约 66 KiB | 由上述官方示例图用 FFmpeg 合成（`PartB_00579.jpg` 10 秒 + `000505.jpg` 5 秒；H.264，640×340，25 fps，无音轨） | 模拟器摄像头推流与 AI 识别演示 |

- 三个 JPG 随 Apache-2.0 许可的 ModelScope 模型快照分发；如课程或答辩要求全部素材自制，可替换 `assets/demo` 来源并调整脚本。
- 本机 ffmpeg 需支持 `libx264`（脚本会检查并给出提示）；当前生成结果（2026-12-25）的 SHA-256：

  ```text
  09d7048817838e37d8953d63ae5bd453d8e4e32df575799e335ee31ef7e583c9  000505.jpg
  e01471b9f99ff51f502031f97f6a6e942c01e1b678a78e3b16a3bb12122f1d28  PartB_00579.jpg
  cfbfa1f5432177972e975b7871d04b7560a5b62b6d6305325186053a6a4ace19  part2_002012.jpg
  f89240ffa62440f1f70a9b7474410ff97de0908e27de52b9365c1c9a533513c7  no-helmet-demo.mp4
  ```

## 不入库的其它图片

- `deploy/snapshots/`：AI 报警抓拍图（`<eventId>.jpg`），运行时生成并持续增加，已在 `.gitignore` 中忽略。
- `deploy/model-cache/`：约 130 MiB 模型权重缓存。
- 测试截图（登录页、看板等）：仅保存在 `/tmp`。
