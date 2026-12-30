#!/usr/bin/env python3
"""
Silo IPTV Self-Hosted Cloud Sync Companion
==========================================
Zero-dependency Python 3 server that syncs AES-256-GCM encrypted IPTV vaults
across every Phone, Tablet, and Android TV signed into your Silo Server.

Authentication:
  Validates each request's `Authorization: Bearer <silo_access_token>` directly
  against your Silo Server's `GET /api/v2/account/me` endpoint (cached for 60s
  in memory keyed by SHA-256 of the token). No separate passwords or database
  needed — each verified Silo user gets an isolated encrypted vault file.

Environment Variables:
  SILO_SERVER_URL   Base URL of your Silo Server (e.g. http://silo:8080 or https://silo.example.com)
                    Required unless ALLOW_CLIENT_SERVER_HEADER=true.
  DATA_DIR          Directory for encrypted vault files (default: /data)
  PORT              HTTP listen port (default: 8787)
  HOST              HTTP bind host (default: 0.0.0.0)
  TOKEN_CACHE_TTL   Seconds to cache verified Silo tokens (default: 60)
  MAX_VAULT_BYTES   Max vault payload size in bytes (default: 4194304 = 4 MiB)
"""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hashlib
import json
import os
from pathlib import Path
import ssl
import threading
import time
import urllib.error
import urllib.request

HOST = os.environ.get("HOST", "0.0.0.0")
PORT = int(os.environ.get("PORT", "8787"))
SILO_SERVER_URL = os.environ.get("SILO_SERVER_URL", "").strip().rstrip("/")
DATA_DIR = Path(os.environ.get("DATA_DIR", "/data"))
VAULTS_DIR = DATA_DIR / "vaults"
TOKEN_CACHE_TTL = int(os.environ.get("TOKEN_CACHE_TTL", "60"))
MAX_VAULT_BYTES = int(os.environ.get("MAX_VAULT_BYTES", str(4 * 1024 * 1024)))
APP_KEY = os.environ.get("APP_KEY", "").strip()
INSECURE_SKIP_TLS = os.environ.get("SILO_INSECURE_TLS", "false").lower() in ("1", "true", "yes")

_token_cache_lock = threading.Lock()
# sha256(token) -> (expires_at_monotonic, user_id, username)
_token_cache: dict[str, tuple[float, str, str]] = {}
_vault_locks_guard = threading.Lock()
_vault_locks: dict[str, threading.Lock] = {}


def get_vault_lock(user_hash: str) -> threading.Lock:
    with _vault_locks_guard:
        lock = _vault_locks.get(user_hash)
        if lock is None:
            lock = threading.Lock()
            _vault_locks[user_hash] = lock
        return lock


def verify_silo_token(bearer_token: str) -> tuple[str, str] | None:
    """Verify the Silo Bearer token against SILO_SERVER_URL/api/v2/account/me."""
    if not SILO_SERVER_URL or not bearer_token:
        return None

    token_hash = hashlib.sha256(bearer_token.encode("utf-8")).hexdigest()
    now = time.monotonic()
    with _token_cache_lock:
        cached = _token_cache.get(token_hash)
        if cached and cached[0] > now:
            return cached[1], cached[2]

    url = f"{SILO_SERVER_URL}/api/v2/account/me"
    req = urllib.request.Request(
        url,
        headers={
            "Authorization": f"Bearer {bearer_token}",
            "Accept": "application/json",
            "User-Agent": "silo-iptv-sync/1.0",
        },
        method="GET",
    )
    ctx = ssl._create_unverified_context() if INSECURE_SKIP_TLS else None
    try:
        with urllib.request.urlopen(req, timeout=10, context=ctx) as resp:
            if resp.status != 200:
                return None
            data = json.loads(resp.read().decode("utf-8"))
    except (urllib.error.URLError, TimeoutError, ValueError, OSError):
        return None

    # Silo /api/v2/account/me returns { id, username, ... } (or wrapped in { account: ... })
    account = data.get("account") if isinstance(data.get("account"), dict) else data
    raw_id = account.get("id") or account.get("user_id") or account.get("sub")
    username = str(account.get("username") or account.get("name") or "")
    if raw_id is None or str(raw_id).strip() == "":
        return None
    user_id = str(raw_id).strip()

    with _token_cache_lock:
        # Opportunistic cleanup to keep memory tiny
        if len(_token_cache) > 512:
            expired = [k for k, v in _token_cache.items() if v[0] <= now]
            for k in expired:
                _token_cache.pop(k, None)
        _token_cache[token_hash] = (now + TOKEN_CACHE_TTL, user_id, username)
    return user_id, username


def vault_path_for_user(user_id: str) -> tuple[str, Path]:
    user_hash = hashlib.sha256(f"silo-user:{user_id}".encode("utf-8")).hexdigest()
    return user_hash, VAULTS_DIR / f"{user_hash}.json"


def normalize_route(raw_path: str) -> str:
    path = raw_path.split("?", 1)[0].rstrip("/") or "/"
    for prefix in ("/api/iptv-sync", "/iptv-sync"):
        if path == prefix:
            return "/"
        if path.startswith(prefix + "/"):
            return path[len(prefix):]
    return path


class SiloIptvSyncHandler(BaseHTTPRequestHandler):
    server_version = "SiloIptvSync/1.0"

    def log_message(self, format: str, *args) -> None:  # noqa: A002
        # Never log Authorization headers or vault contents
        ts = time.strftime("%Y-%m-%d %H:%M:%S")
        print(f"[{ts}] {self.address_string()} {format % args}", flush=True)

    def _send_json(self, status: int, payload: dict) -> None:
        raw = json.dumps(payload, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(raw)

    def _authenticate(self) -> tuple[str, str] | None:
        if APP_KEY:
            provided = self.headers.get("X-App-Key", "").strip()
            if provided != APP_KEY:
                self._send_json(403, {"ok": False, "error": "invalid_app_key"})
                return None
        auth = self.headers.get("Authorization", "")
        if not auth.lower().startswith("bearer "):
            self._send_json(401, {"ok": False, "error": "missing_bearer_token"})
            return None
        token = auth[7:].strip()
        verified = verify_silo_token(token)
        if verified is None:
            self._send_json(401, {"ok": False, "error": "invalid_silo_token"})
            return None
        return verified

    def do_GET(self) -> None:
        route = normalize_route(self.path)
        if route in ("/", "/health"):
            self._send_json(
                200,
                {
                    "ok": True,
                    "service": "silo-iptv-sync",
                    "siloConfigured": bool(SILO_SERVER_URL),
                },
            )
            return

        if route != "/vault":
            self._send_json(404, {"ok": False, "error": "not_found"})
            return

        auth = self._authenticate()
        if auth is None:
            return
        user_id, _ = auth
        user_hash, path = vault_path_for_user(user_id)
        with get_vault_lock(user_hash):
            if not path.is_file():
                self._send_json(404, {"ok": False, "error": "vault_not_found"})
                return
            try:
                stored = json.loads(path.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                self._send_json(500, {"ok": False, "error": "vault_read_failed"})
                return
        self._send_json(200, stored)

    def do_PUT(self) -> None:
        route = normalize_route(self.path)
        if route != "/vault":
            self._send_json(404, {"ok": False, "error": "not_found"})
            return

        auth = self._authenticate()
        if auth is None:
            return
        user_id, _ = auth

        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            self._send_json(400, {"ok": False, "error": "invalid_content_length"})
            return
        if length <= 0 or length > MAX_VAULT_BYTES:
            self._send_json(413, {"ok": False, "error": "payload_too_large"})
            return

        raw_body = self.rfile.read(length)
        try:
            body = json.loads(raw_body.decode("utf-8"))
        except (UnicodeDecodeError, ValueError):
            self._send_json(400, {"ok": False, "error": "invalid_json"})
            return

        envelope = body.get("envelope")
        if not isinstance(envelope, str) or not envelope.strip():
            self._send_json(400, {"ok": False, "error": "missing_encrypted_envelope"})
            return

        now_ms = int(time.time() * 1000)
        client_updated_ms = body.get("updatedAtMs")
        updated_at_ms = int(client_updated_ms) if isinstance(client_updated_ms, (int, float)) and client_updated_ms > 0 else now_ms

        user_hash, path = vault_path_for_user(user_id)
        with get_vault_lock(user_hash):
            VAULTS_DIR.mkdir(parents=True, exist_ok=True)
            prev_rev = 0
            if path.is_file():
                try:
                    prev_rev = int(json.loads(path.read_text(encoding="utf-8")).get("revision", 0))
                except (OSError, ValueError):
                    prev_rev = 0
            record = {
                "ok": True,
                "revision": prev_rev + 1,
                "updatedAtMs": max(updated_at_ms, now_ms),
                "envelope": envelope,
            }
            tmp_path = path.with_suffix(".tmp")
            tmp_path.write_text(json.dumps(record, separators=(",", ":")), encoding="utf-8")
            os.chmod(tmp_path, 0o600)
            os.replace(tmp_path, path)

        self._send_json(
            200,
            {
                "ok": True,
                "revision": record["revision"],
                "updatedAtMs": record["updatedAtMs"],
            },
        )

    def do_DELETE(self) -> None:
        route = normalize_route(self.path)
        if route != "/vault":
            self._send_json(404, {"ok": False, "error": "not_found"})
            return

        auth = self._authenticate()
        if auth is None:
            return
        user_id, _ = auth
        user_hash, path = vault_path_for_user(user_id)
        with get_vault_lock(user_hash):
            if path.is_file():
                path.unlink(missing_ok=True)
        self._send_json(200, {"ok": True})


def main() -> None:
    VAULTS_DIR.mkdir(parents=True, exist_ok=True)
    if not SILO_SERVER_URL:
        print("WARNING: SILO_SERVER_URL is not set! All authenticated requests will return 401.", flush=True)
    server = ThreadingHTTPServer((HOST, PORT), SiloIptvSyncHandler)
    print(f"Silo IPTV Sync listening on http://{HOST}:{PORT} (verifying against {SILO_SERVER_URL or 'UNSET'})", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
