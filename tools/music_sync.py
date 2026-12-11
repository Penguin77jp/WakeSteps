#!/usr/bin/env python3
"""WakeSteps 用の音楽同期サーバー（Python 3.9+、標準ライブラリのみ）。

リポジトリ直下の music\\静か と music\\通常 にある曲を、同じLAN内のスマホへ渡す。
通信は暗号化されないので、自宅の信頼できる Wi-Fi で使う。私設アドレス以外からの接続は無視する。
"""
import argparse
import hashlib
import hmac
import ipaddress
import json
import os
import secrets
import socket
import sys
import threading
import time
import uuid

APP = "wakesteps-music"
VERSION = 1
UDP_PORT = 47810
TCP_PORT = 47811
EXTENSIONS = {".mp3", ".ogg", ".wav", ".m4a", ".flac", ".aac", ".opus"}
KINDS = (("quiet", "静か"), ("normal", "通常"))
MAX_FILE_BYTES = 50 * 1024 * 1024
MAX_FILES = 200
MAX_TOTAL_BYTES = 500 * 1024 * 1024
MAX_REQUEST = 4096
MAX_CONNECTIONS = 8
MAX_WRONG_CODES = 5
MAX_TOKENS = 20
READ_TIMEOUT = 15
SEND_TIMEOUT = 30
CHUNK = 64 * 1024


def default_folder():
    """リポジトリ直下の music。起動した場所ではなく、このファイルの場所から求める。"""
    return os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "music")


def default_config_path():
    base = os.environ.get("LOCALAPPDATA") or os.path.join(os.path.expanduser("~"), ".local", "share")
    return os.path.join(base, "WakeSteps", "music_sync.json")


def is_allowed(address):
    """私設アドレス（LAN・ループバック・リンクローカル）だけを受け付ける。"""
    try:
        ip = ipaddress.ip_address(address)
    except ValueError:
        return False
    return ip.is_private or ip.is_loopback or ip.is_link_local


def _inside(path, root):
    path, root = os.path.normcase(path), os.path.normcase(root)
    try:
        return os.path.commonpath([path, root]) == root
    except ValueError:
        return False


class Library:
    """曲のフォルダー。一覧は毎回数え直し、sha256 は (パス,サイズ,mtime) でキャッシュする。"""

    def __init__(self, root, max_file=MAX_FILE_BYTES, max_files=MAX_FILES, max_total=MAX_TOTAL_BYTES):
        self.root = root
        self.max_file, self.max_files, self.max_total = max_file, max_files, max_total
        self._cache = {}
        self._lock = threading.Lock()

    def ensure_folders(self):
        for _, folder in KINDS:
            os.makedirs(os.path.join(self.root, folder), exist_ok=True)

    def scan(self):
        """(曲のリスト, 除いた理由のリスト)。曲は公開項目に加えて path / mtime_ns を持つ。"""
        with self._lock:
            return self._scan()

    def _scan(self):
        entries, notes = [], []
        total = 0
        root_real = os.path.realpath(self.root)
        for kind, folder in KINDS:
            base_real = os.path.realpath(os.path.join(self.root, folder))
            if not os.path.isdir(base_real):
                continue
            if not _inside(base_real, root_real):
                notes.append("%s フォルダーがフォルダーの外を指しているので使いません" % folder)
                continue
            for dirpath, dirnames, filenames in os.walk(base_real):
                dirnames[:] = sorted(d for d in dirnames
                                     if not os.path.islink(os.path.join(dirpath, d))
                                     and _inside(os.path.realpath(os.path.join(dirpath, d)), base_real))
                for filename in sorted(filenames):
                    ext = os.path.splitext(filename)[1].lower()
                    if ext not in EXTENSIONS:
                        continue
                    real = os.path.realpath(os.path.join(dirpath, filename))
                    if not _inside(real, base_real):
                        notes.append("%s はフォルダーの外を指しているので除きました" % filename)
                        continue
                    try:
                        info = os.stat(real)
                    except OSError:
                        continue
                    if not os.path.isfile(real) or info.st_size == 0:
                        continue
                    if info.st_size > self.max_file:
                        notes.append("%s は %dMB を超えるので除きました" % (filename, self.max_file // (1024 * 1024)))
                        continue
                    if len(entries) >= self.max_files:
                        notes.append("%s は %d曲の上限を超えるので除きました" % (filename, self.max_files))
                        continue
                    if total + info.st_size > self.max_total:
                        notes.append("%s は合計 %dMB の上限を超えるので除きました" % (filename, self.max_total // (1024 * 1024)))
                        continue
                    try:
                        sha256 = self._sha256(real, info)
                    except OSError:
                        notes.append("%s は今読めないので除きました（コピー中かもしれません）" % filename)
                        continue
                    total += info.st_size
                    relative = os.path.relpath(os.path.join(dirpath, filename), self.root).replace(os.sep, "/")
                    entries.append({
                        "key": hashlib.sha256(relative.encode("utf-8")).hexdigest()[:24],
                        "kind": kind,
                        "name": os.path.splitext(filename)[0],
                        "size": info.st_size,
                        "sha256": sha256,
                        "ext": ext[1:],
                        "path": real,
                        "mtime_ns": info.st_mtime_ns,
                    })
        return entries, notes

    def _sha256(self, path, info):
        cache_key = (path, info.st_size, info.st_mtime_ns)
        found = self._cache.get(cache_key)
        if found is None:
            digest = hashlib.sha256()
            with open(path, "rb") as f:
                for block in iter(lambda: f.read(CHUNK), b""):
                    digest.update(block)
            found = self._cache[cache_key] = digest.hexdigest()
        return found

    def find(self, key):
        entries, _ = self.scan()
        return next((e for e in entries if e["key"] == key), None)

    def counts(self):
        entries, notes = self.scan()
        return {kind: sum(1 for e in entries if e["kind"] == kind) for kind, _ in KINDS}, notes


class Config:
    """PCの固定IDと、ペアリング済みトークンの sha256。"""

    def __init__(self, path):
        self.path = path
        self._lock = threading.Lock()
        self.data = {"id": uuid.uuid4().hex, "tokens": []}
        try:
            with open(path, "r", encoding="utf-8") as f:
                loaded = json.load(f)
            if isinstance(loaded, dict) and isinstance(loaded.get("id"), str) and isinstance(loaded.get("tokens"), list):
                self.data = loaded
        except (OSError, ValueError):
            pass
        self._save()

    @property
    def id(self):
        return self.data["id"]

    def _save(self):
        folder = os.path.dirname(self.path)
        if folder:
            os.makedirs(folder, exist_ok=True)
        temporary = self.path + ".tmp"
        with open(temporary, "w", encoding="utf-8") as f:
            json.dump(self.data, f, ensure_ascii=False, indent=2)
        os.replace(temporary, self.path)

    def add_token(self, device):
        token = secrets.token_urlsafe(32)
        with self._lock:
            self.data["tokens"].append({"hash": hashlib.sha256(token.encode("utf-8")).hexdigest(), "device": device})
            self.data["tokens"] = self.data["tokens"][-MAX_TOKENS:]
            self._save()
        return token

    def valid(self, token):
        if not isinstance(token, str) or not 0 < len(token) < 200:
            return False
        digest = hashlib.sha256(token.encode("utf-8")).hexdigest()
        with self._lock:
            ok = False
            for entry in self.data["tokens"]:
                ok |= hmac.compare_digest(str(entry.get("hash", "")), digest)
            return ok


class Server:
    def __init__(self, library, config, code, bind="0.0.0.0", tcp_port=TCP_PORT, udp_port=UDP_PORT, name=None):
        self.library, self.config, self.code = library, config, code
        self.name = name or socket.gethostname()
        self.bind, self._tcp_port, self._udp_port = bind, tcp_port, udp_port
        self.stop_event = threading.Event()
        self._slots = threading.BoundedSemaphore(MAX_CONNECTIONS)
        self._wrong = 0
        self._wrong_lock = threading.Lock()
        self.tcp_port = self.udp_port = 0

    def start(self):
        """ポートを開いて待ち受けを始める（戻る）。使用中なら OSError。"""
        self._tcp = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self._udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            self._tcp.bind((self.bind, self._tcp_port))
            self._udp.bind((self.bind, self._udp_port))
        except OSError:
            self._tcp.close()
            self._udp.close()
            raise
        self._tcp.listen(8)
        self._tcp.settimeout(1)
        self._udp.settimeout(1)
        self.tcp_port = self._tcp.getsockname()[1]
        self.udp_port = self._udp.getsockname()[1]
        for target in (self._accept_loop, self._discovery_loop):
            threading.Thread(target=target, daemon=True).start()

    def stop(self):
        self.stop_event.set()
        self._tcp.close()
        self._udp.close()

    @property
    def locked(self):
        return self._wrong >= MAX_WRONG_CODES

    # 発見（UDP）
    def _discovery_loop(self):
        while not self.stop_event.is_set():
            try:
                data, source = self._udp.recvfrom(1024)
            except socket.timeout:
                continue
            except OSError:
                # Windows では、返事を送った相手がもう居ないときや大きすぎるパケットでもここに来る。待ち受けは続ける。
                time.sleep(0.05)
                continue
            if not is_allowed(source[0]):
                continue
            try:
                request = json.loads(data.decode("utf-8"))
            except ValueError:
                continue
            if not isinstance(request, dict) or request.get("app") != APP or not _is_version(request.get("v")):
                continue
            reply = {"app": APP, "v": VERSION, "id": self.config.id, "name": self.name, "port": self.tcp_port}
            try:
                self._udp.sendto(json.dumps(reply, ensure_ascii=False).encode("utf-8"), source)
            except OSError:
                pass

    # 要求（TCP）
    def _accept_loop(self):
        while not self.stop_event.is_set():
            try:
                conn, source = self._tcp.accept()
            except socket.timeout:
                continue
            except OSError:
                time.sleep(0.05)
                continue
            if not is_allowed(source[0]) or not self._slots.acquire(blocking=False):
                conn.close()
                continue
            threading.Thread(target=self._serve, args=(conn,), daemon=True).start()

    def _serve(self, conn):
        try:
            conn.settimeout(READ_TIMEOUT)
            line = _read_request(conn)
            try:
                request = json.loads(line.decode("utf-8")) if line is not None else None
            except ValueError:
                request = None
            if not isinstance(request, dict) or not isinstance(request.get("cmd"), str):
                _send_json(conn, {"ok": False, "error": "bad"})
                return
            cmd = request["cmd"]
            if cmd == "pair":
                _send_json(conn, self._pair(request))
            elif cmd in ("list", "get"):
                if not self.config.valid(request.get("token")):
                    _send_json(conn, {"ok": False, "error": "token"})
                elif cmd == "list":
                    entries, _ = self.library.scan()
                    files = [{k: e[k] for k in ("key", "kind", "name", "size", "sha256", "ext")} for e in entries]
                    _send_json(conn, {"ok": True, "files": files})
                else:
                    self._get(conn, request.get("key"))
            else:
                _send_json(conn, {"ok": False, "error": "bad"})
        except (OSError, ValueError):
            pass
        finally:
            conn.close()
            self._slots.release()

    def _pair(self, request):
        with self._wrong_lock:
            if self.locked:
                return {"ok": False, "error": "locked"}
            code = request.get("code")
            if not isinstance(code, str) or not hmac.compare_digest(code.encode("utf-8"), self.code.encode("utf-8")):
                self._wrong += 1
                if self.locked:
                    print("ペアリング番号を %d回間違えたので、再起動するまで受け付けません。" % MAX_WRONG_CODES, flush=True)
                return {"ok": False, "error": "code"}
            self._wrong = 0
        device = request.get("device")
        device = device.strip()[:64] if isinstance(device, str) and device.strip() else "スマホ"
        token = self.config.add_token(device)
        print("ペアリングしました：%s" % device, flush=True)
        return {"ok": True, "token": token, "id": self.config.id, "name": self.name}

    def _get(self, conn, key):
        entry = self.library.find(key) if isinstance(key, str) else None
        if entry is None:
            _send_json(conn, {"ok": False, "error": "key"})
            return
        with open(entry["path"], "rb") as f:
            before = os.fstat(f.fileno())
            if before.st_size != entry["size"] or before.st_mtime_ns != entry["mtime_ns"]:
                _send_json(conn, {"ok": False, "error": "changed"})
                return
            _send_json(conn, {"ok": True, "size": entry["size"]})
            conn.settimeout(SEND_TIMEOUT)
            sent = 0
            while sent < entry["size"]:
                block = f.read(min(CHUNK, entry["size"] - sent))
                now = os.fstat(f.fileno())
                # 送る途中で変わったら、最後まで送らずに切る。
                if not block or now.st_size != entry["size"] or now.st_mtime_ns != entry["mtime_ns"]:
                    return
                conn.sendall(block)
                sent += len(block)


def _is_version(value):
    return isinstance(value, int) and not isinstance(value, bool) and value == VERSION


def _read_request(conn):
    """JSON 1行（\\n 終端、4KB上限）を読む。長すぎる・途中で切れたら None。"""
    buffer = b""
    while b"\n" not in buffer:
        if len(buffer) > MAX_REQUEST:
            return None
        block = conn.recv(MAX_REQUEST + 1 - len(buffer))
        if not block:
            return None
        buffer += block
    line = buffer.split(b"\n", 1)[0]
    return line if len(line) <= MAX_REQUEST else None


def _send_json(conn, value):
    conn.settimeout(READ_TIMEOUT)
    conn.sendall(json.dumps(value, ensure_ascii=False).encode("utf-8") + b"\n")


def local_addresses():
    found = []
    try:
        probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        probe.connect(("192.0.2.1", 9))  # UDP なので実際には送らない。使う経路のIPだけ分かる。
        found.append(probe.getsockname()[0])
        probe.close()
    except OSError:
        pass
    try:
        found += socket.gethostbyname_ex(socket.gethostname())[2]
    except OSError:
        pass
    return [a for i, a in enumerate(found) if a not in found[:i] and is_allowed(a) and not a.startswith("127.")]


def main(argv=None):
    parser = argparse.ArgumentParser(description="WakeSteps の曲をスマホへ同期します。")
    parser.add_argument("--folder", help="曲のフォルダー（既定：リポジトリ直下の music）")
    parser.add_argument("--config", help=argparse.SUPPRESS)
    parser.add_argument("--bind", default="0.0.0.0", help=argparse.SUPPRESS)
    args = parser.parse_args(argv)
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")

    root = os.path.abspath(args.folder) if args.folder else default_folder()
    library = Library(root)
    try:
        library.ensure_folders()
        counts, notes = library.counts()
    except OSError as error:
        print("フォルダーを用意できませんでした：%s\n%s" % (root, error))
        return 1
    config = Config(args.config or default_config_path())
    code = "%04d" % secrets.randbelow(10000)
    server = Server(library, config, code, bind=args.bind)
    try:
        server.start()
    except OSError:
        print("ポート %d（または %d）がすでに使われています。music_sync が別の窓で動いている可能性があります。"
              % (TCP_PORT, UDP_PORT))
        return 1

    print("WakeSteps 音楽同期")
    print("  ペアリング番号：%s（初めてのスマホだけ入力します）" % code)
    print("  フォルダー：%s" % root)
    print("    静か：%d曲" % counts["quiet"])
    print("    通常：%d曲" % counts["normal"])
    print("  このPCのIP：%s" % (", ".join(local_addresses()) or "見つかりません"))
    for note in notes:
        print("  除外：%s" % note)
    print("スマホの設定「音楽を同期」から接続できます。終了は Ctrl+C。", flush=True)
    try:
        while True:
            time.sleep(0.5)
    except KeyboardInterrupt:
        pass
    server.stop()
    print("終了しました。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
