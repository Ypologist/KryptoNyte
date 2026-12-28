"""Small, data-free checks for the trace boundary and two different hashes."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import audit


def retired(cycle, pc, word=0x00000013, dest="x0"):
    return f"{cycle} 0 3 {pc:016x} {word:08x} {dest} 0000000000000000 00\n"


class Value(unittest.TestCase):
    def scan(self, *rows):
        with TemporaryDirectory() as tmp:
            f = Path(tmp) / "events"
            f.write_text("".join(rows))
            return audit.interval(f, 4, 12)

    def test_shared_cycle_and_last_excluded(self):
        x = self.scan(retired(3, 0), retired(3, 4), retired(3, 8), retired(20, 12))
        self.assertEqual([x[k] for k in ("retired", "work", "clocks", "first", "last")],
                         [4, 2, 1, 3, 3])

    def test_duplicate_start(self):
        with self.assertRaises(ValueError):
            self.scan(retired(1, 4), retired(2, 4), retired(3, 12))

    def test_wrong_order(self):
        for rows in ((retired(1, 12), retired(2, 4)), (retired(1, 4),),
                     (retired(4, 4), retired(2, 8), retired(9, 12))):
            with self.assertRaises(ValueError):
                self.scan(*rows)

    def test_cycle_change_and_data_change(self):
        base = self.scan(retired(1, 4), retired(2, 8), retired(9, 12))
        slow = self.scan(retired(1, 4), retired(5, 8), retired(9, 12))
        bad = self.scan(retired(1, 4), retired(2, 8, 0x00000093, "x1"), retired(9, 12))
        self.assertEqual(base["events"], slow["events"])
        self.assertNotEqual(base["trace"], slow["trace"])
        self.assertNotEqual(base["events"], bad["events"])
        self.assertNotEqual(base["clocks"], slow["clocks"])

    def test_scalar_load_classes(self):
        for w in (0x00002083, 0x00003283, 0x4000, 0x6000, 0x4082, 0x6082):
            self.assertEqual(audit.kind(w), "int")
        for w in (0x00002087, 0x00003007, 0x2000, 0x2002):
            self.assertEqual(audit.kind(w), "fp")
        for w in (0x00003003, 0x00000013, 0x00003023, 0xc000, 0xa002):
            self.assertEqual(audit.kind(w), "other")

    def test_separate_whole_and_inner(self):
        x = self.scan(retired(1, 0, 0x6000, "x8"), retired(2, 4, 0x2000, "f8"),
                      retired(3, 8, 0x6082, "x1"), retired(6, 12, 0x2000, "f8"))
        self.assertEqual([x[k] for k in ("intLoad", "fpLoad", "roiInt", "roiFp")],
                         [2, 2, 1, 1])

    def test_pair_rejects_different_program_or_stream(self):
        a = dict.fromkeys(("sim", "elf", "reference", "events", "retired", "begin", "end",
                           "startIndex", "stopIndex", "work", "intLoad", "fpLoad", "roiInt",
                           "roiFp"), 1)
        for field in a:
            with patch.object(audit, "collect", side_effect=[a, {**a, field: 2}]):
                with self.assertRaises(ValueError):
                    audit.pair("test", Path(), Path())

    def test_positive_target_does_not_imply_prediction(self):
        self.assertEqual(audit.kind(0x6002), "other")  # reserved C.LDSP x0
        self.assertEqual(audit.kind(0x00002003), "other")  # LW x0
        self.assertEqual(audit.kind(0x00002007), "fp")  # FLW f0
