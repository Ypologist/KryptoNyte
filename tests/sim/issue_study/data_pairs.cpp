// Read the existing little-endian seven-word RV32I retirement format on stdin.
// Count each family separately. For example a scaled add may start an indexed load.
#include <array>
#include <cstdint>
#include <iostream>
#include <set>
#include <string>

struct Family {
  const char *name;
  uint64_t dynamic = 0, same = 0;
  std::set<uint32_t> sites;
  explicit Family(const char *n) : name(n) {}
  void match(uint32_t pc, bool overwritten) {
    ++dynamic;
    same += overwritten;
    sites.insert(pc);
  }
};

static uint32_t word(const uint8_t *p) {
  return uint32_t(p[0]) | uint32_t(p[1]) << 8 | uint32_t(p[2]) << 16 | uint32_t(p[3]) << 24;
}

int main() {
  std::ios_base::sync_with_stdio(false);
  Family lui("luiAddi"), auipc("auipcAddi"), scale("scaledAdd"), load("indexedLoad"),
         zero("indexedZero"), shifts("shifts"), equal("equalShift"),
         z16("zext16"), s16("sext16"), s8("sext8"), z8("zext8");
  uint32_t prev = 0, a = 0;
  uint64_t retired = 0;
  std::array<uint8_t, 28> record;
  while (std::cin.read(reinterpret_cast<char *>(record.data()), record.size())) {
    ++retired;
    const uint32_t pc = word(record.data()), b = word(record.data()+4);
    const unsigned d = a >> 7 & 31, dest = b >> 7 & 31;
    const unsigned x = b >> 15 & 31, y = b >> 20 & 31, sh = a >> 20 & 31;
    const bool left = (a & 0xfe00707f) == 0x1013;
    const bool logical = (b & 0xfe00707f) == 0x5013;
    const bool arithmetic = (b & 0xfe00707f) == 0x40005013;
    const bool same = d == dest;
    if (d && dest && prev+4 == pc) {
      if (x == d && (b & 0x707f) == 0x13) {
        if ((a & 127) == 0x37) lui.match(prev, same);
        if ((a & 127) == 0x17) auipc.match(prev, same);
      }
      if (left && sh && sh <= 3 && (a >> 15 & 31) && (b & 0xfe00707f) == 0x33 &&
          ((x == d && y && y != d) || (y == d && x && x != d)))
        scale.match(prev, same);
      const unsigned width = b >> 12 & 7;
      if ((a & 0xfe00707f) == 0x33 && (a >> 15 & 31) && sh &&
          x == d && (b & 127) == 3 && (width <= 2 || width == 4 || width == 5)) {
        load.match(prev, same);
        if (!(b >> 20)) zero.match(prev, same);
      }
      if (left && x == d && (logical || arithmetic)) {
        shifts.match(prev, same);
        if (sh == y && sh) {
          equal.match(prev, same);
          if (sh == 16) (logical ? z16 : s16).match(prev, same);
          if (sh == 24) (logical ? z8 : s8).match(prev, same);
        }
      }
    }
    prev = pc;
    a = b;
  }
  if (!std::cin.eof() || std::cin.gcount()) return 1;
  for (const Family *f : {&lui,&auipc,&scale,&load,&zero,&shifts,&equal,&z16,&s16,&z8,&s8})
    std::cout << f->name << ',' << retired << ',' << f->sites.size() << ','
              << f->dynamic << ',' << f->same << '\n';
}
