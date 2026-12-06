import hashlib, http.client, json, os, sys, tempfile, threading, unittest, uuid
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "server"))
import server

TOKEN = "test-token"


class ServerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.srv = server.make_server(cls.tmp.name, "127.0.0.1", 0, TOKEN, max_mb=1)
        cls.port = cls.srv.server_address[1]
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.tmp.cleanup()

    def req(self, method, path, body=None, raw=None, headers=None, auth=True):
        c = http.client.HTTPConnection("127.0.0.1", self.port)
        h = dict(headers or {})
        if auth:
            h["Authorization"] = "Bearer " + TOKEN
        data = raw
        if body is not None:
            data = json.dumps(body).encode()
            h["Content-Type"] = "application/json"
        c.request(method, path, body=data, headers=h)
        r = c.getresponse()
        payload = r.read()
        return r, payload

    def j(self, *a, **k):
        r, p = self.req(*a, **k)
        return r.status, json.loads(p)

    def test_auth(self):
        self.assertEqual(self.j("GET", "/api/changes", auth=False)[0], 401)
        r, _ = self.req("POST", "/api/login", {"token": TOKEN}, auth=False)
        self.assertEqual(r.status, 200)
        self.assertIn("sp_token=", r.getheader("Set-Cookie"))
        r, c = self.req("GET", "/api/changes", auth=False,
                        headers={"Cookie": "sp_token=" + TOKEN})
        self.assertEqual(r.status, 200)

    def test_text_roundtrip_and_idempotency(self):
        iid = str(uuid.uuid4())
        _, base = self.j("GET", "/api/changes?since=0")
        s, it = self.j("POST", "/api/items", {"id": iid, "kind": "text", "text": "héllo", "created_at": 5})
        self.assertEqual(s, 201)
        s, again = self.j("POST", "/api/items", {"id": iid, "kind": "text", "text": "héllo", "created_at": 5})
        self.assertEqual(s, 200)
        self.assertEqual(it["seq"], again["seq"])
        _, ch = self.j("GET", "/api/changes?since=%d" % base["seq"])
        self.assertEqual([x["id"] for x in ch["items"]], [iid])
        self.assertEqual(ch["items"][0]["text"], "héllo")

    def test_delete_makes_tombstone(self):
        iid = str(uuid.uuid4())
        _, it = self.j("POST", "/api/items", {"id": iid, "kind": "text", "text": "secret"})
        s, _ = self.j("DELETE", "/api/items/" + iid)
        self.assertEqual(s, 200)
        _, ch = self.j("GET", "/api/changes?since=%d" % it["seq"])
        self.assertEqual(len(ch["items"]), 1)
        self.assertTrue(ch["items"][0]["deleted"])
        self.assertIsNone(ch["items"][0]["text"])
        self.assertGreater(ch["items"][0]["seq"], it["seq"])
        self.assertEqual(self.j("DELETE", "/api/items/" + str(uuid.uuid4()))[0], 404)

    def test_edit(self):
        iid = str(uuid.uuid4())
        self.j("POST", "/api/items", {"id": iid, "kind": "text", "text": "one", "created_at": 5})
        _, base = self.j("GET", "/api/changes?since=0")
        st, it = self.j("PUT", "/api/items/" + iid, {"text": "two", "edited_at": 1000})
        self.assertEqual((st, it["text"], it["edited_at"], it["created_at"]), (200, "two", 1000, 5))
        _, ch = self.j("GET", "/api/changes?since=%d" % base["seq"])      # an edit shows up as a change
        self.assertEqual([i["text"] for i in ch["items"] if i["id"] == iid], ["two"])
        st, it = self.j("PUT", "/api/items/" + iid, {"text": "stale", "edited_at": 500})   # older edit is ignored
        self.assertEqual((st, it["text"]), (200, "two"))
        self.assertEqual(self.j("PUT", "/api/items/" + iid, {"text": "  "})[0], 400)
        self.assertEqual(self.j("PUT", "/api/items/" + iid, {"name": "x"})[0], 400)
        self.assertEqual(self.j("PUT", "/api/items/" + str(uuid.uuid4()), {"text": "x"})[0], 404)
        self.j("DELETE", "/api/items/" + iid)
        self.assertEqual(self.j("PUT", "/api/items/" + iid, {"text": "x"})[0], 404)

    def test_edit_file_name_and_note(self):
        data = b"hello"
        sha = hashlib.sha256(data).hexdigest()
        self.req("PUT", "/api/blobs/" + sha, raw=data)
        iid = str(uuid.uuid4())
        self.j("POST", "/api/items", {"id": iid, "kind": "file", "name": "a.txt", "mime": "text/plain",
                                      "size": 5, "sha256": sha, "text": "note"})
        st, it = self.j("PUT", "/api/items/" + iid, {"name": "b.txt", "text": "", "edited_at": 7})
        self.assertEqual((st, it["name"], it["text"], it["sha256"]), (200, "b.txt", None, sha))
        self.assertEqual(self.req("GET", "/api/blobs/" + sha)[1], data)

    def test_blob_flow(self):
        data = os.urandom(5000)
        sha = hashlib.sha256(data).hexdigest()
        iid = str(uuid.uuid4())
        item = {"id": iid, "kind": "file", "sha256": sha, "name": "../a b.bin",
                "mime": "application/octet-stream", "size": len(data)}
        self.assertEqual(self.j("POST", "/api/items", item)[0], 409)
        self.assertEqual(self.j("PUT", "/api/blobs/" + "0" * 64, raw=data)[0], 400)
        s, r = self.j("PUT", "/api/blobs/" + sha, raw=data)
        self.assertEqual(s, 201)
        s, it = self.j("POST", "/api/items", item)
        self.assertEqual(s, 201)
        self.assertEqual(it["name"], "a b.bin")
        r, body = self.req("GET", "/api/blobs/" + sha)
        self.assertEqual(body, data)
        r, body = self.req("GET", "/api/blobs/" + sha, headers={"Range": "bytes=10-19"})
        self.assertEqual((r.status, body), (206, data[10:20]))
        r, body = self.req("GET", "/api/blobs/" + sha, headers={"Range": "bytes=-5"})
        self.assertEqual(body, data[-5:])
        self.j("DELETE", "/api/items/" + iid)
        self.assertEqual(self.req("GET", "/api/blobs/" + sha)[0].status, 404)

    def test_svg_served_inline_but_sandboxed(self):
        data = b'<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>'
        sha = hashlib.sha256(data).hexdigest()
        self.j("PUT", "/api/blobs/" + sha, raw=data)
        item = {"id": str(uuid.uuid4()), "kind": "file", "name": "a.svg", "mime": "image/svg+xml",
                "size": len(data), "sha256": sha, "created_at": 1}
        self.assertEqual(self.j("POST", "/api/items", item)[0], 201)
        r, body = self.req("GET", "/api/blobs/" + sha)
        self.assertEqual(body, data)
        self.assertTrue(r.getheader("Content-Disposition").startswith("inline"))
        self.assertIn("sandbox", r.getheader("Content-Security-Policy"))

    def test_post_blob_and_size_limit(self):
        data = b"hello"
        s, r = self.j("POST", "/api/blobs", raw=data)
        self.assertEqual(r["sha256"], hashlib.sha256(data).hexdigest())
        s, _ = self.j("POST", "/api/blobs", raw=b"x" * (1024 * 1024 + 1))
        self.assertEqual(s, 413)

    def test_validation(self):
        self.assertEqual(self.j("POST", "/api/items", {"id": "x", "kind": "text", "text": "a"})[0], 400)
        self.assertEqual(self.j("POST", "/api/items", {"id": str(uuid.uuid4()), "kind": "text", "text": ""})[0], 400)

    def test_static_and_traversal(self):
        r, _ = self.req("GET", "/", auth=False)
        self.assertEqual(r.status, 200)
        r, _ = self.req("GET", "/../server/server.py", auth=False)
        self.assertEqual(r.status, 404)
        r, _ = self.req("GET", "/%2e%2e/server/server.py", auth=False)
        self.assertEqual(r.status, 404)


if __name__ == "__main__":
    unittest.main()
