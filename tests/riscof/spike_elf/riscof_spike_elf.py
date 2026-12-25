"""Run an independent Spike instance on the exact ELF under test."""
from pathlib import Path
import subprocess
from riscof.pluginTemplate import pluginTemplate


class spike_elf(pluginTemplate):
    __model__ = "Spike"
    __version__ = "1.0"

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        cfg = kwargs["config"]
        self.isa = cfg.get("elf_isa", "rv32i")
        self.spike = Path(cfg["PATH"]).resolve() / "spike"
        self.isa_spec = str(Path(cfg["ispec"]).resolve())
        self.platform_spec = str(Path(cfg["pspec"]).resolve())

    def initialise(self, suite, work_dir, archtest_env):
        pass

    def build(self, isa_yaml, platform_yaml):
        if not self.spike.is_file():
            raise FileNotFoundError(self.spike)

    def runTests(self, testList):
        # RISCOF's combined run builds and simulates the DUT before this step.
        # Independent recompilation can introduce RVC padding via linker relaxation.
        for test in testList.values():
            work = Path(test["work_dir"])
            sig = work / (self.name[:-1] + ".signature")
            sig.unlink(missing_ok=True)
            subprocess.run([self.spike, "--isa=" + self.isa, "--log-commits", "--log=spike.log",
                            f"+signature={sig}",
                            "+signature-granularity=4", work.parent / "dut/test.elf"],
                           cwd=work, check=True, timeout=60)
            if not sig.stat().st_size:
                raise ValueError(f"Empty Spike signature {sig}")
