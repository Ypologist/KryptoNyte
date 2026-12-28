#!/usr/bin/env python3
"""Export an immutable KryptoNyte revision to fresh scratch with only build changes.

The source Git checkout stays untouched. No Scala, C++, workload, generated
hardware, synthesis or simulator arguments are rewritten. Use Python 3.12+.
"""
import argparse
import difflib
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import tarfile

ROOT = Path(__file__).resolve().parents[2]
PROJECTS = ["DuoIssueNyte", "ReorderNyte", "SpecuNyte", "QuadReorderNyte",
            "DeepNyte", "SimulNyte", "SummitNyte"]
LOCKFILE = Path(__file__).with_name("replay_lock.json")
LOCK = json.loads(LOCKFILE.read_text())
PROFILES = LOCK["frontend"]["sbt"]
PLUGIN = '"org.chipsalliance" % "chisel-plugin" % chiselVersion'
TASK = "runMain scabook.riscv.GenerateSummit "


def digest(data):
    return hashlib.sha256(data).hexdigest()


def check_files(root, expected):
    for relative, sha in expected.items():
        path = root / relative
        with path.open("rb") as handle:
            if hashlib.file_digest(handle, "sha256").hexdigest() != sha:
                raise ValueError(f"Changed input: {path}")


def verify_sources(build):
    receipt = json.loads((build / "source.json").read_bytes())
    if receipt["lock_sha256"] != digest(LOCKFILE.read_bytes()):
        raise ValueError("Tool lock has changed since export")
    check_files(build, {"build.patch": receipt["patch_sha256"]})
    check_files(build, {p: after for p, (_, after) in receipt["files"].items()})
    print("Verified", receipt["revision"], receipt["profile"], len(receipt["files"]), "files")


def rewrite(build, path, old, new):
    if not path.is_file():
        return
    relative = str(path.relative_to(build))
    text = path.read_text()
    if text.count(old) != 1:
        raise ValueError(f"Unexpected original build in {relative}: {old!r}")
    result = text.replace(old, new)
    path.write_text(result)


def adapt(build, profile):
    for project in PROJECTS:
        tree = build / "rtl" / project / ("rv64gc" if project == "SummitNyte" else "rv32i")
        if not tree.is_dir():
            continue
        props = tree / "project/build.properties"
        sbt = tree / "build.sbt"
        if not props.is_file() or 'scalaVersion := "2.13.18"' not in sbt.read_text():
            raise ValueError(f"Unexpected build metadata in {tree}")
        rewrite(build, props, "sbt.version=1.12.9\n", f"sbt.version={PROFILES[profile]}\n")
        rewrite(build, sbt, 'val chiselVersion = "7.15.0"', 'val chiselVersion = "7.17.0"')
        rewrite(build, sbt, PLUGIN + " cross CrossVersion.full", f"({PLUGIN}).cross(CrossVersion.full)")

    if profile != "current":
        return
    # Scala 3 type-checks even the disabled HardFloat branch of the sbt build.
    # PathFinder.get() is a method. Leave Option.get and property access alone.
    deep = build / "rtl/DeepNyte/rv32i/build.sbt"
    if deep.is_file() and 'sys.props.get("deep.fp")' in deep.read_text():
        for source in ("library", 'deep / "src/fp/scala"'):
            glob = f'({source} ** "*.scala").get'
            rewrite(build, deep, glob + " ++", glob + "() ++")

    # sbt 2's client interprets the entire argument list as a single task.
    sim = build / "tests/sim"
    for name in ("check_issue", "check_reorder"):
        rewrite(build, sim / f"{name}.sh", "sbt clean test)", "sbt clean && sbt test)")
    window = sim / "check_window.sh"
    if window.is_file() and "sbt clean test)" in window.read_text():
        rewrite(build, window, "sbt clean test)", "sbt clean && sbt test)")
    bank, core = f'"{TASK}$bank"', f'"{TASK}$core"'
    rewrite(build, sim / "summit/build-terrace.sh", f"sbt {bank} {core}", f"sbt {bank} && sbt {core}")
    walk = sim / "summit/check-walk.sh"
    if walk.is_file():
        # The original walk test built just the walker. Later versions
        # added a cache and then made the walker selectable with $core.
        fixed, cache = f"'{TASK}terrace-walk'", f"'{TASK}terrace'"
        calls = [line for line in walk.read_text().splitlines() if "sbt " in line]
        guard = 'if [[ ${ELABORATE:-1} != 0 ]];then sbt '
        choices = {guard + task + ";fi": task for task in (fixed, f"{fixed} {cache}", f"{core} {cache}")}
        if len(calls) != 1 or calls[0] not in choices:
            raise ValueError("Unexpected original build in tests/sim/summit/check-walk.sh")
        task = choices[calls[0]]
        if task != fixed:
            first = task.removesuffix(" " + cache)
            rewrite(build, walk, f"sbt {task}", f"sbt {first} && sbt {cache}")
    rapids = sim / "summit/check-rapids.sh"
    names = ["rapids-div", "rapids-mul", "div", "mul"]
    calls = [f"'{TASK}{name}'" for name in names]
    rewrite(build, rapids, "sbt " + " ".join(calls[:2]) + " \\\n        " + " ".join(calls[2:]),
            "\n    ".join("sbt " + task for task in calls))


def export(repo, revision, dest, profile):
    if not re.fullmatch("[0-9a-f]{40}", revision):
        raise ValueError("Use the full source commit ID")
    git = ["git", "-C", str(repo)]
    if subprocess.check_output(git + ["cat-file", "-t", revision]).strip() != b"commit":
        raise ValueError("A commit is required")
    raw = subprocess.check_output(git + ["archive", revision, "rtl", "tests", "textbook/rv32i"])
    dest.mkdir(parents=True, exist_ok=False)
    with tarfile.open(fileobj=io.BytesIO(raw)) as archive:
        if any(not (m.isfile() or m.isdir()) for m in archive):
            raise ValueError("Unexpected link or special file in archive")
        archive.extractall(dest, filter="data")
    before = {p: p.read_bytes() for p in sorted(dest.rglob("*")) if p.is_file()}
    adapt(dest, profile)
    patch, manifest = [], {}
    for path, data in before.items():
        name = path.relative_to(dest).as_posix()
        result = path.read_bytes()
        manifest[name] = [digest(data), digest(result)]
        if result != data:
            if not name.endswith(("/build.sbt", "/project/build.properties")) and not (
                    name.startswith("tests/sim/") and name.endswith(".sh")):
                raise ValueError(f"Unexpected modification of {name}")
            patch.extend(difflib.unified_diff(data.decode().splitlines(True),
                                              result.decode().splitlines(True),
                                              "a/" + name, "b/" + name))
    if not patch:
        raise ValueError("No matching projects")
    (dest / "build.patch").write_text("".join(patch))
    receipt = dict(revision=revision, profile=profile, files=manifest,
                   lock_sha256=digest(LOCKFILE.read_bytes()),
                   patch_sha256=digest((dest / "build.patch").read_bytes()))
    (dest / "source.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(revision, profile, len(manifest), "files", receipt["patch_sha256"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("revision", nargs="?", help="unmodified source revision, full Git SHA")
    parser.add_argument("dest", type=Path, nargs="?", help="new scratch directory")
    parser.add_argument("--profile", choices=PROFILES, default="current")
    parser.add_argument("--repo", type=Path, default=ROOT)
    parser.add_argument("--check", type=Path, help="check an earlier export instead of creating one")
    parser.add_argument("--archives", type=Path, help="also verify the original downloaded release files")
    parser.add_argument("--maven", type=Path, help="also verify the compiler and Chisel jars below a Maven root")
    args = parser.parse_args()
    if args.archives:
        check_files(args.archives, {n: v["sha256"] for n, v in LOCK["releases"].items()})
    if args.maven:
        check_files(args.maven, LOCK["maven_sha256"])
    if args.check:
        if args.revision or args.dest:
            parser.error("--check cannot be combined with a new export")
        verify_sources(args.check)
    elif args.revision and args.dest:
        export(args.repo, args.revision, args.dest, args.profile)
    else:
        parser.error("Specify a full source revision and destination, or --check DIR")
