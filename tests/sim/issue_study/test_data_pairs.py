"""Black-box checks for the seven-word retirement data_pairs CLI."""
import pathlib
import struct
import subprocess
import tempfile
import unittest


SOURCE = pathlib.Path(__file__).with_name("data_pairs.cpp")


def r_type(op, rd, f3, rs1, rs2, f7=0):
    return (f7 << 25) | (rs2 << 20) | (rs1 << 15) | (f3 << 12) | (rd << 7) | op


def i_type(op, rd, f3, rs1, imm):
    return ((imm & 0xfff) << 20) | (rs1 << 15) | (f3 << 12) | (rd << 7) | op


def shift(rd, rs1, amount, arithmetic=False, left=False):
    return r_type(0x13, rd, 1 if left else 5, rs1, amount,
                  0x20 if arithmetic else 0)


def record(pc, insn):
    # pc, instruction, then the five unused words in the established record.
    return struct.pack("<7I", pc, insn, 0, 0, 0, 0, 0)


class DataPairsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.exe = pathlib.Path(cls.tmp.name) / "data_pairs"
        subprocess.run(["g++", "-std=c++17", "-O2", str(SOURCE), "-o", str(cls.exe)],
                       check=True, capture_output=True, text=True)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def run_records(self, records):
        result = subprocess.run([str(self.exe)], input=b"".join(records),
                                capture_output=True, check=True)
        rows = {}
        for line in result.stdout.decode().splitlines():
            name, retired, sites, dynamic, same = line.split(",")
            rows[name] = tuple(map(int, (retired, sites, dynamic, same)))
        return rows

    def test_families_and_false_positives(self):
        # Positive pairs for every family; repeat one site to distinguish dynamic
        # frequency from unique PCs. Also cover both operand orders for scaled add.
        rec = []
        pc = 0x100
        def pair(first, second, at=None):
            nonlocal pc
            start = pc if at is None else at
            rec.extend((record(start, first), record(start + 4, second)))
            pc = start + 8

        pair((0x12345 << 12) | (5 << 7) | 0x37, i_type(0x13, 6, 0, 5, 7))
        pair((0x12345 << 12) | (5 << 7) | 0x17, i_type(0x13, 6, 0, 5, 7))
        pair(shift(5, 1, 2, left=True), r_type(0x33, 6, 0, 5, 7))
        pair(shift(5, 1, 3, left=True), r_type(0x33, 6, 0, 7, 5))  # swapped scaled-add inputs
        pair(r_type(0x33, 5, 0, 1, 2), i_type(3, 6, 2, 5, 8))
        pair(r_type(0x33, 5, 0, 1, 2), i_type(3, 6, 2, 5, 0))
        pair(shift(5, 1, 4, left=True), shift(6, 5, 4))
        pair(shift(5, 1, 16, left=True), shift(6, 5, 16))
        pair(shift(5, 1, 16, left=True), shift(6, 5, 16, arithmetic=True))
        pair(shift(5, 1, 24, left=True), shift(6, 5, 24))
        pair(shift(5, 1, 24, left=True), shift(6, 5, 24, arithmetic=True))
        # Same PC contributes two dynamic matches but only one site.
        pair((0x12345 << 12) | (5 << 7) | 0x37, i_type(0x13, 6, 0, 5, 1), at=0x500)
        pair((0x12345 << 12) | (5 << 7) | 0x37, i_type(0x13, 6, 0, 5, 2), at=0x500)
        # False-positive controls: zero register, discontinuous PC, wrong rd,
        # zero/oversized shifts, and unsupported load widths.
        pair((0x12345 << 12) | (0 << 7) | 0x37, i_type(0x13, 6, 0, 0, 1))
        pair((0x12345 << 12) | (5 << 7) | 0x37, i_type(0x13, 0, 0, 5, 1))
        rec.extend((record(0x700, (0x12345 << 12) | (5 << 7) | 0x37),
                    record(0x708, i_type(0x13, 6, 0, 5, 1))))
        pair(shift(5, 1, 0, left=True), shift(6, 5, 0))
        pair(shift(5, 1, 4, left=True), shift(6, 5, 5))
        pair(r_type(0x33, 5, 0, 1, 2), i_type(3, 6, 3, 5, 0))
        pair(r_type(0x33, 5, 0, 1, 2), i_type(3, 6, 6, 5, 0))

        out = self.run_records(rec)
        self.assertEqual(out["luiAddi"], (len(rec), 2, 3, 0))
        self.assertEqual(out["auipcAddi"][1:3], (1, 1))
        self.assertEqual(out["scaledAdd"][1:3], (2, 2))
        self.assertEqual(out["indexedLoad"][1:3], (2, 2))
        self.assertEqual(out["indexedZero"][1:3], (1, 1))
        self.assertEqual(out["shifts"][1:3], (7, 7))
        self.assertEqual(out["equalShift"][1:3], (5, 5))
        self.assertEqual(out["zext16"][1:3], (1, 1))
        self.assertEqual(out["sext16"][1:3], (1, 1))
        self.assertEqual(out["zext8"][1:3], (1, 1))
        self.assertEqual(out["sext8"][1:3], (1, 1))

    def test_truncated_input_is_rejected(self):
        proc = subprocess.run([str(self.exe)], input=record(0x100, 0x13) + b"\x01\x02",
                              capture_output=True)
        self.assertNotEqual(proc.returncode, 0)


if __name__ == "__main__":
    unittest.main()
