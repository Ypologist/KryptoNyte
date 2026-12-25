"""Isolate the textbook cache reproduction from all issue-width results."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import hashlib
import json
import os
import subprocess

here = Path(__file__).resolve().parent
out = here.parent / "build/study"
pinned = here.parents[2] / "textbook/rv32i"
project = out / "book"
manifest = json.loads((out / "manifest.json").read_text())
# Run the existing generator in an ignored directory without editing the pin.
for src in ("build.sbt", "project/build.properties", "src/main/scala", "generators"):
    dst = project / src
    dst.parent.mkdir(parents=True, exist_ok=True)
    if not dst.exists():
        dst.symlink_to(pinned / src)
    if dst.resolve() != (pinned / src).resolve():
        raise ValueError(f"Unexpected source for {dst}")
subprocess.run(["sbt", "runMain generators.GenerateRiscvCores"], cwd=project, check=True)
sim = project / "gshare"
subprocess.run(["verilator", "--cc", "--exe", "--build", "-j", "4", "-O3",
                "--Mdir", "obj_gshare", "--top-module", "RiscvPipelined", "-f", "filelist.f",
                here / "gshare.cpp", "-o", sim], cwd=project / "synth/rv32i_pipelined_gshare", check=True)


def run(name):
    ref = manifest[name]
    base = Path(os.environ["BOOK"]) / "src/test/resources/benchmark" if name == "rv32i_bench" else out
    binary = base / f"{name}.bin"
    if hashlib.sha256(binary.read_bytes()).hexdigest() != ref["sha256"]:
        raise ValueError(f"{name} hash mismatch")
    text = subprocess.check_output([sim, binary, str(ref["tohost"]), str(ref["limit"])], text=True)
    r = {k: int(v) for k, v in (field.split("=") for field in text.split())}
    if r["result"] != ref["expected"] or r["retired"] != ref["retired"]:
        raise ValueError(f"Gshare reference mismatch for {name}, {r}, {ref}")
    print(name, text.strip(), flush=True)
    return name, r


with ThreadPoolExecutor(max_workers=int(os.getenv("JOBS", 4))) as pool:
    data = dict(pool.map(run, manifest))
(out / "gshare.json").write_text(json.dumps(data, indent=2) + "\n")
