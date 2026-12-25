"""Small arithmetic examples with synthetic counts. No RTL measurements."""
import unittest
from summary import MIXES, compare, tasks


class SummaryTest(unittest.TestCase):
    def setUp(self):
        names = sorted(set(sum(MIXES.values(), [])))
        self.manifest = {name: {"sha256": "unused"} for name in names + [f"toy{i}" for i in range(22-len(names))]}
        self.clocks = {f"simul{n}": dict(r2r=1000*n, overall=2000*n, um2=1e6*n) for n in (1, 2, 4)}
        self.records = []
        for key, n, jobs in tasks(self.manifest):
            length = {1: 10, 2: 15, 4: 25}[n]
            totals = dict(cycles=length, retired=4*n, issued=5*n, mixed=0, contested=0, transfers=n)
            rows = [dict(hart=h, name=name, cycles=length, retired=4, longestGap=2) for h, name in enumerate(jobs)]
            self.records.append(dict(key=key, harts=n, totals=totals, rows=rows))

    def test_equal_work(self):
        jobs, batches, totals = compare(self.records, self.clocks, self.manifest)
        self.assertEqual((len(jobs), len(batches), len(totals)), (202, 94, 81))
        suite = [r for r in totals if r["cohort"] == "suite"]
        self.assertEqual([r["cycles"] for r in suite], [40*22, 30*22, 25*22])
        self.assertEqual([r["retired"] for r in suite], [352]*3)
        self.assertEqual([r["repeats"] for r in suite], [4, 2, 1])
        self.assertAlmostEqual(suite[1]["aggregate_ipc"], 8/15)
        self.assertAlmostEqual(suite[1]["cycle_speedup"], 4/3)
        self.assertAlmostEqual(suite[1]["r2r_speedup"], 2/3)
        self.assertAlmostEqual(suite[1]["MIPS_per_mm2"], (8/15)*500/2)
        self.assertAlmostEqual(suite[1]["r2r_ms"], 30*22*2000/1e9)
        self.assertAlmostEqual(suite[1]["all_ms"], 30*22*4000/1e9)

    def test_service_excludes_batch_queueing(self):
        key = "mix-control-2-2"
        record = next(r for r in self.records if r["key"] == key)
        record["rows"][0]["cycles"] = 10
        jobs, batches, totals = compare(self.records, self.clocks, self.manifest)
        job = next(r for r in jobs if r["batch"] == key and not r["hart"])
        self.assertEqual((job["projected_start_cycle"], job["projected_finish_cycle"]), (15, 25))
        self.assertEqual((job["cycle_slowdown"], job["time_slowdown"]), (1, 2))
        pair = next(r for r in batches if r["batch"] == key)
        self.assertAlmostEqual(pair["jain"], 25/26)
        self.assertEqual(pair["max_time_slowdown"], 3)
        cohort = next(r for r in totals if r["cohort"] == "mix-control" and r["harts"] == 2)
        self.assertEqual((cohort["repeats"], cohort["cycles"], cohort["jobs"]), (1, 30, 4))

    def test_reject_unequal_work(self):
        next(r for r in self.records if r["harts"] == 2)["totals"]["retired"] += 1
        with self.assertRaisesRegex(ValueError, "Unequal work"):
            compare(self.records, self.clocks, self.manifest)


if __name__ == "__main__":
    unittest.main()
