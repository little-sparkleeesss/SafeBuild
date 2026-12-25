"""Unit/integration tests for the safety-helmet inference service.

Run inside a container with the model cache mounted at /models and the demo
images mounted at /data (see README.md):

    python -m unittest discover -s tests -v
"""

from __future__ import annotations

import importlib
import io
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from prepare_model import DEFAULT_REVISION

MODEL_RELATIVE = (
    "models/iic--cv_tinynas_object-detection_damoyolo_safety-helmet"
    f"/snapshots/{DEFAULT_REVISION}"
)


def _resolve_model_dir() -> str:
    env_dir = os.environ.get("MODEL_DIR", "").strip()
    if env_dir:
        return env_dir
    candidates = [
        os.path.join("/models", MODEL_RELATIVE),
        str(ROOT.parent / "deploy" / "model-cache" / MODEL_RELATIVE),
        os.path.join("/tmp/ms-cache", MODEL_RELATIVE),
    ]
    for candidate in candidates:
        if os.path.isdir(candidate):
            return candidate
    return candidates[0]


def _resolve_image(name: str) -> Path:
    env_dir = os.environ.get("TEST_IMAGE_DIR", "").strip()
    candidates = []
    if env_dir:
        candidates.append(Path(env_dir) / name)
    candidates.extend(
        [
            Path("/data") / name,
            Path("/tmp/demo_imgs") / name,
            ROOT.parent / "deploy" / "media" / name,
        ]
    )
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    raise FileNotFoundError(
        f"test image {name!r} not found; tried: "
        + ", ".join(str(c) for c in candidates)
    )


def _read_image(name: str) -> bytes:
    return _resolve_image(name).read_bytes()


MODEL_DIR = _resolve_model_dir()
TEST_INTERNAL_TOKEN = "test-internal-token"
os.environ["MODEL_DIR"] = MODEL_DIR
os.environ["INTERNAL_API_TOKEN"] = TEST_INTERNAL_TOKEN
os.environ.pop("MODEL_ID", None)

import numpy as np  # noqa: E402
from PIL import Image  # noqa: E402

import app as app_module  # noqa: E402


class InferenceServiceTest(unittest.TestCase):
    def setUp(self):
        self.client = app_module.app.test_client()

    def _post_infer(self, payload: bytes, headers: dict[str, str] | None = None):
        merged = {app_module.INTERNAL_TOKEN_HEADER: TEST_INTERNAL_TOKEN}
        if headers:
            merged.update(headers)
        return self.client.post(
            "/v1/infer", data=payload, content_type="image/jpeg", headers=merged
        )

    def test_health_up(self):
        response = self.client.get("/health")
        self.assertEqual(response.status_code, 200)
        self.assertEqual(
            response.get_json(),
            {
                "status": "UP",
                "model": "iic/cv_tinynas_object-detection_damoyolo_safety-helmet",
            },
        )

    def test_infer_000505_detects_no_helmet(self):
        payload = _read_image("000505.jpg")
        response = self._post_infer(payload)
        self.assertEqual(response.status_code, 200)
        data = response.get_json()
        self.assertEqual(set(data.keys()), {"detections"})
        detections = data["detections"]
        self.assertTrue(detections, "expected at least one detection")

        no_helmet = [d for d in detections if d["label"] == "NO_HELMET"]
        self.assertTrue(no_helmet, "expected a NO_HELMET detection")
        self.assertGreaterEqual(
            max(d["score"] for d in no_helmet),
            0.6,
            "expected a high-confidence NO_HELMET detection",
        )

        width, height = Image.open(io.BytesIO(payload)).size
        self._assert_detection_shape(detections, width, height)

    def test_infer_part2_detects_helmet(self):
        payload = _read_image("part2_002012.jpg")
        response = self._post_infer(payload)
        self.assertEqual(response.status_code, 200)
        detections = response.get_json()["detections"]
        self.assertTrue(detections, "expected at least one detection")

        helmet = [d for d in detections if d["label"] == "HELMET"]
        self.assertTrue(helmet, "expected a HELMET detection")
        self.assertGreaterEqual(
            max(d["score"] for d in helmet),
            0.6,
            "expected a high-confidence HELMET detection",
        )

        width, height = Image.open(io.BytesIO(payload)).size
        self._assert_detection_shape(detections, width, height)

    def test_infer_invalid_body_returns_400(self):
        for body in (b"", b"this is not a jpeg image"):
            with self.subTest(body=body[:20]):
                response = self._post_infer(body)
                self.assertEqual(response.status_code, 400)
                data = response.get_json()
                self.assertIsInstance(data, dict)
                self.assertIn("error", data)

    def test_infer_truncated_jpeg_returns_400(self):
        payload = _read_image("000505.jpg")[:256]
        response = self._post_infer(payload)
        self.assertEqual(response.status_code, 400)
        self.assertIn("error", response.get_json())

    def test_token_required_when_configured(self):
        payload = _read_image("000505.jpg")
        with mock.patch.dict(
            os.environ, {"INTERNAL_API_TOKEN": TEST_INTERNAL_TOKEN}
        ):
            # /health stays unprotected.
            health = self.client.get("/health")
            self.assertEqual(health.status_code, 200)

            missing = self.client.post(
                "/v1/infer", data=payload, content_type="image/jpeg"
            )
            self.assertEqual(missing.status_code, 401)
            self.assertIn("error", missing.get_json())

            wrong = self.client.post(
                "/v1/infer",
                data=payload,
                content_type="image/jpeg",
                headers={"X-Internal-Token": "wrong-token"},
            )
            self.assertEqual(wrong.status_code, 401)
            self.assertIn("error", wrong.get_json())

            allowed = self._post_infer(payload)
            self.assertEqual(allowed.status_code, 200)
            self.assertTrue(allowed.get_json()["detections"])

    def test_infer_rejects_when_token_not_configured(self):
        payload = _read_image("000505.jpg")
        with mock.patch.dict(os.environ, {"INTERNAL_API_TOKEN": ""}):
            health = self.client.get("/health")
            self.assertEqual(health.status_code, 200)

            response = self.client.post(
                "/v1/infer", data=payload, content_type="image/jpeg"
            )
            self.assertEqual(response.status_code, 401)
            self.assertIn("error", response.get_json())

            with_header = self.client.post(
                "/v1/infer",
                data=payload,
                content_type="image/jpeg",
                headers={"X-Internal-Token": "anything"},
            )
            self.assertEqual(with_header.status_code, 401)

    def test_health_down_when_model_cannot_load(self):
        original_model_dir = os.environ.get("MODEL_DIR")
        original_log_level = os.environ.get("LOG_LEVEL")
        with tempfile.TemporaryDirectory() as tmpdir:
            os.environ["MODEL_DIR"] = os.path.join(tmpdir, "missing-model")
            os.environ["LOG_LEVEL"] = "CRITICAL"
            try:
                importlib.reload(app_module)
                client = app_module.app.test_client()

                health = client.get("/health")
                self.assertEqual(health.status_code, 503)
                self.assertEqual(
                    health.get_json(),
                    {
                        "status": "DOWN",
                        "model": "iic/cv_tinynas_object-detection_damoyolo_safety-helmet",
                    },
                )

                infer = client.post(
                    "/v1/infer",
                    data=b"anything",
                    content_type="image/jpeg",
                    headers={app_module.INTERNAL_TOKEN_HEADER: TEST_INTERNAL_TOKEN},
                )
                self.assertEqual(infer.status_code, 503)
                self.assertIn("error", infer.get_json())
            finally:
                if original_model_dir is None:
                    os.environ.pop("MODEL_DIR", None)
                else:
                    os.environ["MODEL_DIR"] = original_model_dir
                if original_log_level is None:
                    os.environ.pop("LOG_LEVEL", None)
                else:
                    os.environ["LOG_LEVEL"] = original_log_level
                importlib.reload(app_module)

        restored = app_module.app.test_client().get("/health")
        self.assertEqual(restored.status_code, 200)
        self.assertEqual(restored.get_json()["status"], "UP")

    def test_normalize_detections_handles_numpy_and_clamps(self):
        output = {
            "scores": np.array([0.9, 0.8, 0.7, 0.6, 0.01], dtype=np.float32),
            "labels": np.array(
                [
                    "no safety hat",
                    "safety hat",
                    "unknown class",
                    "no safety hat",
                    "no safety hat",
                ]
            ),
            "boxes": np.array(
                [
                    [-5.0, -2.0, 20.0, 30.0],
                    [10.0, 10.0, 500.0, 500.0],
                    [0.0, 0.0, 10.0, 10.0],
                    [50.0, 50.0, 50.0, 60.0],
                    [1.0, 1.0, 5.0, 5.0],
                ],
                dtype=np.float32,
            ),
        }
        detections = app_module.normalize_detections(output, 100, 80)
        self.assertEqual(
            detections,
            [
                {"label": "NO_HELMET", "score": 0.9, "bbox": [0, 0, 20, 30]},
                {"label": "HELMET", "score": 0.8, "bbox": [10, 10, 100, 80]},
            ],
        )

    def test_normalize_detections_skips_invalid_values(self):
        output = {
            "scores": [0.9, 0.8, 0.7, 0.6],
            "labels": ["no safety hat", "safety hat", "no safety hat", "safety hat"],
            "boxes": [
                [float("nan"), 0, 10, 10],
                [200, 200, 300, 300],
                [-10, -10, 0, 0],
                [1, 2, 3],
            ],
        }
        self.assertEqual(app_module.normalize_detections(output, 100, 100), [])
        self.assertEqual(app_module.normalize_detections(None, 100, 100), [])
        self.assertEqual(
            app_module.normalize_detections(
                {"scores": [], "labels": [], "boxes": []}, 100, 100
            ),
            [],
        )

    def test_normalize_detections_tolerates_scalar_entries(self):
        output = {
            "scores": np.array(0.75),
            "labels": np.array("safety hat"),
            "boxes": np.array([1, 2, 11, 12]),
        }
        self.assertEqual(
            app_module.normalize_detections(output, 20, 20),
            [{"label": "HELMET", "score": 0.75, "bbox": [1, 2, 11, 12]}],
        )

    def _assert_detection_shape(self, detections, width, height):
        for det in detections:
            self.assertEqual(set(det.keys()), {"label", "score", "bbox"})
            self.assertIn(det["label"], {"HELMET", "NO_HELMET"})
            self.assertIsInstance(det["score"], float)
            self.assertGreaterEqual(det["score"], app_module.SCORE_FLOOR)
            self.assertLessEqual(det["score"], 1.0)
            bbox = det["bbox"]
            self.assertEqual(len(bbox), 4)
            self.assertTrue(all(isinstance(v, int) for v in bbox), bbox)
            x1, y1, x2, y2 = bbox
            self.assertTrue(0 <= x1 < x2 <= width, bbox)
            self.assertTrue(0 <= y1 < y2 <= height, bbox)


if __name__ == "__main__":
    unittest.main(verbosity=2)
