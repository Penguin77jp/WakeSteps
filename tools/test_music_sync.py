"""music_sync.py のテスト。127.0.0.1・一時フォルダー・一時の設定ファイルだけを使う。"""
import hashlib
import json
import os
import socket
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import music_sync  # noqa: E402


def request(port, payload, body=False):
    """1接続＝1要求。応答のJSONと、body=True なら続くバイトを返す。"""
    with socket.create_connection(("127.0.0.1", port), timeout=5) as conn:
        conn.sendall(payload if isinstance(payload, bytes) else json.dumps(payload, ensure_ascii=False).encode("utf-8") + b"\n")
        data = b""
        while b"\n" not in data:
            block = conn.recv(4096)
            if not block:
                break
            data += block
        head, _, rest = data.partition(b"\n")
        reply = json.loads(head.decode("utf-8")) if head else None
        if not body:
            return reply
        while True:
            block = conn.recv(65536)
            if not block:
                break
            rest += block
        return reply, rest


class ServerCase(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = os.path.join(self.temp.name, "WakeSteps")
        self.library = music_sync.Library(self.root)
        self.library.ensure_folders()
        self.config = music_sync.Config(os.path.join(self.temp.name, "config", "music_sync.json"))
        self.server = music_sync.Server(self.library, self.config, "1234", bind="127.0.0.1", tcp_port=0, udp_port=0, name="テストPC")
        self.server.start()
        self.addCleanup(self.server.stop)
        self.port = self.server.tcp_port

    def write(self, relative, data=b"abc"):
        path = os.path.join(self.root, *relative.split("/"))
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as f:
            f.write(data)
        return path

    def pair(self):
        reply = request(self.port, {"cmd": "pair", "code": "1234", "device": "Pixel"})
        self.assertTrue(reply["ok"])
        return reply["token"]


class PairingTest(ServerCase):
    def test_pair_returns_token_and_id(self):
        reply = request(self.port, {"cmd": "pair", "code": "1234", "device": "Pixel"})
        self.assertTrue(reply["ok"])
        self.assertEqual(self.config.id, reply["id"])
        self.assertEqual("テストPC", reply["name"])
        self.assertTrue(self.config.valid(reply["token"]))

    def test_token_is_stored_as_hash_only(self):
        token = self.pair()
        with open(self.config.path, encoding="utf-8") as f:
            text = f.read()
        self.assertNotIn(token, text)
        self.assertIn(hashlib.sha256(token.encode()).hexdigest(), text)

    def test_wrong_code_then_lock(self):
        for _ in range(5):
            self.assertEqual({"ok": False, "error": "code"}, request(self.port, {"cmd": "pair", "code": "0000"}))
        self.assertEqual({"ok": False, "error": "locked"}, request(self.port, {"cmd": "pair", "code": "1234"}))

    def test_non_string_code_is_wrong(self):
        self.assertEqual("code", request(self.port, {"cmd": "pair", "code": 1234})["error"])

    def test_id_is_stable_across_restarts(self):
        again = music_sync.Config(self.config.path)
        self.assertEqual(self.config.id, again.id)


class ListGetTest(ServerCase):
    def test_list_and_get(self):
        data = b"hello music" * 1000
        self.write("静か/子守唄.mp3", data)
        self.write("通常/sub/dir/朝の歌.OGG", b"xyz")
        token = self.pair()
        reply = request(self.port, {"cmd": "list", "token": token})
        self.assertTrue(reply["ok"])
        files = {f["name"]: f for f in reply["files"]}
        self.assertEqual({"子守唄", "朝の歌"}, set(files))
        quiet = files["子守唄"]
        self.assertEqual("quiet", quiet["kind"])
        self.assertEqual("mp3", quiet["ext"])
        self.assertEqual(len(data), quiet["size"])
        self.assertEqual(hashlib.sha256(data).hexdigest(), quiet["sha256"])
        self.assertEqual("normal", files["朝の歌"]["kind"])
        self.assertEqual("ogg", files["朝の歌"]["ext"])
        self.assertNotIn("path", quiet)
        head, body = request(self.port, {"cmd": "get", "token": token, "key": quiet["key"]}, body=True)
        self.assertEqual({"ok": True, "size": len(data)}, head)
        self.assertEqual(data, body)

    def test_bad_token(self):
        self.assertEqual("token", request(self.port, {"cmd": "list", "token": "nope"})["error"])
        self.assertEqual("token", request(self.port, {"cmd": "list"})["error"])
        self.assertEqual("token", request(self.port, {"cmd": "get", "token": 5, "key": "x"})["error"])

    def test_unknown_key_and_path_are_rejected(self):
        self.write("静か/a.mp3")
        self.write("通常/b.mp3")
        token = self.pair()
        for key in ("nope", "../静か/a.mp3", os.path.join(self.root, "静か", "a.mp3"), 5, None):
            self.assertEqual("key", request(self.port, {"cmd": "get", "token": token, "key": key})["error"])

    def test_broken_requests(self):
        self.assertEqual("bad", request(self.port, b"not json\n")["error"])
        self.assertEqual("bad", request(self.port, b"[1,2]\n")["error"])
        self.assertEqual("bad", request(self.port, {"cmd": "boom"})["error"])
        self.assertEqual("bad", request(self.port, {"cmd": 5})["error"])
        self.assertEqual("bad", request(self.port, b"\xff\xfe\n")["error"])
        # 4KB を超える要求は読まずに断る
        self.assertEqual("bad", request(self.port, b"x" * 5000)["error"])
        with socket.create_connection(("127.0.0.1", self.port), timeout=5) as conn:
            conn.sendall(b"x" * 5000)
            conn.shutdown(socket.SHUT_WR)
        self.assertEqual("token", request(self.port, {"cmd": "list"})["error"])

    def test_other_extensions_are_ignored(self):
        self.write("静か/a.txt")
        self.write("静か/b.jpg")
        self.write("静か/c.flac")
        self.write("WakeSteps直下.mp3")
        files = request(self.port, {"cmd": "list", "token": self.pair()})["files"]
        self.assertEqual(["c"], [f["name"] for f in files])

    def test_japanese_file_names(self):
        self.write("通常/日本語のファイル名　全角.m4a")
        files = request(self.port, {"cmd": "list", "token": self.pair()})["files"]
        self.assertEqual("日本語のファイル名　全角", files[0]["name"])

    def test_file_changed_while_sending_cuts_connection(self):
        path = self.write("通常/big.wav", b"a" * (music_sync.CHUNK * 4))
        token = self.pair()
        entry = request(self.port, {"cmd": "list", "token": token})["files"][0]
        with open(path, "ab") as f:
            f.write(b"more")
        # 一覧のあとで変わったファイルは、古い一覧のまま送らず「changed」で断る
        self.library.find = lambda key: dict(entry, path=path, mtime_ns=0)
        self.assertEqual("changed", request(self.port, {"cmd": "get", "token": token, "key": entry["key"]})["error"])


class LimitTest(unittest.TestCase):
    def library(self, **limits):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        library = music_sync.Library(os.path.join(temp.name, "W"), **limits)
        library.ensure_folders()
        return library

    def put(self, library, relative, size):
        path = os.path.join(library.root, *relative.split("/"))
        with open(path, "wb") as f:
            f.write(b"x" * size)

    def test_file_count_total_and_size_limits(self):
        library = self.library(max_file=100, max_files=3, max_total=250)
        self.put(library, "静か/big.mp3", 101)
        for name in "abcd":
            self.put(library, "静か/%s.mp3" % name, 100)
        entries, notes = library.scan()
        self.assertEqual(["a", "b"], [e["name"] for e in entries])  # 3曲目は合計250を超える
        self.assertTrue(any("big.mp3" in n for n in notes))
        self.assertTrue(any("c.mp3" in n and "合計" in n for n in notes))

    def test_count_limit(self):
        library = self.library(max_files=2)
        for name in "abc":
            self.put(library, "通常/%s.mp3" % name, 10)
        entries, notes = library.scan()
        self.assertEqual(2, len(entries))
        self.assertTrue(any("上限" in n for n in notes))

    def test_defaults_match_the_phone(self):
        self.assertEqual((50 * 1024 * 1024, 200, 500 * 1024 * 1024),
                         (music_sync.MAX_FILE_BYTES, music_sync.MAX_FILES, music_sync.MAX_TOTAL_BYTES))


class LinkTest(unittest.TestCase):
    def test_links_outside_the_folder_are_skipped(self):
        with tempfile.TemporaryDirectory() as temp:
            outside = os.path.join(temp, "outside")
            os.makedirs(outside)
            with open(os.path.join(outside, "secret.mp3"), "wb") as f:
                f.write(b"secret")
            library = music_sync.Library(os.path.join(temp, "W"))
            library.ensure_folders()
            with open(os.path.join(library.root, "静か", "ok.mp3"), "wb") as f:
                f.write(b"ok")
            try:
                os.symlink(os.path.join(outside, "secret.mp3"), os.path.join(library.root, "静か", "link.mp3"))
                os.symlink(outside, os.path.join(library.root, "通常", "dirlink"), target_is_directory=True)
            except (OSError, NotImplementedError):
                if os.name != "nt":
                    raise
                # 権限がなければ、ジャンクションで同じ確認をする
                import subprocess
                made = subprocess.run(["cmd", "/c", "mklink", "/J", os.path.join(library.root, "通常", "dirlink"), outside],
                                      capture_output=True)
                if made.returncode != 0:
                    self.skipTest("リンクを作れない環境")
            entries, _ = library.scan()
            self.assertEqual(["ok"], [e["name"] for e in entries])

    def test_loopback_and_private_only(self):
        for address in ("127.0.0.1", "192.168.1.5", "10.0.0.2", "172.16.3.4", "169.254.1.1"):
            self.assertTrue(music_sync.is_allowed(address), address)
        for address in ("8.8.8.8", "1.1.1.1", "not an ip", ""):
            self.assertFalse(music_sync.is_allowed(address), address)


class DiscoveryTest(ServerCase):
    def ask(self, payload):
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as udp:
            udp.settimeout(1)
            udp.sendto(payload, ("127.0.0.1", self.server.udp_port))
            try:
                return json.loads(udp.recvfrom(2048)[0].decode("utf-8"))
            except socket.timeout:
                return None

    def test_reply_has_id_name_and_port(self):
        reply = self.ask(json.dumps({"app": "wakesteps-music", "v": 1}).encode())
        self.assertEqual({"app": "wakesteps-music", "v": 1, "id": self.config.id, "name": "テストPC", "port": self.port}, reply)

    def test_ignores_other_requests(self):
        self.assertIsNone(self.ask(json.dumps({"app": "other", "v": 1}).encode()))
        self.assertIsNone(self.ask(json.dumps({"app": "wakesteps-music", "v": 2}).encode()))
        self.assertIsNone(self.ask(json.dumps({"app": "wakesteps-music", "v": True}).encode()))
        self.assertIsNone(self.ask(b"garbage"))


if __name__ == "__main__":
    unittest.main()
