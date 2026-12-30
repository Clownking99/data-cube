"""Rehearse the API desktop in a clean Windows image with an ephemeral loopback TLS service."""

import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

NAME = "com/datacube/fx/ApiDesktopImageProbe"


def admitted(path):
    def check(candidate):
        if any(p.rstrip(" .").casefold() in {".testagent", ".git", ".g10-verify-blobs.ps1"} for p in candidate.parts):
            raise ValueError("Disallowed verification path")
    candidate = Path(path).absolute()
    check(candidate)
    result = candidate.resolve(strict=True)
    check(result)
    return result


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", required=True, help="Fresh DataCube app-image folder")
    parser.add_argument("--jdk", required=True, help="Matching Java 25 JDK, used for javac and keytool only")
    parser.add_argument("--owned-root", required=True, help="Existing disposable verification folder")
    args = parser.parse_args()
    if os.name != "nt":
        raise ValueError("Windows with a JavaFX desktop required")
    image = admitted(args.image)
    runtime = admitted(image / "runtime")
    jdk = admitted(args.jdk)
    java = admitted(runtime / "bin/java.exe")
    javac = admitted(jdk / "bin/javac.exe")
    keytool = admitted(jdk / "bin/keytool.exe")
    recorded = [admitted(image / "DataCube.exe"), admitted(runtime / "lib/modules"), admitted(image / "app/DataCube.cfg")]
    expected = [digest(p) for p in recorded]
    guide = admitted(image / "guide")
    for entry in ("LICENSE", "guide/usage.md", "guide/pilot.md", "guide/example-vector.json", "guide/partner-checklist.md",
                  "guide/examples/README.md", "guide/examples/04-outbound-vector.json",
                  "guide/examples/practice-bundle.json", "guide/examples/practice-handoff.txt",
                  "guide/examples/sample-log.txt", "guide/examples/sample-gateway.txt",
                  "guide/examples/before.json", "guide/examples/after.json", "guide/examples/orders.csv",
                  "guide/examples/order-response.schema.json"):
        if not admitted(image / entry).is_file():
            raise RuntimeError("Missing offline guide")
    for component in ("httpclient5-5.7", "httpcore5-5.5.1", "httpcore5-h2-5.5.1"):
        for notice in ("LICENSE", "NOTICE"):
            if not admitted(guide / "third-party" / component / notice).stat().st_size:
                raise RuntimeError("Missing HTTP dependency notice")
    source = admitted(Path(__file__).with_name("probes") / "ApiDesktopImageProbe.java")
    root = admitted(args.owned_root)
    if image == root or image in root.parents:
        raise ValueError("Do not write into the packaged application")
    with tempfile.TemporaryDirectory(prefix="ops-image-", dir=root) as name:
        work = Path(name)
        home, temp, classes, empty = (work / part for part in ("profile", "tmp", "classes", "empty"))
        for folder in (home, temp, classes, empty):
            folder.mkdir()
        env = {k: v for k, v in os.environ.items() if not k.upper().startswith("DATACUBE_") and k.upper()
               not in {"JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS", "CLASSPATH"}}
        env.update(USERPROFILE=str(home), HOME=str(home), TEMP=str(temp), TMP=str(temp), TMPDIR=str(temp))

        def run(*args, deadline=40):
            subprocess.run(args, cwd=work, env=env, stdin=subprocess.DEVNULL, timeout=deadline, check=True)

        run(javac, "--system", runtime, "--add-modules", "com.datacube", "-encoding", "UTF-8", "-implicit:none",
            "--class-path", empty, "--patch-module", f"com.datacube={source.parent}", "-d", classes, source)
        compiled = {p.relative_to(classes).as_posix() for p in classes.rglob("*.class")}
        if NAME + ".class" not in compiled or any(not f.startswith(NAME + "$") for f in compiled - {NAME + ".class"}):
            raise RuntimeError("Unexpected classes in the probe")
        run(keytool, "-genkeypair", "-alias", "loopback", "-keyalg", "EC", "-storetype", "PKCS12",
            "-keystore", temp / "loopback.p12", "-storepass", "loopback-fixture", "-validity", "2",
            "-dname", "CN=DataCube Test Only", "-ext", "SAN=IP:127.0.0.1", "-ext", "BC=ca:true")
        run(java, f"-Duser.home={home}", f"-Djava.io.tmpdir={temp}", "-Dprism.order=sw",
            "-Xmx256m", "-Dfile.encoding=UTF-8", "--enable-native-access=javafx.graphics,com.datacube", "--class-path", empty,
            "--patch-module", f"com.datacube={classes}", "-m", "com.datacube/" + NAME.replace("/", "."), guide,
            deadline=100)
    if [digest(p) for p in recorded] != expected:
        raise RuntimeError("Image changed while running the probe")
    print("PASS packaged executable, runtime modules and configuration unchanged", *expected)


if __name__ == "__main__":
    main()
