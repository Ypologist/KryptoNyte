"""Build equal-work RV32I and RV32I_Zmmul pairs with one ISA change.

Uses the open Chapter 19 sources, linker script, RV32I libraries and inputs.csv.
A program's own mailbox check and Spike counts are separate from the RTL run.
"""
import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess

from elftools.elf.elffile import ELFFile


HERE = Path(__file__).resolve().parent
ISA = {"i": "rv32i", "z": "rv32i_zmmul"}
EMBENCH = "0466a18e4f6b47e19598d7c6ba72916d54b68f65"


def require(ok, context):
    if not ok:
        raise ValueError(context)


def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def run(*args):
    print(shlex.join(map(str, args)), flush=True)
    return subprocess.check_output(args, text=True, stderr=subprocess.STDOUT).strip()


def inputs(chapter):
    for tool in ("clang", "ld.lld", "llvm-objcopy-21"):
        require("21.1.8" in run(tool, "--version"), tool)
    gcc = Path(run("riscv64-unknown-elf-gcc", "-march=rv32i", "-mabi=ilp32",
                   "-print-libgcc-file-name"))
    with (chapter / "inputs.csv").open() as f:
        for row in csv.DictReader(f):
            key, _, rel = row["input"].partition("/")
            if key == "SIM":
                if rel != "issue_study/start.S":
                    continue  # Simulators have a separate revision and test gate.
                path = HERE.parent.parent / rel
            elif key == "RV32I_LIBGCC":
                path = gcc
            else:
                path = Path(os.environ[key]) / rel
            require(sha(path) == row["sha256"], path)
    suite = Path(os.environ["EMBENCH"])
    require(run("git", "-C", suite, "rev-parse", "HEAD") == EMBENCH, "Embench version")
    require(not run("git", "-C", suite, "status", "--porcelain", "--",
                    "src", "support", "config"), "modified Embench")
    return gcc


def sources(name, gcc):
    original = Path(os.environ["ORIGINAL"])
    core = original / "coremark"
    boot = HERE.parent / "start.S"
    if name == "fir":
        return [boot, HERE / "fir.c", gcc]
    if name == "dhrystone":
        return [original / "dhrystone/dhrystone_baremetal.c"]
    if name == "coremark":
        return ["-I", core / "riscv_baremetal", "-I", core,
                core / "riscv_baremetal/core_portme.c",
                *(core / f"core_{v}.c" for v in ("list_join", "main", "matrix", "state", "util"))]
    suite = Path(os.environ["EMBENCH"])
    pico = Path(os.environ["PICOLIBC"])
    lib = pico / "lib/rv32i/ilp32"
    support = suite / "support"
    return ["-isystem", pico / "include", "-I", support, "-I",
            suite / "config/riscv32/boards/ri5cyverilator", "-Wno-unknown-attributes",
            "-DCPU_MHZ=1", "-DWARMUP_HEAT=1", boot, support / "main.c",
            support / "beebsc.c", support / "board.c", *sorted((suite / "src" / name).glob("*.c")),
            "-Wl,--start-group", lib / "libm.a", lib / "libc.a", gcc, "-Wl,--end-group"]


def reference(folder, variant, host, goal):
    obj, envelope = folder / "image.o", folder / "spike.elf"
    run("riscv64-unknown-elf-objcopy", "-I", "binary", "-O", "elf32-littleriscv",
        "-B", "riscv", folder / "code.bin", obj)
    run("riscv64-unknown-elf-ld", "-N", "-m", "elf32lriscv", "-Tdata=0x80000000",
        "-e", "0x80000000", "-s", obj, "-o", envelope)
    cmd = folder / "spike.cmd"
    cmd.write_text(f"until pc 0 80000000\nreg 0 minstret\nwhile mem {host:x} 0\n"
                   f"mem {host:x}\nreg 0 minstret\nquit\n")
    log = run("timeout", "300", "spike", f"--isa={ISA[variant]}_zicclsm",
              "-m0x80000000:0x400000", "-d", f"--debug-cmd={cmd}", envelope)
    (folder / "spike.log").write_text(log + "\n")
    before, result, after = map(lambda v: int(v, 16), re.findall(r"^0x[\da-fA-F]+$", log, re.M))
    require(result == goal and after > before, (folder, log))
    return after - before


def pair(root, name, opt, row, gcc):
    for kind, isa in ISA.items():
        folder = root / opt / name / kind
        folder.mkdir(parents=True, exist_ok=True)
        elf, img = folder / "code.elf", folder / "code.bin"
        text = None
        if opt == "archive":
            # Two historical binaries with no recovered build, never an ISA-only rebuild.
            book = Path(os.environ["BOOK"]) / "src/test/resources/benchmark"
            shutil.copyfile(book / ("rv32i_bench.bin" if kind == "i" else "dsp_bench.bin"), img)
            require(sha(img) == (row["image_sha256"] if kind == "i" else
                    "927f904a5a9e15c8fc420fbf59dd4172973ae6136b9a30e5259e3695042556cb"), img)
        else:
            run("clang", "--target=riscv32", "-march=" + isa, "-mabi=ilp32",
                "-ffreestanding", "-fno-builtin", "-nostdlib", "-fuse-ld=lld",
                "-Wno-macro-redefined", "-T", Path(os.environ["ORIGINAL"]) / "bench.ld",
                "-" + opt.upper(), *sources(name, gcc), "-o", elf)
            run("llvm-objcopy-21", "-O", "binary", elf, img)
            attrs = run("readelf", "-A", elf)
            (folder / "attributes.txt").write_text(attrs + "\n")
            require(re.search(r'"rv32i2p1(?:_zicsr2p0)?' +
                              (r"_zmmul1p0" if kind == "z" else "") + '"', attrs), attrs)
            with elf.open("rb") as f:
                ef = ELFFile(f)
                require(ef.header.e_entry == 0x80000000 and ef.elfclass == 32, elf)
                text = sum(s["sh_size"] for s in ef.iter_sections() if s["sh_flags"] & 4)
        if kind == "i" and name != "fir":
            require(sha(img) == row["image_sha256"], ("control changed", img))
            retired = int(row["retired"])  # Exact hash of a previously validated image.
        else:
            retired = reference(folder, kind, int(row["tohost"]), int(row["expected"]))
        if opt == "archive" and kind == "z":
            require(retired == 804, retired)
        info = dict(name=name, opt=opt, isa=isa, sha256=sha(img), retired=retired, text=text,
                    expected=int(row["expected"]), tohost=int(row["tohost"]), limit=int(row["limit"]))
        (folder / "build.json").write_text(json.dumps(info, indent=2) + "\n")
        print("BUILT", opt, name, kind, retired, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("chapter", type=Path, help="Chapter 19 ilp directory")
    parser.add_argument("out", type=Path)
    parser.add_argument("set", choices=("fir", "archive", "suite"))
    parser.add_argument("--only", nargs="+")
    args = parser.parse_args()
    gcc = inputs(args.chapter)
    with (args.chapter / "observations.csv").open() as f:
        rows = {(r["build"], r["program"]): r for r in csv.DictReader(f)
                if r["build"] in {"o1", "o3"}}
    dsp = rows.pop(("o1", "rv32i_bench"))
    require(len(rows) == 42, len(rows))
    if args.set == "archive":
        pair(args.out, "dsp", "archive", dsp, gcc)
    elif args.set == "fir":
        for opt in ("o1", "o3"):
            pair(args.out, "fir", opt, dict(tohost=0x80040000, expected=1, limit=5000000), gcc)
    else:
        for (opt, name), row in sorted(rows.items()):
            if not args.only or name in args.only:
                pair(args.out, name, opt, row, gcc)


if __name__ == "__main__":
    main()
