"""Unit and async integration tests for EzCar10 crypto & compatible relay server."""

from __future__ import annotations

import asyncio
import base64
import json
import sys
import tempfile
import unittest
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from ezcar10_crypto import (
    AES_KEY,
    FLAG_REQ,
    FLAG_RESP_OK,
    FLAG_SERVER_OR_AUTH,
    compute_xor16,
    decrypt_json_text,
    encode_frame,
    encode_keepalive,
    encrypt_json_text,
    extract_frames,
)
from ezcar10_relay import EzCar10RelayServer, start_http_file_server


class TestEzCar10Crypto(unittest.TestCase):
    def test_aes_matches_cryptography_library(self) -> None:
        from cryptography.hazmat.primitives import padding
        from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

        sample = '{"CMD":"LogIn","ID":"testuser","DTYPE":"C","MSG":"안녕하세요"}'
        ours = encrypt_json_text(sample)

        padder = padding.PKCS7(128).padder()
        padded = padder.update(sample.encode("utf-8")) + padder.finalize()
        cipher = Cipher(algorithms.AES(AES_KEY), modes.ECB())
        enc = cipher.encryptor()
        expected = base64.b64encode(enc.update(padded) + enc.finalize()).decode("ascii")

        self.assertEqual(ours, expected)
        self.assertEqual(decrypt_json_text(ours), sample)

    def test_xor16_even_and_odd(self) -> None:
        self.assertEqual(compute_xor16(b""), 0)
        self.assertEqual(compute_xor16(b"\x12\x34\x56\x78"), 0x1234 ^ 0x5678)
        self.assertEqual(compute_xor16(b"\x12\x34\xAB"), 0x1234 ^ 0xAB00)

    def test_keepalive_and_chunked_extract(self) -> None:
        ka = encode_keepalive()
        self.assertEqual(len(ka), 18)
        buf = bytearray(ka[:7])
        self.assertEqual(extract_frames(buf), [])
        buf.extend(ka[7:])
        frames = extract_frames(buf)
        self.assertEqual(len(frames), 1)
        self.assertTrue(frames[0][3])
        self.assertEqual(len(buf), 0)

    def test_garbage_resync_and_aes_roundtrip(self) -> None:
        payload = {"CMD": "RemoteControl", "CONTROLNAME": "CAR_DOORLOCK", "CONTROLVALUE": "O"}
        frame = encode_frame(FLAG_SERVER_OR_AUTH, payload, use_aes=True)
        buf = bytearray(b"\xFF\x00noise" + frame)
        frames = extract_frames(buf)
        self.assertEqual(len(frames), 1)
        flags, obj, bdata, is_ka = frames[0]
        self.assertFalse(is_ka)
        self.assertIsNone(bdata)
        self.assertEqual(obj, payload)
        self.assertTrue((flags & 0x00100000) == 0x00100000)


class TestEzCar10RelayIntegration(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self) -> None:
        self.relay = EzCar10RelayServer(allowed_users={"owner01": "pass1234"})
        await self.relay.start("127.0.0.1", 0)
        self.port = self.relay.port

    async def asyncTearDown(self) -> None:
        await self.relay.stop()

    async def _read_one(self, reader: asyncio.StreamReader, buf: bytearray):
        while True:
            frames = extract_frames(buf)
            if frames:
                return frames[0]
            chunk = await asyncio.wait_for(reader.read(4096), timeout=2.0)
            self.assertTrue(chunk, "Unexpected EOF")
            buf.extend(chunk)

    async def test_car_user_full_flow_and_offline(self) -> None:
        u_r, u_w = await asyncio.open_connection("127.0.0.1", self.port)
        u_buf = bytearray()
        try:
            # 1) User LogIn (plaintext)
            u_w.write(
                encode_frame(
                    FLAG_SERVER_OR_AUTH,
                    {"CMD": "LogIn", "ID": "owner01", "PASSWORD": "pass1234", "DTYPE": "U"},
                    use_aes=False,
                )
            )
            await u_w.drain()
            _, login_ack, _, _ = await self._read_one(u_r, u_buf)
            self.assertEqual(login_ack["CMD"], "LogIn")
            self.assertEqual(login_ack["RESPONSE"], "OK")
            self.assertEqual(login_ack["USERNAME"], "owner01")

            # 2) User sends RemoteControl while Car is offline -> immediate FAIL
            u_w.write(
                encode_frame(
                    FLAG_REQ,
                    {"CMD": "RemoteControl", "CONTROLNAME": "CAR_DOORLOCK", "CONTROLVALUE": "O"},
                    use_aes=False,
                )
            )
            await u_w.drain()
            _, off_ack, _, _ = await self._read_one(u_r, u_buf)
            self.assertEqual(off_ack["CMD"], "RemoteControl")
            self.assertEqual(off_ack["RESPONSE"], "FAIL")

            # 3) Car LogIn (AES encrypted, matching Car/e/d/b.smali)
            c_r, c_w = await asyncio.open_connection("127.0.0.1", self.port)
            c_buf = bytearray()
            try:
                c_w.write(
                    encode_frame(
                        FLAG_SERVER_OR_AUTH,
                        {"CMD": "LogIn", "ID": "owner01", "PASSWORD": "pass1234", "DTYPE": "C"},
                        use_aes=True,
                    )
                )
                await c_w.drain()
                c_flags, c_login_ack, _, _ = await self._read_one(c_r, c_buf)
                self.assertEqual(c_login_ack["RESPONSE"], "OK")
                self.assertTrue((c_flags & 0x00100000) == 0x00100000)

                # 4) Keep-Alive echo test
                c_w.write(encode_keepalive())
                await c_w.drain()
                _, _, _, is_ka = await self._read_one(c_r, c_buf)
                self.assertTrue(is_ka)

                # 5) User -> Car RemoteControl -> User response
                u_w.write(
                    encode_frame(
                        FLAG_REQ,
                        {"CMD": "RemoteControl", "CONTROLNAME": "CAR_DOORLOCK", "CONTROLVALUE": "O"},
                        use_aes=False,
                    )
                )
                await u_w.drain()
                _, car_rx, _, _ = await self._read_one(c_r, c_buf)
                self.assertEqual(car_rx["CMD"], "RemoteControl")
                self.assertEqual(car_rx["ID"], "owner01")

                c_w.write(
                    encode_frame(
                        FLAG_RESP_OK,
                        {
                            "CMD": "RemoteControl",
                            "ID": "owner01",
                            "RESPONSE": "OK",
                            "ERRORCODE": 0,
                            "CAR_STATUS": {"CAR_DOORLOCK": "O"},
                        },
                        use_aes=True,
                    )
                )
                await c_w.drain()
                u_flags, user_rx, _, _ = await self._read_one(u_r, u_buf)
                self.assertEqual(user_rx["RESPONSE"], "OK")
                self.assertEqual(user_rx["CAR_STATUS"]["CAR_DOORLOCK"], "O")
                self.assertFalse((u_flags & 0x00100000) == 0x00100000)
            finally:
                c_w.close()
                await c_w.wait_closed()
        finally:
            u_w.close()
            await u_w.wait_closed()

    def test_http_multipart_upload_and_fetch(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            srv = start_http_file_server("127.0.0.1", 0, Path(tmpdir))
            try:
                hport = srv.server_address[1]
                sample_jpg = b"\xff\xd8\xff\xe0FAKEJPEGDATA\xff\xd9"
                body = (
                    b"--*****\r\n"
                    b'Content-Disposition: form-data; name="image"; filename="shot.jpg"\r\n'
                    b"Content-Type: image/jpg\r\n\r\n"
                    + sample_jpg
                    + b"\r\n\r\n--*****--\r\n"
                )
                req = urllib.request.Request(
                    f"http://127.0.0.1:{hport}/file/upload/image/owner01",
                    data=body,
                    headers={"Content-Type": "multipart/form-data; boundary=*****"},
                    method="POST",
                )
                with urllib.request.urlopen(req, timeout=2) as resp:
                    self.assertEqual(resp.status, 200)
                    upload_meta = json.loads(resp.read().decode("utf-8"))
                    self.assertIn("rootpath", upload_meta)
                    self.assertTrue(upload_meta["path"].startswith("/owner01/"))

                with urllib.request.urlopen(
                    f"http://127.0.0.1:{hport}/file?path={upload_meta['path']}", timeout=2
                ) as resp:
                    self.assertEqual(resp.status, 200)
                    self.assertEqual(resp.read(), sample_jpg)
            finally:
                srv.shutdown()
                srv.server_close()


if __name__ == "__main__":
    unittest.main()
