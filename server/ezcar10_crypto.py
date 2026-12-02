"""Pure-Python EzCar10 wire framing, XOR16 checksum, and AES-128-ECB codec.

Matches the exact byte layout observed in:
- Car/smali/com/ieasycar/smarttfree/car/e/d/b.smali (TCPClientStream)
- Car/smali/com/ieasycar/smarttfree/car/e/c/a.smali (AES/ECB/PKCS5Padding)
- User/smali/com/ieasycar/smarttfree/user/f/c/c.smali (TCPClientStream)

Zero third-party dependencies are required (works on stock Python 3.8+).
If `cryptography` is installed, it can be validated against it in tests, while
the embedded AES-128 implementation ensures portability on fresh Linux VMs.
"""

from __future__ import annotations

import base64
import json
import struct
from typing import Any, Dict, List, Optional, Tuple

MAGIC_PREFIX = b"EzCar10"
HEADER_LEN = 16
AES_KEY = b"iEzCarsmartTfree"  # 16 bytes UTF-8 from Car/e/c/a.smali

FLAG_JSON = 0x00010000
FLAG_BINARY = 0x00020000
FLAG_AES = 0x00100000
FLAG_REQ = 0x20000000
FLAG_SERVER_OR_AUTH = 0x40000000
FLAG_RESP_FAIL = 0x80000000
FLAG_RESP_OK = 0xC0000000

# ---------------------------------------------------------------------------
# Pure-Python AES-128-ECB (FIPS 197) — avoids pip/venv friction on fresh VMs
# ---------------------------------------------------------------------------

_SBOX = (
    0x63, 0x7C, 0x77, 0x7B, 0xF2, 0x6B, 0x6F, 0xC5, 0x30, 0x01, 0x67, 0x2B, 0xFE, 0xD7, 0xAB, 0x76,
    0xCA, 0x82, 0xC9, 0x7D, 0xFA, 0x59, 0x47, 0xF0, 0xAD, 0xD4, 0xA2, 0xAF, 0x9C, 0xA4, 0x72, 0xC0,
    0xB7, 0xFD, 0x93, 0x26, 0x36, 0x3F, 0xF7, 0xCC, 0x34, 0xA5, 0xE5, 0xF1, 0x71, 0xD8, 0x31, 0x15,
    0x04, 0xC7, 0x23, 0xC3, 0x18, 0x96, 0x05, 0x9A, 0x07, 0x12, 0x80, 0xE2, 0xEB, 0x27, 0xB2, 0x75,
    0x09, 0x83, 0x2C, 0x1A, 0x1B, 0x6E, 0x5A, 0xA0, 0x52, 0x3B, 0xD6, 0xB3, 0x29, 0xE3, 0x2F, 0x84,
    0x53, 0xD1, 0x00, 0xED, 0x20, 0xFC, 0xB1, 0x5B, 0x6A, 0xCB, 0xBE, 0x39, 0x4A, 0x4C, 0x58, 0xCF,
    0xD0, 0xEF, 0xAA, 0xFB, 0x43, 0x4D, 0x33, 0x85, 0x45, 0xF9, 0x02, 0x7F, 0x50, 0x3C, 0x9F, 0xA8,
    0x51, 0xA3, 0x40, 0x8F, 0x92, 0x9D, 0x38, 0xF5, 0xBC, 0xB6, 0xDA, 0x21, 0x10, 0xFF, 0xF3, 0xD2,
    0xCD, 0x0C, 0x13, 0xEC, 0x5F, 0x97, 0x44, 0x17, 0xC4, 0xA7, 0x7E, 0x3D, 0x64, 0x5D, 0x19, 0x73,
    0x60, 0x81, 0x4F, 0xDC, 0x22, 0x2A, 0x90, 0x88, 0x46, 0xEE, 0xB8, 0x14, 0xDE, 0x5E, 0x0B, 0xDB,
    0xE0, 0x32, 0x3A, 0x0A, 0x49, 0x06, 0x24, 0x5C, 0xC2, 0xD3, 0xAC, 0x62, 0x91, 0x95, 0xE4, 0x79,
    0xE7, 0xC8, 0x37, 0x6D, 0x8D, 0xD5, 0x4E, 0xA9, 0x6C, 0x56, 0xF4, 0xEA, 0x65, 0x7A, 0xAE, 0x08,
    0xBA, 0x78, 0x25, 0x2E, 0x1C, 0xA6, 0xB4, 0xC6, 0xE8, 0xDD, 0x74, 0x1F, 0x4B, 0xBD, 0x8B, 0x8A,
    0x70, 0x3E, 0xB5, 0x66, 0x48, 0x03, 0xF6, 0x0E, 0x61, 0x35, 0x57, 0xB9, 0x86, 0xC1, 0x1D, 0x9E,
    0xE1, 0xF8, 0x98, 0x11, 0x69, 0xD9, 0x8E, 0x94, 0x9B, 0x1E, 0x87, 0xE9, 0xCE, 0x55, 0x28, 0xDF,
    0x8C, 0xA1, 0x89, 0x0D, 0xBF, 0xE6, 0x42, 0x68, 0x41, 0x99, 0x2D, 0x0F, 0xB0, 0x54, 0xBB, 0x16,
)

_INV_SBOX = (
    0x52, 0x09, 0x6A, 0xD5, 0x30, 0x36, 0xA5, 0x38, 0xBF, 0x40, 0xA3, 0x9E, 0x81, 0xF3, 0xD7, 0xFB,
    0x7C, 0xE3, 0x39, 0x82, 0x9B, 0x2F, 0xFF, 0x87, 0x34, 0x8E, 0x43, 0x44, 0xC4, 0xDE, 0xE9, 0xCB,
    0x54, 0x7B, 0x94, 0x32, 0xA6, 0xC2, 0x23, 0x3D, 0xEE, 0x4C, 0x95, 0x0B, 0x42, 0xFA, 0xC3, 0x4E,
    0x08, 0x2E, 0xA1, 0x66, 0x28, 0xD9, 0x24, 0xB2, 0x76, 0x5B, 0xA2, 0x49, 0x6D, 0x8B, 0xD1, 0x25,
    0x72, 0xF8, 0xF6, 0x64, 0x86, 0x68, 0x98, 0x16, 0xD4, 0xA4, 0x5C, 0xCC, 0x5D, 0x65, 0xB6, 0x92,
    0x6C, 0x70, 0x48, 0x50, 0xFD, 0xED, 0xB9, 0xDA, 0x5E, 0x15, 0x46, 0x57, 0xA7, 0x8D, 0x9D, 0x84,
    0x90, 0xD8, 0xAB, 0x00, 0x8C, 0xBC, 0xD3, 0x0A, 0xF7, 0xE4, 0x58, 0x05, 0xB8, 0xB3, 0x45, 0x06,
    0xD0, 0x2C, 0x1E, 0x8F, 0xCA, 0x3F, 0x0F, 0x02, 0xC1, 0xAF, 0xBD, 0x03, 0x01, 0x13, 0x8A, 0x6B,
    0x3A, 0x91, 0x11, 0x41, 0x4F, 0x67, 0xDC, 0xEA, 0x97, 0xF2, 0xCF, 0xCE, 0xF0, 0xB4, 0xE6, 0x73,
    0x96, 0xAC, 0x74, 0x22, 0xE7, 0xAD, 0x35, 0x85, 0xE2, 0xF9, 0x37, 0xE8, 0x1C, 0x75, 0xDF, 0x6E,
    0x47, 0xF1, 0x1A, 0x71, 0x1D, 0x29, 0xC5, 0x89, 0x6F, 0xB7, 0x62, 0x0E, 0xAA, 0x18, 0xBE, 0x1B,
    0xFC, 0x56, 0x3E, 0x4B, 0xC6, 0xD2, 0x79, 0x20, 0x9A, 0xDB, 0xC0, 0xFE, 0x78, 0xCD, 0x5A, 0xF4,
    0x1F, 0xDD, 0xA8, 0x33, 0x88, 0x07, 0xC7, 0x31, 0xB1, 0x12, 0x10, 0x59, 0x27, 0x80, 0xEC, 0x5F,
    0x60, 0x51, 0x7F, 0xA9, 0x19, 0xB5, 0x4A, 0x0D, 0x2D, 0xE5, 0x7A, 0x9F, 0x93, 0xC9, 0x9C, 0xEF,
    0xA0, 0xE0, 0x3B, 0x4D, 0xAE, 0x2A, 0xF5, 0xB0, 0xC8, 0xEB, 0xBB, 0x3C, 0x83, 0x53, 0x99, 0x61,
    0x17, 0x2B, 0x04, 0x7E, 0xBA, 0x77, 0xD6, 0x26, 0xE1, 0x69, 0x14, 0x63, 0x55, 0x21, 0x0C, 0x7D,
)

_RCON = (0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80, 0x1B, 0x36)


def _xtime(a: int) -> int:
    return ((a << 1) ^ 0x1B) & 0xFF if (a & 0x80) else (a << 1)


def _gmul(a: int, b: int) -> int:
    res = 0
    for _ in range(8):
        if b & 1:
            res ^= a
        a = _xtime(a)
        b >>= 1
    return res


def _expand_key_128(key: bytes) -> List[List[int]]:
    if len(key) != 16:
        raise ValueError("AES-128 key must be 16 bytes")
    words = [list(key[i : i + 4]) for i in range(0, 16, 4)]
    for i in range(4, 44):
        temp = list(words[i - 1])
        if i % 4 == 0:
            temp = [_SBOX[b] for b in (temp[1], temp[2], temp[3], temp[0])]
            temp[0] ^= _RCON[(i // 4) - 1]
        prev = words[i - 4]
        words.append([prev[j] ^ temp[j] for j in range(4)])
    return [sum(words[4 * r : 4 * (r + 1)], []) for r in range(11)]


_ROUND_KEYS = _expand_key_128(AES_KEY)


def _add_round_key(state: List[int], rkey: List[int]) -> None:
    for i in range(16):
        state[i] ^= rkey[i]


def _aes128_encrypt_block(block: bytes) -> bytes:
    state = list(block)
    _add_round_key(state, _ROUND_KEYS[0])
    for rnd in range(1, 11):
        # SubBytes
        for i in range(16):
            state[i] = _SBOX[state[i]]
        # ShiftRows (column-major: idx = col*4 + row)
        state[1], state[5], state[9], state[13] = state[5], state[9], state[13], state[1]
        state[2], state[6], state[10], state[14] = state[10], state[14], state[2], state[6]
        state[3], state[7], state[11], state[15] = state[15], state[3], state[7], state[11]
        # MixColumns (all rounds except final)
        if rnd < 10:
            for c in range(0, 16, 4):
                a0, a1, a2, a3 = state[c], state[c + 1], state[c + 2], state[c + 3]
                state[c] = _xtime(a0) ^ _xtime(a1) ^ a1 ^ a2 ^ a3
                state[c + 1] = a0 ^ _xtime(a1) ^ _xtime(a2) ^ a2 ^ a3
                state[c + 2] = a0 ^ a1 ^ _xtime(a2) ^ _xtime(a3) ^ a3
                state[c + 3] = _xtime(a0) ^ a0 ^ a1 ^ a2 ^ _xtime(a3)
        _add_round_key(state, _ROUND_KEYS[rnd])
    return bytes(state)


def _aes128_decrypt_block(block: bytes) -> bytes:
    state = list(block)
    _add_round_key(state, _ROUND_KEYS[10])
    for rnd in range(9, -1, -1):
        # InvShiftRows
        state[1], state[5], state[9], state[13] = state[13], state[1], state[5], state[9]
        state[2], state[6], state[10], state[14] = state[10], state[14], state[2], state[6]
        state[3], state[7], state[11], state[15] = state[7], state[11], state[15], state[3]
        # InvSubBytes
        for i in range(16):
            state[i] = _INV_SBOX[state[i]]
        _add_round_key(state, _ROUND_KEYS[rnd])
        # InvMixColumns
        if rnd > 0:
            for c in range(0, 16, 4):
                a0, a1, a2, a3 = state[c], state[c + 1], state[c + 2], state[c + 3]
                state[c] = _gmul(a0, 14) ^ _gmul(a1, 11) ^ _gmul(a2, 13) ^ _gmul(a3, 9)
                state[c + 1] = _gmul(a0, 9) ^ _gmul(a1, 14) ^ _gmul(a2, 11) ^ _gmul(a3, 13)
                state[c + 2] = _gmul(a0, 13) ^ _gmul(a1, 9) ^ _gmul(a2, 14) ^ _gmul(a3, 11)
                state[c + 3] = _gmul(a0, 11) ^ _gmul(a1, 13) ^ _gmul(a2, 9) ^ _gmul(a3, 14)
    return bytes(state)


def _pkcs5_pad(data: bytes) -> bytes:
    pad_len = 16 - (len(data) % 16)
    return data + bytes([pad_len] * pad_len)


def _pkcs5_unpad(data: bytes) -> bytes:
    if not data or len(data) % 16 != 0:
        raise ValueError("Invalid padded ciphertext length")
    pad_len = data[-1]
    if pad_len < 1 or pad_len > 16 or data[-pad_len:] != bytes([pad_len] * pad_len):
        raise ValueError("Invalid PKCS5 padding")
    return data[:-pad_len]


def encrypt_json_text(plaintext: str) -> str:
    """Encrypt UTF-8 JSON string using AES-128-ECB/PKCS5 + Base64 (NO_WRAP)."""
    padded = _pkcs5_pad(plaintext.encode("utf-8"))
    ct = b"".join(_aes128_encrypt_block(padded[i : i + 16]) for i in range(0, len(padded), 16))
    return base64.b64encode(ct).decode("ascii")


def decrypt_json_text(b64_text: str) -> str:
    """Decrypt Base64(AES-128-ECB/PKCS5) string back to UTF-8 plaintext."""
    raw = base64.b64decode(b64_text.encode("ascii"))
    if len(raw) % 16 != 0:
        raise ValueError("Ciphertext not aligned to 16 bytes")
    pt_padded = b"".join(_aes128_decrypt_block(raw[i : i + 16]) for i in range(0, len(raw), 16))
    return _pkcs5_unpad(pt_padded).decode("utf-8")


# ---------------------------------------------------------------------------
# EzCar10 Framing & Checksum
# ---------------------------------------------------------------------------


def compute_xor16(buf: bytes) -> int:
    """Compute big-endian 16-bit XOR checksum over `buf` (matches b.smali a([BII)S)."""
    acc = 0
    n = len(buf)
    i = 0
    while i < n - 1:
        acc ^= ((buf[i] & 0xFF) << 8) | (buf[i + 1] & 0xFF)
        i += 2
    if n % 2 == 1:
        acc ^= (buf[n - 1] & 0xFF) << 8
    return acc & 0xFFFF


def encode_keepalive() -> bytes:
    """Return the exact 18-byte EzCar10 Keep-Alive packet."""
    return b"EzCar10\x00" + struct.pack(">IIH", 0, 2, 0)


def encode_frame(
    flags: int,
    json_obj: Optional[Dict[str, Any]] = None,
    binary_data: Optional[bytes] = None,
    use_aes: bool = False,
) -> bytes:
    """Encode an EzCar10 TCP frame compatible with Car/User TCPClientStream."""
    body = bytearray()
    out_flags = flags & 0xFFFFFFFF

    if json_obj is not None:
        out_flags |= FLAG_JSON
        json_str = json.dumps(json_obj, ensure_ascii=False, separators=(",", ":"))
        if use_aes:
            out_flags |= FLAG_AES
            json_bytes = encrypt_json_text(json_str).encode("utf-8")
        else:
            out_flags &= ~FLAG_AES
            json_bytes = json_str.encode("utf-8")
        body += struct.pack(">I", len(json_bytes))
        body += json_bytes

    if binary_data is not None:
        out_flags |= FLAG_BINARY
        body += struct.pack(">I", len(binary_data))
        body += binary_data

    payload_len = len(body) + 2
    checksum = compute_xor16(bytes(body))
    header = b"EzCar10\x00" + struct.pack(">II", out_flags, payload_len)
    return header + bytes(body) + struct.pack(">H", checksum)


def extract_frames(buffer: bytearray) -> List[Tuple[int, Optional[Dict[str, Any]], Optional[bytes], bool]]:
    """Consume complete EzCar10 frames from `buffer` in-place.

    Returns a list of `(flags, json_obj, binary_data, is_keepalive)` tuples.
    Corrupted prefix bytes before `"EzCar10"` or bad-checksum frames are skipped
    gracefully in the same spirit as TCPClientStream.e().
    """
    frames: List[Tuple[int, Optional[Dict[str, Any]], Optional[bytes], bool]] = []

    while len(buffer) >= HEADER_LEN:
        if bytes(buffer[:7]) != MAGIC_PREFIX:
            idx = buffer.find(MAGIC_PREFIX, 1)
            if idx == -1:
                # Keep at most last 6 bytes in case MAGIC_PREFIX spans chunks
                del buffer[: max(0, len(buffer) - 6)]
                break
            del buffer[:idx]
            continue

        flags, payload_len = struct.unpack_from(">II", buffer, 8)
        if payload_len < 2 or payload_len > 10 * 1024 * 1024:
            # Invalid length -> advance 1 byte and resync
            del buffer[:1]
            continue

        total_len = HEADER_LEN + payload_len
        if len(buffer) < total_len:
            break

        body = bytes(buffer[HEADER_LEN : total_len - 2])
        expected_csum = struct.unpack_from(">H", buffer, total_len - 2)[0]
        actual_csum = compute_xor16(body)
        del buffer[:total_len]

        if expected_csum != actual_csum:
            continue

        if flags == 0 and len(body) == 0:
            frames.append((flags, None, None, True))
            continue

        offset = 0
        json_obj: Optional[Dict[str, Any]] = None
        binary_data: Optional[bytes] = None

        if (flags & FLAG_JSON) == FLAG_JSON:
            if len(body) < offset + 4:
                continue
            json_len = struct.unpack_from(">I", body, offset)[0]
            offset += 4
            if len(body) < offset + json_len:
                continue
            raw_json_bytes = body[offset : offset + json_len]
            offset += json_len
            raw_text = raw_json_bytes.decode("utf-8", errors="replace")
            if (flags & FLAG_AES) == FLAG_AES:
                raw_text = decrypt_json_text(raw_text)
            json_obj = json.loads(raw_text)

        if (flags & FLAG_BINARY) == FLAG_BINARY:
            if len(body) >= offset + 4:
                bin_len = struct.unpack_from(">I", body, offset)[0]
                offset += 4
                if len(body) >= offset + bin_len:
                    binary_data = body[offset : offset + bin_len]

        frames.append((flags, json_obj, binary_data, False))

    return frames
