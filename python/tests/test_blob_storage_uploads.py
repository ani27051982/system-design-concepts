import pytest

import blob_storage_uploads as bs


def make():
    now = [1000.0]
    return bs.ObjectStore(b"secret", lambda: now[0]), now


def test_signed_put_then_get_roundtrip():
    s, _ = make()
    s.put(s.sign_url("PUT", "a.txt", 60), b"hello")
    assert s.get(s.sign_url("GET", "a.txt", 60)) == b"hello"


def test_url_expires_exactly_at_deadline():
    s, now = make()
    url = s.sign_url("PUT", "a.txt", 60)
    now[0] = 1059.0
    s.put(url, b"x")
    now[0] = 1060.0
    with pytest.raises(bs.AccessDenied):
        s.put(url, b"y")
    assert s.objects["a.txt"] == b"x"


def test_tampered_key_rejected():
    s, _ = make()
    key, exp, sig = s.sign_url("GET", "mine.txt", 60)
    s.objects["other.txt"] = b"secret data"
    with pytest.raises(bs.AccessDenied):
        s.get(("other.txt", exp, sig))


def test_tampered_expiry_rejected():
    s, _ = make()
    key, exp, sig = s.sign_url("GET", "a.txt", 60)
    s.objects["a.txt"] = b"x"
    with pytest.raises(bs.AccessDenied):
        s.get((key, exp + 3600, sig))


def test_get_url_cannot_be_used_for_put():
    s, _ = make()
    with pytest.raises(bs.AccessDenied):
        s.put(s.sign_url("GET", "a.txt", 60), b"x")


def test_signature_depends_on_secret():
    s1, _ = make()
    s2 = bs.ObjectStore(b"other", lambda: 1000.0)
    with pytest.raises(bs.AccessDenied):
        s2.put(s1.sign_url("PUT", "a", 60), b"x")


def test_multipart_upload_assembles_in_part_order():
    s, _ = make()
    data = bytes(range(256)) * 4
    chunks = bs.split_chunks(data, 300)
    uid = s.initiate("big.bin", len(chunks))
    for n in reversed(range(1, len(chunks) + 1)):  # out of order
        s.upload_part(uid, n, chunks[n - 1], bs.sha256_hex(chunks[n - 1]))
    assert s.complete(uid) == bs.sha256_hex(data)
    assert s.objects["big.bin"] == data


def test_resume_sends_only_missing_chunks():
    s, _ = make()
    chunks = bs.split_chunks(b"abcdefghij", 2)  # 5 chunks
    uid = s.initiate("f", 5)
    for n in (1, 2, 4):  # connection dropped after these
        s.upload_part(uid, n, chunks[n - 1], bs.sha256_hex(chunks[n - 1]))
    assert s.missing_parts(uid) == [3, 5]
    sent = []
    bs.upload_resumable(s, uid, chunks, sent)
    assert sent == [3, 5]
    s.complete(uid)
    assert s.objects["f"] == b"abcdefghij"


def test_checksum_catches_corruption_and_part_not_stored():
    s, _ = make()
    uid = s.initiate("f", 1)
    good = b"payload"
    with pytest.raises(bs.ChecksumMismatch):
        s.upload_part(uid, 1, b"paylaod", bs.sha256_hex(good))
    assert s.missing_parts(uid) == [1]


def test_complete_with_missing_parts_fails():
    s, _ = make()
    uid = s.initiate("f", 2)
    s.upload_part(uid, 1, b"a", bs.sha256_hex(b"a"))
    with pytest.raises(bs.IncompleteUpload):
        s.complete(uid)
    assert "f" not in s.objects


def test_part_number_out_of_range():
    s, _ = make()
    uid = s.initiate("f", 2)
    with pytest.raises(ValueError):
        s.upload_part(uid, 3, b"a", bs.sha256_hex(b"a"))


def test_get_of_missing_object_with_valid_url_raises_keyerror():
    s, _ = make()
    with pytest.raises(KeyError):
        s.get(s.sign_url("GET", "nope.txt", 60))


def test_initiate_requires_at_least_one_part():
    s, _ = make()
    with pytest.raises(ValueError):
        s.initiate("f", 0)
    assert s.initiate("f", 1) == "up-1"
    assert s.initiate("g", 1) == "up-2"


def test_upload_resumable_without_log_still_uploads():
    s, _ = make()
    chunks = bs.split_chunks(b"abcd", 2)
    uid = s.initiate("f", 2)
    bs.upload_resumable(s, uid, chunks)
    assert s.missing_parts(uid) == []
    s.complete(uid)
    assert s.objects["f"] == b"abcd"
