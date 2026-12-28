"""Reconstruct matched ASAP7 RVT TT views from pinned public NLDM files."""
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
AO = ("AO", "211120", "b1ece108c0a2acd8d01c05cee6daee2834425037b1d9aad625d6f1dd640f1940")
OA = ("OA", "211120", "6529c6c72465cd133dfbfb03952327ab2774bb6aa4be866d78fd7bc6c58c9f6f")
# All four views retain identical headers and common cell definitions.
# A matching cell count alone does not identify an older library.
VIEWS = {
    "core": ([], 126, EXPECTED),
    "oa": ([OA], 160, "e5cd4bc52dd6def508a76f1c370f9e585c54d3c1f76135b43fd1154ad9bd107b"),
    "ao": ([AO], 168, "15fb4f06ff6733e3bd816cca2d25dba9b360d0f5e59bc10d0ad5620b22fd035b"),
    "full": ([AO, OA], 202, "2be719b654e43bffc5a1ca1199b1de7ecff019969e68f7a23fc04b388b231ba8"),
}


def merge(directory, view="core"):
    bodies = []
    headers = {}
    extra, count, expected = VIEWS[view]
    for family, release, digest in PARTS[:-1] + extra + PARTS[-1:]:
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
    result = (header + "\n" + "".join(templates + bodies) + "}\n").encode()
    cells = re.findall(rb"^  cell \(([^)]+)\)", result, re.M)
    if len(cells) != count or len(set(cells)) != count or sha256(result).hexdigest() != expected:
        raise ValueError(f"Unexpected {view} Liberty contents")
    return result


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("directory", type=Path, help="extracted public .lib files")
    cli.add_argument("out", type=Path, help="output Liberty in scratch")
    cli.add_argument("--view", choices=VIEWS, default="core")
    args = cli.parse_args()
    result = merge(args.directory, args.view)
    args.out.write_bytes(result)
    print(VIEWS[args.view][2], args.out)
