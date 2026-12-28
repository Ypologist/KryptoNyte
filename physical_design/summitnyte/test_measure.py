"""Unit tests for the SDC boundary checks in measure.py."""

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import measure


TOP = "ExampleBlock"


def sdc(inputs=("request", "operand"), outputs=("result", "ready")):
    lines = [
        f"current_design {TOP}",
        "create_clock -name clk -period 1000.0000 [get_ports {clock}]",
    ]
    for port in inputs:
        lines.append(
            f"set_input_delay 0.0000 -clock [get_clocks {{clk}}] -add_delay "
            f"[get_ports {{{port}}}]"
        )
    for port in outputs:
        lines.append(
            f"set_output_delay 0.0000 -clock [get_clocks {{clk}}] -add_delay "
            f"[get_ports {{{port}}}]"
        )
    for port in inputs:
        lines.append(f"set_input_transition 50.0000 [get_ports {{{port}}}]")
    for port in outputs:
        lines.append(f"set_load -pin_load 2.0000 [get_ports {{{port}}}]")
    return "\n".join(lines) + "\n"


class ConstraintsTests(unittest.TestCase):
    def test_accepts_complete_boundary(self):
        measure.constraints(sdc(), TOP, inputs=2, outputs=2)

    def test_rejects_wrong_clock(self):
        text = sdc().replace("-period 1000.0000", "-period 500.0000")
        with self.assertRaisesRegex(ValueError, "clock or design"):
            measure.constraints(text, TOP, inputs=2, outputs=2)

    def test_rejects_missing_input_port(self):
        text = sdc(inputs=("request",), outputs=("result", "ready"))
        with self.assertRaises(ValueError):
            measure.constraints(text, TOP, inputs=2, outputs=2)

    def test_rejects_duplicate_port_constraint(self):
        text = sdc().replace(
            "set_input_delay 0.0000 -clock [get_clocks {clk}] -add_delay [get_ports {operand}]",
            "set_input_delay 0.0000 -clock [get_clocks {clk}] -add_delay [get_ports {request}]",
        )
        with self.assertRaises(ValueError):
            measure.constraints(text, TOP, inputs=2, outputs=2)

    def test_rejects_extra_path_cut_constraint(self):
        text = sdc() + "set_false_path -from [get_ports {request}]\n"
        with self.assertRaisesRegex(ValueError, "unexpected constraint"):
            measure.constraints(text, TOP, inputs=2, outputs=2)

    def test_accepts_renamed_output_at_same_boundary(self):
        # The checker receives port counts, not an interface manifest. It must
        # accept arbitrary output identifiers while still matching all commands.
        text = sdc(outputs=("computed_value", "completion_flag"))
        measure.constraints(text, TOP, inputs=2, outputs=2)

    def test_rejects_independently_renamed_load(self):
        data = sdc().replace("2.0000 [get_ports {ready}]", "2.0000 [get_ports {different}]")
        with self.assertRaisesRegex(ValueError, "port coverage"):
            measure.constraints(data, TOP, inputs=2, outputs=2)

    def test_rejects_load_or_transition_change(self):
        for a, b in (("2.0000", "5.0000"), ("50.0000", "25.0000")):
            with self.subTest(value=a), self.assertRaises(ValueError):
                measure.constraints(sdc().replace(a, b), TOP, inputs=2, outputs=2)

    def test_clock_cannot_be_a_data_pin(self):
        with self.assertRaisesRegex(ValueError, "port coverage"):
            measure.constraints(sdc(inputs=("clock", "request")), TOP, inputs=2, outputs=2)

    def test_rejects_zero_or_negative_boundary_counts(self):
        for inputs, outputs in ((0, 2), (2, 0), (-1, 2), (2, -1)):
            with self.subTest(inputs=inputs, outputs=outputs):
                with self.assertRaises(ValueError):
                    measure.constraints(sdc(), TOP, inputs, outputs)


class Identity(unittest.TestCase):
    def test_fingerprints_include_names_and_contents(self):
        with TemporaryDirectory() as root:
            path = Path(root)
            for name in ["x.sv", "y.sv"]:
                (path / name).write_bytes(b"input")
            first = measure.manifest(path, ["x.sv"])
            self.assertNotEqual(first, measure.manifest(path, ["y.sv"]))
            (path / "x.sv").write_bytes(b"changed")
            self.assertNotEqual(first, measure.manifest(path, ["x.sv"]))

    def test_refuses_existing_output(self):
        with TemporaryDirectory() as root:
            path = Path(root)
            (path / "double").mkdir()
            with self.assertRaisesRegex(ValueError, "fresh destination"):
                measure.run(path, path, path, path, "double")


if __name__ == "__main__":
    unittest.main()
