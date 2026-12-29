"""Object store with signed URLs and resumable multipart uploads.

What it is: large files go straight to an object store, not through app
servers. Access is granted with short-lived signed URLs (HMAC over method, key
and expiry). Big uploads are split into chunks, each verified with a checksum;
the server remembers which parts it has, so an interrupted upload resumes by
sending only the missing parts, then completes.

The multipart calls below are not signed, to keep the demo short. In S3 the app
server starts the upload with its own credentials and hands out one signed URL
per part; without that, anyone who knows a key could overwrite the object.

Production note: keep the signing secret in a KMS and rotate it, sign more
fields (content-type, size limit), store parts and metadata durably, expire
abandoned uploads, and compare signatures with constant-time compare (done here).
"""
import hashlib
import hmac
from typing import Callable, Dict, List, Optional, Tuple


class AccessDenied(Exception):
    pass


class ChecksumMismatch(Exception):
    pass


class IncompleteUpload(Exception):
    pass


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class ObjectStore:
    def __init__(self, secret: bytes, clock: Callable[[], float]) -> None:
        self._secret = secret
        self._clock = clock
        self.objects: Dict[str, bytes] = {}
        self._uploads: Dict[str, Dict[str, object]] = {}
        self._next_upload = 1

    # ---- signed URLs ----
    def _sig(self, method: str, key: str, expires: int) -> str:
        msg = ("%s\n%s\n%d" % (method, key, expires)).encode()
        return hmac.new(self._secret, msg, hashlib.sha256).hexdigest()

    def sign_url(self, method: str, key: str, ttl_seconds: int) -> Tuple[str, int, str]:
        expires = int(self._clock()) + ttl_seconds
        return key, expires, self._sig(method, key, expires)

    def _verify(self, method: str, url: Tuple[str, int, str]) -> str:
        key, expires, sig = url
        if not hmac.compare_digest(sig, self._sig(method, key, expires)):
            raise AccessDenied("bad signature")
        if self._clock() >= expires:
            raise AccessDenied("url expired")
        return key

    def put(self, url: Tuple[str, int, str], data: bytes) -> None:
        self.objects[self._verify("PUT", url)] = data

    def get(self, url: Tuple[str, int, str]) -> bytes:
        key = self._verify("GET", url)
        if key not in self.objects:
            raise KeyError(key)
        return self.objects[key]

    # ---- multipart / resumable ----
    def initiate(self, key: str, total_parts: int) -> str:
        if total_parts < 1:
            raise ValueError("total_parts must be >= 1")
        uid = "up-%d" % self._next_upload
        self._next_upload += 1
        self._uploads[uid] = {"key": key, "total": total_parts, "parts": {}}
        return uid

    def upload_part(self, upload_id: str, number: int, data: bytes, checksum: str) -> None:
        up = self._uploads[upload_id]
        if not 1 <= number <= up["total"]:  # type: ignore[operator]
            raise ValueError("part number out of range")
        if sha256_hex(data) != checksum:
            raise ChecksumMismatch("part %d corrupted in transit" % number)
        up["parts"][number] = data  # type: ignore[index]

    def missing_parts(self, upload_id: str) -> List[int]:
        up = self._uploads[upload_id]
        return [n for n in range(1, up["total"] + 1) if n not in up["parts"]]  # type: ignore[operator]

    def complete(self, upload_id: str) -> str:
        up = self._uploads[upload_id]
        missing = self.missing_parts(upload_id)
        if missing:
            raise IncompleteUpload("missing parts %s" % missing)
        body = b"".join(up["parts"][n] for n in range(1, up["total"] + 1))  # type: ignore[index,operator]
        self.objects[up["key"]] = body  # type: ignore[index]
        del self._uploads[upload_id]
        return sha256_hex(body)


def split_chunks(data: bytes, size: int) -> List[bytes]:
    return [data[i:i + size] for i in range(0, len(data), size)] or [b""]


def upload_resumable(store: ObjectStore, upload_id: str, chunks: List[bytes],
                     sent_log: Optional[List[int]] = None) -> None:
    """Client side: ask the server what is missing and send only that."""
    for n in store.missing_parts(upload_id):
        store.upload_part(upload_id, n, chunks[n - 1], sha256_hex(chunks[n - 1]))
        if sent_log is not None:
            sent_log.append(n)


if __name__ == "__main__":
    now = [1000.0]
    s = ObjectStore(b"secret", lambda: now[0])
    s.put(s.sign_url("PUT", "a.txt", 60), b"hello")
    assert s.get(s.sign_url("GET", "a.txt", 60)) == b"hello"
    print("blob_storage_uploads ok")
