"""Translate the exact flat Yosys map to a settled binary activity model.

Only the scalar, symmetric ASAP7 gates actually used here are supported.
Never substitute an unknown gate. Check the program against the RTL ports.
"""
from collections import Counter
from pathlib import Path
import json
import re
import sys

# Model syntax is a truth table, LSB indexed by input A. Pads are tied low.
def truth(kind, n):
    mask = (1 << (1 << n)) - 1
    if kind in ("BUF", "HB", "INV") and n == 1:
        return 1 if kind == "INV" else 2
    if kind in ("OR", "NOR", "AND", "NAND") and 2 <= n <= 5:
        table = mask ^ 1 if "OR" in kind else (mask + 1) >> 1
        return table ^ (mask if kind.startswith("N") else 0)
    if kind in ("XOR", "XNOR") and n == 2:
        return 6 if kind == "XOR" else 9
    if kind in ("MAJ", "MAJI") and n == 3:
        return 0xe8 if kind == "MAJ" else 0x17
    raise ValueError((kind, n))


def build(folder):
    data = json.loads(Path("gates.json").read_bytes())["modules"]["RiscvSimul"]
    del data["netnames"]
    ports = data["ports"]
    if Counter(c["type"] for c in data["cells"].values()) != json.loads((folder/"cells.json").read_text()):
        raise ValueError("gate inventory differs from STA")
    with open("capture.h", "w") as f:
        fields = ",\n    ".join("cpu." + name for name in ports)
        f.write("""#include <fstream>
static void sample(const VSimul& cpu) {
  static std::ofstream file("ports.bin", std::ios::binary);
  const uint32_t frame[] = {
    """ + fields + """
  };
  if (!file.write(reinterpret_cast<const char*>(frame), sizeof(frame))) std::abort();
}
""")
    with open("graph.txt", "w") as f:
        print(len(ports), file=f)
        for name, port in ports.items():
            bits = port["bits"]
            if len(bits) > 32 or any(bit in ("x", "z") for bit in bits):
                raise ValueError(name)
            print(name, port["direction"], len(bits), *bits, file=f)
        for name, cell in data["cells"].items():
            pins = {k: v[0] for k,v in cell["connections"].items() if len(v) == 1}
            if len(pins) != len(cell["connections"]) or any(v in ("x", "z") for v in pins.values()):
                raise ValueError(name)
            if cell["type"] == "DFFHQNx1_ASAP7_75t_R":
                # Liberty ff(IQN, IQNN), next_state !D, rising CLK, QN=IQN.
                if set(pins) != {"CLK","D","QN"} or pins["CLK"] != ports["clock"]["bits"][0]:
                    raise ValueError(name)
                print(name+"/QN", pins["QN"], -1, pins["D"], file=f)
            else:
                y = pins.pop("Y")
                k = re.fullmatch(r"([A-Z]+)\d*x\w*_ASAP7_75t_R", cell["type"])
                if not k or sorted(pins) != list("ABCDE"[:len(pins)]):
                    raise ValueError(cell)
                print(name+"/Y", y, truth(k[1], len(pins)), *pins.values(), file=f)


if __name__ == "__main__":
    build(Path(sys.argv[1]))
