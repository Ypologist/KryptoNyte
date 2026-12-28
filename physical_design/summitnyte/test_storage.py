"""Small, tool-independent regression tests for the storage inventory."""
import unittest

from storage import COLUMNS, analyze, describe, hierarchy
from check_storage import compare


def module(cells, count=0, bits=0):
    return {'num_cells_by_type': cells, 'num_memories': count, 'num_memory_bits': bits}


class Storage(unittest.TestCase):
    def setUp(self):
        self.report = {
            'design': module({}, 5, 80),
            'modules': {
                r'\Confluence': module({'Window': 2, 'Assist': 1}),
                r'\Window': module({'names_4x8': 1}),
                r'\names_4x8': module({'$memrd': 3, '$memwr_v2': 1}, 1, 32),
                r'\Assist': module({'$memrd_v2': 3}, 3, 16),
            }}
        self.connections = [
            r'module \Window', r'cell \names_4x8 \names_ext',
            r'connect \R0_addr \index', r'connect \R1_addr \index',
            r"connect \R2_addr 2'11", r'connect \W0_addr \dest',
            r'connect \W0_en \accept', 'end', 'end']

    def test_repeated_parent_and_rom(self):
        rows, inner = analyze(self.report, self.connections)
        self.assertEqual(rows, [['Window', 'names_ext', 'names_4x8', 2, 32, 3, 1, 1, 1, 0, 1]])
        self.assertEqual(inner, {'Assist': (1, 3, 16)})

    def test_reordered_header(self):
        with self.assertRaisesRegex(ValueError, 'column names'):
            compare(iter([COLUMNS[::-1]]), [])

    def test_two_children(self):
        self.report['modules'][r'\Window']['num_cells_by_type']['names_4x8'] = 2
        self.report['design'] = module({}, 7, 144)
        second = [line.replace('names_ext', 'backup') for line in self.connections[1:-1]]
        data = self.connections[:-1] + second + ['end']
        rows, _ = analyze(self.report, data)
        self.assertEqual([r[1] for r in rows], ['backup', 'names_ext'])
        self.assertEqual(sum(r[3] * r[4] for r in rows), 128)

    def test_missing_pin(self):
        with self.assertRaisesRegex(ValueError, 'address'):
            analyze(self.report, self.connections[:2] + self.connections[3:])

    def test_lost_instance(self):
        with self.assertRaisesRegex(ValueError, 'instance count'):
            analyze(self.report, [])

    def test_bad_total(self):
        self.report['design']['num_memory_bits'] = 48
        with self.assertRaisesRegex(ValueError, 'hierarchy'):
            hierarchy(self.report)

    def test_unresolved_module(self):
        del self.report['modules'][r'\Window']
        with self.assertRaisesRegex(ValueError, 'unresolved'):
            hierarchy(self.report)

    def test_same_name_different_enables(self):
        self.assertEqual(describe({'W0': r'\dst', 'W1': r'\dst', 'R0': r'\a'},
                                  'W', 4, 2), [2, 0, 1])

    def test_constant_outside_array(self):
        with self.assertRaisesRegex(ValueError, 'out-of-bounds'):
            describe({'R0': "3'111"}, 'R', 6, 1)

    def test_nondeterministic_index(self):
        with self.assertRaisesRegex(ValueError, 'unrecognized'):
            describe({'R0': "3'x10"}, 'R', 6, 1)

    def test_truncated_connections(self):
        with self.assertRaisesRegex(ValueError, 'incomplete'):
            analyze(self.report, self.connections[:-2])


if __name__ == '__main__':
    unittest.main()
