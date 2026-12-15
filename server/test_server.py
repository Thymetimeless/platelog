"""Run: python server/test_server.py  (as a script, so `import server` finds server.py, not the folder)."""
import http.server
import json
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path

import sys
sys.path.insert(0, str(Path(__file__).parent))
import server  # noqa: E402


class ApiTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        static = Path(cls.tmp.name) / 'dist'
        static.mkdir()
        (static / 'index.html').write_text('<title>PlateLog</title>')
        cls.store = server.Store(str(Path(cls.tmp.name) / 'test.db'))
        cls.store.add_user('Alice', 'pw-alice')
        cls.store.add_user('bob', 'pw-bob')
        cls.store.add_user('carol', 'pw-carol')
        cls.gemini_calls = []
        server.gemini_call = lambda model, key, body: (cls.gemini_calls.append((model, key, body)) or
                                                       (200, b'{"candidates": []}'))
        cls.releases = Path(cls.tmp.name) / 'app-releases'
        cls.releases.mkdir()
        handler = server.make_handler(cls.store, static, ai_key='test-key', ai_model='test-model', ai_limit=server.AiLimiter(2),
                                      releases=cls.releases)
        cls.httpd = http.server.ThreadingHTTPServer(('127.0.0.1', 0), handler)
        cls.base = f'http://127.0.0.1:{cls.httpd.server_port}/platelog'
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        cls.store.db.close()
        cls.tmp.cleanup()

    def call(self, method, path, body=None, token=None, csrf=True):
        headers = {'Content-Type': 'application/json'}
        if csrf:
            headers['X-PlateLog'] = '1'
        if token:
            headers['Cookie'] = f'{server.COOKIE}={token}'
        req = urllib.request.Request(self.base + path, method=method, headers=headers,
                                     data=None if body is None else json.dumps(body).encode())
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, json.loads(r.read() or b'null'), r.headers.get('Set-Cookie')
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read() or b'null'), None

    def login(self, user, pw):
        status, body, cookie = self.call('POST', '/api/login', {'username': user, 'password': pw})
        self.assertEqual(status, 200, body)
        self.assertIn('HttpOnly', cookie)
        self.assertIn('Secure', cookie)
        return cookie.split(';')[0].split('=', 1)[1]

    def test_static_app_is_served_under_prefix(self):
        with urllib.request.urlopen(self.base + '/') as r:
            self.assertIn(b'PlateLog', r.read())

    def test_login_is_case_insensitive_and_rejects_wrong_password(self):
        self.assertEqual(self.call('POST', '/api/login', {'username': 'alice', 'password': 'nope'})[0], 401)
        token = self.login('alice', 'pw-alice')
        self.assertEqual(self.call('GET', '/api/me', token=token)[1], {'username': 'Alice'})

    def test_requires_session_and_csrf_header(self):
        self.assertEqual(self.call('GET', '/api/data')[0], 401)
        token = self.login('Alice', 'pw-alice')
        self.assertEqual(self.call('PUT', '/api/kv/water', {'2026-12-15': 3}, token=token, csrf=False)[0], 403)

    def test_each_user_sees_only_their_data(self):
        a, b = self.login('Alice', 'pw-alice'), self.login('bob', 'pw-bob')
        entry = {'id': 'e1', 'date': '2026-12-15', 'name': 'Rice', 'nutrients': {'kcal': 260}}
        self.assertEqual(self.call('PUT', '/api/entries/e1', entry, token=a)[0], 200)
        self.assertEqual(self.call('PUT', '/api/kv/water', {'2026-12-15': 3}, token=a)[0], 200)
        self.assertEqual(self.call('GET', '/api/data', token=a)[1], {'entries': [entry], 'kv': {'water': {'2026-12-15': 3}}})
        self.assertEqual(self.call('GET', '/api/data', token=b)[1], {'entries': [], 'kv': {}})
        # Bob deleting Alice's entry id must not touch Alice's data.
        self.call('DELETE', '/api/entries/e1', token=b)
        self.assertEqual(len(self.call('GET', '/api/data', token=a)[1]['entries']), 1)
        self.call('DELETE', '/api/entries/e1', token=a)
        self.assertEqual(self.call('GET', '/api/data', token=a)[1]['entries'], [])

    def test_rejects_bad_input(self):
        a = self.login('Alice', 'pw-alice')
        self.assertEqual(self.call('PUT', '/api/kv/evil', 1, token=a)[0], 404)
        self.assertEqual(self.call('PUT', '/api/entries/x1', {'id': 'other', 'date': '2026-12-15', 'nutrients': {}}, token=a)[0], 400)
        self.assertEqual(self.call('PUT', '/api/entries/x1', {'id': 'x1', 'date': 'today', 'nutrients': {}}, token=a)[0], 400)

    def test_ai_forwards_with_server_key_and_daily_limit(self):
        self.assertEqual(self.call('POST', '/api/ai', {'contents': []})[0], 401)
        token = self.login('bob', 'pw-bob')
        body = {'contents': [{'role': 'user', 'parts': [{'text': 'hi'}]}], 'generationConfig': {'a': 1}, 'evil': 'x'}
        self.assertEqual(self.call('POST', '/api/ai', body, token=token), (200, {'candidates': []}, None))
        model, key, sent = self.gemini_calls[-1]
        self.assertEqual((model, key), ('test-model', 'test-key'))
        self.assertEqual(sent, {'contents': body['contents'], 'generationConfig': {'a': 1}})  # extra fields dropped
        self.assertEqual(self.call('POST', '/api/ai', {'nope': 1}, token=token)[0], 400)
        self.call('POST', '/api/ai', body, token=token)  # 2nd allowed call today
        self.assertEqual(self.call('POST', '/api/ai', body, token=token)[0], 429)

    def test_app_release_needs_session_and_valid_files(self):
        self.assertEqual(self.call('GET', '/api/app/latest')[0], 401)
        token = self.login('bob', 'pw-bob')
        self.assertEqual(self.call('GET', '/api/app/latest', token=token)[0], 404)  # nothing published
        apk = b'PK-fake-apk' * 100
        (self.releases / 'platelog-3.apk').write_bytes(apk)
        meta = {'version_code': 3, 'version_name': '0.3', 'file': 'platelog-3.apk', 'notes': 'Goals'}
        (self.releases / 'latest.json').write_bytes(b'\xef\xbb\xbf' + json.dumps(meta).encode())  # PowerShell's BOM
        status, got, _ = self.call('GET', '/api/app/latest', token=token)
        self.assertEqual(status, 200)
        self.assertEqual(got, {'version_code': 3, 'version_name': '0.3', 'notes': 'Goals', 'size': len(apk),
                               'sha256': __import__('hashlib').sha256(apk).hexdigest()})
        req = urllib.request.Request(self.base + '/api/app/download', headers={'Cookie': f'{server.COOKIE}={token}'})
        with urllib.request.urlopen(req) as r:
            self.assertEqual(r.read(), apk)
        meta['file'] = '../test.db'  # never serve anything outside the folder
        (self.releases / 'latest.json').write_text(json.dumps(meta))
        self.assertEqual(self.call('GET', '/api/app/download', token=token)[0], 404)

    def test_bulk_upload_and_logout(self):
        a = self.login('carol', 'pw-carol')
        data = {'entries': [{'id': 'b1', 'date': '2026-12-14', 'nutrients': {'kcal': 100}}, {'id': 'bad'}],
                'kv': {'weights': [{'date': '2026-12-14', 'kg': 70}], 'evil': 1}}
        self.assertEqual(self.call('PUT', '/api/data', data, token=a)[0], 200)
        got = self.call('GET', '/api/data', token=a)[1]
        self.assertEqual([e['id'] for e in got['entries']], ['b1'])
        self.assertEqual(set(got['kv']), {'weights'})
        self.call('POST', '/api/logout', token=a)
        self.assertEqual(self.call('GET', '/api/me', token=a)[0], 401)


if __name__ == '__main__':
    unittest.main()
