"""Unit tests for the pinned ModelScope snapshot manifest and verification."""

from __future__ import annotations

import hashlib
import io
import os
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

import prepare_model  # noqa: E402


def _fake_snapshot() -> tuple[dict[str, bytes], dict[str, str]]:
    payload = {
        "configuration.json": b"fake-config",
        "damoyolo.py": b"fake-model-code",
        "weight.pt": b"fake-weights",
    }
    manifest = {
        name: hashlib.sha256(data).hexdigest() for name, data in payload.items()
    }
    return payload, manifest


class ModelSnapshotPinTest(unittest.TestCase):
    def test_default_revision_is_pinned_commit_sha(self):
        self.assertRegex(prepare_model.DEFAULT_REVISION, r"^[0-9a-f]{40}$")
        self.assertNotEqual(prepare_model.DEFAULT_REVISION, "master")
        self.assertIn("damoyolo.py", prepare_model.REQUIRED_FILE_SHA256)
        for digest in prepare_model.REQUIRED_FILE_SHA256.values():
            self.assertRegex(digest, r"^[0-9a-f]{64}$")

    def test_verify_snapshot_accepts_matching_files(self):
        payload, manifest = _fake_snapshot()
        with tempfile.TemporaryDirectory() as tmpdir, mock.patch.object(
            prepare_model, "REQUIRED_FILE_SHA256", manifest
        ):
            snapshot = Path(tmpdir)
            for name, data in payload.items():
                (snapshot / name).write_bytes(data)
            self.assertEqual(prepare_model.verify_snapshot(snapshot), [])

    def test_verify_snapshot_reports_missing_empty_and_tampered_files(self):
        payload, manifest = _fake_snapshot()
        with tempfile.TemporaryDirectory() as tmpdir, mock.patch.object(
            prepare_model, "REQUIRED_FILE_SHA256", manifest
        ):
            snapshot = Path(tmpdir)
            (snapshot / "configuration.json").write_bytes(payload["configuration.json"])
            (snapshot / "damoyolo.py").write_bytes(b"tampered-code")
            (snapshot / "weight.pt").write_bytes(b"")
            problems = prepare_model.verify_snapshot(snapshot)
            self.assertEqual(len(problems), 2)
            self.assertTrue(
                any("damoyolo.py" in p and "sha256 mismatch" in p for p in problems)
            )
            self.assertTrue(
                any("weight.pt" in p and "missing or empty" in p for p in problems)
            )

    def test_main_skips_network_when_cached_snapshot_verified(self):
        payload, manifest = _fake_snapshot()
        with tempfile.TemporaryDirectory() as tmpdir, mock.patch.object(
            prepare_model, "REQUIRED_FILE_SHA256", manifest
        ):
            cache = Path(tmpdir)
            snapshot = prepare_model.snapshot_dir(
                cache, prepare_model.DEFAULT_MODEL_ID, prepare_model.DEFAULT_REVISION
            )
            snapshot.mkdir(parents=True)
            for name, data in payload.items():
                (snapshot / name).write_bytes(data)
            out, err = io.StringIO(), io.StringIO()
            with mock.patch.dict(
                os.environ,
                {
                    "MODELSCOPE_CACHE": str(cache),
                    "MODEL_ID": "",
                    "MODEL_REVISION": "",
                },
            ), redirect_stdout(out), redirect_stderr(err):
                rc = prepare_model.main(["--offline"])
            self.assertEqual(rc, 0, err.getvalue())
            self.assertIn("already cached", out.getvalue())

    def test_main_rejects_cached_snapshot_with_tampered_file(self):
        payload, manifest = _fake_snapshot()
        with tempfile.TemporaryDirectory() as tmpdir, mock.patch.object(
            prepare_model, "REQUIRED_FILE_SHA256", manifest
        ):
            cache = Path(tmpdir)
            snapshot = prepare_model.snapshot_dir(
                cache, prepare_model.DEFAULT_MODEL_ID, prepare_model.DEFAULT_REVISION
            )
            snapshot.mkdir(parents=True)
            for name, data in payload.items():
                (snapshot / name).write_bytes(
                    data if name != "damoyolo.py" else b"tampered"
                )
            out, err = io.StringIO(), io.StringIO()
            with mock.patch.dict(
                os.environ,
                {
                    "MODELSCOPE_CACHE": str(cache),
                    "MODEL_ID": "",
                    "MODEL_REVISION": "",
                },
            ), redirect_stdout(out), redirect_stderr(err):
                rc = prepare_model.main(["--offline"])
            self.assertEqual(rc, 1)
            self.assertIn("sha256 mismatch", err.getvalue())
            self.assertNotIn("download", out.getvalue().lower())


if __name__ == "__main__":
    unittest.main(verbosity=2)
