"""Focused checks for the ASAP7 RVT TT view and ABC override."""

import hashlib
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

import library

MAP_PATH = Path(__file__).with_name("map.sh")


def cell_blocks(liberty):
    """Return cell-name to full source block, preserving source bytes."""
    starts = list(re.finditer(rb"^  cell \(([^)]+)\) \{", liberty, re.M))
    blocks = {}
    for index, match in enumerate(starts):
        end = starts[index + 1].start() if index + 1 < len(starts) else liberty.rfind(b"}\n")
        blocks[match.group(1)] = liberty[match.start():end].rstrip()
    return blocks


class RealLibertyViews(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        configured = os.environ.get("ASAP7_NLDM")
        if not configured:
            raise unittest.SkipTest("set ASAP7_NLDM to run public NLDM input checks")
        cls.directory = Path(configured)
        if not cls.directory.is_dir():
            raise ValueError(f"ASAP7_NLDM is not a directory: {cls.directory}")

    def test_four_views_hash_counts_and_unique_cells(self):
        outputs = {}
        for view, (_, expected_count, expected_hash) in library.VIEWS.items():
            result = library.merge(self.directory, view)
            self.assertEqual(hashlib.sha256(result).hexdigest(), expected_hash, view)
            blocks = cell_blocks(result)
            self.assertEqual(len(blocks), expected_count, view)
            self.assertEqual(len(blocks), len(re.findall(rb"^  cell ", result, re.M)), view)
            outputs[view] = blocks

        # Every view extends the core by adding complete source cell blocks.
        core = outputs["core"]
        for view in ("oa", "ao", "full"):
            for name, block in core.items():
                self.assertEqual(outputs[view].get(name), block, f"{view}: {name!r}")

    def test_ao_oa_and_full_have_expected_additions(self):
        core = cell_blocks(library.merge(self.directory))
        ao = cell_blocks(library.merge(self.directory, "ao"))
        oa = cell_blocks(library.merge(self.directory, "oa"))
        full = cell_blocks(library.merge(self.directory, "full"))
        self.assertEqual(set(ao) - set(core), set(full) - set(oa))
        self.assertEqual(set(oa) - set(core), set(full) - set(ao))
        self.assertEqual(set(full), set(ao) | set(oa))


class AbcOverrideValidation(unittest.TestCase):
    def run_map(self, root, abc_path, fake_yosys):
        output = root / "out"
        rtl = root / "rtl"
        output.mkdir(exist_ok=True)
        rtl.mkdir(exist_ok=True)
        (rtl / "top.sv").write_text("// placeholder\n")
        env = os.environ.copy()
        env.update({
            "ASAP7_LIB": str(root / "prepared.lib"),
            "ASAP7_OUT": str(output),
            "ASAP7_ABC": str(abc_path),
        })
        env["PATH"] = str(fake_yosys.parent) + os.pathsep + env.get("PATH", "")
        return subprocess.run(
            ["bash", str(MAP_PATH), "case", "top", str(rtl)],
            env=env, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            check=False,
        ), output

    def test_rejects_bad_abc_path_before_yosys(self):
        with tempfile.TemporaryDirectory(prefix="asap7-test-") as temporary:
            root = Path(temporary)
            bin_dir = root / "bin"
            bin_dir.mkdir()
            marker = root / "yosys-called"
            fake = bin_dir / "yosys"
            fake.write_text(f"#!/bin/sh\ntouch '{marker}'\nexit 99\n")
            fake.chmod(0o755)
            bad = root / "bad path"
            bad.write_text("#!/bin/sh\nexit 0\n")
            bad.chmod(0o755)
            for candidate in (bad, bin_dir, "relative", root / "absent"):
                with self.subTest(candidate=candidate):
                    result, _ = self.run_map(root, candidate, fake)
                    self.assertEqual(result.returncode, 2)
                    self.assertIn("ASAP7_ABC", result.stderr)
                    self.assertFalse(marker.exists())

    def test_accepts_executable_absolute_path_and_passes_it_to_abc(self):
        with tempfile.TemporaryDirectory(prefix="asap7-test-") as temporary:
            root = Path(temporary)
            bin_dir = root / "bin"
            bin_dir.mkdir()
            abc = bin_dir / "abc-custom"
            abc.write_text("#!/bin/sh\nexit 0\n")
            abc.chmod(0o755)
            capture = root / "yosys-command"
            fake = bin_dir / "yosys"
            fake.write_text(
                "#!/usr/bin/env python3\n"
                "import os, pathlib, sys\n"
                "if sys.argv[-1] == 'help dump':\n"
                "    print('    -readable')\n"
                "    sys.exit(0)\n"
                f"pathlib.Path({str(capture)!r}).write_text(sys.argv[2])\n"
                "out = pathlib.Path(os.environ['ASAP7_OUT']) / 'case'\n"
                "(out / 'netlist.v').write_text('// placeholder\\n')\n"
                "(out / 'names.v').write_text('// placeholder\\n')\n"
                "print('Chip area: 1.0')\n"
            )
            fake.chmod(0o755)
            result, output = self.run_map(root, abc, fake)
            log = output / "case" / "map.log"
            self.assertEqual(result.returncode, 0, result.stderr + (log.read_text() if log.exists() else ""))
            command = capture.read_text()
            self.assertIn(f"abc -exe {abc} -script", command)
            self.assertIn("dump -readable t:DFF*", command)
            self.assertTrue((output / "case" / "abc.sha256").is_file())
            recorded = (output / "case" / "abc.sha256").read_text().split()[0]
            expected = hashlib.sha256(abc.read_bytes()).hexdigest()
            self.assertEqual(recorded, expected)
            # Reusing the path for a bundled ABC run would leave a false
            # attribution to the previously selected executable.
            rerun, _ = self.run_map(root, "", fake)
            self.assertEqual(rerun.returncode, 2)
            self.assertIn("fresh output directory", rerun.stderr)
            self.assertEqual(capture.read_text(), command)
            self.assertEqual((output / "case" / "abc.sha256").read_text().split()[0], expected)


if __name__ == "__main__":
    unittest.main(verbosity=2)
