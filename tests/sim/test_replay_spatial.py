"""Small synthetic epilogues exercise both instruction lengths and the rejection paths."""
import unittest

from replay_spatial import exit_record, instrument


def example(jump="ff9ff06f"):
    return [
        "core   0: 3 0x00000000800013ec (0x00001397) x7  0x00000000800023ec",
        "core   0: 3 0x00000000800013f0 (0xc013aa23) mem 0x0000000080002000 0x00000001",
        f"core   0: 3 0x00000000800013f4 (0x{jump})",
    ]


class ExitRecords(unittest.TestCase):
    def test_repeat_and_partial_final_iteration(self):
        for jump in ("ff9ff06f", "bfe5"):
            rows = example(jump)
            for tail in range(3):
                with self.subTest(jump=jump, tail=tail):
                    self.assertEqual(
                        exit_record(rows + rows + rows[:tail]),
                        (0x800013ec, 0x1397, 0x800023ec, 0xc013aa23, int(jump, 16), 0x80002000),
                    )

    def test_different_effects_fail(self):
        for index, old, new in [
            (2, "ff9ff06f", "0000006f"),
            (1, "80002000", "80002004"),
            (0, "800023ec", "800023ed"),
            (1, "00000001", "00000002"),
            (0, "x7 ", "x6 "),
            (1, "0: 3 ", "0: 0 "),
        ]:
            with self.subTest(index=index, new=new):
                rows = example()
                rows[index] = rows[index].replace(old, new)
                with self.assertRaises(ValueError):
                    exit_record(rows)

    def test_extra_effect_after_exit_fails(self):
        rows = example()
        with self.assertRaisesRegex(ValueError, "unexpected event"):
            exit_record(rows + rows + [rows[0].replace("x7", "x6")])

    def test_refuse_incomplete_or_changed_driver(self):
        with self.assertRaises(ValueError):
            exit_record(example()[:2])
        with self.assertRaisesRegex(ValueError, "layout"):
            instrument("    while (cycles<limit && !visible) {")


if __name__ == "__main__":
    unittest.main()
