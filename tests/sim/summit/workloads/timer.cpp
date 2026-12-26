// Stream the pinned GU100 ELF's original architectural events. Other ELFs
// must first supply independently audited symbols and reference boundaries.
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>

int main() {
    char line[256];
    uint64_t records=0, first=0, last=0, begin=0, end=0;
    uint64_t previousPC=0, previousCycle=0, resume=0;
    while (std::fgets(line,sizeof line,stdin)) {
        char *s=nullptr;
        const auto tick=std::strtoull(line,&s,10);
        if (tick<previousCycle || std::strlen(s)<26 || std::strncmp(s," 0 ",3)) return 1;
        const auto pc=std::strtoull(s+5,&s,16);
        if (pc==0x800054a4) {
            if (resume || previousPC!=0x800016f0) return 2;
            resume=previousPC+4;
        }
        if (resume && pc==resume) {
            if (first) return 3;
            first=tick;
            begin=records;
        }
        if (pc==0x800054b0) {
            if (!first || last || previousPC!=0x800016fa) return 4;
            last=previousCycle;
            end=records;
        }
        previousPC=pc;
        previousCycle=tick;
        ++records;
    }
    if (!first || !last || end<=begin || std::ferror(stdin)) return 5;
    std::printf("records=%lu begin=%lu end=%lu first=%lu last=%lu timed=%lu clocks=%lu ipc=%.9f\n",
                records,begin,end,first,last,end-begin,last-first+1,double(end-begin)/(last-first+1));
}
