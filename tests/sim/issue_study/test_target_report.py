"""Sanity checks for redirect attribution, elapsed time and Chapter 19 replay paths."""
import csv
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest

from retirement import measure
from target_report import COUNTERS, TARGETS, counters, metrics


class TargetTests(unittest.TestCase):
    def test_returns(self):
        run = dict.fromkeys(COUNTERS + TARGETS, 0)
        run.update(conditional=2, branches=2, jalr=6, returns=5, btbHit=3, btbWrong=1,
                   returnHit=2, returnWrong=1, rasHit=2, rasWrong=1, branchMiss=1, jalrMiss=3,
                   retired=8, cycles=14, redirects=4, group0=6, group1=8)
        self.assertEqual(counters(run, run, False)["jalrMiss"], 3)
        for k in ("btbWrong", "rasWrong", "redirects", "retired", "cycles", "jalrMiss"):
            with self.assertRaises(ValueError):
                counters(dict(run, **{k: run[k] + 1}), run, False)

    def test_elapsed_time(self):
        # 20% less work in cycles can still take longer at a slower clock.
        clocks = dict(sustained=dict(r2r=600), design=dict(r2r=800))
        results = metrics(dict(retired=400, cycles=800, redirects=20), clocks, "design", 1000)
        self.assertEqual(float(results["ms"]), 0.00064)
        self.assertEqual(float(results["speedup"]), 0.9375)
        self.assertEqual(float(results["mpki"]), 50)

    @unittest.skipUnless("ILP" in os.environ and "IMAGES" in os.environ, "Set ILP and IMAGES")
    def test_layout(self):
        with (Path(os.environ["ILP"]) / "observations.csv").open() as f:
            ref = next(r for r in csv.DictReader(f)
                       if r["build"] == "o1" and r["program"] == "dhrystone")
        b = Path(os.environ["IMAGES"]) / "o1"
        img = b / "dhrystone.bin"
        if not img.is_file():
            img = b / "dhrystone/code.bin"
        sim = Path(__file__).resolve().parents[1] / "build"
        with TemporaryDirectory() as d:
            root = Path(d)
            folder = root / "o1/dhrystone"
            folder.mkdir(parents=True)
            (folder / "code.bin").symlink_to(img.resolve())
            args = SimpleNamespace(images=root, out=root, sim=sim / "btb_sim", probe_o1=False)
            baseline = measure(ref, args)
            args.sim = sim / "btbif_sim"
            self.assertEqual(measure(ref, args), baseline)
            with self.assertRaisesRegex(ValueError, "commit mismatch"):
                measure(dict(ref, trace_sha256="0" * 64), args)


if __name__ == "__main__":
    unittest.main()
