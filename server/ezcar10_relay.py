#!/usr/bin/env python3
"""Standalone EzCar10 compatible relay server for original Smart T free Car/User APKs.

Replaces EasyCar's legacy relay (222.122.43.87:19101 and optional HTTP photo server)
for personal independent operation on a VPS or home server.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import logging
import os
import posixpath
import threading
import time
import urllib.parse
from dataclasses import dataclass, field
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Dict, List, Optional

from ezcar10_crypto import (
    FLAG_AES,
    FLAG_RESP_FAIL,
    FLAG_RESP_OK,
    FLAG_SERVER_OR_AUTH,
    encode_frame,
    encode_keepalive,
    extract_frames,
)

LOGGER = logging.getLogger("ezcar10_relay")

USER_TO_CAR_CMDS = {
    "ReqCarStatus",
    "ReqCarTabStatus",
    "RemoteControl",
    "ChangeOption",
    "ChangeSetting",
    "ReqCaptureImage",
}

CAR_ASYNC_EVENTS = {
    "UpdateCarStatus",
    "NotiEvent",
}

CAR_COMMAND_REPLIES = {
    "ReqCarStatus",
    "ReqCarTabStatus",
    "RemoteControl",
    "ChangeOption",
    "ChangeSetting",
    "ReqCaptureImage",
}


@dataclass
class ClientConn:
    """Represents a single connected TCP client (Car or User)."""

    writer: asyncio.StreamWriter
    peer: str
    user_id: Optional[str] = None
    dtype: Optional[str] = None  # "C" or "U"
    use_aes: bool = False
    last_seen: float = field(default_factory=time.monotonic)


class EzCar10RelayServer:
    """Asyncio TCP server routing EzCar10 JSON/Binary packets between Car and User."""

    def __init__(
        self,
        allowed_users: Optional[Dict[str, str]] = None,
        allow_any: bool = False,
        idle_timeout: float = 90.0,
    ) -> None:
        self.allowed_users: Dict[str, str] = allowed_users or {}
        self.allow_any = allow_any
        self.idle_timeout = idle_timeout
        self.car_by_id: Dict[str, ClientConn] = {}
        self.users_by_id: Dict[str, List[ClientConn]] = {}
        self.last_status_by_id: Dict[str, Dict[str, Any]] = {}
        self._server: Optional[asyncio.AbstractServer] = None
        self.port: int = 0

    async def start(self, host: str = "0.0.0.0", port: int = 19101) -> None:
        self._server = await asyncio.start_server(self._handle_client, host, port)
        sockets = self._server.sockets
        if sockets:
            self.port = sockets[0].getsockname()[1]
        LOGGER.info("EzCar10 TCP relay listening on %s:%d", host, self.port)

    async def stop(self) -> None:
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()
            self._server = None

    async def serve_forever(self) -> None:
        if self._server is None:
            raise RuntimeError("Server not started")
        async with self._server:
            await self._server.serve_forever()

    async def _send_raw(self, conn: ClientConn, data: bytes) -> bool:
        try:
            conn.writer.write(data)
            await conn.writer.drain()
            return True
        except Exception:
            return False

    async def _send_json(
        self,
        conn: ClientConn,
        flags: int,
        obj: Dict[str, Any],
        binary_data: Optional[bytes] = None,
    ) -> bool:
        frame = encode_frame(
            flags=flags,
            json_obj=obj,
            binary_data=binary_data,
            use_aes=conn.use_aes,
        )
        return await self._send_raw(conn, frame)

    def _authenticate(self, user_id: str, password: str) -> bool:
        if self.allow_any:
            return bool(user_id)
        expected = self.allowed_users.get(user_id)
        return expected is not None and expected == password

    def _unregister(self, conn: ClientConn) -> None:
        uid = conn.user_id
        if not uid:
            return
        if conn.dtype == "C":
            if self.car_by_id.get(uid) is conn:
                del self.car_by_id[uid]
                LOGGER.info("Car disconnected: id=%s peer=%s", uid, conn.peer)
        elif conn.dtype == "U":
            ulist = self.users_by_id.get(uid)
            if ulist and conn in ulist:
                ulist.remove(conn)
                if not ulist:
                    del self.users_by_id[uid]
                LOGGER.info("User disconnected: id=%s peer=%s", uid, conn.peer)

    async def _close_writer(self, writer: asyncio.StreamWriter) -> None:
        try:
            writer.close()
            await writer.wait_closed()
        except Exception:
            pass

    async def _handle_client(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter
    ) -> None:
        peer = str(writer.get_extra_info("peername"))
        conn = ClientConn(writer=writer, peer=peer)
        buf = bytearray()
        LOGGER.info("TCP connected: peer=%s", peer)

        try:
            while True:
                try:
                    chunk = await asyncio.wait_for(reader.read(8192), timeout=self.idle_timeout)
                except asyncio.TimeoutError:
                    LOGGER.info("Idle timeout (%ss): peer=%s id=%s", self.idle_timeout, peer, conn.user_id)
                    break

                if not chunk:
                    break

                conn.last_seen = time.monotonic()
                buf.extend(chunk)

                for flags, json_obj, binary_data, is_keepalive in extract_frames(buf):
                    if is_keepalive:
                        # Echo Keep-Alive back so client resets its 70s read-activity timer.
                        await self._send_raw(conn, encode_keepalive())
                        continue
                    if json_obj is None:
                        continue
                    await self._dispatch(conn, flags, json_obj, binary_data)
        except Exception as exc:
            LOGGER.warning("Client error (%s): %s", peer, exc)
        finally:
            self._unregister(conn)
            await self._close_writer(writer)

    async def _dispatch(
        self,
        conn: ClientConn,
        flags: int,
        msg: Dict[str, Any],
        binary_data: Optional[bytes],
    ) -> None:
        cmd = str(msg.get("CMD", "")).strip()
        if not cmd:
            return

        client_used_aes = (flags & FLAG_AES) == FLAG_AES

        if cmd == "LogIn":
            user_id = str(msg.get("ID", "")).strip()
            password = str(msg.get("PASSWORD", ""))
            dtype = str(msg.get("DTYPE", "")).strip().upper()
            conn.use_aes = client_used_aes

            if dtype not in ("C", "U"):
                await self._send_json(
                    conn,
                    FLAG_SERVER_OR_AUTH,
                    {
                        "CMD": "LogIn",
                        "RESPONSE": "FAIL",
                        "ERRORCODE": 2,
                        "REASON": "Invalid DTYPE",
                    },
                )
                return

            if not self._authenticate(user_id, password):
                LOGGER.warning("Auth failed: id=%s dtype=%s peer=%s", user_id, dtype, conn.peer)
                await self._send_json(
                    conn,
                    FLAG_SERVER_OR_AUTH,
                    {
                        "CMD": "LogIn",
                        "RESPONSE": "FAIL",
                        "ERRORCODE": 1,
                        "REASON": "Invalid ID or password",
                    },
                )
                return

            self._unregister(conn)
            conn.user_id = user_id
            conn.dtype = dtype

            if dtype == "C":
                prev = self.car_by_id.get(user_id)
                if prev is not None and prev is not conn:
                    LOGGER.info("Replacing stale Car connection for id=%s", user_id)
                    await self._close_writer(prev.writer)
                self.car_by_id[user_id] = conn
            else:
                self.users_by_id.setdefault(user_id, []).append(conn)

            LOGGER.info(
                "LogIn OK: id=%s dtype=%s aes=%s peer=%s",
                user_id,
                dtype,
                conn.use_aes,
                conn.peer,
            )
            await self._send_json(
                conn,
                FLAG_SERVER_OR_AUTH,
                {
                    "CMD": "LogIn",
                    "RESPONSE": "OK",
                    "USERNAME": user_id,
                    "ERRORCODE": 0,
                    "REASON": "NONE",
                },
            )
            return

        if cmd == "LogOut":
            await self._send_json(
                conn,
                FLAG_SERVER_OR_AUTH,
                {
                    "CMD": "LogOut",
                    "RESPONSE": "OK",
                    "ERRORCODE": 0,
                    "REASON": "NONE",
                },
            )
            self._unregister(conn)
            return

        if cmd == "ReqEventList":
            await self._send_json(
                conn,
                FLAG_RESP_OK,
                {
                    "CMD": "ReqEventList",
                    "RESPONSE": "OK",
                    "TOTAL": 0,
                    "THISCOUNT": 0,
                    "ELIST": [],
                    "ERRORCODE": 0,
                    "REASON": "NONE",
                },
            )
            return

        if cmd == "ReqNoticeList":
            await self._send_json(
                conn,
                FLAG_RESP_OK,
                {
                    "CMD": "ReqNoticeList",
                    "RESPONSE": "OK",
                    "TOTAL": 0,
                    "THISCOUNT": 0,
                    "NLIST": [],
                    "ERRORCODE": 0,
                    "REASON": "NONE",
                },
            )
            return

        if cmd == "ReqFAQList":
            await self._send_json(
                conn,
                FLAG_RESP_OK,
                {
                    "CMD": "ReqFAQList",
                    "RESPONSE": "OK",
                    "TOTAL": 0,
                    "THISCOUNT": 0,
                    "FLIST": [],
                    "ERRORCODE": 0,
                    "REASON": "NONE",
                },
            )
            return

        uid = conn.user_id or str(msg.get("ID", "")).strip()
        if not uid:
            LOGGER.warning("Unauthenticated command ignored: cmd=%s peer=%s", cmd, conn.peer)
            return

        # Route User -> Car
        if conn.dtype == "U" or (cmd in USER_TO_CAR_CMDS and "RESPONSE" not in msg):
            car = self.car_by_id.get(uid)
            if car is None:
                LOGGER.info("Car offline for %s (id=%s)", cmd, uid)
                await self._send_json(
                    conn,
                    FLAG_RESP_FAIL,
                    {
                        "CMD": cmd,
                        "RESPONSE": "FAIL",
                        "ERRORCODE": 99,
                        "REASON": "Car device offline",
                    },
                )
                return

            forward_msg = dict(msg)
            forward_msg.setdefault("ID", uid)
            ok = await self._send_json(car, flags, forward_msg, binary_data=binary_data)
            if not ok:
                self._unregister(car)
                await self._send_json(
                    conn,
                    FLAG_RESP_FAIL,
                    {
                        "CMD": cmd,
                        "RESPONSE": "FAIL",
                        "ERRORCODE": 99,
                        "REASON": "Car connection lost",
                    },
                )
            else:
                LOGGER.debug("Forwarded User->Car: id=%s cmd=%s", uid, cmd)
            return

        # Route Car -> User(s)
        if conn.dtype == "C" or cmd in CAR_ASYNC_EVENTS or (cmd in CAR_COMMAND_REPLIES and "RESPONSE" in msg):
            if cmd == "UpdateCarStatus":
                self.last_status_by_id[uid] = msg
            users = list(self.users_by_id.get(uid, []))
            dead: List[ClientConn] = []
            for uconn in users:
                sent = await self._send_json(uconn, flags, msg, binary_data=binary_data)
                if not sent:
                    dead.append(uconn)
            for uconn in dead:
                self._unregister(uconn)
            LOGGER.debug("Forwarded Car->Users(%d): id=%s cmd=%s", len(users) - len(dead), uid, cmd)
            return

        LOGGER.debug("Unhandled CMD=%s from dtype=%s id=%s", cmd, conn.dtype, uid)


# ---------------------------------------------------------------------------
# Optional HTTP server for /file/upload/image/<subpath> and /file?path=<subpath>
# ---------------------------------------------------------------------------


def _safe_rel_path(raw_path: str) -> Optional[Path]:
    cleaned = posixpath.normpath("/" + raw_path.lstrip("/")).lstrip("/")
    if not cleaned or cleaned.startswith(".."):
        return None
    return Path(cleaned)


def _extract_multipart_image(content_type: str, body: bytes) -> tuple[Optional[str], bytes]:
    """Extract (filename, bytes) from multipart/form-data (Car/e/b/a.smali)."""
    boundary = None
    for part in content_type.split(";"):
        part = part.strip()
        if part.lower().startswith("boundary="):
            boundary = part.split("=", 1)[1].strip('"')
            break
    if not boundary:
        return None, body

    marker = ("--" + boundary).encode("ascii", errors="ignore")
    chunks = body.split(marker)
    for chunk in chunks:
        if b"Content-Disposition:" not in chunk:
            continue
        sep = b"\r\n\r\n"
        idx = chunk.find(sep)
        if idx == -1:
            continue
        headers_raw = chunk[:idx].decode("utf-8", errors="ignore")
        filename: Optional[str] = None
        for token in headers_raw.split(";"):
            token = token.strip()
            if token.lower().startswith("filename="):
                filename = Path(token.split("=", 1)[1].strip('"')).name
                break
        payload = chunk[idx + len(sep) :]
        # Trim trailing CRLF added before next boundary in a.smali (lines 208-214)
        while payload.endswith(b"\r\n"):
            payload = payload[:-2]
        return filename, payload
    return None, body


def start_http_file_server(host: str, port: int, data_dir: Path) -> ThreadingHTTPServer:
    data_dir.mkdir(parents=True, exist_ok=True)

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:
            LOGGER.info("HTTP %s", format % args)

        def do_POST(self) -> None:
            prefix = "/file/upload/image/"
            if not self.path.startswith(prefix):
                self.send_error(HTTPStatus.NOT_FOUND)
                return
            rel_dir = _safe_rel_path(self.path[len(prefix) :])
            if rel_dir is None:
                self.send_error(HTTPStatus.BAD_REQUEST)
                return

            length = int(self.headers.get("Content-Length", "0"))
            raw_body = self.rfile.read(length)
            ctype = self.headers.get("Content-Type", "")
            filename, img_bytes = _extract_multipart_image(ctype, raw_body)

            if filename:
                safe_name = f"{int(time.time())}_{Path(filename).name}"
                rel_file = rel_dir / safe_name
            else:
                rel_file = rel_dir

            dest = (data_dir / rel_file).resolve()
            if data_dir.resolve() not in dest.parents and dest != data_dir.resolve():
                self.send_error(HTTPStatus.FORBIDDEN)
                return
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(img_bytes)

            resp_obj = {
                "rootpath": str(data_dir.resolve()),
                "path": "/" + rel_file.as_posix(),
            }
            resp_bytes = json.dumps(resp_obj, separators=(",", ":")).encode("utf-8")
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(resp_bytes)))
            self.end_headers()
            self.wfile.write(resp_bytes)

        def do_GET(self) -> None:
            parsed = urllib.parse.urlparse(self.path)
            if parsed.path != "/file":
                self.send_error(HTTPStatus.NOT_FOUND)
                return
            qs = urllib.parse.parse_qs(parsed.query)
            raw_path = (qs.get("path") or [""])[0]
            rel = _safe_rel_path(raw_path)
            if rel is None:
                self.send_error(HTTPStatus.BAD_REQUEST)
                return
            target = (data_dir / rel).resolve()
            if not target.is_file() or (
                data_dir.resolve() not in target.parents and target != data_dir.resolve()
            ):
                self.send_error(HTTPStatus.NOT_FOUND)
                return

            data = target.read_bytes()
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "image/jpeg")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

    server = ThreadingHTTPServer((host, port), Handler)
    t = threading.Thread(target=server.serve_forever, daemon=True)
    t.start()
    LOGGER.info("HTTP photo relay listening on %s:%d (dir=%s)", host, server.server_address[1], data_dir)
    return server


def _load_users(user_args: List[str], users_file: Optional[str]) -> Dict[str, str]:
    users: Dict[str, str] = {}
    env_users = os.environ.get("EZCAR_USERS", "").strip()
    if env_users:
        for entry in env_users.split(","):
            if ":" in entry:
                u, p = entry.split(":", 1)
                users[u.strip()] = p
    if users_file:
        path = Path(users_file)
        if path.is_file():
            loaded = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(loaded, dict):
                users.update({str(k): str(v) for k, v in loaded.items()})
    for entry in user_args:
        if ":" not in entry:
            raise ValueError(f"Invalid --user '{entry}', expected ID:PASSWORD")
        u, p = entry.split(":", 1)
        users[u.strip()] = p
    return users


async def _amain(args: argparse.Namespace) -> None:
    users = _load_users(args.user, args.users_file)
    allow_any = args.allow_any or (os.environ.get("EZCAR_ALLOW_ANY", "") == "1")
    if not users and not allow_any:
        raise SystemExit(
            "No users configured. Pass --user ID:PASSWORD, --users-file path.json, "
            "or --allow-any for testing."
        )

    http_srv = None
    if args.http_port > 0:
        http_srv = start_http_file_server(args.host, args.http_port, Path(args.data_dir))

    relay = EzCar10RelayServer(
        allowed_users=users,
        allow_any=allow_any,
        idle_timeout=args.idle_timeout,
    )
    await relay.start(args.host, args.port)
    try:
        await relay.serve_forever()
    finally:
        await relay.stop()
        if http_srv is not None:
            http_srv.shutdown()


def main() -> None:
    parser = argparse.ArgumentParser(description="EzCar10 compatible relay server")
    parser.add_argument("--host", default=os.environ.get("EZCAR_HOST", "0.0.0.0"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("EZCAR_PORT", "19101")))
    parser.add_argument(
        "--http-port",
        type=int,
        default=int(os.environ.get("EZCAR_HTTP_PORT", "0")),
        help="Optional HTTP port for camera image upload/fetch (e.g., 80 or 8080; 0 disables)",
    )
    parser.add_argument("--data-dir", default=os.environ.get("EZCAR_DATA_DIR", "./data/images"))
    parser.add_argument("--user", action="append", default=[], help="Allowed ID:PASSWORD pair")
    parser.add_argument("--users-file", default=os.environ.get("EZCAR_USERS_FILE"))
    parser.add_argument("--allow-any", action="store_true", help="Allow any non-empty ID without checking password")
    parser.add_argument("--idle-timeout", type=float, default=90.0)
    parser.add_argument("--log-level", default=os.environ.get("EZCAR_LOG_LEVEL", "INFO"))
    args = parser.parse_args()

    logging.basicConfig(
        level=getattr(logging, args.log_level.upper(), logging.INFO),
        format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
    )
    try:
        asyncio.run(_amain(args))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
