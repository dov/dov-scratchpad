#!/usr/bin/env python3
"""Dov Scratchpad server: a private "Saved Messages" store with sync.

Standard library only. Stores item metadata in SQLite and file contents on disk
(content-addressed by sha256). Serves the web UI from ../static and a JSON API.

Environment:
  SP_DATA    data directory            (default ./data)
  SP_PORT    listen port               (default 3150)
  SP_HOST    listen address            (default 127.0.0.1)
  SP_TOKEN   access token              (default: contents of $SP_DATA/token,
                                        generated on first start)
  SP_MAX_MB  max size of a file in MB  (default 100)

API (all under /api, auth: "Authorization: Bearer <token>" or the sp_token cookie):
  POST   /api/login            {"token": "..."}  -> sets the cookie
  POST   /api/logout           clears the cookie
  GET    /api/changes?since=N  -> {"items": [...], "seq": M, "more": bool}
  POST   /api/items            add an item (idempotent on its id)
  PUT    /api/items/<id>       edit text and/or name ({"text", "name", "edited_at"}); stamps edited_at
  DELETE /api/items/<id>       delete an item (leaves a tombstone)
  PUT    /api/blobs/<sha256>   upload file contents, verified against the hash
  POST   /api/blobs            upload file contents, returns {"sha256": ...}
  GET    /api/blobs/<sha256>   download (supports Range)
  GET    /api/events           Server-Sent Events: "data: {"seq": N}" on change
"""
import hashlib
import hmac
import json
import os
import re
import secrets
import sqlite3
import sys
import threading
import time
import urllib.parse
import uuid
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

_fails = []  # monotonic times of recent failed logins
_fail_lock = threading.Lock()

HERE = os.path.dirname(os.path.abspath(__file__))
STATIC = os.path.abspath(os.path.join(HERE, "..", "static"))
SHA_RE = re.compile(r"^[0-9a-f]{64}$")
ID_RE = re.compile(r"^[0-9a-fA-F-]{8,64}$")
MAX_TEXT = 1_000_000
CHUNK = 1 << 20


class Store:
    """SQLite metadata + blob files. All writes go through one lock."""

    def __init__(self, data_dir, max_bytes):
        self.dir = data_dir
        self.max_bytes = max_bytes
        os.makedirs(os.path.join(data_dir, "blobs"), exist_ok=True)
        os.makedirs(os.path.join(data_dir, "tmp"), exist_ok=True)
        self.db = sqlite3.connect(os.path.join(data_dir, "items.db"),
                                  check_same_thread=False, isolation_level=None)
        self.db.row_factory = sqlite3.Row
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("""CREATE TABLE IF NOT EXISTS items (
            id TEXT PRIMARY KEY,
            seq INTEGER NOT NULL UNIQUE,
            kind TEXT NOT NULL,
            text TEXT,
            name TEXT,
            mime TEXT,
            size INTEGER,
            sha256 TEXT,
            created_at INTEGER NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0)""")
        cols = [r["name"] for r in self.db.execute("PRAGMA table_info(items)")]
        if "edited_at" not in cols:  # databases created before items could be edited
            self.db.execute("ALTER TABLE items ADD COLUMN edited_at INTEGER")
        self.lock = threading.Lock()
        self.cond = threading.Condition()
        self.listeners = []  # callables(seq), e.g. an MQTT doorbell

    # -- helpers
    def blob_path(self, sha):
        return os.path.join(self.dir, "blobs", sha[:2], sha)

    def has_blob(self, sha):
        return os.path.exists(self.blob_path(sha))

    def max_seq(self):
        r = self.db.execute("SELECT COALESCE(MAX(seq),0) FROM items").fetchone()
        return r[0]

    def _next_seq(self):
        return self.max_seq() + 1

    @staticmethod
    def _row(r):
        d = dict(r)
        d["deleted"] = bool(d["deleted"])
        return d

    def _announce(self, seq):
        with self.cond:
            self.cond.notify_all()
        for fn in self.listeners:
            try:
                fn(seq)
            except Exception as e:  # a broken doorbell must not break the API
                print("listener failed:", e, file=sys.stderr)

    # -- items
    def changes(self, since, limit=500):
        rows = self.db.execute(
            "SELECT * FROM items WHERE seq > ? ORDER BY seq LIMIT ?",
            (since, limit + 1)).fetchall()
        more = len(rows) > limit
        rows = rows[:limit]
        items = [self._row(r) for r in rows]
        seq = items[-1]["seq"] if items else since
        return {"items": items, "seq": seq if more else max(seq, self.max_seq()), "more": more}

    def add(self, it):
        """Adds an item; returns (item, created). Idempotent on id."""
        with self.lock:
            r = self.db.execute("SELECT * FROM items WHERE id=?", (it["id"],)).fetchone()
            if r:
                return self._row(r), False
            seq = self._next_seq()
            self.db.execute(
                "INSERT INTO items(id,seq,kind,text,name,mime,size,sha256,created_at)"
                " VALUES(?,?,?,?,?,?,?,?,?)",
                (it["id"], seq, it["kind"], it.get("text"), it.get("name"),
                 it.get("mime"), it.get("size"), it.get("sha256"), it["created_at"]))
            r = self.db.execute("SELECT * FROM items WHERE id=?", (it["id"],)).fetchone()
        self._announce(seq)
        return self._row(r), True

    def edit(self, item_id, changes, edited_at):
        """Changes an item's text and/or name and stamps it. Returns the item, None if unknown or deleted.
        An edit older than the one already applied is ignored (last edit wins, even when it arrives late)."""
        with self.lock:
            r = self.db.execute("SELECT * FROM items WHERE id=?", (item_id,)).fetchone()
            if not r or r["deleted"]:
                return None
            if r["edited_at"] is not None and r["edited_at"] > edited_at:
                return self._row(r)
            seq = self._next_seq()
            sets, args = ["seq=?", "edited_at=?"], [seq, edited_at]
            for k in ("text", "name"):
                if k in changes:
                    sets.append(k + "=?")
                    args.append(changes[k])
            self.db.execute("UPDATE items SET " + ",".join(sets) + " WHERE id=?", args + [item_id])
            r = self.db.execute("SELECT * FROM items WHERE id=?", (item_id,)).fetchone()
        self._announce(seq)
        return self._row(r)

    def delete(self, item_id):
        """Turns an item into a tombstone; returns False if unknown."""
        with self.lock:
            r = self.db.execute("SELECT * FROM items WHERE id=?", (item_id,)).fetchone()
            if not r:
                return False
            if r["deleted"]:
                return True
            seq = self._next_seq()
            self.db.execute(
                "UPDATE items SET deleted=1, seq=?, text=NULL, name=NULL, mime=NULL,"
                " size=NULL, sha256=NULL WHERE id=?", (seq, item_id))
            sha = r["sha256"]
            if sha:
                left = self.db.execute(
                    "SELECT 1 FROM items WHERE sha256=? AND deleted=0", (sha,)).fetchone()
                if not left:
                    try:
                        os.remove(self.blob_path(sha))
                    except FileNotFoundError:
                        pass
        self._announce(seq)
        return True

    def blob_meta(self, sha):
        """Name and mime of a live item that uses this blob."""
        r = self.db.execute(
            "SELECT name, mime, size FROM items WHERE sha256=? AND deleted=0 LIMIT 1",
            (sha,)).fetchone()
        return dict(r) if r else None

    # -- blobs
    def store_blob(self, stream, length, expect=None):
        """Streams `length` bytes to disk; returns the sha256. Raises ValueError."""
        tmp = os.path.join(self.dir, "tmp", uuid.uuid4().hex)
        h = hashlib.sha256()
        try:
            with open(tmp, "wb") as f:
                left = length
                while left > 0:
                    b = stream.read(min(CHUNK, left))
                    if not b:
                        raise ValueError("short body")
                    h.update(b)
                    f.write(b)
                    left -= len(b)
            sha = h.hexdigest()
            if expect and sha != expect:
                raise ValueError("sha256 mismatch")
            dest = self.blob_path(sha)
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            os.replace(tmp, dest)
            return sha
        finally:
            if os.path.exists(tmp):
                os.remove(tmp)


def validate_item(d):
    """Returns a clean item dict or raises ValueError."""
    if not isinstance(d, dict):
        raise ValueError("body must be an object")
    iid = d.get("id")
    if not isinstance(iid, str) or not ID_RE.match(iid):
        raise ValueError("bad id")
    kind = d.get("kind")
    created = d.get("created_at", int(time.time() * 1000))
    if not isinstance(created, int) or created < 0:
        raise ValueError("bad created_at")
    it = {"id": iid.lower(), "kind": kind, "created_at": created}
    if kind == "text":
        t = d.get("text")
        if not isinstance(t, str) or not t or len(t) > MAX_TEXT:
            raise ValueError("bad text")
        it["text"] = t
    elif kind == "file":
        sha = d.get("sha256")
        if not isinstance(sha, str) or not SHA_RE.match(sha):
            raise ValueError("bad sha256")
        name = d.get("name") or "file"
        mime = d.get("mime") or "application/octet-stream"
        size = d.get("size")
        if not isinstance(name, str) or not isinstance(mime, str) or not isinstance(size, int) or size < 0:
            raise ValueError("bad file metadata")
        it.update(sha256=sha, name=os.path.basename(name)[:255], mime=mime[:100], size=size)
        t = d.get("text")  # optional caption
        if t:
            if not isinstance(t, str) or len(t) > MAX_TEXT:
                raise ValueError("bad text")
            it["text"] = t
    else:
        raise ValueError("kind must be text or file")
    return it


def validate_edit(d, kind):
    """Returns ({"text": ..., "name": ...} subset, edited_at) or raises ValueError. An empty caption clears it."""
    if not isinstance(d, dict):
        raise ValueError("body must be an object")
    edited = d.get("edited_at", int(time.time() * 1000))
    if not isinstance(edited, int) or edited < 0:
        raise ValueError("bad edited_at")
    ch = {}
    if "text" in d:
        t = d["text"]
        if t is None:
            t = ""
        if not isinstance(t, str) or len(t) > MAX_TEXT:
            raise ValueError("bad text")
        if kind == "text" and not t.strip():
            raise ValueError("text cannot be empty")
        ch["text"] = t or None
    if "name" in d:
        if kind != "file":
            raise ValueError("only files have a name")
        n = d["name"]
        if not isinstance(n, str) or not os.path.basename(n):
            raise ValueError("bad name")
        ch["name"] = os.path.basename(n)[:255]
    return ch, edited


def make_handler(store, token):
    token_b = token.encode()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        server_version = "DovScratchpad/1"

        def log_message(self, fmt, *args):
            sys.stderr.write("%s %s\n" % (self.address_string(), fmt % args))

        # -- plumbing
        def send_json(self, obj, status=200, headers=()):
            body = json.dumps(obj, ensure_ascii=False).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            for k, v in headers:
                self.send_header(k, v)
            self.end_headers()
            self.wfile.write(body)

        def err(self, status, msg):
            # Drain the request body so a keep-alive connection stays in sync.
            self._drain()
            self.send_json({"error": msg}, status)

        def _drain(self):
            try:
                n = int(self.headers.get("Content-Length") or 0)
            except ValueError:
                n = 0
            if n > 0 and not getattr(self, "_body_read", False):
                if n > 4 * CHUNK:
                    self.close_connection = True
                else:
                    self.rfile.read(n)
            self._body_read = True

        def authed(self):
            cand = []
            a = self.headers.get("Authorization", "")
            if a.startswith("Bearer "):
                cand.append(a[7:].strip())
            c = self.headers.get("Cookie")
            if c:
                try:
                    m = SimpleCookie(c).get("sp_token")
                    if m:
                        cand.append(urllib.parse.unquote(m.value))
                except Exception:
                    pass
            return any(hmac.compare_digest(x.encode(), token_b) for x in cand)

        def read_json(self, limit=2_000_000):
            n = int(self.headers.get("Content-Length") or 0)
            if n > limit:
                raise ValueError("body too large")
            raw = self.rfile.read(n)
            self._body_read = True
            return json.loads(raw.decode("utf-8") or "null")

        # -- routing
        def do_GET(self):
            self._body_read = False
            u = urllib.parse.urlsplit(self.path)
            p = u.path
            if not p.startswith("/api/"):
                return self.static(p)
            if not self.authed():
                return self.err(401, "unauthorized")
            if p == "/api/changes":
                q = urllib.parse.parse_qs(u.query)
                try:
                    since = int(q.get("since", ["0"])[0])
                    limit = max(1, min(1000, int(q.get("limit", ["500"])[0])))
                except ValueError:
                    return self.err(400, "bad query")
                return self.send_json(store.changes(since, limit))
            if p == "/api/events":
                return self.events()
            m = re.match(r"^/api/blobs/([0-9a-f]{64})$", p)
            if m:
                return self.get_blob(m.group(1))
            self.err(404, "not found")

        def do_POST(self):
            self._body_read = False
            p = urllib.parse.urlsplit(self.path).path
            if p == "/api/login":
                now = time.monotonic()
                with _fail_lock:
                    while _fails and now - _fails[0] > 60:
                        _fails.pop(0)
                    if len(_fails) >= 10:  # global throttle: nginx hides the client IP
                        self._drain()
                        return self.err(429, "too many failed logins, try again in a minute")
                try:
                    d = self.read_json()
                    ok = isinstance(d, dict) and isinstance(d.get("token"), str) and \
                        hmac.compare_digest(d["token"].encode(), token_b)
                except (ValueError, json.JSONDecodeError):
                    ok = False
                if not ok:
                    with _fail_lock:
                        _fails.append(time.monotonic())
                    time.sleep(1)  # slow down guessing
                    return self.err(401, "bad token")
                cookie = ("sp_token=%s; Path=/; HttpOnly; SameSite=Strict; Max-Age=31536000%s"
                          % (urllib.parse.quote(token),
                             "; Secure" if self.headers.get("X-Forwarded-Proto") == "https" else ""))
                return self.send_json({"ok": True}, headers=[("Set-Cookie", cookie)])
            if p == "/api/logout":
                self._drain()
                return self.send_json({"ok": True}, headers=[(
                    "Set-Cookie", "sp_token=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0")])
            if not self.authed():
                return self.err(401, "unauthorized")
            if p == "/api/items":
                try:
                    it = validate_item(self.read_json())
                except (ValueError, json.JSONDecodeError) as e:
                    return self.err(400, str(e))
                if it["kind"] == "file" and not store.has_blob(it["sha256"]):
                    return self.err(409, "blob not uploaded")
                item, created = store.add(it)
                return self.send_json(item, 201 if created else 200)
            if p == "/api/blobs":
                return self.put_blob(None)
            self.err(404, "not found")

        def do_PUT(self):
            self._body_read = False
            p = urllib.parse.urlsplit(self.path).path
            if not self.authed():
                return self.err(401, "unauthorized")
            m = re.match(r"^/api/blobs/([0-9a-f]{64})$", p)
            if m:
                return self.put_blob(m.group(1))
            m = re.match(r"^/api/items/([0-9a-fA-F-]{8,64})$", p)
            if m:
                iid = m.group(1).lower()
                cur = store.db.execute("SELECT kind, deleted FROM items WHERE id=?", (iid,)).fetchone()
                try:
                    body = self.read_json()
                    if not cur or cur["deleted"]:
                        return self.err(404, "no such item")
                    ch, edited = validate_edit(body, cur["kind"])
                except (ValueError, json.JSONDecodeError) as e:
                    return self.err(400, str(e))
                item = store.edit(iid, ch, edited)
                if item is None:
                    return self.err(404, "no such item")
                return self.send_json(item)
            self.err(404, "not found")

        def do_DELETE(self):
            self._body_read = False
            p = urllib.parse.urlsplit(self.path).path
            if not self.authed():
                return self.err(401, "unauthorized")
            m = re.match(r"^/api/items/([0-9a-fA-F-]{8,64})$", p)
            if m:
                if store.delete(m.group(1).lower()):
                    return self.send_json({"ok": True})
                return self.err(404, "no such item")
            self.err(404, "not found")

        # -- handlers
        def put_blob(self, expect):
            try:
                n = int(self.headers.get("Content-Length"))
            except (TypeError, ValueError):
                return self.err(411, "Content-Length required")
            if n > store.max_bytes:
                self.close_connection = True
                return self.send_json({"error": "file too large"}, 413)
            try:
                sha = store.store_blob(self.rfile, n, expect)
            except ValueError as e:
                self.close_connection = True
                return self.send_json({"error": str(e)}, 400)
            self._body_read = True
            self.send_json({"sha256": sha, "size": n}, 201)

        def get_blob(self, sha):
            path = store.blob_path(sha)
            try:
                size = os.path.getsize(path)
            except OSError:
                return self.err(404, "no such blob")
            meta = store.blob_meta(sha) or {}
            mime = meta.get("mime") or "application/octet-stream"
            name = meta.get("name") or sha
            start, end, status = 0, size - 1, 200
            rng = self.headers.get("Range")
            if rng:
                m = re.match(r"^bytes=(\d*)-(\d*)$", rng.strip())
                if m and (m.group(1) or m.group(2)):
                    if m.group(1):
                        start = int(m.group(1))
                        if m.group(2):
                            end = min(end, int(m.group(2)))
                    else:  # suffix range
                        start = max(0, size - int(m.group(2)))
                    if start > end or start >= size:
                        self.send_response(416)
                        self.send_header("Content-Range", "bytes */%d" % size)
                        self.send_header("Content-Length", "0")
                        self.end_headers()
                        return
                    status = 206
            safe_mime = mime if re.match(r"^[\w.+-]+/[\w.+-]+$", mime) else "application/octet-stream"
            inline = safe_mime.split("/")[0] in ("image", "video", "audio") or safe_mime == "application/pdf"
            is_svg = safe_mime == "image/svg+xml"
            disp = "inline" if inline else "attachment"
            self.send_response(status)
            self.send_header("Content-Type", safe_mime)
            self.send_header("Content-Length", str(end - start + 1))
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("X-Content-Type-Options", "nosniff")
            if is_svg:   # shown as an <img> (no scripts run there); opened directly it is sandboxed and inert
                self.send_header("Content-Security-Policy", "sandbox; default-src 'none'; style-src 'unsafe-inline'")
            self.send_header("Cache-Control", "private, max-age=31536000, immutable")
            self.send_header("Content-Disposition", "%s; filename*=UTF-8''%s"
                             % (disp, urllib.parse.quote(name)))
            if status == 206:
                self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, size))
            self.end_headers()
            try:
                with open(path, "rb") as f:
                    f.seek(start)
                    left = end - start + 1
                    while left > 0:
                        b = f.read(min(CHUNK, left))
                        if not b:
                            break
                        self.wfile.write(b)
                        left -= len(b)
            except (BrokenPipeError, ConnectionResetError):
                self.close_connection = True

        def events(self):
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Accel-Buffering", "no")  # tell nginx not to buffer
            self.send_header("Connection", "keep-alive")
            self.end_headers()
            last = -1
            try:
                while True:
                    seq = store.max_seq()
                    if seq != last:
                        self.wfile.write(b'data: {"seq": %d}\n\n' % seq)
                        last = seq
                    else:
                        self.wfile.write(b": ping\n\n")
                    self.wfile.flush()
                    with store.cond:
                        store.cond.wait(25)
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass
            self.close_connection = True

        def static(self, p):
            if p == "/":
                p = "/index.html"
            rel = os.path.normpath(urllib.parse.unquote(p)).lstrip("/")
            full = os.path.abspath(os.path.join(STATIC, rel))
            if not full.startswith(STATIC + os.sep) or not os.path.isfile(full):
                return self.err(404, "not found")
            ext = os.path.splitext(full)[1].lower()
            ctype = {".html": "text/html; charset=utf-8", ".js": "text/javascript",
                     ".css": "text/css", ".json": "application/json",
                     ".webmanifest": "application/manifest+json", ".svg": "image/svg+xml",
                     ".png": "image/png", ".ico": "image/x-icon"}.get(ext, "application/octet-stream")
            with open(full, "rb") as f:
                body = f.read()
            self.send_response(200)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-cache")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            self.wfile.write(body)

    return Handler


def load_token(data_dir):
    t = os.environ.get("SP_TOKEN")
    if t:
        return t
    path = os.path.join(data_dir, "token")
    if os.path.exists(path):
        return open(path).read().strip()
    t = secrets.token_urlsafe(32)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(t + "\n")
    print("Generated a new access token in", path, file=sys.stderr)
    return t


def make_server(data_dir, host, port, token, max_mb=100):
    store = Store(data_dir, max_mb * 1024 * 1024)
    srv = ThreadingHTTPServer((host, port), make_handler(store, token))
    srv.daemon_threads = True
    srv.store = store
    return srv


def main():
    data_dir = os.path.abspath(os.environ.get("SP_DATA", "data"))
    os.makedirs(data_dir, exist_ok=True)
    os.chmod(data_dir, 0o700)
    srv = make_server(data_dir, os.environ.get("SP_HOST", "127.0.0.1"),
                      int(os.environ.get("SP_PORT", "3150")), load_token(data_dir),
                      int(os.environ.get("SP_MAX_MB", "100")))
    print("Dov Scratchpad listening on %s:%d, data in %s" % (*srv.server_address, data_dir),
          file=sys.stderr)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
