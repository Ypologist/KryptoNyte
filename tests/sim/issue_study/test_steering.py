"""Compare the early-fetch observer against ordinary Verilator counters."""
import csv
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest

from retirement import measure


class SteeringProbeTest(unittest.TestCase):
    @unittest.skipUnless(all(k in os.environ for k in ("ILP", "IMAGES", "W")),
                         "Set ILP, IMAGES and W after building the observer")
    def test_control_and_wrong_hint(self):
        with (Path(os.environ["ILP"]) / "observations.csv").open() as f:
            reference = {(r["build"], r["program"]): r for r in csv.DictReader(f)}
        build = Path(__file__).resolve().parents[1] / "build"
        for key in (("o1", "dhrystone"), ("o3", "dhrystone"), ("o1", "rv32i_bench")):
            with self.subTest(key=key), TemporaryDirectory() as folder:
                args = SimpleNamespace(images=Path(os.environ["IMAGES"]), out=Path(folder),
                                       sim=build / "ahead_sim", probe_o1=False)
                ordinary = measure(reference[key], args)
                args.probe_o1 = True
                args.sim = Path(os.environ["W"]) / "bin/probe"
                observed = measure(reference[key], args)
                self.assertLessEqual(ordinary.items(), observed.items())
                self.assertEqual(int(observed["cleanup"]), observed["redirects"])
                for name, count in (("unresolved", 33), ("resolved", 5)):
                    self.assertEqual(sum(int(observed[f"{name}{i}"]) for i in range(count)),
                                     ordinary["cycles"]-ordinary["redirects"])
                self.assertEqual(ordinary["recoveryBubbles"],
                                 13*ordinary["redirects"]-ordinary["earlyUsed"])
                if key[1] == "rv32i_bench":
                    self.assertEqual(ordinary["earlyWrong"], 3)
                    self.assertGreater(int(observed["resolved2"]), 0)


if __name__ == "__main__":
    unittest.main()
