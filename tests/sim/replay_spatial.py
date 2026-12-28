#!/usr/bin/env python3
"""Relink a signature-only observer against either archived one-thread Spatial control.

The benchmark executable and the generated hardware stay untouched. See REPLAY.md.
"""
from argparse import ArgumentParser
from collections import Counter
from hashlib import sha256
import difflib
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess as sp

# Revision -> generator preset, simulator source, raw firtool 1.162 input manifest.
CASES = {
    "fccd777af02b52c540caac32c057196ec56997b3": (
        "hierarchy", "8fa202dddf325d989246894f96328e63738091538c1d30b73be3c1569d7d1530",
        "3f1428d236db48354985ff1050939c34e4a55dd0f685f8dad2e1c8559a0b8ae2"),
    "c6e588b799e3e8bd6ed3a1efadb1f8d1115a52a2": (
        "read-pair", "98d8cf602ad568b507abc5bf2c5e0b4541d82c8beba22795ae38e571f0ade365",
        "e09472f41cfc4a6952d73d6ccfbaea0f8490de2c49ed8224f5f7696b925a99f9"),
}
EVENT = re.compile(r"^core\s+0: (\d) (0x[\da-f]+) \((0x[\da-f]+)\)(.*)")
JUMP = (0xff9ff06f, 0xbfe5)  # jal x0,-8 or c.j -8


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def manifest(files):
    return sha256("".join(f"{digest(p)}  {p.name}\n" for p in files).encode()).hexdigest()


def exit_record(lines):
    """Require the complete recorded suffix to repeat SW, jump, AUIPC."""
    events = [(int(m[1]), int(m[2], 16), int(m[3], 16), m[4])
              for line in lines if (m := EVENT.match(line))]
    i = next((j for j, x in enumerate(events)
              if x[3].endswith(" 0x00000001") and x[2] & 0x1fff07f == 0x13a023), -1)
    require(0 < i < len(events) - 1, "missing host loop")
    u, s, j = events[i-1:i+2]
    require(u[0] == s[0] == j[0] == 3 and u[2] & 4095 == 0x397, "expected M-mode AUIPC x7")
    require(j[1] == s[1] + 4 == u[1] + 8 and j[2] in JUMP and not j[3].strip(), "bad jump")
    rd, dst = u[3].split()
    kind, addr, value = s[3].split()
    require(kind == "mem" and int(value, 16) == 1 and rd == "x7", "bad exit operands")
    register = int(dst, 16)
    require(register == u[1] + ((u[2] & 0xfffff000) ^ 0x80000000) - 0x80000000, "bad AUIPC result")
    displacement = ((s[2] >> 25) << 5) | ((s[2] >> 7) & 31)
    require(int(addr, 16) == register + (displacement ^ 2048) - 2048, "bad SW address")
    require(all(event == (s, j, u)[offset % 3] for offset, event in enumerate(events[i:])),
            "unexpected event after mailbox")
    return u[1], u[2], register, s[2], j[2], int(addr, 16)


def prepare(act, out):
    """Check the fixed ELF and signature corpus before extracting any termination records."""
    images = sorted(act.glob("*.elf"))
    expected = "4ca56c33108526ecd4e326e7d7b0cafb2a0ec21b6ef134ebc363184d6a9c2b4a"
    require(manifest(images + sorted(act.glob("*.signature"))) == expected, "different ACT3 corpus")
    lines, counts = [], Counter()
    for elf in images:
        attributes = sp.check_output(["riscv64-unknown-elf-readelf", "-A", elf], text=True)
        if "_zcb" in attributes:
            continue
        with gzip.open(elf.with_suffix(".trace.gz"), "rt") as trace:
            record = exit_record(trace)
        dest = out / (elf.stem + ".record")
        dest.write_text(" ".join(f"{word:x}" for word in record) + "\n")
        lines.append(f"{elf.stem} {digest(elf)} {digest(dest)}\n")
        counts[record[4]] += 1
    require(counts == {JUMP[0]: 126, JUMP[1]: 33}, "unexpected exit coverage")
    require(sha256("".join(lines).encode()).hexdigest() == "cd9db3983b84dc0a6679eb90766ff8e2a93d733ffcf3adbc3d5f26aef7bbf051", "changed reference loops")
    (out / "records.sha256").write_text("".join(lines))


def instrument(original):
    """Insert passive checks at the existing acceptance and retirement points."""
    def insert(text, anchor, extra):
        require(text.count(anchor) == 1, "unexpected driver layout")
        return text.replace(anchor, extra + anchor)

    prefix = "    while (cycles<limit && !visible"
    code = insert(original, prefix, Path(__file__).with_name("replay_exit.inc").read_text())
    code = code.replace(prefix, "    while (cycles<limit && (!visible || (record && needs_ack()))")
    code = insert(code, "            soc.accept(p.address,1u<<p.size,p.write,p.data);", """
            if (record && p.write && j<8) {
                auto &q=pending[j];
                check(q.live && q.addr==p.address && q.value==p.data,"unexpected writeback");
                q.live=false;
            }
""".lstrip("\n"))
    code = insert(code, "            if (done[h]) {", """
            if (record && c.store) {
                auto &q=pending[(c.addr>>3)&7];
                check(!q.live,"overwrote unacknowledged write");
                q={true,c.addr,c.value};
            }
            if (record && done[h]) {
                loop.consume(c);
                continue;
            }
""".lstrip("\n"))
    code = insert(code, "                exitval=c.value;done[h]=cycles+1;",
                  "                if (record) loop.consume(c);\n")
    code = insert(code, "        d.clock=1;d.eval();++cycles;",
                  "        if (record && visible && !mailbox) mailbox=cycles+1;\n")
    return insert(code, "    if (sig) soc.signature(sig);", r"""
    if (record) {
        check(!needs_ack() && mailbox,"unacknowledged committed data");
        fprintf(stderr,"mailbox edge %lu extra drain %lu\n",mailbox,cycles-mailbox);
        check(loop.seen && visible==1 && exitval==1,"host write must drain");
        fprintf(stderr,"verified host events %lu\n",loop.seen);
    }
""".lstrip("\n"))


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path, help="fresh replay_build.py export after build-spatial.sh")
    parser.add_argument("act", type=Path, help="pinned Spike .elf, .signature and .trace.gz directory")
    parser.add_argument("out", type=Path, help="unused POSIX output directory")
    parser.add_argument("--jobs", type=int, default=2)
    args = parser.parse_args()
    root, act, out = (x.resolve() for x in (args.root, args.act, args.out))
    revision = json.loads((root / "source.json").read_text())["revision"]
    require(revision in CASES, "only Cache and ReadPair are supported")
    preset, driver, rtl = CASES[revision]
    sim = root / "tests/sim/summit"
    core = root / "rtl/SummitNyte/rv64gc"
    build = core / "build" / preset
    require(digest(sim / "spatial.cpp") == driver, "changed simulator")
    require(manifest(sorted((core / "generated" / preset).glob("*.sv"))) == rtl, "changed RTL")
    sp.run(["python3", "-B", Path(__file__).with_name("replay_build.py"), "--check", root], check=True)
    files = ["VSpatial", "VSpatial__ALL.a", "verilated.o", "verilated_threads.o"]
    before = {f: digest(build / f) for f in files}
    out.mkdir(parents=True)
    prepare(act, out)
    old = (sim / "spatial.cpp").read_text()
    new = instrument(old)
    (out / "observe.cpp").write_text(new)
    diff = difflib.unified_diff(old.splitlines(True), new.splitlines(True), "spatial.cpp", "observe.cpp")
    (out / "change.diff").write_text("".join(diff))
    include = Path(os.environ.get("VERILATOR_ROOT", "/usr/share/verilator")) / "include"
    sp.run(["g++", "-I.", f"-I{sim}", f"-I{include}", f"-I{include}/vltstd",
            "-DVM_COVERAGE=0", "-DVM_SC=0", "-DVM_TIMING=0", "-DVM_TRACE=0",
            "-DVM_TRACE_FST=0", "-DVM_TRACE_VCD=0", "-faligned-new", "-fcf-protection=none",
            "-DTHREADS=1", "-DBANKS=8", "-DRECORDS=16", "-std=c++17", "-O2",
            out / "observe.cpp", "verilated.o", "verilated_threads.o", "VSpatial__ALL.a",
            "-pthread", "-lpthread", "-latomic", "-o", out / "observer"], cwd=build, check=True)
    wrapper = out / "compare"
    wrapper.write_text(r'''#!/bin/bash
set -eo pipefail
here=$(dirname "$0")
unset MATCHED_ACT3_EXIT
if [[ " $* " == *" --signature "* ]]; then
    test "$1" = --elf
    elf=$(basename "$2" .elf)
    export MATCHED_ACT3_EXIT="$here/$elf.record"
    read -r e sha record < <(awk -v name="$elf" '$1==name' "$here/records.sha256")
    [[ "$elf" = "$e" && $(sha256sum "$2"|cut -d' ' -f1) = "$sha" ]]
    [[ $(sha256sum "$MATCHED_ACT3_EXIT"|cut -d' ' -f1) = "$record" ]]
fi
exec "$here/observer" "$@"
''')
    wrapper.chmod(0o700)
    gate = out / "signatures"
    sp.run(["python3", "-Bu", sim / "regression.py", "--sim", wrapper, "--out", gate,
            "--act", act, "--jobs", str(args.jobs)], cwd=root, check=True)
    rows = [line.split() for line in (gate / "gate.tsv").read_text().splitlines()]
    wanted = {(f.stem, w, "PASS") for f in out.glob("*.record") for w in ("0", "5")}
    require(len(rows) == 318 and set(map(tuple, rows)) == wanted, "incomplete gate")
    drains = Counter()
    for name, wait, _ in rows:
        report = (gate / f"{name}.{wait}.log").read_text()
        delay, = re.findall(r"mailbox edge \d+ extra drain (\d+)", report)
        require("verified host events " in report, "missing epilogue check")
        drains[wait, int(delay)] += 1
    require(before == {f: digest(build / f) for f in files}, "simulator changed during replay")
    (out / "objects.json").write_text(json.dumps(before, indent=2) + "\n")
    print("Verified signature counts by wait and extra drain clocks", sorted(drains.items()))


if __name__ == "__main__":
    main()
