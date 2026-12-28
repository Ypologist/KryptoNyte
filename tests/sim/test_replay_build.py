"""Check the two DeepNyte source selectors without importing a processor checkout."""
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


if __name__ == "__main__":
    unittest.main()
