import hashlib, http.client, json, os, sqlite3, sys, tempfile, threading, unittest, uuid
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "server"))
import server
import snapshot

TOKEN = "test-token"


class SnapshotTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.data = os.path.join(self.tmp.name, "data")
        self.export = os.path.join(self.tmp.name, "export")
        os.makedirs(self.data)
        self.srv = server.make_server(self.data, "127.0.0.1", 0, TOKEN, max_mb=1)
        self.port = self.srv.server_address[1]
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        with open(os.path.join(self.data, "token"), "w") as f:
            f.write(TOKEN + "\n")

    def tearDown(self):
        self.srv.shutdown()
        self.tmp.cleanup()

    def j(self, method, path, body=None, raw=None):
        c = http.client.HTTPConnection("127.0.0.1", self.port)
        h = {"Authorization": "Bearer " + TOKEN}
        if body is not None:
            raw = json.dumps(body).encode()
            h["Content-Type"] = "application/json"
        c.request(method, path, body=raw, headers=h)
        r = c.getresponse()
        return r.status, json.loads(r.read() or b"null")

    def add_file(self, data):
        sha = hashlib.sha256(data).hexdigest()
        self.j("PUT", "/api/blobs/" + sha, raw=data)
        iid = str(uuid.uuid4())
        self.j("POST", "/api/items", {"id": iid, "kind": "file", "name": "f", "mime": "x/y",
                                      "size": len(data), "sha256": sha})
        return iid, sha

    def blob(self, sha):
        return os.path.join(self.export, "blobs", sha[:2], sha)

    def test_snapshot_and_deletion_mirror(self):
        self.j("POST", "/api/items", {"id": str(uuid.uuid4()), "kind": "text", "text": "hello"})
        keep_id, keep = self.add_file(b"keep me")
        gone_id, gone = self.add_file(b"delete me")
        os.makedirs(self.export)

        items, added, removed = snapshot.snapshot(self.data, self.export)
        self.assertEqual((items, added, removed), (3, 2, 0))
        db = sqlite3.connect(os.path.join(self.export, "items.db"))
        self.assertEqual(db.execute("SELECT COUNT(*) FROM items").fetchone()[0], 3)
        db.close()
        self.assertEqual(open(self.blob(keep), "rb").read(), b"keep me")
        self.assertEqual(open(os.path.join(self.export, "token")).read().strip(), TOKEN)
        self.assertEqual(os.stat(self.blob(keep)).st_nlink, 2)       # hardlink, not a copy

        self.j("DELETE", "/api/items/" + gone_id)                    # the server removes the blob
        items, added, removed = snapshot.snapshot(self.data, self.export)
        self.assertEqual((items, added, removed), (2, 0, 1))
        self.assertFalse(os.path.exists(self.blob(gone)))
        self.assertTrue(os.path.exists(self.blob(keep)))

    def test_rerun_is_stable(self):
        self.add_file(b"x")
        os.makedirs(self.export)
        snapshot.snapshot(self.data, self.export)
        self.assertEqual(snapshot.snapshot(self.data, self.export), (1, 0, 0))
        self.assertFalse(os.path.exists(os.path.join(self.export, "items.db.tmp")))


if __name__ == "__main__":
    unittest.main()
