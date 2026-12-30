"""Build and exercise the separate, opt-in local pilot on a linked Windows image with Java 25."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile


def admitted(path):
    path = Path(path).absolute()
    for candidate in (path, path.resolve(strict=True)):
        if any(part.rstrip(" .").casefold() in {".testagent", ".git", ".g10-verify-blobs.ps1"}
               for part in candidate.parts):
            raise ValueError("Unsupported build path")
    return candidate


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", required=True, help="Directory containing DataCube.exe")
    parser.add_argument("--previous-image", help="Optional trusted older DataCube image for a catalog round trip")
    parser.add_argument("--jdk", required=True, help="Matching JDK 25 used only to compile")
    parser.add_argument("--output", required=True, help="New folder, separate from the image")
    parser.add_argument("--verify-bundled", action="store_true", help="Also match and drive the pilot in the image")
    args = parser.parse_args()
    if os.name != "nt":
        raise OSError("The exercise image requires Windows")
    source = admitted(Path(__file__).parent)
    examples = source.parents[1] / "docs/product/intranet-toolbox/examples"
    image = admitted(args.image)
    runtime = admitted(image / "runtime")
    previous = admitted(Path(args.previous_image) / "runtime") if args.previous_image else None
    if previous == runtime:
        raise ValueError("Select a separate trusted previous image")
    javac = admitted(Path(args.jdk) / "bin/javac.exe")
    java = admitted(runtime / "bin/java.exe")
    out = Path(args.output)
    out = admitted(out.parent) / out.name
    if out == image or image in out.parents or out.name in ("", ".", "..") or (
            previous and (out == previous.parent or previous.parent in out.parents)):
        raise ValueError("Use a new output directory outside the image")
    files = [source / x for x in ("build.py", "LocalPilot.java", "PilotSocket.java", "PilotWindow.java", "PilotTest.java", "PilotContractTest.java",
                                   "CatalogRoundTrip.java", "CatalogBundleCheck.java", "Start-Local-Pilot.cmd",
                                   "README.md", "05-receipt-status.json")]
    files += [examples / x for x in ("01-outbound.json", "02-stock.json", "03-receipt.json", "order-response.schema.json")]

    def snapshot():
        return {f.relative_to(source.parents[1]).as_posix(): digest(admitted(f)) for f in files}

    inputs = snapshot()
    tracked = [image / "DataCube.exe", image / "app/DataCube.cfg", runtime / "lib/modules", java,
               runtime / "bin/keytool.exe", runtime / "bin/javaw.exe", image / "guide/examples/orders.csv",
               image / "guide/examples/order-response.schema.json"]
    def image_state():
        return {x.relative_to(image).as_posix(): digest(admitted(x)) for x in tracked}

    def previous_state():
        return {x: digest(admitted(previous / x)) for x in ("lib/modules", "bin/java.exe")} if previous else {}

    original, prior = image_state(), previous_state()
    if prior and prior["lib/modules"] == original["runtime/lib/modules"]:
        raise ValueError("The images have identical application modules")
    out.mkdir()
    companion_modules = "jdk.httpserver,tools.jackson.databind"
    with tempfile.TemporaryDirectory(prefix="work-", dir=out) as temp:
        base = Path(temp)
        profile, tmp, app, tests, driver, empty, pilot = [base / d for d in
                                                          ("user", "tmp", "app", "tests", "driver", "empty", "pilot")]
        for folder in (profile, tmp, app, tests, driver, empty, pilot):
            folder.mkdir()
        env = {k: v for k, v in os.environ.items() if k.upper() not in {
            "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS", "CLASSPATH"}
            and not k.upper().startswith("DATACUBE_")}
        env.update(TEMP=str(tmp), TMPDIR=str(tmp), TMP=str(tmp), HOME=str(profile), USERPROFILE=str(profile))

        def run(*cmd, timeout=50):
            subprocess.run(cmd, cwd=base, env=env, stdin=subprocess.DEVNULL, check=True, timeout=timeout)

        if previous:
            patch, catalog = base / "compat", base / "catalog"
            catalog.mkdir()
            run(javac, "--system", previous, "-encoding", "UTF-8", "-implicit:none", "-proc:none",
                "--add-modules", "com.datacube", "-classpath", empty, "--patch-module", "com.datacube=" + str(source),
                "-d", patch, source / "CatalogRoundTrip.java")
            bundle_patch = base / "bundle-compat"
            run(javac, "--system", runtime, "-encoding", "UTF-8", "-implicit:none", "-proc:none",
                "--add-modules", "com.datacube", "-classpath", empty, "--patch-module", "com.datacube=" + str(source),
                "-d", bundle_patch, source / "CatalogBundleCheck.java")
            for step, system in (("create", previous), ("upgrade", runtime), ("pack", runtime),
                                 ("rollback", previous), ("reopen", runtime), ("verify", runtime)):
                is_bundle = step in ("pack", "verify")
                driver_name = "workspace.CatalogBundleCheck" if is_bundle else "runtime.CatalogRoundTrip"
                run(system / "bin/java.exe", "-Xmx96m", f"-Duser.home={profile}", f"-Djava.io.tmpdir={tmp}",
                    "-Dfile.encoding=UTF-8", "--patch-module", "com.datacube=" + str(bundle_patch if is_bundle else patch),
                    "-m", "com.datacube/com.datacube.httpdebug." + driver_name, step, catalog,
                    examples / "02-stock.json", source / "05-receipt-status.json", examples / "03-receipt.json")

        compile_cmd = [javac, "--system", runtime, "-encoding", "UTF-8", "-implicit:none", "-proc:none"]
        run(*compile_cmd, "--add-modules", companion_modules + ",javafx.graphics", "-classpath", empty,
            "-d", app, source / "LocalPilot.java", source / "PilotSocket.java", source / "PilotWindow.java")
        jar = pilot / "pilot.jar"
        resources = {f"examples/{f.name}": f for f in files if f.suffix == ".json"}
        for c in app.rglob("*.class"):
            rel = c.relative_to(app).as_posix()
            if rel not in {"datacube/pilot/LocalPilot.class", "datacube/pilot/PilotWindow.class",
                           "datacube/pilot/LocalPilot$Lab.class", "datacube/pilot/PilotSocket.class"}:
                raise ValueError("Unexpected exercise class")
            resources[rel] = c
        with zipfile.ZipFile(jar, "x") as archive:
            for name, asset in sorted(resources.items()):
                archive.writestr(zipfile.ZipInfo(name), asset.read_bytes().replace(b"\r\n", b"\n")
                                 if name.endswith(".json") else asset.read_bytes(), zipfile.ZIP_DEFLATED)
        for name in ("README.md", "Start-Local-Pilot.cmd"):
            (pilot / name).write_text((source / name).read_text(encoding="utf-8"), encoding="utf-8", newline="\r\n")
        hashes = {p.name: digest(p) for p in pilot.iterdir()}
        if args.verify_bundled:
            bundled = admitted(image / "pilot")
            if set(hashes) != {p.name for p in bundled.iterdir()} or any(digest(bundled / n) != h for n, h in hashes.items()):
                raise ValueError("Shipped pilot differs from the tested build")
            jar = bundled / "pilot.jar"
        run(*compile_cmd, "--add-modules", companion_modules, "-classpath", jar, "-d", tests, source / "PilotTest.java")
        run(*compile_cmd, "--add-modules", "com.datacube", "-classpath", empty,
            "--patch-module", "com.datacube=" + str(source), "-d", driver, source / "PilotContractTest.java")
        run(java, "-Xmx96m", "-Djdk.httpserver.maxConnections=12", "-Dsun.net.httpserver.maxReqTime=12",
            "-Dsun.net.httpserver.maxRspTime=12", f"-Duser.home={profile}", f"-Djava.io.tmpdir={tmp}",
            "-Dfile.encoding=UTF-8", "--add-modules", companion_modules, "-cp", f"{jar};{tests}",
            "datacube.pilot.PilotTest", driver, timeout=175)
        if inputs != snapshot() or original != image_state() or prior != previous_state():
            raise ValueError("Source or image changed")
        pilot.rename(out / "pilot")
    (out / "verification.json").write_text(json.dumps({"inputs": inputs, "image": original, "pilot": hashes,
                                                     "previous": prior, "bundled": args.verify_bundled}, indent=2), encoding="utf-8")
    print("PASS local exercise", hashes)


if __name__ == "__main__":
    main()
