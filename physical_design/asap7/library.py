"""Reconstruct the historical 126-cell ASAP7 TT view from public NLDM files."""
import argparse
from hashlib import sha256
from pathlib import Path
import re

# asap7sc7p5t_28 f970bd3c3292b79ae4d022a3ec80533534614066, LIB/NLDM
PARTS = [
    ("INVBUF", "220122", "a4ceb32e418e1aac8667e28fbd8e9e46baf520180be4db075598a4d7c681a56e"),
    ("SIMPLE", "211120", "fa92e6ab1481810602811b1eea54bc016a341f11fb5188d7512c026599adf038"),
    ("SEQ", "220123", "57a0b403485b99ebd676942af4673ac086b86c7c75fbdc3e5c0038501dd22ba3"),
]
EXPECTED = "86f53ce9a8ab73857f4020a5db7dd82694bef2162572c432ecda7c27e22ad0fa"


def merge(directory):
    bodies = []
    headers = {}
    for family, release, digest in PARTS:
        path = directory / f"asap7sc7p5t_{family}_RVT_TT_nldm_{release}.lib"
        raw = path.read_bytes()
        if sha256(raw).hexdigest() != digest:
            raise ValueError(f"Unexpected Liberty version in {path}")
        text = raw.decode()
        start = text.index("  cell (")
        headers[family] = text[:start]
        bodies.append(text[start:text.rindex("}")].rstrip() + "\n")
    # Preserve the license, the SIMPLE header and the SEQ template names
    # required by the sequential arcs. Cell bodies stay byte-for-byte intact.
    header = headers["SIMPLE"].replace("asap7sc7p5t_SIMPLE_RVT_TT_nldm_211120",
                                       "asap7sc7p5t_28_RVT_TT")
    templates = re.findall(r"^  \w+_template \((?:delay_template_7x7|passive_power_template_7x1|power_template_7x7)\) \{.*?^  \}\n",
                           headers["SEQ"], re.S | re.M)
    return (header + "\n" + "".join(templates + bodies) + "}\n").encode()


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("directory", type=Path, help="extracted public .lib files")
    cli.add_argument("out", type=Path, help="output Liberty in scratch")
    args = cli.parse_args()
    result = merge(args.directory)
    if sha256(result).hexdigest() != EXPECTED:
        raise ValueError("Reconstructed library differs from the study input")
    args.out.write_bytes(result)
    print(EXPECTED, args.out)
