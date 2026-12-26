// A hosted Spike can execute several iterations of the terminal spin loop
// before polling HTIF. Only the application up to and including the host
// store belongs in the differential stream. Drain and validate any suffix.
#include <cstdio>
#include <cstdlib>
#include <cstring>

int main(int argc,char **argv) {
    if (argc!=3) return 1;
    auto events=std::strtoul(argv[1],nullptr,10);
    auto base=std::strtoul(argv[2],nullptr,16);
    char line[1024], terminal[128], spin[128];
    std::snprintf(terminal,sizeof terminal,"core   0: 3 0x%016lx (0x00a2b023) mem 0x%016lx 0x0000000000000001\n",
                  base+0x4a,base+0x40000);
    std::snprintf(spin,sizeof spin,"core   0: 3 0x%016lx (0xa001)\n",base+0x4e);
    for (unsigned long i=0;i<events;++i) {
        if (!std::fgets(line,sizeof line,stdin)) return 2;
        if (i==events-1 && std::strcmp(line,terminal)) return 3;
        if (std::fputs(line,stdout)==EOF) return 4;
    }
    if (std::fclose(stdout)) return 5;
    unsigned long tail=0;
    while (std::fgets(line,sizeof line,stdin)) {
        if (std::strcmp(line,spin)) {
            std::fprintf(stderr,"unexpected post-HTIF instruction %s",line);
            return 6;
        }
        ++tail;
    }
    std::fprintf(stderr,"matched boundary=%lu post-HTIF spins=%lu\n",events,tail);
    return std::ferror(stdin) ? 7 : 0;
}
