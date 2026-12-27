#!/usr/bin/env python3
"""Compare ACT3 signatures and the directed architectural stream with Spike."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import re
import subprocess as sp

PROJECT = Path(__file__).resolve().parents[3] / "rtl/SummitNyte/rv64gc"
FIX = PROJECT / "src/test/resources"


def run(*args):
    sp.run(args, check=True, timeout=120)


def compare(ref, actual):
    pattern = re.compile(r"core\s+0: (\d) 0x(\w+) \(0x(\w+)\)(.*)")
    with ref.open() as golden, actual.open() as dut:
        for index, row in enumerate(dut, 1):
            _, hart, mode, pc, insn, dest, data, _flags = row.split()
            if int(hart):
                raise ValueError("directed comparison requires one hart")
            m = next((m for line in golden if (m := pattern.match(line))), None)
            if m is None:
                raise ValueError("Spike trace ended early")
            level, addr, bits, rest = m.groups()
            reg = re.search(r"\b([xf]\d+)\s+0x(\w+)", rest)
            name, value = reg.groups() if reg else ("x0", "0")
            expected = level, int(addr, 16), int(bits, 16), name, int(value, 16)
            got = mode, int(pc, 16), int(insn, 16), dest, int(data, 16)
            if got != expected:
                raise ValueError(f"retirement {index} {got} != {expected}")
        # Spike polls HTIF periodically. Require identical execution through
        # the first nonzero tohost write; ignore only later polling iterations.
        if not re.search(r"mem 0x\w+ 0x0*1\b", rest):
            raise ValueError("unexpected end of trace")
    return index


def directed(args, name):
    obj = args.out / (name + ".o")
    elf = obj.with_suffix(".elf")
    ref = obj.with_suffix(".spike")
    run("clang", "--target=riscv64-unknown-elf", "-march=rv64gc", "-mabi=lp64d",
        "-nostdlib", "-ffreestanding", "-c", FIX / (name + ".S"), "-o", obj)
    run("ld.lld", "-m", "elf64lriscv", "-T", FIX / "link.ld", obj, "-o", elf)
    isa = "rv64gc_svadu" if name == "sv39" else "rv64gc"
    run("spike", "-m256", f"--isa={isa}", "--priv=msu", "--log-commits", f"--log={ref}", elf)
    for w in (0, 5):
        actual = args.out / f"{name}.{w}.rtl"
        run(args.sim, "--elf", elf, "--wait", str(w), "--trace", actual, "--cycles", "200000")
        print(name, w, compare(ref, actual), "matched retirements")


def signatures(args):
    def check(pair):
        elf, wait = pair
        base = args.out / f"{elf.stem}.{wait}"
        sig = Path(str(base) + ".sig")
        log = Path(str(base) + ".log")
        with log.open("w") as fd:
            result = sp.run([args.sim, "--elf", elf, "--wait", str(wait), "--cycles",
                             "2000000", "--signature", sig], stderr=fd, timeout=args.signature_timeout)
        ok = result.returncode == 0 and sig.stat().st_size > 0 and (
            sig.read_bytes() == elf.with_suffix(".signature").read_bytes())
        return elf.stem, wait, "PASS" if ok else "FAIL"

    tests = []
    for elf in sorted(args.act.glob("*.elf")):
        desc = sp.check_output(["riscv64-unknown-elf-readelf", "-A", elf], text=True)
        if "_zcb" in desc:
            print("excluded Zcb", elf.stem)
            continue
        tests.extend((elf, w) for w in (0, 5))
    if not tests:
        raise ValueError("empty ISA test directory")
    with ThreadPoolExecutor(args.jobs) as pool, (args.out / "gate.tsv").open("w") as report:
        passed = 0
        for name, wait, status in pool.map(check, tests):
            print(name, wait, status, file=report, sep="\t", flush=True)
            if status == "PASS":
                passed += 1
            else:
                print(name, wait, status, flush=True)
        print(passed, "of", len(tests), "Spike signatures")
        if passed != len(tests):
            raise SystemExit(1)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--sim", type=Path, default=PROJECT / "build/hart/VSummitHart")
    parser.add_argument("--out", type=Path, default=PROJECT / "build/gate")
    parser.add_argument("--act", type=Path, help="directory of paired .elf and .signature files")
    parser.add_argument("--pmp", action="store_true",
                        help="use guard.py's explicit supervisor grant and protection checks")
    parser.add_argument("--jobs", type=int, default=3)
    parser.add_argument("--signature-timeout", type=int, default=90, metavar="SECONDS",
                        help="host wait per signature, independent of the simulated cycle limit")
    parser.add_argument("--single-retire", action="store_true", help="check the protected single-retire hart with --pmp")
    args = parser.parse_args()
    if args.signature_timeout <= 0:
        parser.error("--signature-timeout must be positive")
    if args.single_retire and not args.pmp:
        parser.error("--single-retire needs --pmp")
    args.out.mkdir(parents=True, exist_ok=True)
    directed(args, "rv64_directed")
    if args.pmp:
        import sys
        run(sys.executable, Path(__file__).with_name("guard.py"), args.out / "guard", args.sim,
            *(["--single-retire"] if args.single_retire else []))
    else:
        directed(args, "sv39")
    if args.act:
        signatures(args)
