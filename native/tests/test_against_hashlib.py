#!/usr/bin/env python3
"""Independent check: the native C ABI must agree with Python's hashlib (OpenSSL) on every backend.

Usage: test_against_hashlib.py <path-to-libavntsd_native>
"""
import ctypes
import hashlib
import random
import sys

lib = ctypes.CDLL(sys.argv[1])
lib.avntsd_set_backend.argtypes = [ctypes.c_char_p]
lib.avntsd_sha256.argtypes = [ctypes.c_char_p, ctypes.c_size_t, ctypes.c_char_p]
lib.avntsd_sha256_batch.argtypes = [ctypes.POINTER(ctypes.c_void_p), ctypes.POINTER(ctypes.c_size_t), ctypes.c_size_t, ctypes.c_char_p]
lib.avntsd_backend_name.restype = ctypes.c_char_p

rng = random.Random(0xA17B)
backends = [b for b in (b"portable", b"sha-ni", b"avx2", b"avx512", b"arm-sha2", b"auto") if lib.avntsd_set_backend(b) == 0]
checked = 0
for backend in backends:
    assert lib.avntsd_set_backend(backend) == 0
    out = ctypes.create_string_buffer(32)
    for length in list(range(0, 200)) + [rng.randrange(200, 70000) for _ in range(150)]:
        data = rng.randbytes(length)
        assert lib.avntsd_sha256(data, length, out) == 0
        assert out.raw == hashlib.sha256(data).digest(), (backend, length)
        checked += 1
    for _ in range(40):
        count = rng.randrange(1, 80)
        messages = [rng.randbytes(rng.choice((0, 1, 55, 56, 63, 64, 65, rng.randrange(0, 5000), rng.randrange(0, 70000)))) for _ in range(count)]
        buffers = [ctypes.create_string_buffer(m, max(len(m), 1)) for m in messages]
        ptrs = (ctypes.c_void_p * count)(*[ctypes.addressof(b) for b in buffers])
        lens = (ctypes.c_size_t * count)(*[len(m) for m in messages])
        digests = ctypes.create_string_buffer(32 * count)
        assert lib.avntsd_sha256_batch(ptrs, lens, count, digests) == 0
        for i, m in enumerate(messages):
            assert digests.raw[32 * i:32 * i + 32] == hashlib.sha256(m).digest(), (backend, i, len(m))
            checked += 1
print(f"HASHLIB CROSS-CHECK PASS: {checked} digests, backends={[b.decode() for b in backends]}")
