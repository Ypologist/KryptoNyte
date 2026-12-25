#!/usr/bin/env python3
"""Build/run the applicable local ACT3 tests for an RV64GC reference."""
from __future__ import annotations

import argparse
import gzip
import pathlib
import re
import subprocess
import time
import yaml

GROUPS = {"I", "M", "A", "C", "F", "D", "D_Zcd", "hints", "privilege", "vm_sv39"}
ALLOWED_MULTI = {"Zicsr", "Zifencei", "Zca", "Zcd"}


def pack_trace(trace: pathlib.Path) -> None:
    if trace.exists():
        with trace.open("rt", errors="replace") as src:
            lines = [next(src, "") for _ in range(30)]
        with gzip.open(trace.with_suffix(".trace.gz"), "wt", compresslevel=6) as dst:
            dst.writelines(lines)
            dst.write("[trace clipped to first 30 lines]\n")
        trace.unlink()


def pick_group(key: str) -> tuple[str, str] | None:
    match = re.search(r"/(rv(?:32|64)i_m)/([^/]+)/src/(.+\.S)$", key)
    if not match:
        return None
    root, group, _ = match.groups()
    if group not in GROUPS:
        return None
    # The old suite shares some RV64 F/D tests under rv32i_m; RISCOF's
    # selected ISA and XLEN make them valid for this RV64 configuration.
    if root == "rv32i_m" and group not in {"F", "D"}:
        return None
    return root, group


def isa_is_rv64gc(isa: str) -> bool:
    if not isa.startswith("RV64"):
        return False
    pieces = isa[4:].split("_")
    base = pieces[0]
    if not base or set(base) - set("IMAFDC"):
        return False
    if "I" not in base:
        return False
    multi = set(pieces[1:])
    return not (multi - ALLOWED_MULTI)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--testlist", required=True, type=pathlib.Path)
    ap.add_argument("--act3-repo", required=True, type=pathlib.Path)
    ap.add_argument("--out", required=True, type=pathlib.Path)
    ap.add_argument("--compile-timeout", type=float, default=120.0)
    ap.add_argument("--spike-timeout", type=float, default=10.0)
    ap.add_argument("--list-only", action="store_true")
    args = ap.parse_args()

    repo = args.act3_repo.expanduser().resolve()
    out = args.out.expanduser().resolve()
    tests = yaml.safe_load(args.testlist.expanduser().read_text())
    selected = []
    for key, item in tests.items():
        source_key = str(key)
        group_info = pick_group(source_key)
        if group_info is not None and isa_is_rv64gc(str(item.get("isa", ""))):
            selected.append((group_info[0], group_info[1], source_key, item))
    selected.sort(key=lambda row: (row[0], row[1], row[2]))
    counts: dict[str, int] = {}
    for root, group, _, _ in selected:
        bucket = f"{root}_{group}"
        counts[bucket] = counts.get(bucket, 0) + 1
    print(f"selected={len(selected)}")
    for bucket, count in sorted(counts.items()):
        print(f"{bucket}\t{count}")
    if not selected:
        raise SystemExit("no matching RV64 tests")
    if args.list_only:
        return 0

    plugin = repo / "riscof-plugins/rv64/spike_simple"
    suite = repo / "riscv-test-suite"
    if out.exists() and any(out.iterdir()):
        raise SystemExit("use an empty reference directory to avoid stale signatures")
    out.mkdir(parents=True, exist_ok=True)
    rows = []
    start = time.time()
    for index, (root, group, source_key, item) in enumerate(selected, 1):
        source = pathlib.Path(item["test_path"]).expanduser().resolve()
        bucket = f"{root}_{group}"
        label = source.relative_to(suite).as_posix()
        stem = source.stem
        test_dir = out / bucket / source.relative_to(suite).parent / stem
        test_dir.mkdir(parents=True, exist_ok=True)
        elf = test_dir / "test.elf"
        sig = test_dir / "test.signature"
        trace = test_dir / "test.trace"
        compile_cmd = [
            "riscv64-unknown-elf-gcc", f"-march={str(item['isa']).lower()}",
            "-mabi=lp64", "-static", "-mcmodel=medany", "-fvisibility=hidden",
            "-nostdlib", "-nostartfiles", "-g",
            *[f"-D{macro}" for macro in item["macros"]],
            f"-T{plugin / 'env/link.ld'}",
            f"-I{plugin / 'env'}", f"-I{suite / 'env'}",
            str(source), "-o", str(elf),
        ]
        try:
            comp = subprocess.run(compile_cmd, cwd=test_dir, text=True,
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                  timeout=args.compile_timeout)
        except subprocess.TimeoutExpired:
            rows.append((bucket, label, "COMPILE_TIMEOUT", "gcc timeout"))
            print(f"[{index}/{len(selected)}] {bucket}/{stem}: COMPILE_TIMEOUT", flush=True)
            continue
        if comp.returncode:
            rows.append((bucket, label, "COMPILE_FAIL", (comp.stderr or "")[-800:]))
            print(f"[{index}/{len(selected)}] {bucket}/{stem}: COMPILE_FAIL", flush=True)
            continue
        run_cmd = [
            "spike", "-m256", "--isa=rv64gc", "--priv=msu",
            "--log-commits", f"--log={trace}",
            f"+signature={sig}", "+signature-granularity=8", str(elf),
        ]
        try:
            run = subprocess.run(run_cmd, cwd=test_dir, text=True,
                                 stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                 timeout=args.spike_timeout)
        except subprocess.TimeoutExpired:
            pack_trace(trace)
            rows.append((bucket, label, "SPIKE_TIMEOUT", f"exceeded {args.spike_timeout}s"))
            print(f"[{index}/{len(selected)}] {bucket}/{stem}: SPIKE_TIMEOUT", flush=True)
            continue
        ok = run.returncode == 0 and sig.is_file() and sig.stat().st_size > 0
        if not ok:
            sig.unlink(missing_ok=True)
        status = "PASS" if ok else "SPIKE_FAIL"
        detail = (run.stdout + run.stderr)[-800:]
        rows.append((bucket, label, status, detail))
        pack_trace(trace)
        print(f"[{index}/{len(selected)}] {bucket}/{label}: {status}", flush=True)

    (out / "summary.tsv").write_text(
        "bucket\ttest\tstatus\tdetail\n" +
        "".join(f"{a}\t{b}\t{c}\t{d.replace(chr(9), ' ').replace(chr(10), ' | ')}\n"
                for a, b, c, d in rows)
    )
    print(
        f"finished={len(rows)} pass={sum(r[2] == 'PASS' for r in rows)} "
        f"compile_fail={sum(r[2] == 'COMPILE_FAIL' for r in rows)} "
        f"compile_timeout={sum(r[2] == 'COMPILE_TIMEOUT' for r in rows)} "
        f"spike_fail={sum(r[2] == 'SPIKE_FAIL' for r in rows)} "
        f"spike_timeout={sum(r[2] == 'SPIKE_TIMEOUT' for r in rows)} "
        f"seconds={time.time() - start:.1f}"
    )
    print(out / "summary.tsv")
    return int(any(row[2] != "PASS" for row in rows))


if __name__ == "__main__":
    raise SystemExit(main())
