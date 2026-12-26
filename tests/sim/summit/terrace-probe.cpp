// Port-driving tests, separate from architectural instruction counts.
#include "terrace.h"

static constexpr auto line=Terrace::L;
static constexpr auto banks=Terrace::B;
struct Probe {
    Platform ram;
    std::unique_ptr<Terrace> hierarchy;
    explicit Probe(unsigned footprint=0) {
        if(footprint) {
            unsigned lines=footprint*1024/line;
            for(unsigned i=0;i<lines;i++)
                ram.accept(base+i*line,8,true,base+((i+1)%lines)*line);
        }
        hierarchy=std::make_unique<Terrace>(ram);
    }
    Word access(Word a,bool write=false,Word value=0,unsigned n=8) {
        auto& d=*hierarchy;
        for(unsigned age=0;age<20000;age++) {
            Word v=0;
            auto granted=d.probe(a,n,v,write);
            if(granted) {
                d.accept(a,n,write,value);
                if(write) ram.accept(a,n,true,value);
            }
            d.finish();
            if(granted) return v;
        }
        throw std::runtime_error("no progress");
    }
    void quiet() {
        auto& d=*hierarchy;
        for(unsigned i=0;i<50000&&d.active;i++) d.finish();
        check(!d.active,"unfinished transactions");
    }
    void pressure() {
        auto& d=*hierarchy;
        for(unsigned i=0;i<12;i++) {
            Word v;
            d.probe(base+line*banks*(128+i),8,v,false);
            d.finish();
        }
        quiet();
        check(d.totals.full>0 && d.totals.peak==d.slots,"queue saturation");
        printf("pressure depth=%u peak=%lu full=%lu\n",d.slots,d.totals.peak,d.totals.full);
    }
    void throughput() {
        auto& d=*hierarchy;
        auto location=[](unsigned i){return base+(i+32)*line;};
        for(unsigned i=0;i<8;i++) access(location(i),true,i+1);
        quiet();
        Word start=d.time;
        for(unsigned pass=0;pass<2048;pass++) {
            for(unsigned i=0;i<6;i++) {
                auto a=location(i);
                Word v=0;
                check(d.probe(a,8,v,i>=4),"unexpected stall on independent hit");
                if(i<4)check(v==i+1,"lane data");
                d.accept(a,8,i>=4,pass+i);
                if(i>=4)ram.accept(a,8,true,pass+i);
            }
            d.finish();
        }
        check(d.time-start==2048 && d.totals.hist[4][2]==2048,"lost bandwidth");
        printf("hot clocks=%lu loads=8192 stores=4096 simultaneous=%lu\n",d.time-start,d.totals.hist[4][2]);
        // Two byte writes on one line merge with the old data. Ownership
        // transfers must preserve the other 62 bytes.
        for(unsigned i=0;i<2;i++) {
            Word v;
            check(d.probe(location(0)+i,1,v,true),"merge");
            d.accept(location(0)+i,1,true,i+12);
            ram.accept(location(0)+i,1,true,i+12);
        }
        d.finish();
        check(access(location(0))==0x0d0c && d.totals.combined==1,"byte merge");
        // True read-port contention on different lines sharing a slice.
        access(location(8));access(location(16));
        Word v;
        check(d.probe(location(0),8,v,false),"primary");
        bool secondary=d.probe(location(8),8,v,false);
        check(secondary==(d.ports==2),"secondary");
        check(!d.probe(location(16),8,v,false),"third read was granted");
        d.finish();
        check(access(location(16))==0,"failed conflict retry");
    }
    void dirt() {
        auto& d=*hierarchy;
        // 40 lines collide at all three levels even on the pair. A
        // single pass overflows the sum of their ways. Read the initial
        // value from actual backing after writeback and then through RAM.
        auto a=[](Word k){return base+0x800000+524288*k;};
        Word old=0;
        for(unsigned i=0;i<40;i++)access(a(i),true,i+0x123400);
        quiet();
        memcpy(&old,d.backing.get()+(a(0)-base),8);
        check(d.totals.wb[1] && d.totals.wb[2] && d.totals.wb[3],"missing dirty spill");
        if(!d.random)check(old==0x123400,"missing first backing write");
        if(TERRACE_CORES==2) {
            d.current=1;check(access(a(39))==39+0x123400,"remote owner");
            access(a(39)+3,true,0xab,1);
            d.current=0;
            check(access(a(39))==0xab123427,"remote subword");
            check(d.totals.src[4]>=2,"missing ownership transfers");
        }
        for(unsigned i=40;i-- > 0;) {
            Word want=i+0x123400;
            if(i==39 && TERRACE_CORES==2)want|=0xab000000;
            check(access(a(i))==want,"dirty readback");
        }
        quiet();
        printf("victims d=%lu l2=%lu ram=%lu peer=%lu\n",d.totals.wb[1],d.totals.wb[2],d.totals.wb[3],d.totals.src[4]);
    }
    void stride(unsigned lines) {
        // The same 32 KiB stride aliases one set on both 96 KiB shapes.
        // The stored link, not an independent sequence, supplies the address.
        auto& d=*hierarchy;
        auto node=[](unsigned i){return base+i*32768;};
        for(unsigned i=0;i<lines;i++)access(node(i),true,node((i+1)%lines));
        quiet();
        d.totals={};
        Word start=d.time,ptr=node(0);
        for(unsigned i=0;i<16*lines;i++) {
            ptr=access(ptr);
            check(ptr==node((i+1)%lines),"alias chain");
        }
        const auto& t=d.totals;
        printf("stride lines=%u nodes=%u clocks=%lu alloc=%lu l2=%lu l3=%lu dram=%lu\n",
               lines,16*lines,d.time-start,t.dmiss,t.src[2],t.src[3],t.src[0]);
    }
    void walk(unsigned kib) {
        auto& d=*hierarchy;
        for(int pass=0;pass<2;pass++) {
            quiet();
            d.totals={};
            const auto start=d.time;
            Word link=base;
            unsigned n=kib*1024/line;
            for(unsigned i=0;i<n;i++) {
                link=access(link);
                check(link==base+(i+1)%n*line,"dependent chase");
            }
            auto& t=d.totals;
            printf("walk kib=%u pass=%u nodes=%u clocks=%lu l1=%lu l2=%lu l3=%lu dram=%lu retries=%lu prefetch=%lu\n",
                   kib,pass,n,d.time-start,t.dh,t.src[2],t.src[3],t.src[0],t.back,t.pref);
            if(!d.prefetch && d.cycles==1)check(t.src[0]+t.src[2]+t.src[3]==t.dmiss,"unbalanced misses");
        }
    }
};
int main(int argc,char **argv) try {
    Verilated::threadContextp()->threads(1);
    if(argc>1 && std::string(argv[1])=="stride") {
        for(unsigned n:{3u,4u,6u,7u}) {Probe p;p.stride(n);}
    } else if(argc>1) {
        unsigned n=std::stoul(argv[1]);
        check(n && n<=65536,"footprint in KiB");
        Probe p(n);p.walk(n);
    } else {
        Probe p;
        if(banks>=6 && !p.hierarchy->prefetch && p.hierarchy->cycles==1)p.throughput();
        p.dirt();
        if(!p.hierarchy->prefetch)p.pressure();
    }
    return 0;
} catch(const std::exception& e) {fprintf(stderr,"%s\n",e.what());return 2;}
