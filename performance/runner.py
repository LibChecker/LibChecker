"""Collect only the requested workload. Android runners use already installed APKs."""
import os
from pathlib import Path
import platform
import re
import subprocess
import tempfile

from collectors import MACRO, ROOT, TESTS, ZIP, digest, selector
from record_benchmarks import collect

TARGET = "com.absinthe.libchecker.debug"
ZIP_CLASS = "com.absinthe.libchecker.utils.apk.ZipOptimizationBenchmarkTest"


def command(*args):
    return subprocess.check_output(args, cwd=ROOT, text=True).strip()


def revision():
    diff = subprocess.check_output(["git", "diff", "--binary", "HEAD"], cwd=ROOT)
    untracked = command("git", "ls-files", "--others", "--exclude-standard", "-z")
    parts = [diff]
    for name in sorted(filter(None, untracked.split("\0"))):
        path = ROOT / name
        if path.is_file():
            parts.extend([name.encode(), digest(path.read_bytes()).encode()])
    return {"git": command("git", "rev-parse", "HEAD"), "branch": command("git", "branch", "--show-current"),
            "worktree": digest(b"\0".join(parts)) if any(parts) else "clean"}


def definition(folder, owner):
    path, = (ROOT / folder).rglob(owner + ".kt")
    return digest(path.read_bytes())


def environment(name, serial, workload, *, collecting=False):
    if name == "zip" or name.startswith("zip."):
        version = definition("app/src/test", "ZipOptimizationBenchmarkTest")
        java = subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT, text=True)
        return "zip", dict(device=platform.node(), os=platform.platform(), variant="FossDebug",
                           dataset="generated-zip", version=version, compilation=java.strip()), {}
    if not serial or not workload or not workload.strip():
        raise ValueError("Android runs require --serial and --workload (rules, settings and cache state)")

    def shell(*args):
        return command("adb", "-s", serial, "shell", *args)

    if name in MACRO:
        kind = "macro"
        owner, _, packages = MACRO[name]
        version = definition("macrobenchmark/src/main", owner) + definition("macrobenchmark/src/main", "BenchmarkEnvironment")
        variant, compilation = "FossBenchmark", "None"
    elif name in TESTS:
        kind = "instrumentation"
        owner = TESTS[name].split("#")[0].split(".")[-1]
        version = definition("app/src/androidTest", owner)
        packages = (TARGET,) if name == "features.filters" else ()
        variant, compilation = "FossDebug", "installed"
    else:
        raise ValueError("Unknown runnable scenario")
    apex = shell("pm", "list", "packages", "--apex-only", "--show-versioncode")
    art = re.search(r"package:com\.(?:google\.)?android\.art\s+versionCode:(\d+)", apex)
    if not art:
        art = re.search(r"package:com\.android\.runtime\s+versionCode:(\d+)", apex)
    if not art:
        raise ValueError("Cannot identify ART version")
    dataset = [workload]
    if name != "snapshot.room":
        inventory = shell("pm", "list", "packages", "--show-versioncode", "--user", "current")
        versions = dict(re.findall(r"^package:(\S+)\s+versionCode:(\d+)", inventory, re.M))
        if not versions or (collecting and TARGET not in versions):
            raise ValueError("Missing LibChecker target or incomplete inventory")
        selected = packages or sorted(key for key in versions if not key.startswith("com.absinthe.libchecker"))
        if not selected or set(selected) - versions.keys():
            raise ValueError("Missing packages for " + name)
        dataset.extend(f"{key}:{versions[key]}" for key in selected)
    context = dict(device=serial, os=shell("getprop", "ro.build.fingerprint"), art=art[1],
                   variant=variant, compilation=compilation, version=version, workload=workload,
                   refresh=shell("settings", "get", "system", "peak_refresh_rate"))
    context["dataset"] = digest("\n".join(dataset).encode())
    if not collecting and name != "features.filters":
        return kind, context, {}
    info = shell("dumpsys", "package", TARGET)
    flags = re.search(r"^\s*flags=\[(.*?)\]", info, re.M)
    if not flags or ("DEBUGGABLE" in flags[1]) != (kind == "instrumentation"):
        raise ValueError(f"Install {variant} target before collecting")
    paths = shell("pm", "path", TARGET).splitlines()
    if not paths or not all(path.startswith("package:/") for path in paths):
        raise ValueError("Missing APK paths")
    hashes = [shell("sha256sum", path[8:]).partition(" ")[0] for path in paths]
    if not all(re.fullmatch("[0-9a-f]{64}", value) for value in hashes):
        raise ValueError("Cannot fingerprint target APK")
    if name == "features.filters":
        dataset.extend(hashes)
        context["dataset"] = digest("\n".join(dataset).encode())
    metadata = {"apk": hashes}
    temp = re.search(r"temperature: (\d+)", shell("dumpsys", "battery"))
    if temp:
        metadata["temperature"] = int(temp[1]) / 10
    return kind, context, metadata


def run(history, args):
    name = args.scenario
    if name in MACRO and not args.allow_jetpack_media:
        raise ValueError("Jetpack writes Android/media. Requires explicit user exception and --allow-jetpack-media")
    kind, context, metadata = environment(name, args.serial, args.workload, collecting=True)
    metadata.update(revision())
    with tempfile.TemporaryDirectory() as tmp:
        directory = Path(tmp) / "measurement"
        attachments = []
        expected = [name]
        if kind == "macro":
            collect(args.serial, directory, {selector(name)})
            source = directory / "benchmark.json"
            attachments.append(directory / "instrumentation.log")
        elif kind == "instrumentation":
            source = Path(tmp) / "instrumentation.log"
            runner = TARGET + ".test/androidx.test.runner.AndroidJUnitRunner"
            test = "com.absinthe.libchecker." + TESTS[name]
            with source.open("wb") as log:
                subprocess.run(["adb", "-s", args.serial, "shell", "am", "instrument", "-w", "-r",
                                "-e", "class", test, runner], stdout=log, check=True)
        else:
            if name != "zip":
                raise ValueError("Run 'zip' for the single JVM test that produces all eight scenarios")
            source = ROOT / "app/build/reports/zip-optimization-benchmark.csv"
            previous = source.stat().st_mtime_ns if source.exists() else None
            wrapper = "gradlew.bat" if os.name == "nt" else "./gradlew"
            subprocess.run([wrapper, ":app:testFossDebugUnitTest", "--tests", ZIP_CLASS,
                            "--rerun", "--no-build-cache"], cwd=ROOT, check=True)
            if source.stat().st_mtime_ns == previous:
                raise ValueError("JVM test did not write a fresh report")
            expected = ["zip." + key for key in ZIP]
        return history.record(kind, source, context, metadata, attachments, expected)
