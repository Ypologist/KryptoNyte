"""Build the 19 Embench 1.0 programs and verify the three Chapter 19 images."""
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess

here = Path(__file__).resolve().parent
out = here.parent / "build/study"
out.mkdir(parents=True, exist_ok=True)
book = Path(os.environ["BOOK"]) / "src/test/resources/benchmark"
original = Path(os.environ["ORIGINAL"])
suite = Path(os.environ["EMBENCH"])
pico = Path(os.environ["PICOLIBC"])
manifest = {}


def output(*args):
    return subprocess.check_output(args, text=True).strip()


def check(*args):
    subprocess.run(args, check=True)


revision = "0466a18e4f6b47e19598d7c6ba72916d54b68f65"
if output("git", "-C", suite, "rev-parse", "HEAD") != revision or output(
        "git", "-C", suite, "status", "--porcelain", "--", "src", "support", "config"):
    raise ValueError("Use a clean embench-1.0 source tree")
for tool in ("clang", "ld.lld", "llvm-objcopy-21"):
    version = output(tool, "--version")
    if "21.1.8" not in version:
        raise ValueError(f"{tool} version mismatch")
    print(version.splitlines()[0])

flags = ["--target=riscv32", "-march=rv32i", "-mabi=ilp32", "-ffreestanding",
         "-fno-builtin", "-nostdlib", "-fuse-ld=lld", "-Wno-macro-redefined",
         "-T", original / "bench.ld", "-O1"]
libgcc = output("riscv64-unknown-elf-gcc", "-march=rv32i", "-mabi=ilp32", "-print-libgcc-file-name")
lib = pico / "lib/rv32i/ilp32"
support = suite / "support"
board = suite / "config/riscv32/boards/ri5cyverilator"
hashes = {
    "coremark": "2a55c57c1fdc20219f274cf79a39f0fe858445defff2d3e8bc5d39ec7e5cd89b",
    "dhrystone": "064c38a4746f9211e37425c78f24fd01464df5f02a34956c9eb043c3942280d3",
    "rv32i_bench": "3d11ce607173367ab161ef3cd77eedecf33e65dca1fd8790adffb96a2172d467",
}


def build(name, args):
    elf, image = out / f"{name}.elf", out / f"{name}.bin"
    check("clang", *flags, *args, "-o", elf)
    check("llvm-objcopy-21", "-O", "binary", elf, image)
    if name in hashes and image.read_bytes() != (original / "binaries" / f"{name}_O1.bin").read_bytes():
        raise ValueError(f"{name} rebuild differs from original O1")
    record(name, image)


def record(name, image):
    digest = hashlib.sha256(image.read_bytes()).hexdigest()
    if name in hashes and (digest != hashes[name] or image.read_bytes() != (book / f"{name}.bin").read_bytes()):
        raise ValueError(f"{name} differs from the textbook image")
    dsp = name == "rv32i_bench"
    # The DSP program is supplied as a flat image only. Use the same payload
    # in a minimal ELF envelope for Spike, without altering any instruction.
    addr = 0x80001000 if dsp else 0x80040000
    obj = out / f"{name}.o"
    check("riscv64-unknown-elf-objcopy", "-I", "binary", "-O", "elf32-littleriscv",
          "-B", "riscv", image, obj)
    check("riscv64-unknown-elf-ld", "-N", "-m", "elf32lriscv", "-Tdata=0x80000000", "-e", "0x80000000",
          "-s", obj, "-o", out / f"{name}.spike.elf")
    # Read the result directly. HTIF would interpret the DSP sum as an exit
    # code. Subtract the boot ROM's retired instructions at the entry PC.
    commands = out / f"{name}.cmd"
    commands.write_text(f"until pc 0 80000000\nreg 0 minstret\nwhile mem {addr:x} 0\n"
                        f"mem {addr:x}\nreg 0 minstret\nquit\n")
    ref = subprocess.run(["spike", "--isa=rv32i_zicclsm", "-m0x80000000:0x400000",
                          "-d", f"--debug-cmd={commands}", out / f"{name}.spike.elf"],
                         capture_output=True, text=True, timeout=180, check=True)
    before, result, after = [int(v, 16) for v in re.findall(
        r"^0x[0-9a-fA-F]+$", ref.stdout + ref.stderr, re.MULTILINE)]
    if result != (1809 if dsp else 1) or after <= before:
        raise ValueError(f"{name} failed on Spike, tohost={result}, retired={after-before}")
    if name in hashes and after - before != {"dhrystone": 13826, "coremark": 874891, "rv32i_bench": 6511}[name]:
        raise ValueError(f"{name} instruction count mismatch")
    manifest[name] = dict(sha256=digest, tohost=addr, expected=result, retired=after - before,
                          limit={"rv32i_bench": 500000, "coremark": 2000000,
                                 "dhrystone": 500000}.get(name, 250000000))
    print(name, image.stat().st_size, digest, result, after - before, flush=True)


core = original / "coremark"
build("dhrystone", [original / "dhrystone/dhrystone_baremetal.c"])
build("coremark", ["-I", core / "riscv_baremetal", "-I", core, core / "riscv_baremetal/core_portme.c",
                   *[core / f"core_{part}.c" for part in ("list_join", "main", "matrix", "state", "util")]])
record("rv32i_bench", book / "rv32i_bench.bin")
for bench in sorted((suite / "src").iterdir()):
    if bench.is_dir():
        build(bench.name, ["-isystem", pico / "include", "-I", support, "-I", board,
                           "-Wno-unknown-attributes", "-DCPU_MHZ=1", "-DWARMUP_HEAT=1", here / "start.S",
                           support / "main.c", support / "beebsc.c", support / "board.c",
                           *sorted(bench.glob("*.c")), "-Wl,--start-group", lib / "libm.a",
                           lib / "libc.a", libgcc, "-Wl,--end-group"])
if len(manifest) != 22:
    raise ValueError("Expected three textbook images and all 19 Embench programs")
(out / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
