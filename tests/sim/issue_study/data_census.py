"""Count adjacent data pairs only on complete matching D7 retirement streams."""
import argparse
import csv
from hashlib import sha256
import json
from pathlib import Path
import subprocess
import tempfile


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("out", type=Path)
    p.add_argument("--saved", type=Path, required=True, help="D7 <name>.raw files from drain_sim")
    p.add_argument("--study", type=Path, default=Path(__file__).resolve().parents[1] / "build/study")
    args = p.parse_args()
    d7, refs = (json.loads((args.study / (f+".json")).read_text()) for f in ("drain", "measurements"))
    if len(d7) != 22 or d7.keys() != refs.keys():
        raise ValueError("Expected the complete RV32I suite")
    rows = []
    with tempfile.TemporaryDirectory() as tmp:
        tool = Path(tmp) / "pairs"
        subprocess.run(["c++", "-O3", "-std=c++17", Path(__file__).with_name("data_pairs.cpp"),
                        "-o", tool], check=True)
        for name, r in sorted(d7.items()):
            checksum = sha256()
            with (args.saved / (name+".raw")).open("rb") as f:
                with subprocess.Popen([tool], stdin=subprocess.PIPE, stdout=subprocess.PIPE) as proc:
                    with proc.stdin:
                        while block := f.read(1 << 20):
                            checksum.update(block)
                            proc.stdin.write(block)
                    output = proc.stdout.read().decode()
                    if proc.wait():
                        raise ValueError(f"Truncated stream for {name}")
                if f.tell() != 28*r["retired"] or checksum.hexdigest() != r["trace"] or (
                        refs[name]["1"]["trace"] != r["trace"]):
                    raise ValueError(f"Trace mismatch for {name}")
            for family, retired, sites, dynamic, same in csv.reader(output.splitlines()):
                if int(retired) != r["retired"] or not 0 <= int(same) <= int(dynamic) <= int(retired):
                    raise ValueError(f"Count mismatch for {name}")
                rows.append([name, family, retired, sites, dynamic, same, r["trace"]])
            print(name, r["retired"], flush=True)
    with args.out.open("w", newline="") as f:
        writer = csv.writer(f, lineterminator="\n")
        writer.writerow(("name", "family", "retired", "sites", "dynamic", "overwrite", "trace"))
        writer.writerows(rows)


if __name__ == "__main__":
    main()
