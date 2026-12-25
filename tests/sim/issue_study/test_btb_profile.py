"""Compare the target replay against independent ordered-dictionary LRU tables."""
from collections import Counter, OrderedDict
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
import btb_profile as profile


def simulate(events, entries, ways):
    banks = [OrderedDict() for _ in range(entries // ways)]
    all_tags = OrderedDict()
    seen = set()
    for phase in ("cold", "warm"):
        result = Counter()
        for pc, target in events:
            bank = banks[(pc // 4) % len(banks)]
            if pc in bank:
                result["hits"] += 1
                result["correct" if bank[pc] == target else "wrong_target"] += 1
            elif pc not in seen:
                result["cold"] += 1
            elif pc in all_tags:
                result["conflict"] += 1
            else:
                result["capacity"] += 1
            for table, limit in ((bank, ways), (all_tags, entries)):
                table[pc] = target
                table.move_to_end(pc)
                if len(table) > limit:
                    table.popitem(last=False)
            seen.add(pc)
        yield phase, result


class TargetReplay(unittest.TestCase):
    def test_lru_and_validation(self):
        # Each site executes JALR x0,0(x1). The preceding load supplies
        # the next PC. Link addresses, hot conflicts and repeated targets
        # exercise a stale hit even in a large fully associative table.
        with tempfile.TemporaryDirectory() as folder:
            p = Path(folder)
            exe = p / "profile"
            subprocess.run(["g++", "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror",
                            Path(__file__).with_name("btb_profile.cpp"), "-o", exe], check=True)
            nodes = [0, 16, 0, 16, 0, 32, 0, *range(1, 600), 0, 16, 0, 16, 0, 601]
            records, events = [], []
            base = 0x80000000
            for i, j in zip(nodes, nodes[1:]):
                pc, target = base + 8*i, base + 8*j
                records.extend([(pc, 0x2083, 1, target, 0, 0, 0),
                                (pc + 4, 0x8067, 0, 0, 0, 0, 0)])
                events.append((pc + 4, target))
            records.append((target, 0x2023, 0, 0, 0, 15, 0))
            f = p / "trace"
            f.write_bytes(b"".join(struct.pack("<7I", *r) for r in records))
            subprocess.run([exe, f, p], check=True, capture_output=True)
            rows = profile.read(p / "sweep.csv")
            self.assertEqual(len(rows), 64)
            for row in rows:
                size, ways = int(row["entries"]), int(row["ways"])
                ref = dict(simulate(events, size, ways))[row["phase"]]
                for k in ("hits", "correct", "wrong_target", "capacity", "conflict", "cold"):
                    self.assertEqual(int(row[k]), ref[k], (row, k))
            f.write_bytes(f.read_bytes()[:-1])
            self.assertNotEqual(subprocess.run([exe, f, p], capture_output=True, cwd=p).returncode, 0)


if __name__ == "__main__":
    unittest.main()
