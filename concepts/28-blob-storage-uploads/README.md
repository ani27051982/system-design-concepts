# 28. Blob Storage and Resumable Uploads

Large files should flow directly between clients and object storage rather than through app servers. The app hands out short-lived signed URLs (an HMAC over method, key and expiry) so the store can verify access without a session. Big files are uploaded in checksummed parts; the server tracks which parts it has, so an interrupted upload resumes by sending only what is missing.

```mermaid
sequenceDiagram
    participant C as Client
    participant A as App server
    participant S as Object store
    C->>A: request upload
    A-->>C: signed URL with expiry
    C->>S: initiate multipart
    C->>S: part 1 with checksum
    C->>S: part 2 with checksum
    Note over C,S: connection drops
    C->>S: which parts are missing?
    S-->>C: parts 3, 4
    C->>S: parts 3, 4 with checksums
    C->>S: complete
    S-->>C: object checksum
```

## Tradeoffs
- In this demo only `put` and `get` check the signature. In S3 the app server starts the multipart upload with its own credentials and signs one URL per part; unsigned, anyone who knows a key could overwrite the object.
- Direct-to-storage uploads offload bandwidth from app servers but need careful URL scoping.
- Short expiry limits leaks but breaks slow uploads unless URLs are re-issued.
- Smaller parts resume cheaper but add request overhead.
- Per-part checksums catch corruption early; an end-to-end checksum is still advisable.
- Abandoned multipart uploads cost storage and need a lifecycle cleanup.

## Interview angle
- Walk through why the app server should not proxy file bytes.
- Explain what the signature covers and what tampering it prevents.
- Describe resumable upload protocol and idempotent part retries.
- Discuss virus scanning, size limits and cleanup of incomplete uploads.

## In the wild
Amazon S3 presigned URLs and multipart uploads, and the equivalent features in Google Cloud Storage, follow this model.

## Code
- [python/blob_storage_uploads.py](../../python/blob_storage_uploads.py)
- [python/tests/test_blob_storage_uploads.py](../../python/tests/test_blob_storage_uploads.py)
- [java/src/main/java/BlobStorageUploads.java](../../java/src/main/java/BlobStorageUploads.java)
- [java/src/test/java/BlobStorageUploadsTest.java](../../java/src/test/java/BlobStorageUploadsTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_blob_storage_uploads.py && python3 blob_storage_uploads.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=BlobStorageUploadsTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/BlobStorageUploads.java && java -cp out BlobStorageUploads
```
