"""Exercise the packaged Windows JavaFX Ollama first-use path against a synthetic peer."""

import argparse
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading


PROMPT = "镜像合成提示雪"
REPLY = "镜像合成回复😀"
PROBE = "com/datacube/fx/OllamaDesktopImageProbe"


def admitted(path):
    def check(candidate):
        if any(part.rstrip(" .").casefold() in (".testagent", ".g10-verify-blobs.ps1", ".git")
               for part in candidate.parts):
            raise ValueError("Disallowed verification path")

    candidate = Path(path).absolute()
    check(candidate)
    resolved = candidate.resolve(strict=True)
    check(resolved)
    return resolved


@contextmanager
def fixture():
    attempts = []
    requests = []
    errors = []

    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            super().setup()
            self.connection.settimeout(5)

        def log_message(self, *args):
            pass

        def parse_request(self):
            attempts.append(None)
            return super().parse_request()

        def send_error(self, code, message=None, explain=None):
            errors.append(f"HTTP_{code}")
            super().send_error(code, message, explain)

        def capture(self):
            try:
                lengths = self.headers.get_all("Content-Length", [])
                if len(lengths) != 1 or not 0 < int(lengths[0]) <= 4096:
                    raise ValueError("Missing or invalid synthetic request length")
                if self.headers.get("Content-Type") != "application/json":
                    raise ValueError("Expected application/json request")
                if "Authorization" in self.headers or "Proxy-Authorization" in self.headers or "Cookie" in self.headers:
                    raise ValueError("Credential header reached the synthetic peer")
                body = json.loads(self.rfile.read(int(lengths[0])).decode("utf-8"), object_pairs_hook=unique_fields)
                requests.append({"method": self.command, "path": self.path, "body": body})
                reply = json.dumps({"message": {"role": "assistant", "content": REPLY}, "done": True,
                                    "done_reason": "stop"}, ensure_ascii=False).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(reply)))
                self.send_header("Connection", "close")
                self.end_headers()
                self.wfile.write(reply)
            except (OSError, ValueError) as error:
                errors.append(type(error).__name__)

        do_POST = capture
        do_GET = capture
        do_HEAD = capture

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        worker = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.1}, daemon=True)
        worker.start()
        try:
            yield f"http://127.0.0.1:{server.server_address[1]}/", attempts, requests, errors
        finally:
            server.shutdown()
            worker.join(timeout=5)
            if worker.is_alive():
                raise RuntimeError("Synthetic HTTP owner did not stop")


def unique_fields(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON field")
        result[key] = value
    return result


def run_child(argv, cwd, env, deadline):
    with subprocess.Popen(argv, cwd=cwd, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, encoding="utf-8", errors="replace") as child:
        try:
            out, _ = child.communicate(timeout=deadline)
        except BaseException:
            child.kill()
            out, _ = child.communicate(timeout=10)
            print(out, end="", flush=True)
            raise
    print(out, end="", flush=True)
    if child.returncode != 0:
        raise RuntimeError(f"{Path(argv[0]).name} exited {child.returncode}")
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", required=True, help="Existing DataCube jpackage application image")
    parser.add_argument("--jdk", required=True, help="Full matching JDK used for javac only")
    parser.add_argument("--owned-root", required=True, help="Existing directory for an isolated temporary run")
    args = parser.parse_args()
    if os.name != "nt":
        raise ValueError("This probe requires a Windows graphical desktop")
    image = admitted(args.image)
    runtime = admitted(image / "runtime")
    java = admitted(runtime / "bin/java.exe")
    javac = admitted(Path(args.jdk) / "bin/javac.exe")
    admitted(runtime / "lib/modules")
    admitted(image / "app/DataCube.cfg")
    source = admitted(Path(__file__).with_name("probes") / "OllamaDesktopImageProbe.java")
    root = admitted(args.owned_root)
    with tempfile.TemporaryDirectory(prefix="ollama-image-", dir=root) as temp:
        work = Path(temp)
        home, scratch, classes, empty = (work / sub for sub in ("home", "temp", "probe-classes", "empty-classpath"))
        for directory in (home, scratch, classes, empty):
            directory.mkdir()
        env = {key: value for key, value in os.environ.items() if key.upper() not in
               {"JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS", "CLASSPATH"}}
        env.update({key: str(home) for key in ("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA")})
        env.update({key: str(scratch) for key in ("TEMP", "TMP", "TMPDIR")})
        run_child([javac, "--system", runtime, "--add-modules", "com.datacube", "-encoding", "UTF-8", "-implicit:none",
                   "--class-path", empty, "--patch-module", f"com.datacube={source.parent}", "-d", classes, source],
                  work, env, 30)
        compiled = {path.relative_to(classes).as_posix() for path in classes.rglob("*.class")}
        if PROBE + ".class" not in compiled or any(not name.startswith(PROBE + "$") for name in compiled - {PROBE + ".class"}):
            raise RuntimeError("The patch must contain the acceptance probe only")
        with fixture() as (base, attempts, requests, errors):
            out = run_child([java, f"-Duser.home={home}", f"-Djava.io.tmpdir={scratch}", "-Dprism.order=sw",
                             "--class-path", empty, "--patch-module", f"com.datacube={classes}",
                             "--module", "com.datacube/com.datacube.fx.OllamaDesktopImageProbe",
                             runtime, home / "model.properties", base], work, env, 75)
        expected = {"method": "POST", "path": "/api/chat", "body": {"model": "image-fixture:tag", "stream": False,
                    "messages": [{"role": "user", "content": PROMPT}]}}
        if (errors or len(attempts) != 1 or requests != [expected] or requests[0]["body"]["stream"] is not False
                or "OLLAMA_DESKTOP_IMAGE_PASS pid=" not in out):
            raise RuntimeError(f"Synthetic wire contract failed: received={len(attempts)}, captured={len(requests)}, errors={errors}")
        print("OLLAMA_IMAGE_WIRE " + json.dumps(requests[0], ensure_ascii=True))
        print("OLLAMA_IMAGE_WIRE_PASS requests=1 credentials=absent")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, RuntimeError, ValueError, subprocess.TimeoutExpired) as error:
        print(f"OLLAMA_IMAGE_FAILED: {error}", file=sys.stderr)
        sys.exit(1)
