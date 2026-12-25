#!/usr/bin/env python3
"""Populate the ModelScope cache with the safety-helmet model snapshot.

The cache root is read from the MODELSCOPE_CACHE environment variable
(default: ../deploy/model-cache next to this directory). deploy/scripts/
prepare-models.sh calls this script before Compose starts; the cache directory
is then mounted read-only at /models in the ai-inference container.

The script is idempotent: when the pinned-revision snapshot already exists and
matches model-files.sha256 it exits successfully without touching the network.
Use --force to re-run snapshot_download anyway, or --offline to resolve only
from cache. Model weights are never stored in the Git repository.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import sys
from pathlib import Path

DEFAULT_MODEL_ID = "iic/cv_tinynas_object-detection_damoyolo_safety-helmet"
# Pinned to the ModelScope repository commit that produced the audited snapshot.
DEFAULT_REVISION = "013e3f401e6aaf81dc03f8048515e33b78a09052"
CHECKSUM_MANIFEST = Path(__file__).with_name("model-files.sha256")


def load_required_file_sha256(path: Path = CHECKSUM_MANIFEST) -> dict[str, str]:
    """Load filename -> SHA-256 from the pinned checksum manifest."""
    entries: dict[str, str] = {}
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        if len(parts) != 2:
            raise ValueError(f"invalid checksum line in {path}: {raw_line!r}")
        digest, name = parts
        if len(digest) != 64:
            raise ValueError(f"invalid sha256 length for {name} in {path}")
        try:
            int(digest, 16)
        except ValueError as exc:
            raise ValueError(f"invalid sha256 for {name} in {path}") from exc
        entries[name] = digest.lower()
    if not entries:
        raise ValueError(f"checksum manifest is empty: {path}")
    return entries


# SHA-256 of every file required to load the pinned snapshot. In particular,
# damoyolo.py is executed via trust_remote_code only after these checks pass.
REQUIRED_FILE_SHA256 = load_required_file_sha256()
REQUIRED_FILES = tuple(REQUIRED_FILE_SHA256)


def default_cache_dir() -> Path:
    return (Path(__file__).resolve().parent.parent / "deploy" / "model-cache").resolve()


def snapshot_dir(cache_dir: Path, model_id: str, revision: str) -> Path:
    return cache_dir / "models" / model_id.replace("/", "--") / "snapshots" / revision


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def verify_snapshot(path: Path) -> list[str]:
    """Return integrity problems for a snapshot; empty means complete and pinned."""
    if not path.is_dir():
        return [f"snapshot directory missing: {path}"]
    problems: list[str] = []
    for name, expected in REQUIRED_FILE_SHA256.items():
        candidate = path / name
        if not candidate.is_file() or candidate.stat().st_size <= 0:
            problems.append(f"missing or empty file: {name}")
            continue
        try:
            actual = sha256_file(candidate)
        except OSError as exc:
            problems.append(f"cannot read {name}: {exc}")
            continue
        if actual != expected:
            problems.append(
                f"sha256 mismatch for {name}: expected {expected}, got {actual}"
            )
    return problems


def is_complete(path: Path) -> bool:
    return not verify_snapshot(path)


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
    if expected.is_dir() and not args.force:
        problems = verify_snapshot(expected)
        if not problems:
            print(f"[prepare_model] snapshot already cached and verified: {expected}")
            print(f"[prepare_model] mount {cache_dir} at /models (read-only is fine)")
            return 0
        if any(problem.startswith("sha256 mismatch") for problem in problems):
            print(
                f"[prepare_model] cached snapshot failed integrity check: {expected}",
                file=sys.stderr,
            )
            for problem in problems:
                print(f"[prepare_model] - {problem}", file=sys.stderr)
            print(
                "[prepare_model] remove the snapshot directory or re-run with --force",
                file=sys.stderr,
            )
            return 1
        # Missing or empty files may be an interrupted download; retry below.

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

    problems = verify_snapshot(resolved)
    if problems:
        print(
            f"[prepare_model] snapshot at {resolved} failed integrity check:",
            file=sys.stderr,
        )
        for problem in problems:
            print(f"[prepare_model] - {problem}", file=sys.stderr)
        return 1

    print(f"[prepare_model] snapshot ready and verified: {resolved}")
    print(f"[prepare_model] mount {cache_dir} at /models (read-only is fine)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
