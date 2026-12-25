// Profile true low-MUL to ADD consumers. Input is the validated little-endian
// seven-word retirement record. No timing, packet prediction or hardware model.
#include <algorithm>
#include <array>
#include <string>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <set>
#include <stdexcept>

struct Record { uint32_t pc, word, rd, result, address, mask, data; };
static_assert(sizeof(Record) == 28);
using Count = uint64_t;
int main(int argc, char **argv) {
    if (argc != 4) throw std::runtime_error("pairs stream.raw skip count");
    std::ifstream in(argv[1], std::ios::binary);
    Count skip = std::stoull(argv[2]), n = std::stoull(argv[3]);
    in.seekg(skip * sizeof(Record));
    if (!in || n == 0) throw std::runtime_error("empty input");
    std::array<Count, 32> last{};
    std::set<uint32_t> sites;
    Count mul=0, add=0, direct=0, two=0, near=0, far=0, local=0, tied=0, both=0, dead=0;
    uint32_t previous=0;
    for (Count i=1; i<=n; ++i) {
        Record r;
        if (!in.read(reinterpret_cast<char*>(&r), sizeof r) || r.rd >= last.size())
            throw std::runtime_error("incomplete trace");
        uint32_t kind = r.word & 0xfe00707f;
        bool product = kind == 0x02000033;
        mul += product;
        if (kind == 0x33) {
            ++add;
            unsigned a = r.word>>15 & 31, b = r.word>>20 & 31;
            Count p = std::max(last[a], last[b]);
            if (p) {
                // Count a consumer once, using the closer producer even if
                // two different products reach the same instruction.
                both += last[a] && last[b] && a != b;
                if (p+1==i && r.pc==previous+4) {
                    ++direct;
                    sites.insert(previous);
                    if (a==b) ++tied;
                    else if (!r.rd) ++dead;
                    else if (r.rd==(last[a]==p ? a : b)) ++local;
                } else if (i-p==2) ++two;
                else if (i-p<=4) ++near;
                else ++far;
            }
        }
        if (r.rd) last[r.rd] = product ? i : 0;
        previous = r.pc;
    }
    std::cout << "retired,mul,add,adjacent,sites,distinct_other,destructive,twice,discard,dist2,dist3_4,dist5_plus,both_products\n"
              << n << ',' << mul << ',' << add << ',' << direct << ',' << sites.size()
              << ',' << direct-tied-dead << ',' << local << ',' << tied << ',' << dead
              << ',' << two << ',' << near << ',' << far << ',' << both << '\n';
}
