"""At-rest encryption for per-device HMAC keys (AES-256-GCM)."""

import base64
import os

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from app.core.config import get_settings


def _aead() -> AESGCM:
    kek = base64.b64decode(get_settings().key_encryption_key)
    if len(kek) != 32:
        raise RuntimeError("KEY_ENCRYPTION_KEY must be base64 of exactly 32 bytes")
    return AESGCM(kek)


def encrypt_key(plain: bytes, associated: str) -> bytes:
    nonce = os.urandom(12)
    return nonce + _aead().encrypt(nonce, plain, associated.encode())


def decrypt_key(blob: bytes, associated: str) -> bytes:
    return _aead().decrypt(blob[:12], blob[12:], associated.encode())
