"""Use KryptoNyte's ZeroNyte RV32I environment for both single-thread widths."""

from pathlib import Path
import os
import subprocess
from riscof.pluginTemplate import pluginTemplate


class duoissuenyte(pluginTemplate):
    __model__ = "DuoIssueNyte"
    __version__ = "1.0"

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        cfg = kwargs["config"]
        self.sim = (Path(cfg["PATH"]) / cfg["sim"]).resolve()
        self.isa_spec = str(Path(cfg["ispec"]).resolve())
        self.platform_spec = str(Path(cfg["pspec"]).resolve())
        self.env = Path(self.isa_spec).parent / "env"

    def initialise(self, suite, work_dir, archtest_env):
        self.arch_env = str(Path(archtest_env).resolve())

    def build(self, isa_yaml, platform_yaml):
        if not self.sim.is_file():
            raise FileNotFoundError(self.sim)

    def runTests(self, testList):
        for test in testList.values():
            work = Path(test["work_dir"])
            sig = self.name[:-1] + ".signature"
            (work / sig).unlink(missing_ok=True)
            subprocess.run([
                os.environ.get("RISCV_PREFIX", "riscv64-unknown-elf-") + "gcc", "-march=" + test["isa"].lower(), "-mabi=ilp32",
                "-mno-relax", "-mcmodel=medany", "-static", "-nostdlib", "-nostartfiles",
                "-T", self.env / "link.ld", "-I", self.env, "-I", self.arch_env,
                "-DXLEN=32", *("-D" + m for m in test["macros"]), test["test_path"],
                "-o", "test.elf",
            ], cwd=work, check=True)
            subprocess.run([self.sim, "--elf", "test.elf", "--signature", sig,
                            "--trace", "retirement.trace", "--log", "retirement.log", "--max-cycles", "1000000"],
                           cwd=work, check=True, timeout=300)
