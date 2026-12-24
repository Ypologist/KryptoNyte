"""Quick end-to-end controls for the retirement study, including invalid evidence."""
import csv
import os
from pathlib import Path
from types import SimpleNamespace
import tempfile
import unittest

from retirement import measure
from retirement_sanity import execution_summary


class RetirementTests(unittest.TestCase):
    def test_empty_cycles_split_streaks(self):
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "trace"
            path.write_text("cycle retire_pcs\n1 0,4,8,c,\n2 -\n3 10,14,18,1c,\n")
            groups = dict(group0=1, group1=0, group2=0, group3=0, group4=2)
            self.assertEqual(execution_summary(path, groups), 1)
            path.write_text("cycle retire_pcs\n1 0,4,8,c,\n3 10,14,18,1c,\n")
            with self.assertRaisesRegex(AssertionError, "nonconsecutive"):
                execution_summary(path, groups)

    @unittest.skipUnless(all(k in os.environ for k in ("ILP", "W", "IMAGES")),
                         "Set ILP, W and IMAGES after building the simulators and observer")
    def test_dhrystone(self):
        with (Path(os.environ["ILP"]) / "observations.csv").open() as f:
            r = next(row for row in csv.DictReader(f)
                     if row["build"] == "o1" and row["program"] == "dhrystone")
        build = Path(__file__).resolve().parents[1] / "build"
        with tempfile.TemporaryDirectory() as d:
            args = SimpleNamespace(images=Path(os.environ["IMAGES"]), out=Path(d),
                                   sim=build / "drain_sim", probe_o1=False)
            self.assertEqual(measure(r, args)["cycles"], int(r["cycles"]))
            with self.assertRaisesRegex(ValueError, "commit mismatch"):
                measure(dict(r, trace_sha256="0" * 64), args)
            args.sim = build / "sustained_sim"
            ordinary = measure(r, args)
            args.probe_o1 = True
            (args.out / "o1-dhrystone.probe").write_text("stale")
            with self.assertRaisesRegex(ValueError, "retirement_probe"):
                measure(r, args)
            args.sim = Path(os.environ["W"]) / "bin/probe"
            observed = measure(r, args)
            self.assertLessEqual(ordinary.items(), observed.items())
            self.assertGreater(int(observed["exchanges"]), 0)
            self.assertLessEqual(int(observed["exchanges"]), int(observed["promises"]))


if __name__ == "__main__":
    unittest.main()
