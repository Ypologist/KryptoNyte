// Pin-level interconnect for repeated Chisel TerraceSlice instances.
// No cache contents or tags live in the CPU driver. The independent RAM
// image below changes only on a dirty last-level eviction. Platform::ram
// remains a coherent architectural scoreboard for signatures and assertions.
#pragma once
#include "VTerraceSlice.h"
#include "platform.h"
#include <algorithm>
#include <array>
#include <cstdlib>
#include <unordered_map>

#ifndef TERRACE_MAXREAD
#define TERRACE_MAXREAD 2
#endif

#ifndef TERRACE_BANKS
#define TERRACE_BANKS 8
#endif
#ifndef TERRACE_LINE
#define TERRACE_LINE 64
#endif

#ifdef BROOK
#include "brook.h"
#endif
struct Terrace {
#ifdef BROOK
    BrookMeter brook;
    // Only idle slices after all demand arbitration. No bypass of ongoing
    // refills, no reservation of a load port or change to architectural RAM.
    void suggest(Word a,bool graph) {
        check(!prefetch && a%L==0 && dram(a,L) && a/L!=soc.tohost/L,"invalid Brook hint");
        if(active & (1u<<bank(a))) { brook.request(a,graph,true,false);return; }
        auto& x=*use(bank(a));
        x.io_d_valid=1;x.io_d_bits=key(a);x.eval();
        check((x.io_allocate^x.io_dHit)==1,"unexpected idle hint response");
        brook.request(a,graph,false,x.io_dHit);
        if(x.io_allocate)count(&Stats::pref);
    }
#endif
    static constexpr unsigned B=TERRACE_BANKS, L=TERRACE_LINE;
    static_assert(B<=16 && B>=2 && !(B&(B-1)) && (L==32||L==64||L==128));
    static unsigned setting(const char *name, unsigned def, unsigned lo, unsigned hi) {
        auto s=getenv(name); if (!s) return def;
        char *end=nullptr;
        auto n=strtoul(s,&end,0);
        check(*s && !*end && n>=lo && n<=hi,name);
        return n;
    }
    struct Stats {
        Word ic=0,dc=0,ih=0,dh=0,busy=0,bus=0,back=0,full=0,join=0,peak=0,delayed=0;
        Word imiss=0,dmiss=0,probes=0,spare=0,pref=0,writes=0,combined=0;
        Word src[5]={},wb[4]={},hist[5][3]={};
        void edgeDelta(const Stats& a,const Stats& b) {
            ic=b.ic-a.ic;
            dc=b.dc-a.dc;
            ih=b.ih-a.ih;
            dh=b.dh-a.dh;
            busy=b.busy-a.busy;
            back=b.back-a.back;
            delayed=b.delayed-a.delayed;
            probes=b.probes-a.probes;
            spare=b.spare-a.spare;
            pref=b.pref-a.pref;
            writes=b.writes-a.writes;
            combined=b.combined-a.combined;
        }
        void print(const char *part) const {
            fprintf(stderr,"%s iLookup=%lu iHit=%lu dLookup=%lu dHit=%lu iAlloc=%lu dAlloc=%lu "
                "snoopD=%lu l2Hit=%lu l3Hit=%lu peer=%lu ramRead=%lu dDirty=%lu l2Dirty=%lu ramWrite=%lu "
                "conflict=%lu coalesce=%lu full=%lu mshrPeak=%lu replay=%lu busBlocked=%lu hitWait=%lu "
                "dAccept=%lu writes=%lu merged=%lu secondary=%lu prefetch=%lu\n",part,ic,ih,dc,dh,imiss,dmiss,
                src[1],src[2],src[3],src[4],src[0],wb[1],wb[2],wb[3],busy,join,full,peak,back,bus,delayed,
                probes,writes,combined,spare,pref);
            for(unsigned i=0;i<=4;i++)
                fprintf(stderr,"%s ld%u %lu %lu %lu\n",part,i,hist[i][0],hist[i][1],hist[i][2]);
        }
    } totals,region;
    struct Slice {
        std::unique_ptr<VTerraceSlice> chip;
        unsigned loads=0;
        bool written=false,active=false,started=false;
        Word last=~Word(0);
    };
    std::array<Slice,B> slices;
    std::unique_ptr<unsigned char[]> backing;
    Platform& soc;
    unsigned active=0, current=0, loads=0, stores=0, rotate=0;
    const unsigned ports=setting("TERRACE_READS",TERRACE_MAXREAD,1,TERRACE_MAXREAD);
    const unsigned cycles=setting("TERRACE_L1",1,1,32);
    const unsigned prefetch=setting("TERRACE_PREFETCH",0,0,1);
    const unsigned slots=setting("TERRACE_MSHR",3,1,3);
    const unsigned lat2=setting("TERRACE_L2",8,2,4095);
    const unsigned lat3=setting("TERRACE_L3",24,2,4095);
    const unsigned latRam=setting("TERRACE_RAM",90,2,4095);
    const unsigned random=setting("TERRACE_RANDOM",0,0,1);
    FILE *training=nullptr;
    bool track=false;
    Word time=0,next=0;
    // Optional input delay belongs to the interconnect. A later retry
    // rechecks both identity and the actual tag. No stale data is saved.
    // A direct-mapped retry timer can livelock two unrelated addresses.
    // Only the optional latency experiment needs pending retry credits.
    std::array<std::unordered_map<Word,Word>,2> delays{};
    static unsigned bank(Word addr) {return addr/L%B;}
    static unsigned key(Word addr) {return (addr-base)/(L*B);}
    static Word addr(unsigned b,unsigned tag) { return base+(Word(tag)*B+b)*L; }
    static void edge(VTerraceSlice& x) { x.clock=1; x.eval(); }
    static void low(VTerraceSlice& x) { x.clock=0; x.eval(); }
    inline void count(Word Stats::*m) { totals.*m+=1; if(track) region.*m+=1; }
    bool available(Word a,bool fetch) {
        if(cycles==1) return true;
        Word k=(a<<1)|fetch;
        auto& pending=delays[current];
        auto entry=pending.emplace(k,time+cycles-1).first;
        if(time<entry->second) {count(&Stats::delayed);return false;}
        pending.erase(entry);
        return true;
    }
    explicit Terrace(Platform& platform):backing(new unsigned char[bytes]),soc(platform) {
        memcpy(backing.get(),soc.ram.get(),bytes);
        for(unsigned b=0;b<B;b++) {
            auto& g=slices[b];
            g.chip=std::make_unique<VTerraceSlice>(("slice"+std::to_string(b)).c_str());
            auto& x=*g.chip;
            x.io_depth=slots; x.io_lat2=lat2; x.io_lat3=lat3; x.io_latRam=latRam; x.io_random=random;
            x.io_change=x.io_fence=x.io_core=x.io_busReady=0;
            x.io_i_valid=x.io_d_valid=x.io_other_valid=0;
            x.reset=1; low(x);edge(x);x.reset=0;
            do {low(x);edge(x);} while(!x.io_resetDone);
        }
        if(auto file=getenv("TERRACE_PRIME")) prime(file);
        if(auto file=getenv("TERRACE_TRAIN")) {
            training=fopen(file,"w");check(training,"cannot record initial fills");
        }
        fprintf(stderr,"terrace cores=%u banks=%u line=%u reads=%u hit=%u mshr=%u delay=%u/%u/%u random=%u prefetch=%u\n",
                TERRACE_CORES,B,L,ports,cycles,slots,lat2,lat3,latRam,random,prefetch);
    }
    ~Terrace() {
        if(training) fclose(training);
        for(auto& g:slices) g.chip->final();
    }
    VTerraceSlice* use(unsigned b) {
        auto& g=slices[b];auto& x=*g.chip;
        if(g.started && x.io_core!=current) {count(&Stats::busy);return nullptr;}
        if(!g.started) {
            g.started=true;active|=1u<<b;x.clock=0;x.io_core=current;
            x.io_change=x.io_fence=x.io_busReady=x.io_i_valid=x.io_d_valid=x.io_other_valid=0;
        }
        return &x;
    }
    bool fetch(Word a,unsigned n,void *dst) {
        if(!dram(a,n)) return false;
        unsigned remain=n; auto out=static_cast<unsigned char*>(dst);
        bool hit=true;
        while(remain) {
            unsigned size=std::min<unsigned>(remain,L-a%L);
            auto x=use(bank(a));
            if(!x) return false;
            if(x->io_i_valid && x->io_i_bits!=key(a)) {count(&Stats::busy);return false;}
            if(!x->io_i_valid) {
                x->io_i_valid=1;x->io_i_bits=key(a);x->eval();
                count(&Stats::ic);if(x->io_iHit)count(&Stats::ih);
            }
            if(x->io_iHit) memcpy(out,(const char*)x->io_iLine.data()+a%L,size);
            else hit=false;
            a+=size;out+=size;remain-=size;
        }
        return hit && available(a-n,true);
    }
    bool probe(Word a,unsigned n,Word& data,bool store) {
        check(dram(a,n)&&a%L+n<=L,"invalid cache request");
        auto& g=slices[bank(a)];
        auto x=use(bank(a));
        if(!x) {count(&Stats::back);return false;}
        bool other=x->io_d_valid && x->io_d_bits!=key(a);
        if(other && (store || ports==1 || x->io_other_valid || g.written)) {
            count(&Stats::busy);count(&Stats::back);return false;
        }
        if(!x->io_d_valid) {x->io_d_valid=1;x->io_d_bits=key(a);g.written=store;x->eval();}
        else if(other) {x->io_other_valid=1;x->io_other_bits=key(a);x->eval();}
#ifdef BROOK
        brook.demand(a-a%L,store);
#endif
        count(&Stats::dc);
        if(!(other ? x->io_second : x->io_dHit)) {count(&Stats::back);return false;}
        count(&Stats::dh);
        if(!available(a,false)) {count(&Stats::back);return false;}
        data=0;
        const auto ptr=other?x->io_value.data():x->io_dLine.data();
        memcpy(&data,(const char*)ptr+a%L,n);
        if(data!=soc.load(a,n)) {
            fprintf(stderr,"coherence error addr=%lx n=%u observed=%lx expected=%lx\n",a,n,data,soc.load(a,n));
            throw std::runtime_error("cache payload differs from independent memory");
        }
        if(other) count(&Stats::spare);
        if(prefetch && !store && dram(a+L,n))next=a+L;
        return true;
    }
    void accept(Word a,unsigned n,bool store,Word data) {
        auto& x=*slices[bank(a)].chip;
        count(&Stats::probes);
        if(!store) { loads++;return; }
        check(x.io_dHit && x.io_d_bits==key(a),"store without primary grant");
        ++stores;count(&Stats::writes);
        if(!x.io_change) memcpy(x.io_merged.data(),x.io_dLine.data(),L);
        else count(&Stats::combined);
        memcpy((char*)x.io_merged.data()+a%L,&data,n);
        x.io_change=1;
    }
    void finish(unsigned fence=0) {
        // Only a completely unused port can initiate a next-line prefetch.
        if(next && !(active & (1u<<bank(next)))) {
            auto& x=*use(bank(next));
            x.io_d_valid=1;x.io_d_bits=key(next);x.eval();
            if(x.io_allocate)count(&Stats::pref);
        }
        next=0;
        bool bus=false;unsigned waiting=0,pending=0;
        unsigned mask=fence ? ((1u<<B)-1):active;
        while(mask) {
            unsigned k=__builtin_ctz(mask & (~0u<<rotate) ? mask & (~0u<<rotate) : mask);
            mask&=~(1u<<k);
            auto& g=slices[k];auto& x=*g.chip;
            if(!g.started)use(k);
            x.io_fence=fence;
            if(!x.io_i_valid && !x.io_d_valid) x.eval();
            pending+=x.io_outstanding;
            if(x.io_joined)count(&Stats::join);
            if(x.io_full)count(&Stats::full);
            if(x.io_allocate) {
                bool isI=!x.io_d_valid || x.io_dHit;
                count(isI?&Stats::imiss:&Stats::dmiss);
                if(training) fprintf(training,"%u %u %lx\n",x.io_core,isI,addr(k,isI?x.io_i_bits:x.io_d_bits));
            }
            if(x.io_read || x.io_write) {
                if(bus)count(&Stats::bus);
                else {
                    auto address=addr(k,x.io_transfer);
                    check(dram(address,L),"backing range");
                    auto ram=backing.get()+address-base;
                    if(x.io_write) {
                        memcpy(ram,x.io_toRam.data(),L);
                    } else memcpy(x.io_fromRam.data(),ram,L);
                    bus=true;rotate=(k+1)%B;x.io_busReady=1;x.eval();
                }
            }
#ifdef BROOK
            if(x.changeD_fill)brook.fill(addr(k,x.changeD_arriving),x.changeD_replaced,
                                        addr(k,x.changeD_leaving),x.changeD_dirty);
#endif
            if(x.io_fill) {
                ++totals.src[x.io_source];if(track)++region.src[x.io_source];
            }
            if(x.io_victim) {
                ++totals.wb[x.io_victim];if(track)++region.wb[x.io_victim];
            }
            if(x.io_change || fence)x.eval();
            edge(x);
            if(!x.io_idle)waiting|=1u<<k;
            g.started=false;g.written=false;
        }
        active=waiting;
        totals.peak=std::max<Word>(pending,totals.peak);
        if(track)region.peak=std::max<Word>(pending,region.peak);
        check(loads<=4 && stores<=2,"port budget");
        ++totals.hist[loads][stores];
        if(track)++region.hist[loads][stores];
        loads=stores=0;
        ++time;
        // Bound orphan credits from squashed requests. Only an address is
        // remembered. A retry still requires a fresh successful RTL lookup.
        if(cycles!=1 && !(time%1024)) for(auto& m:delays) {
            for(auto it=m.begin();it!=m.end();)
                if(it->second+1024<time)it=m.erase(it);
                else ++it;
        }
    }
    // Untimed warm start. Only line addresses cross runs. Values are
    // fetched again from the freshly initialized, unmodified image.
    void prime(const char *path) {
        std::ifstream f(path);check(f.good(),"cannot open warm addresses");
        unsigned who,isI;Word a,lines=0,v;
        while(f>>who>>isI>>std::hex>>a>>std::dec) {
            check(who<TERRACE_CORES && isI<=1 && dram(a,L) && !(a%L),"bad warm address");
            current=who;
            unsigned limit=100000;
            do {
                unsigned char dst[L];
                bool ok=isI?fetch(a,L,dst):probe(a,8,v,false);
                finish();check(--limit,"warm start stuck");
                if(ok)break;
            } while(true);
            lines++;
        }
        check(f.eof() && lines,"incomplete warm file");
        while(active) finish();
        fprintf(stderr,"warm addresses=%lu untimed=%lu\n",lines,time);
        totals={};time=0;delays={};
    }
};

// Use only retired PCs. User jobs specify exact return and call addresses.
// Wall clocks include kernel preemption, with user instructions counted alone.
struct Interval {
    Word firstPC=0,lastPC=0,first=0,last=0,count=0,miss=0,walk=0,steps=0;
    unsigned hart=0;
    bool users=false,live=false,done=false;
    void event(Word cycle,unsigned h,unsigned mode,Word pc) {
        if(!firstPC || done || (users && mode!=0))return;
        // Linux logical CPU 0 is the elected boot hart. Bind to the
        // unique start PC in the pinned test ELF, not a fixed hart ID.
        if(!live && users && pc==firstPC)hart=h;
        if(h!=hart)return;
        if(!live && pc==firstPC){first=cycle;live=true;}
        if(!live)return;
        count++;
        if(pc==lastPC){last=cycle;live=false;done=true;}
    }
    void report() const {
        if(firstPC) {
            check(done && count>0,"missing interval boundary");
            fprintf(stderr,"interval start=%lx stop=%lx first=%lu last=%lu timed=%lu clocks=%lu ipc=%.9f hart=%u tlb2=%lu ptw=%lu walking=%lu\n",
               firstPC,lastPC,first,last,count,last-first+1,double(count)/(last-first+1),hart,miss,walk,steps);
        }
    }
};
