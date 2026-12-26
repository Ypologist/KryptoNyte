// Compare interleaved application retirements with independent Spike runs.
// The dispatcher and post-CRC rendezvous lie outside the measured regions.
#include "../trace.h"
#include <algorithm>
#include <cstdlib>

struct Job {
    Reference ref;
    Word low=0, previous=0, first=0, last=0, start=0, end=0;
    Word previousPC=0;
    bool live=false, complete=false, started=false;
    void init(const char* source, unsigned hart) {
        low=base+hart*0x1000000;
        ref.start(source);
        // The solo Spike ROM dispatches directly. The two-hart machine
        // uses a separate launcher. Check and consume the five ROM events.
        ref.consume(3,0x1000,0x297,false,5,0x1000);
        ref.consume(3,0x1004,0x02028593,false,11,0x1020);
        ref.consume(3,0x1008,0xf1402573,false,10,0);
        ref.consume(3,0x100c,0x0182b283,false,5,low);
        ref.consume(3,0x1010,0x00028067,false,0,0);
    }
    void event(Word cycle, unsigned mode, Word pc, unsigned bits, bool fp, unsigned rd, Word value) {
        if (pc==low) {
            check(!live && !complete,"second entry");
            live=true;
        }
        if (!live) return;
        if (pc==low+0x4a) {
            // Only this final jump after the CRC result replaces the
            // single-hart store. Both images branch to a rendezvous.
            check(last && (bits&0xfff)==0x6f,"unexpected end");
            live=false;
            complete=true;
            return;
        }
        if (pc==low+0x54a4) {
            check(!started && previousPC==low+0x16f0,"unexpected timer caller");
            started=true;
        }
        if (pc==low+0x16f4) {
            check(started && !first,"missing or repeated start");
            first=cycle;
            start=ref.count;
        }
        if (pc==low+0x54b0) {
            check(first && !last && previousPC==low+0x16fa,"missing or repeated timer");
            last=previous;
            end=ref.count;
        }
        ref.consume(mode,pc,bits,fp,rd,value);
        previous=cycle;
        previousPC=pc;
    }
};

int main(int argc,char **argv) try {
    check(argc==2 || argc==3,"expected one or two Spike streams");
    Job jobs[2];
    for (int i=1;i<argc;i++) jobs[i-1].init(argv[i],i-1);
    char line[256];
    Word previous=0;
    while (std::fgets(line,sizeof line,stdin)) {
        char *s=nullptr;
        auto tick=std::strtoull(line,&s,10);
        check(tick>=previous,"non-monotonic cycles");
        previous=tick;
        unsigned hart=std::strtoul(s,&s,10);
        unsigned mode=std::strtoul(s,&s,10);
        Word pc=std::strtoull(s,&s,16);
        unsigned bits=std::strtoul(s,&s,16);
        check(hart<unsigned(argc-1) && *s==' ' && (s[1]=='x' || s[1]=='f'),"event syntax");
        bool fp=s[1]=='f';
        unsigned dest=std::strtoul(s+2,&s,10);
        Word value=std::strtoull(s,&s,16);
        jobs[hart].event(tick,mode,pc,bits,fp,dest,value);
    }
    check(!std::ferror(stdin),"failed to read the trace");
    Word sum=0, begin=~Word(0),finish=0;
    for (int i=0;i<argc-1;i++) {
        Job& j=jobs[i];
        check(j.complete && j.last>=j.first && j.end>j.start,"incomplete stream");
        // The independent image ends with an SD to its own HTIF word.
        j.ref.consume(3,j.low+0x4a,0x00a2b023,false,0,0);
        fclose(j.ref.stream);
        auto clocks=j.last-j.first+1;
        std::printf("hart=%d body=%lu begin=%lu end=%lu first=%lu last=%lu timed=%lu clocks=%lu ipc=%.9f\n",
            i,j.ref.count-6,j.start,j.end,j.first,j.last,j.end-j.start,clocks,double(j.end-j.start)/clocks);
        sum+=j.end-j.start;
        begin=std::min(begin,j.first);
        finish=std::max(finish,j.last);
    }
    auto elapsed=finish-begin+1;
    std::printf("timed=%lu makespan=%lu ipc=%.9f\n",sum,elapsed,double(sum)/elapsed);
    return 0;
} catch (const std::exception& e) {
    std::fprintf(stderr,"stream check: %s\n",e.what());
    return 1;
}
