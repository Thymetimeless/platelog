"""PlateLog server: serves the built app and a small JSON API with user accounts, backed by SQLite.

Python standard library only.
  Run:       python3 server.py --port 8795 --db platelog.db --static ../dist
  Add user:  python3 server.py adduser USERNAME        (password is read from stdin)

API (all JSON, session cookie auth, writes need the header X-PlateLog: 1 against CSRF):
  POST /api/login {username, password}   POST /api/logout   GET /api/me
  GET  /api/data -> {entries: [...], kv: {key: value}}
  PUT  /api/data {entries, kv}            merge upload (first login from a device that already has data)
  PUT  /api/kv/<key>                      settings | water | weights | favorites | products
  PUT  /api/entries/<id>   DELETE /api/entries/<id>
  POST /api/ai {contents, generationConfig}   Gemini generateContent, sent with the server's key (see below)
  GET  /api/app/latest   GET /api/app/download   newest Android release for the in-app updater (404 until published)

App releases: android/scripts/publish.ps1 puts two files in the releases folder (--releases, default app-releases
next to this file): latest.json {"version_code", "version_name", "file", "notes"} and the signed APK it names.
The server measures the APK's SHA-256 itself; the phone checks it after download, and Android only installs an
APK signed with the same key as the installed app.

AI: set GEMINI_API_KEY (and optionally GEMINI_MODEL, AI_DAILY_LIMIT) in the environment, for example through
EnvironmentFile= in the systemd unit. The key never reaches a phone or browser.
"""
import argparse
import hashlib
import hmac
import http.server
import json
import os
import re
import secrets
import sqlite3
import sys
import threading
import time
import urllib.error
import urllib.request
from http import cookies
from pathlib import Path

SESSION_SECONDS = 90 * 24 * 3600
COOKIE = 'platelog_session'
COOKIE_PATH = '/platelog/'
KV_KEYS = {'settings', 'water', 'weights', 'favorites', 'products'}
ENTRY_ID = re.compile(r'^[\w-]{1,64}$')
DATE = re.compile(r'^\d{4}-\d{2}-\d{2}$')
MAX_BODY = 5 * 1024 * 1024
PREFIX = '/platelog'  # tailscale serve may or may not strip its mount path; accept both
GEMINI_URL = 'https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent'
DEFAULT_MODEL = 'gemini-3.5-flash-lite'  # ~3 s per meal photo; gemini-4-hydrogen took 20-98 s in tests
APK_NAME = re.compile(r'^[A-Za-z0-9][A-Za-z0-9._-]{0,80}\.apk$')  # also rules out path separators
MAX_APK_BYTES = 50 * 1024 * 1024
_apk_hash: dict = {}


def latest_release(folder: Path) -> dict | None:
    """The published release {version_code, version_name, notes, size, sha256, path}, or None if unusable."""
    try:
        # utf-8-sig: Windows PowerShell writes a byte-order mark in front of "utf8" files.
        meta = json.loads((folder / 'latest.json').read_text(encoding='utf-8-sig'))
        code, name, file = meta['version_code'], meta['version_name'], meta['file']
        if isinstance(code, bool) or not isinstance(code, int) or code < 1:
            return None
        if not isinstance(name, str) or not 1 <= len(name) <= 40 or not isinstance(file, str) or not APK_NAME.match(file):
            return None
        path = folder / file
        st = path.stat()
        if not 0 < st.st_size <= MAX_APK_BYTES:
            return None
        key = (str(path), st.st_size, st.st_mtime_ns)
        if key not in _apk_hash:
            digest = hashlib.sha256()
            with path.open('rb') as f:
                for chunk in iter(lambda: f.read(1 << 20), b''):
                    digest.update(chunk)
            _apk_hash.clear()  # one release at a time is enough
            _apk_hash[key] = digest.hexdigest()
        notes = meta.get('notes', '')
        return {'version_code': code, 'version_name': name, 'notes': notes[:1000] if isinstance(notes, str) else '',
                'size': st.st_size, 'sha256': _apk_hash[key], 'path': path}
    except (OSError, ValueError, KeyError, TypeError):
        return None


def gemini_call(model: str, key: str, body: dict) -> tuple[int, bytes]:
    """Sends one generateContent request; returns Gemini's status and JSON body unchanged. Replaced in tests."""
    req = urllib.request.Request(GEMINI_URL.format(model=model), data=json.dumps(body).encode(), method='POST',
                                 headers={'Content-Type': 'application/json', 'x-goog-api-key': key})
    try:
        with urllib.request.urlopen(req, timeout=180) as res:
            return res.status, res.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()
    except (urllib.error.URLError, TimeoutError) as e:
        return 504, json.dumps({'error': {'message': f'Could not reach Gemini: {e}'}}).encode()


class AiLimiter:
    """Requests per user per day. shortcut: kept in memory, so a restart resets the count; move to SQLite if abused."""

    def __init__(self, per_day: int):
        self.per_day, self.counts, self.lock = per_day, {}, threading.Lock()

    def take(self, uid: int) -> bool:
        key = (uid, time.strftime('%Y-%m-%d'))
        with self.lock:
            self.counts = {k: v for k, v in self.counts.items() if k[1] == key[1]}
            if self.counts.get(key, 0) >= self.per_day:
                return False
            self.counts[key] = self.counts.get(key, 0) + 1
            return True

SCHEMA = """
create table if not exists users (
  id integer primary key, username text not null unique collate nocase, salt blob not null, pw_hash blob not null);
create table if not exists sessions (
  token_hash text primary key, user_id integer not null references users(id) on delete cascade, expires integer not null);
create table if not exists entries (
  user_id integer not null references users(id) on delete cascade, id text not null, date text not null,
  data text not null, primary key (user_id, id));
create table if not exists kv (
  user_id integer not null references users(id) on delete cascade, key text not null, data text not null,
  updated integer not null, primary key (user_id, key));
"""


def hash_password(password: str, salt: bytes) -> bytes:
    return hashlib.scrypt(password.encode(), salt=salt, n=2**14, r=8, p=1, maxmem=64 * 1024 * 1024)


def token_hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


class Store:
    """All database access. One connection guarded by a lock: plenty for a handful of users."""

    def __init__(self, path: str):
        self.lock = threading.Lock()
        self.db = sqlite3.connect(path, check_same_thread=False)
        self.db.execute('pragma foreign_keys = on')
        self.db.execute('pragma journal_mode = wal')
        self.db.executescript(SCHEMA)

    def add_user(self, username: str, password: str) -> None:
        salt = secrets.token_bytes(16)
        with self.lock, self.db:
            self.db.execute('insert into users (username, salt, pw_hash) values (?, ?, ?)',
                            (username, salt, hash_password(password, salt)))

    def set_password(self, username: str, password: str) -> bool:
        salt = secrets.token_bytes(16)
        with self.lock, self.db:
            cur = self.db.execute('update users set salt = ?, pw_hash = ? where username = ?',
                                  (salt, hash_password(password, salt), username))
            self.db.execute('delete from sessions where user_id = (select id from users where username = ?)', (username,))
        return cur.rowcount == 1

    def login(self, username: str, password: str) -> str | None:
        with self.lock:
            row = self.db.execute('select id, salt, pw_hash from users where username = ?', (username,)).fetchone()
        # Hash even for unknown users so response time does not reveal which usernames exist.
        salt = row[1] if row else b'0' * 16
        ok = hmac.compare_digest(hash_password(password, salt), row[2] if row else b'')
        if not (row and ok):
            return None
        token = secrets.token_urlsafe(32)
        with self.lock, self.db:
            self.db.execute('delete from sessions where expires < ?', (int(time.time()),))
            self.db.execute('insert into sessions values (?, ?, ?)', (token_hash(token), row[0], int(time.time()) + SESSION_SECONDS))
        return token

    def user_for(self, token: str) -> tuple[int, str] | None:
        with self.lock:
            return self.db.execute(
                'select users.id, users.username from sessions join users on users.id = sessions.user_id '
                'where token_hash = ? and expires > ?', (token_hash(token), int(time.time()))).fetchone()

    def logout(self, token: str) -> None:
        with self.lock, self.db:
            self.db.execute('delete from sessions where token_hash = ?', (token_hash(token),))

    def get_data(self, uid: int) -> dict:
        with self.lock:
            entries = [json.loads(d) for (d,) in self.db.execute(
                'select data from entries where user_id = ? order by date, rowid', (uid,))]
            kv = {k: json.loads(d) for k, d in self.db.execute('select key, data from kv where user_id = ?', (uid,))}
        return {'entries': entries, 'kv': kv}

    def put_kv(self, uid: int, key: str, value) -> None:
        with self.lock, self.db:
            self.db.execute('insert into kv values (?, ?, ?, ?) on conflict (user_id, key) do update set '
                            'data = excluded.data, updated = excluded.updated', (uid, key, json.dumps(value), int(time.time())))

    def put_entry(self, uid: int, entry: dict) -> None:
        with self.lock, self.db:
            self.db.execute('insert into entries values (?, ?, ?, ?) on conflict (user_id, id) do update set '
                            'date = excluded.date, data = excluded.data', (uid, entry['id'], entry['date'], json.dumps(entry)))

    def delete_entry(self, uid: int, entry_id: str) -> None:
        with self.lock, self.db:
            self.db.execute('delete from entries where user_id = ? and id = ?', (uid, entry_id))


def valid_entry(entry) -> bool:
    return (isinstance(entry, dict) and isinstance(entry.get('id'), str) and ENTRY_ID.match(entry['id']) is not None
            and isinstance(entry.get('date'), str) and DATE.match(entry['date']) is not None
            and isinstance(entry.get('nutrients'), dict))


class ApiError(Exception):
    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status


def make_handler(store: Store, static_dir: Path, ai_key: str = '', ai_model: str = DEFAULT_MODEL,
                 ai_limit: AiLimiter | None = None, releases: Path | None = None):
    ai_limit = ai_limit or AiLimiter(300)
    releases = releases or Path(__file__).resolve().parent / 'app-releases'

    class Handler(http.server.SimpleHTTPRequestHandler):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, directory=str(static_dir), **kwargs)

        def end_headers(self):
            self.send_header('Cache-Control', 'no-cache')
            self.send_header('X-Content-Type-Options', 'nosniff')
            super().end_headers()

        def log_message(self, fmt, *args):  # journald adds timestamps; never log bodies (passwords)
            sys.stderr.write('%s %s\n' % (self.command, self.path.split('?')[0]))

        # ---------- routing ----------
        def route(self):
            path = self.path.split('?')[0]
            if path == PREFIX:
                path = '/'
            elif path.startswith(PREFIX + '/'):
                path = path[len(PREFIX):]
            return path

        def do_GET(self):
            path = self.route()
            if path.startswith('/api/'):
                return self.api('GET', path)
            self.path = path  # static file from dist/; SimpleHTTPRequestHandler blocks path traversal
            return super().do_GET()

        def do_HEAD(self):
            self.path = self.route()
            return super().do_HEAD()

        def do_POST(self):
            self.api('POST', self.route())

        def do_PUT(self):
            self.api('PUT', self.route())

        def do_DELETE(self):
            self.api('DELETE', self.route())

        # ---------- API ----------
        def send_json(self, status: int, body, cookie: str | None = None):
            data = json.dumps(body).encode()
            self.send_response(status)
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(data)))
            if cookie is not None:
                self.send_header('Set-Cookie', cookie)
            self.end_headers()
            self.wfile.write(data)

        def send_file(self, path: Path, size: int):
            self.send_response(200)
            self.send_header('Content-Type', 'application/vnd.android.package-archive')
            self.send_header('Content-Length', str(size))
            self.send_header('Content-Disposition', 'attachment; filename="platelog.apk"')
            self.end_headers()
            with path.open('rb') as f:
                for chunk in iter(lambda: f.read(1 << 16), b''):
                    self.wfile.write(chunk)

        def body(self):
            length = int(self.headers.get('Content-Length') or 0)
            if length > MAX_BODY:
                raise ApiError(413, 'Request too large')
            try:
                return json.loads(self.rfile.read(length) or b'null')
            except json.JSONDecodeError:
                raise ApiError(400, 'Invalid JSON')

        def session_token(self) -> str | None:
            jar = cookies.SimpleCookie(self.headers.get('Cookie') or '')
            return jar[COOKIE].value if COOKIE in jar else None

        def api(self, method: str, path: str):
            try:
                if method != 'GET' and self.headers.get('X-PlateLog') != '1':
                    raise ApiError(403, 'Missing X-PlateLog header')
                if method == 'POST' and path == '/api/login':
                    return self.login()
                token = self.session_token()
                user = store.user_for(token) if token else None
                if not user:
                    raise ApiError(401, 'Not signed in')
                uid, username = user
                if method == 'POST' and path == '/api/logout':
                    store.logout(token)
                    return self.send_json(200, {'ok': True}, f'{COOKIE}=; Path={COOKIE_PATH}; Max-Age=0; HttpOnly; Secure; SameSite=Strict')
                if method == 'GET' and path == '/api/me':
                    return self.send_json(200, {'username': username})
                if method == 'GET' and path == '/api/data':
                    return self.send_json(200, store.get_data(uid))
                if method == 'PUT' and path == '/api/data':
                    data = self.body()
                    if not isinstance(data, dict):
                        raise ApiError(400, 'Expected an object')
                    for e in data.get('entries') or []:
                        if valid_entry(e):
                            store.put_entry(uid, e)
                    for k, v in (data.get('kv') or {}).items():
                        if k in KV_KEYS:
                            store.put_kv(uid, k, v)
                    return self.send_json(200, {'ok': True})
                if method == 'POST' and path == '/api/ai':
                    return self.ai(uid)
                if method == 'GET' and path in ('/api/app/latest', '/api/app/download'):
                    release = latest_release(releases)
                    if release is None:
                        raise ApiError(404, 'No release is published.')
                    if path == '/api/app/latest':
                        return self.send_json(200, {k: v for k, v in release.items() if k != 'path'})
                    return self.send_file(release['path'], release['size'])
                m = re.fullmatch(r'/api/kv/(\w+)', path)
                if m and method == 'PUT':
                    if m[1] not in KV_KEYS:
                        raise ApiError(404, 'Unknown key')
                    store.put_kv(uid, m[1], self.body())
                    return self.send_json(200, {'ok': True})
                m = re.fullmatch(r'/api/entries/([\w-]{1,64})', path)
                if m and method == 'PUT':
                    entry = self.body()
                    if not valid_entry(entry) or entry['id'] != m[1]:
                        raise ApiError(400, 'Invalid entry')
                    store.put_entry(uid, entry)
                    return self.send_json(200, {'ok': True})
                if m and method == 'DELETE':
                    store.delete_entry(uid, m[1])
                    return self.send_json(200, {'ok': True})
                raise ApiError(404, 'Not found')
            except ApiError as e:
                self.send_json(e.status, {'error': str(e)})

        def ai(self, uid: int):
            """Forwards a Gemini generateContent body with the server's key; only contents and generationConfig pass."""
            if not ai_key:
                raise ApiError(503, 'AI is not set up on this server (GEMINI_API_KEY is missing).')
            data = self.body()
            if not isinstance(data, dict) or not isinstance(data.get('contents'), list):
                raise ApiError(400, 'Expected {contents, generationConfig}')
            if not ai_limit.take(uid):
                raise ApiError(429, f'Daily AI limit reached ({ai_limit.per_day} requests). Try again tomorrow.')
            body = {'contents': data['contents']}
            if isinstance(data.get('generationConfig'), dict):
                body['generationConfig'] = data['generationConfig']
            status, raw = gemini_call(ai_model, ai_key, body)
            self.send_response(status)
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def login(self):
            data = self.body()
            username = data.get('username') if isinstance(data, dict) else None
            password = data.get('password') if isinstance(data, dict) else None
            if not isinstance(username, str) or not isinstance(password, str) or len(password) > 200:
                raise ApiError(400, 'Username and password are required')
            token = store.login(username.strip(), password)
            if not token:
                time.sleep(1)  # slows down password guessing
                raise ApiError(401, 'Wrong username or password')
            cookie = f'{COOKIE}={token}; Path={COOKIE_PATH}; Max-Age={SESSION_SECONDS}; HttpOnly; Secure; SameSite=Strict'
            user = store.user_for(token)
            self.send_json(200, {'username': user[1]}, cookie)

    return Handler


def main():
    here = Path(__file__).resolve().parent
    p = argparse.ArgumentParser()
    p.add_argument('command', nargs='?', choices=['serve', 'adduser', 'passwd'], default='serve')
    p.add_argument('username', nargs='?')
    p.add_argument('--port', type=int, default=8795)
    p.add_argument('--db', default=str(here / 'platelog.db'))
    p.add_argument('--static', default=str(here.parent / 'dist'))
    p.add_argument('--releases', default=str(here / 'app-releases'))
    a = p.parse_args()
    store = Store(a.db)
    if a.command in ('adduser', 'passwd'):
        if not a.username:
            p.error('username required')
        password = sys.stdin.readline().rstrip('\r\n')
        if not password:
            p.error('password required on stdin')
        if a.command == 'adduser':
            store.add_user(a.username, password)
        elif not store.set_password(a.username, password):
            p.error('no such user')
        print('ok')
        return
    handler = make_handler(store, Path(a.static), ai_key=os.environ.get('GEMINI_API_KEY', ''),
                           ai_model=os.environ.get('GEMINI_MODEL') or DEFAULT_MODEL,
                           ai_limit=AiLimiter(int(os.environ.get('AI_DAILY_LIMIT') or 300)),
                           releases=Path(a.releases))
    server = http.server.ThreadingHTTPServer(('127.0.0.1', a.port), handler)
    print(f'PlateLog on http://127.0.0.1:{a.port}', file=sys.stderr)
    server.serve_forever()


if __name__ == '__main__':
    main()
