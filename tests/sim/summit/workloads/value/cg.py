"""Extract one exact q = A.p from the serial NPB CG implementation.

Keep upstream source and generated files local. The host also runs the
complete original class S conjugate-gradient verification.
"""
from pathlib import Path
import sys
from struct import unpack

if sys.argv[1] == "verify":
    def array(name, code):
        b = Path(name + ".bin").read_bytes()
        return unpack("<" + code * (len(b) // (4 if code == "i" else 8)), b)
    r, c = array("rowstr", "i"), array("colidx", "i")
    a, p, q = (array(k, "d") for k in ("a", "p", "q"))
    assert r[1] == 1 and r[-1] == len(c) == len(a)
    assert len(r) == len(p) + 1 == len(q) + 1
    for j in range(1, len(q)):
        assert r[j] < r[j+1]
        check = 0.0
        for k in range(r[j], r[j+1]):
            assert 0 < c[k] < len(p)
            check += a[k] * p[c[k]]
        assert check == q[j]
    print(f"{len(q)-1} rows, {len(a)-1} nonzeros, {len(set(p[1:]))} distinct inputs")
    sys.exit(0)

n = int(sys.argv[2])
assert n in (128, 1400)
source = Path(sys.argv[1], "CG/cg.c").read_text()
# Parameter values from sys/setparams.c. 128 is a diagnostic, not an NPB class.
params = f"""#define NA {n}
#define NONZER 7
#define NITER 15
#define SHIFT 10.0
#define RCOND 1.0e-1
#define NPBVERSION "3.0"
#define COMPILETIME "local"
""" + "".join(f'#define CS{i} "serial"\n' for i in range(1, 8))
Path("npbparams.h").write_text(params)
loop = source.split("/* rolled version */", 1)[1].split("/* unrolled-by-two version", 1)[0]
loop = loop[loop.index("\tfor (j ="):].rstrip()
assert loop.count("q[j] = sum;") == 1 and source.count(loop) == 1
Path("loop.inc").write_text(loop + "\n")
emit = r"""
        if (cgit == 2) {
            static int done = 0;
            if (!done) {
                done = 1;
#define SAVE(name, length) do { \
    FILE *out = fopen(#name ".bin", "wb"); \
    if (!out || fwrite(name, sizeof(*name), (length), out) != (size_t)(length) || fclose(out)) exit(2); \
} while (0)
                SAVE(rowstr, NA+2);
                SAVE(colidx, rowstr[NA+1]);
                SAVE(a, rowstr[NA+1]);
                SAVE(p, NA+1);
                SAVE(q, NA+1);
#undef SAVE
            }
        }
"""
Path("capture.c").write_text(source.replace(loop, loop + emit))
with Path("input.S").open("w") as out:
    print(".data", file=out)
    for name in ("rowstr", "colidx", "a", "p", "q"):
        label = "gold" if name == "q" else name
        print(f'.balign 64\n.globl {label}\n{label}:\n.incbin "{name}.bin"', file=out)
