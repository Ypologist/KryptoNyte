"""Small deterministic positive and negative tests for check.cpp (no RTL needed)."""
import argparse
from pathlib import Path
import struct
import subprocess
import tempfile

from build import require

BASE = 0x80000000


def check(executable, d):
    img, raw, freq = [d / x for x in ("code", "stream", "frequency")]
    # Multiplying -2 by -3 distinguishes both signed high and unsigned high.
    # LUI x4,0x80000 and the final SW write a known nonzero sentinel.
    words = [0xffe00093, 0xffd00113, 0x80000237]
    words.extend(0x022081b3 | (f << 12) for f in range(4))
    words.extend([0x00100293, 0x10522023])
    values = [(1, 0xfffffffe), (2, 0xfffffffd), (4, BASE),
              (3, 6), (3, 0), (3, 0xfffffffe), (3, 0xfffffffb), (5, 1), (0, 0)]

    def invoke(kind, good, code=words, corrupt=None, extra=b""):
        img.write_bytes(struct.pack("<9I", *code))
        stream = []
        for i, (w, (reg, value)) in enumerate(zip(code, values)):
            stream.extend([BASE + i * 4, w, reg, value,
                           *([BASE + 256, 15, 1] if i == 8 else [0, 0, 0])])
        if corrupt is not None:
            stream[corrupt] ^= 1
        raw.write_bytes(struct.pack("<63I", *stream) + extra)
        result = subprocess.run([executable, img, raw, str(BASE + 256), "1", kind, freq],
                                cwd=d, capture_output=True, text=True)
        if good:
            require(result.returncode == 0 and result.stdout.strip() == "9", result)
        else:
            require(result.returncode != 0, "accepted malformed or unsupported stream")

    invoke("z", True)
    invoke("i", False)
    for column in range(7):
        invoke("z", False, corrupt=56 + column)
    for i in range(3, 7):
        invoke("z", False, corrupt=7*i + 3)
    invoke("z", False, extra=b"x")
    invoke("z", False, extra=bytes(28))
    for f in range(4, 8):
        div = words.copy()
        div[3] |= f << 12
        invoke("z", False, code=div)
    print("PASS 1 accepted, 18 rejected")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checker", type=Path)
    with tempfile.TemporaryDirectory() as temp:
        check(parser.parse_args().checker.resolve(), Path(temp))
