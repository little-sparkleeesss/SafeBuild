"""Safety-helmet inference service (Flask + ModelScope DAMO-YOLO-S).

Implements the internal API from docs/API_CONTRACT.md section 12:

  GET  /health    -> service/model readiness
  POST /v1/infer  -> raw JPEG bytes -> normalized detections

The ModelScope model is loaded once at startup. Inference is serialized by a
lock so the PyTorch CPU model is never entered concurrently from gunicorn
threads. Frames are processed in memory only and are never persisted.
"""

from __future__ import annotations

import hmac
import io
import logging
import math
import os
import threading
import time
import warnings
from pathlib import Path

from prepare_model import DEFAULT_REVISION, verify_snapshot

# Keep third-party libraries quiet; the log level env var is read on import by
# ModelScope and must be a numeric logging level.
os.environ.setdefault("MODELSCOPE_LOG_LEVEL", str(logging.ERROR))
os.environ.setdefault("TRANSFORMERS_VERBOSITY", "error")
os.environ.setdefault("TOKENIZERS_PARALLELISM", "false")

warnings.filterwarnings("ignore", category=DeprecationWarning)
warnings.filterwarnings("ignore", category=FutureWarning)
warnings.filterwarnings("ignore", category=UserWarning)
warnings.filterwarnings("ignore", category=ResourceWarning)


def _build_logger() -> logging.Logger:
    raw_level = os.environ.get("LOG_LEVEL", "INFO").strip().upper()
    level = getattr(logging, raw_level, logging.INFO)
    if not isinstance(level, int):
        level = logging.INFO
    log = logging.getLogger("ai-inference")
    log.setLevel(level)
    log.propagate = False
    if not log.handlers:
        handler = logging.StreamHandler()
        handler.setFormatter(
            logging.Formatter("%(asctime)s %(levelname)s [%(name)s] %(message)s")
        )
        log.addHandler(handler)
    return log


logger = _build_logger()

for _noisy_logger in (
    "modelscope",
    "modelscope_hub",
    "timm",
    "transformers",
    "httpx",
    "httpcore",
    "urllib3",
    "requests",
    "matplotlib",
    "PIL",
    "datasets",
    "huggingface_hub",
):
    logging.getLogger(_noisy_logger).setLevel(logging.ERROR)

import numpy as np
import torch
from flask import Flask, jsonify, request
from PIL import Image

DEFAULT_MODEL_ID = "iic/cv_tinynas_object-detection_damoyolo_safety-helmet"
DEFAULT_MODEL_DIR = (
    "/models/models/"
    "iic--cv_tinynas_object-detection_damoyolo_safety-helmet"
    f"/snapshots/{DEFAULT_REVISION}"
)


def _env_float(name: str, default: float) -> float:
    raw = os.environ.get(name, "").strip()
    if not raw:
        return default
    try:
        value = float(raw)
    except ValueError:
        logger.warning("ignoring invalid %s=%r, using %s", name, raw, default)
        return default
    if not math.isfinite(value):
        logger.warning("ignoring non-finite %s=%r, using %s", name, raw, default)
        return default
    return value


MODEL_ID = os.environ.get("MODEL_ID", "").strip() or DEFAULT_MODEL_ID
MODEL_DIR = os.environ.get("MODEL_DIR", "").strip() or DEFAULT_MODEL_DIR

try:
    PORT = int(os.environ.get("PORT", "5000") or "5000")
except ValueError:
    logger.warning("ignoring invalid PORT=%r, using 5000", os.environ.get("PORT"))
    PORT = 5000

# Detections below this raw score are dropped; the Worker applies its own
# 0.60 threshold. Kept low so the raw detections remain available.
SCORE_FLOOR = _env_float("SCORE_FLOOR", 0.05)

# Raw ModelScope labels -> normalized labels exposed to the Worker.
LABEL_MAP = {
    "safety hat": "HELMET",
    "no safety hat": "NO_HELMET",
}

INTERNAL_TOKEN_HEADER = "X-Internal-Token"
if not os.environ.get("INTERNAL_API_TOKEN", ""):
    logger.warning("INTERNAL_API_TOKEN is not set; /v1/infer will reject requests")


def _configure_torch() -> None:
    raw = os.environ.get("TORCH_THREADS", "").strip()
    if not raw:
        return
    try:
        threads = int(raw)
    except ValueError:
        logger.warning("ignoring invalid TORCH_THREADS=%r", raw)
        return
    if threads <= 0:
        logger.warning("ignoring non-positive TORCH_THREADS=%r", raw)
        return
    torch.set_num_threads(threads)
    logger.info("torch num_threads=%d", threads)


_configure_torch()

# ---------------------------------------------------------------------------
# Model lifecycle
# ---------------------------------------------------------------------------

_model = None
_model_error: Exception | None = None
_load_attempted = False
_load_lock = threading.Lock()
_infer_lock = threading.Lock()


class ModelUnavailableError(RuntimeError):
    """Raised when the model failed to load or has not been loaded."""


def load_model():
    """Load the ModelScope pipeline exactly once (thread-safe)."""
    global _model, _model_error, _load_attempted
    if _model is not None:
        return _model
    with _load_lock:
        if _model is not None:
            return _model
        if _load_attempted:
            raise ModelUnavailableError("model failed to load") from _model_error
        _load_attempted = True
        started = time.monotonic()
        try:
            if not os.path.isdir(MODEL_DIR):
                raise FileNotFoundError(f"model directory not found: {MODEL_DIR}")
            problems = verify_snapshot(Path(MODEL_DIR))
            if problems:
                raise RuntimeError(
                    "model snapshot integrity check failed: " + "; ".join(problems)
                )
            from modelscope.pipelines import pipeline
            from modelscope.utils.constant import Tasks

            model = pipeline(
                Tasks.domain_specific_object_detection,
                model=MODEL_DIR,
                trust_remote_code=True,
                device="cpu",
            )
        except Exception as exc:
            _model_error = exc
            logger.exception("failed to load model %s from %s", MODEL_ID, MODEL_DIR)
            raise ModelUnavailableError("model failed to load") from exc
        _model = model
        _model_error = None
        logger.info(
            "loaded model %s from %s in %.2fs",
            MODEL_ID,
            MODEL_DIR,
            time.monotonic() - started,
        )
        return model


def _startup_load() -> None:
    try:
        load_model()
    except ModelUnavailableError:
        # Health reports DOWN (503) and infer returns 503; keep serving so the
        # failure is observable instead of crash-looping the worker.
        pass


# ---------------------------------------------------------------------------
# Post-processing
# ---------------------------------------------------------------------------


def _as_list(value):
    """Convert numpy arrays/scalars and sequences to a plain Python list."""
    if value is None:
        return []
    if hasattr(value, "tolist"):
        value = value.tolist()
    if isinstance(value, (str, bytes)) or not hasattr(value, "__iter__"):
        return [value]
    return list(value)


def _normalize_label(raw) -> str | None:
    if isinstance(raw, bytes):
        raw = raw.decode("utf-8", errors="replace")
    key = " ".join(str(raw).strip().lower().replace("_", " ").split())
    return LABEL_MAP.get(key)


def _clamp_box(box, width: int, height: int) -> list[int] | None:
    if hasattr(box, "tolist"):
        box = box.tolist()
    try:
        if len(box) != 4:
            return None
        x1, y1, x2, y2 = (float(v) for v in box)
    except (TypeError, ValueError):
        return None
    if not all(math.isfinite(v) for v in (x1, y1, x2, y2)):
        return None
    x1 = min(max(x1, 0.0), float(width))
    x2 = min(max(x2, 0.0), float(width))
    y1 = min(max(y1, 0.0), float(height))
    y2 = min(max(y2, 0.0), float(height))
    ix1, iy1, ix2, iy2 = (
        int(round(x1)),
        int(round(y1)),
        int(round(x2)),
        int(round(y2)),
    )
    if ix1 >= ix2 or iy1 >= iy2:
        return None
    return [ix1, iy1, ix2, iy2]


def normalize_detections(output, width: int, height: int) -> list[dict]:
    """Map raw ModelScope output to API detections with pixel bboxes."""
    if not isinstance(output, dict):
        return []
    scores = _as_list(output.get("scores"))
    labels = _as_list(output.get("labels"))
    boxes = _as_list(output.get("boxes"))
    # Some model versions flatten a single box to [x1, y1, x2, y2].
    if (
        len(scores) == 1
        and len(boxes) == 4
        and all(isinstance(v, (int, float)) for v in boxes)
    ):
        boxes = [boxes]
    detections: list[dict] = []
    for score_raw, label_raw, box_raw in zip(scores, labels, boxes):
        label = _normalize_label(label_raw)
        if label is None:
            continue
        try:
            score = float(score_raw)
        except (TypeError, ValueError):
            continue
        if not math.isfinite(score) or score < SCORE_FLOOR:
            continue
        bbox = _clamp_box(box_raw, width, height)
        if bbox is None:
            continue
        detections.append(
            {"label": label, "score": round(score, 4), "bbox": bbox}
        )
    detections.sort(key=lambda item: (-item["score"], item["label"], item["bbox"]))
    return detections


def run_inference(image: Image.Image) -> list[dict]:
    """Run the loaded pipeline on an RGB PIL image (CPU, serialized)."""
    model = _model
    if model is None:
        raise ModelUnavailableError("model not loaded")
    array = np.asarray(image)
    height, width = array.shape[:2]
    with _infer_lock:
        with torch.no_grad():
            output = model(array)
    return normalize_detections(output, width, height)


# ---------------------------------------------------------------------------
# HTTP API
# ---------------------------------------------------------------------------

app = Flask(__name__)


def _is_authorized() -> bool:
    expected = os.environ.get("INTERNAL_API_TOKEN", "")
    if not expected:
        return False
    provided = request.headers.get(INTERNAL_TOKEN_HEADER, "")
    return hmac.compare_digest(provided.encode("utf-8"), expected.encode("utf-8"))


@app.get("/health")
def health():
    if _model is None and not _load_attempted:
        try:
            load_model()
        except ModelUnavailableError:
            pass
    if _model is None:
        return jsonify({"status": "DOWN", "model": MODEL_ID}), 503
    return jsonify({"status": "UP", "model": MODEL_ID}), 200


@app.post("/v1/infer")
def infer():
    if not _is_authorized():
        return jsonify({"error": "unauthorized"}), 401

    if _model is None and not _load_attempted:
        try:
            load_model()
        except ModelUnavailableError:
            pass
    if _model is None:
        return jsonify({"error": "model unavailable"}), 503

    payload = request.get_data(cache=False)
    if not payload:
        return jsonify({"error": "empty request body"}), 400

    try:
        with Image.open(io.BytesIO(payload)) as image:
            image.load()
            rgb_image = image.convert("RGB")
    except Exception as exc:
        logger.warning("rejected invalid image: %s", exc)
        return jsonify({"error": "invalid image"}), 400

    started = time.perf_counter()
    try:
        detections = run_inference(rgb_image)
    except ModelUnavailableError:
        return jsonify({"error": "model unavailable"}), 503
    except Exception:
        logger.exception("inference failed")
        return jsonify({"error": "inference failed"}), 500

    logger.debug(
        "inferred %dx%d -> %d detections in %.3fs",
        rgb_image.width,
        rgb_image.height,
        len(detections),
        time.perf_counter() - started,
    )
    return jsonify({"detections": detections}), 200


_startup_load()

if __name__ == "__main__":
    app.run(host="0.0.0.0", port=PORT, threaded=True)
