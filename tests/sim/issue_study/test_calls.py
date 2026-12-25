"""Encoding and stream guards independent of the Chisel implementation."""
import unittest
from call_census import census, call_kind


class CallTests(unittest.TestCase):
    def test_exact_link_fields(self):
        for op, kind in [(0x17, "auipc"), (0x37, "lui")]:
            for rd in range(32):
                for base in range(32):
                    for link in (0, 1, 5, 6):
                        word = 0xfff00067 | base << 15 | link << 7
                        u = 0xfffff000 | rd << 7 | op
                        want = kind if rd == base == link and link in (1, 5) else None
                        self.assertEqual(call_kind(u, word), want)
                        self.assertIsNone(call_kind(u, word | 0x1000))

    def test_dynamic_adjacency(self):
        self.assertEqual(census([(12, 0x97), (16, 0x80e7)])["cross16"], 1)
        self.assertEqual(census([(12, 0x97), (24, 0x80e7)])["auipc"], 0)
        self.assertEqual(census([(12, 0x97), (16, 0x13), (20, 0x80e7)])["auipc"], 0)

    def test_far_conditional_with_non_linking_jump(self):
        # beq x0,x0,+12, auipc t1,0, jalr zero,0(t1)
        for b, n in [(0x663, 1), (0x463, 0), (0x2663, 0)]:
            self.assertEqual(census([(0, b), (4, 0x317), (8, 0x30067)])["far"], n)
        self.assertEqual(census([(0, 0x663), (16, 0x317), (20, 0x30067)])["far"], 0)


if __name__ == "__main__":
    unittest.main()
