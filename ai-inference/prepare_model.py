#!/usr/bin/env python3
"""Populate the ModelScope cache with the safety-helmet model snapshot.

The cache root is read from the MODELSCOPE_CACHE environment variable
(default: ../deploy/model-cache next to this directory). deploy/scripts/
prepare-models.sh calls this script before Compose starts; the cache directory
is then mounted read-only at /models in the ai-inference container.

The script is idempotent: when the expected snapshot already contains the
model files it exits successfully without touching the network. Use --force
to re-run snapshot_download anyway, or --offline to resolve only from cache.
Model weights are never stored in the Git repository.
"""

from __future__ import annotations

import argparse
import os
import sys
from pathlib import Path

DEFAULT_MODEL_ID = "iic/cv_tinynas_object-detection_damoyolo_safety-helmet"
DEFAULT_REVISION = "master"

# Files that must exist in a complete snapshot for the service to load it.
REQUIRED_FILES = (
    "configuration.json",
    "damoyolo.py",
    "damoyolo_tinynasL25_S_safetyhelmet.pt",
    "label_map.pkl",
    "tinynas_L25_k1kx.txt",
)


def default_cache_dir() -> Path:
    return (Path(__file__).resolve().parent.parent / "deploy" / "model-cache").resolve()


def snapshot_dir(cache_dir: Path, model_id: str, revision: str) -> Path:
    return cache_dir / "models" / model_id.replace("/", "--") / "snapshots" / revision


def is_complete(path: Path) -> bool:
    if not path.is_dir():
        return False
    for name in REQUIRED_FILES:
        candidate = path / name
        if not candidate.is_file() or candidate.stat().st_size <= 0:
            return False
    return True


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Download/cache the ModelScope safety-helmet model snapshot."
    )
    parser.add_argument(
        "--model-id",
        default=os.environ.get("MODEL_ID", "").strip() or DEFAULT_MODEL_ID,
        help=f"ModelScope model ID (default: {DEFAULT_MODEL_ID})",
    )
    parser.add_argument(
        "--revision",
        default=os.environ.get("MODEL_REVISION", "").strip() or DEFAULT_REVISION,
        help=f"Model revision/branch (default: {DEFAULT_REVISION})",
    )
    parser.add_argument(
        "--offline",
        action="store_true",
        help="Resolve the snapshot from the local cache only; never download.",
    )
    parser.add_argument(
        "--force",
        action="store_true",
        help="Run snapshot_download even when a complete snapshot is already cached.",
    )
    args = parser.parse_args(argv)

    raw_cache = os.environ.get("MODELSCOPE_CACHE", "").strip()
    cache_dir = Path(raw_cache).expanduser().resolve() if raw_cache else default_cache_dir()
    if not cache_dir.is_dir():
        cache_dir.mkdir(parents=True, exist_ok=True)
    # ModelScope-hub also reads this env var for legacy symlink compatibility.
    os.environ["MODELSCOPE_CACHE"] = str(cache_dir)

    expected = snapshot_dir(cache_dir, args.model_id, args.revision)
    if is_complete(expected) and not args.force:
        print(f"[prepare_model] snapshot already cached: {expected}")
        print(f"[prepare_model] mount {cache_dir} at /models (read-only is fine)")
        return 0

    # Keep ModelScope's INFO chatter out of the build/prepare output.
    os.environ.setdefault("MODELSCOPE_LOG_LEVEL", "30")

    try:
        from modelscope.hub.snapshot_download import snapshot_download
    except Exception as exc:  # pragma: no cover - dependency/environment failure
        print(f"[prepare_model] failed to import modelscope: {exc}", file=sys.stderr)
        return 1

    try:
        resolved = Path(
            snapshot_download(
                args.model_id,
                revision=args.revision,
                cache_dir=str(cache_dir),
                local_files_only=args.offline,
            )
        ).resolve()
    except Exception as exc:
        action = "resolve offline" if args.offline else "download"
        print(
            f"[prepare_model] failed to {action} {args.model_id}@{args.revision}: {exc}",
            file=sys.stderr,
        )
        return 1

    if not is_complete(resolved):
        print(
            f"[prepare_model] snapshot at {resolved} is incomplete; "
            f"required files: {', '.join(REQUIRED_FILES)}",
            file=sys.stderr,
        )
        return 1

    print(f"[prepare_model] snapshot ready: {resolved}")
    print(f"[prepare_model] mount {cache_dir} at /models (read-only is fine)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
