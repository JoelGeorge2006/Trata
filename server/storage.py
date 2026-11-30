"""
Audio storage: local disk (default) or Amazon S3 when S3_BUCKET is set.

The database keeps one string per recording (extra.audio_path / messages.audio_path):
- local: an absolute file path, as before;
- S3:    "s3://<bucket>/<key>". Objects are private; the API streams them to logged-in users only.

AWS credentials come from the standard boto3 chain (EC2 instance profile / ECS task role). Never put keys in code.
"""
from __future__ import annotations

import contextlib
import os
import tempfile
from pathlib import Path
from typing import Iterator, Optional

S3_BUCKET = os.environ.get("S3_BUCKET", "").strip()
S3_PREFIX = os.environ.get("S3_PREFIX", "audio/").strip().lstrip("/")
AWS_REGION = os.environ.get("AWS_REGION") or os.environ.get("AWS_DEFAULT_REGION") or None

_client = None


def enabled() -> bool:
    return bool(S3_BUCKET)


def _s3():
    global _client
    if _client is None:
        import boto3  # only needed when S3 is on
        _client = boto3.client("s3", region_name=AWS_REGION)
    return _client


def _split(ref: str) -> tuple[str, str]:
    bucket, _, key = ref[len("s3://"):].partition("/")
    return bucket, key


def save(local_dir: Path, name: str, data: bytes, content_type: str) -> str:
    """Store a recording and return the reference to keep in the database."""
    if enabled():
        key = f"{S3_PREFIX}{name}"
        _s3().put_object(Bucket=S3_BUCKET, Key=key, Body=data, ContentType=content_type, ServerSideEncryption="AES256")
        return f"s3://{S3_BUCKET}/{key}"
    path = local_dir / name
    path.write_bytes(data)
    return str(path)


def read(ref: Optional[str]) -> Optional[bytes]:
    """The recording's bytes, or None if it is missing (deleted object, wrong bucket, S3 unreachable)."""
    if not ref:
        return None
    if ref.startswith("s3://"):
        bucket, key = _split(ref)
        try:
            return _s3().get_object(Bucket=bucket, Key=key)["Body"].read()
        except Exception as e:  # NoSuchKey, AccessDenied, network
            print(f"S3 read failed for {key}: {type(e).__name__}")
            return None
    p = Path(ref)
    return p.read_bytes() if p.is_file() else None


@contextlib.contextmanager
def local_copy(ref: Optional[str]) -> Iterator[Optional[str]]:
    """A local file path for analysis (Whisper / tone). S3 objects go to a temp file that is always removed."""
    if not ref or not ref.startswith("s3://"):
        yield ref if ref and Path(ref).is_file() else None
        return
    data = read(ref)
    if data is None:
        yield None
        return
    fd, tmp = tempfile.mkstemp(suffix=Path(ref).suffix or ".wav", prefix="trata-")
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(data)
        yield tmp
    finally:
        with contextlib.suppress(OSError):
            os.unlink(tmp)


def check() -> dict:
    """For /healthz: is the bucket reachable with the current role?"""
    if not enabled():
        return {"audio_storage": "local"}
    try:
        _s3().head_bucket(Bucket=S3_BUCKET)
        return {"audio_storage": "s3", "s3_ok": True}
    except Exception as e:
        return {"audio_storage": "s3", "s3_ok": False, "s3_error": type(e).__name__}
