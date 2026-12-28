"""Check historical build changes without importing a processor checkout."""
from pathlib import Path
import tempfile
import unittest

import replay_build as replay


class SourceSelectors(unittest.TestCase):
    def example(self, root):
        sbt = root / "rtl/DeepNyte/rv32i/build.sbt"
        props = sbt.parent / "project/build.properties"
        props.parent.mkdir(parents=True)
        props.write_text("sbt.version=1.12.9\n")
        sbt.write_text(
            'scalaVersion := "2.13.18"\nval chiselVersion = "7.15.0"\n'
            + replay.PLUGIN + " cross CrossVersion.full\n"
            + 'if (sys.props.get("deep.fp").contains("true")) {\n'
            + '  (library ** "*.scala").get ++ (deep / "src/fp/scala" ** "*.scala").get ++\n'
            + '  Seq(other.get)\n}\n'
        )
        return sbt

    def test_only_sbt2_needs_parentheses(self):
        for profile in ("bridge", "current"):
            with self.subTest(profile=profile), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                sbt = self.example(root)
                original = sbt.read_text()
                replay.adapt(root, profile)
                expected = original.replace('chiselVersion = "7.15.0"', 'chiselVersion = "7.17.0"')
                expected = expected.replace(
                    replay.PLUGIN + " cross CrossVersion.full", f"({replay.PLUGIN}).cross(CrossVersion.full)"
                )
                if profile == "current":
                    expected = expected.replace(".get ++", ".get() ++")
                self.assertEqual(sbt.read_text(), expected)
                self.assertEqual(
                    (sbt.parent / "project/build.properties").read_text(),
                    f"sbt.version={replay.PROFILES[profile]}\n",
                )

    def test_unexpected_selector_is_not_silently_rewritten(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            sbt = self.example(root)
            sbt.write_text(sbt.read_text().replace("src/fp/scala", "src/other/scala"))
            with self.assertRaisesRegex(ValueError, "Unexpected original"):
                replay.adapt(root, "current")


class WalkTasks(unittest.TestCase):
    def test_preserve_walker_order_and_guard(self):
        for profile in ("bridge", "current"):
            for core, cache in (("'terrace-walk'", False), ("'terrace-walk'", True), ('"$core"', True)):
                with self.subTest(profile=profile, core=core, cache=cache), tempfile.TemporaryDirectory() as tmp:
                    root = Path(tmp)
                    walk = root / "tests/sim/summit/check-walk.sh"
                    walk.parent.mkdir(parents=True)
                    first = core[0] + replay.TASK + core[1:]
                    second = f"'{replay.TASK}terrace'"
                    prefix = 'if [[ ${ELABORATE:-1} != 0 ]];then sbt '
                    original = prefix + first + (" " + second if cache else "") + ";fi\n"
                    walk.write_text(original)
                    replay.adapt(root, profile)
                    expected = original
                    if cache and profile == "current":
                        expected = prefix + first + " && sbt " + second + ";fi\n"
                    self.assertEqual(walk.read_text(), expected)

    def test_reject_unknown_or_duplicate_walk(self):
        call = f"if [[ ${{ELABORATE:-1}} != 0 ]];then sbt '{replay.TASK}terrace-walk';fi\n"
        for invalid in (call * 2, call.replace("terrace-walk", "unknown"), call.replace(";fi", " extra;fi")):
            with self.subTest(invalid=invalid), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                walk = root / "tests/sim/summit/check-walk.sh"
                walk.parent.mkdir(parents=True)
                walk.write_text(invalid)
                with self.assertRaisesRegex(ValueError, "Unexpected original"):
                    replay.adapt(root, "current")
                self.assertEqual(walk.read_text(), invalid)


if __name__ == "__main__":
    unittest.main()
