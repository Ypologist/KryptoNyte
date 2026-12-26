// The two-hart platform interleaves two architectural controls. This is
// a deterministic functional SMP test, separate from shared-issue SMT.
#ifdef PARALLEL
#include "parallel.h"
#else
#include "VSummitHart.h"
using Engine=VSummitHart;
#endif
#include "platform.h"
#include "trace.h"
#include <array>
#include <cstdlib>
#ifdef TERRACE
#include "terrace.h"
#endif

struct Wait {
    unsigned left=0, seq=1;
    bool busy=false;
    bool ready(bool request,unsigned bound) {
        if (!request) { busy=false; return false; }
        if (!busy) {
            seq=1664525*seq+1013904223;
            left=(seq>>8)%(bound+1); busy=true;
        }
        if (left) { --left; return false; }
        busy=false; return true;
    }
};
struct Context {
    Engine cpu;
#ifdef PARALLEL
    Pins pins{cpu};
    Counters stats;
#endif
    Wait fi,ld;
    Word retired=0,traps=0,imiss=0,dmiss=0,walk=0,loads=0,stores=0,stalls=0;
    bool snoop=false;
    Word addr=0;
};
int main(int argc,char** argv) try {
    Platform soc;
#ifdef TERRACE
    Interval roi;
    Word l2hit=0,walkStart=0;
    bool direct=false;
#endif
    Reference ref;
    unsigned harts=1,wait=0,tick=1,traplog=20;
    Word deny=~Word(0);
    Word limit=10000000,logFrom=0,logTo=~0ul,progress=0;
    const char *sig=nullptr;
    FILE* events=nullptr;
    for (int i=1;i<argc;i++) {
        std::string key=argv[i];
        auto arg=[&](){ check(++i<argc,key+" needs an argument"); return argv[i]; };
        auto num=[&](){ return strtoul(arg(),nullptr,0); };
        if (key=="--elf") soc.elf(arg());
        else if (key=="--boot") {
            auto fw=arg(); auto image=arg(); auto dt=arg(); soc.boot(fw,image,dt);
        } else if (key=="--harts") harts=num();
        else if (key=="--initrd") soc.raw(arg(),base+0x8000000);
        else if (key=="--tick") tick=num();
        else if (key=="--deny-word") deny=num();
        else if (key=="--wait") wait=num();
        else if (key=="--cycles") limit=num();
        else if (key=="--until") soc.stop=arg();
        else if (key=="--input") soc.input=arg();
        else if (key=="--on") { soc.trigger=arg(); soc.script=arg(); }
        else if (key=="--from") logFrom=num();
        else if (key=="--to") logTo=num();
        else if (key=="--progress") progress=num();
        else if (key=="--traps") traplog=num();
        else if (key=="--signature") sig=arg();
        else if (key=="--spike") ref.start(arg());
        else if (key=="--trace") { events=fopen(arg(),"w"); check(events,"trace output"); }
#ifdef TERRACE
        else if(key=="--user-region") {roi.users=true;roi.firstPC=num();roi.lastPC=num();}
        else if(key=="--direct") direct=true;
#endif
        else check(false,"unexpected option "+key);
    }
    check(harts>=1 && harts<=2 && tick>0 && wait<=1024 && limit,"bad platform parameters");
#ifdef PARALLEL
    check(harts==1,"use the spatial top for two wide contexts");
#endif
    if (deny!=~Word(0)) check(dram(deny,8) && !(deny & 7),"denied doubleword must be aligned RAM");
    Verilated::threadContextp()->threads(1);
#ifdef TERRACE
    check(harts<=TERRACE_CORES,"each functional Linux hart needs a separate physical core");
    auto cache=direct?nullptr:std::make_unique<Terrace>(soc);
    if(getenv("TERRACE_GU")) {roi.firstPC=0x800016f4;roi.lastPC=0x800016fa;}
#endif
    auto ctx=std::make_unique<Context[]>(harts);
    for (unsigned h=0;h<harts;h++) {
        auto& d=ctx[h].cpu;
        d.io_resetPc=0x1000; d.io_hart=h;
        d.reset=1; d.clock=0; d.eval(); d.clock=1; d.eval(); d.reset=0;
    }
    Word cycle=0,exitval=0;
    while (cycle<limit && !soc.done && !exitval) {
        soc.mtime=cycle/tick;
#ifdef TERRACE
        unsigned fence=0;
        bool in=roi.live;
        auto prior=(cache && roi.firstPC && !in && !roi.done)?cache->totals:Terrace::Stats{};
#endif
        for (unsigned turn=0;turn<harts;turn++) {
            unsigned h=turn;
#ifdef TERRACE
            if(cache) {
                if(harts==2)h^=cycle&1;
                cache->current=h;
            }
#endif
            auto& s=ctx[h]; auto& d=s.cpu;
#ifdef PARALLEL
#ifdef PACKED
            d.wide_deviceWord=soc.tohost>>3;
#endif
            s.pins.drive(cycle,wait,soc.tohost!=0);
#endif
            d.clock=0; d.io_time=soc.mtime; d.io_pending=soc.pending(h);
            d.io_snoop_valid=s.snoop; d.io_snoop_bits=s.addr; s.snoop=false;
            d.io_fetch_ready=d.io_mem_ready=d.io_fetch_error=d.io_mem_error=0;
            d.eval();
            const auto fa=d.io_fetch_address,ma=d.io_mem_address;
            unsigned fn=1u<<d.io_fetch_size,mn=1u<<d.io_mem_size;
            d.io_fetch_ready=s.fi.ready(d.io_fetch_valid,wait);
            d.io_mem_ready=s.ld.ready(d.io_mem_valid,wait);
#ifdef TERRACE
            const bool ci=cache && dram(fa,fn);
            const bool cd=cache && dram(ma,mn) && ((ma>>3)!=(soc.tohost>>3));
            if(ci && d.io_fetch_ready) {
                Word v=0;
                d.io_fetch_ready=cache->fetch(fa,fn,&v);
                d.io_fetch_read=v;
            } else
#endif
            if (d.io_fetch_ready) {
                d.io_fetch_read=soc.load(fa,fn);
                d.io_fetch_error=!(dram(fa,fn) || (fa>=0x1000 && fa<=0x1028-fn));
            }
            if (d.io_mem_ready) {
#ifdef TERRACE
                if(cd) {
                    Word value=0;
                    d.io_mem_ready=cache->probe(ma,mn,value,d.io_mem_write);
                    d.io_mem_read=value;
                } else
#endif
                d.io_mem_read=soc.peek(ma,mn);
                d.io_mem_error=(deny!=~Word(0) && (ma>>3)==(deny>>3)) || !(dram(ma,mn) || soc.device(ma) ||
                    (!d.io_mem_write && ma>=0x1000 && ma<=0x1028-mn));
            }
            if (d.io_fetch_ready || d.io_mem_ready) d.eval();
#ifdef PARALLEL
#ifdef TERRACE
            if(cache && d.wide_stats_running) {
                if(d.wide_fetch_valid && d.wide_fetch_ready)
                    d.wide_fetch_ready=cache->fetch(d.wide_fetch_address,SUMMIT_LANES*4,d.wide_fetch_bits.data());
                if(d.wide_extra_valid && d.wide_extra_ready)
                    d.wide_extra_ready=cache->fetch(d.wide_extra_address,SUMMIT_LANES*4,d.wide_extra_bits.data());
                for(auto& port:s.pins.data) if(port.valid && port.ready) {
                    Word a=port.addr, v=0;
                    port.ready=cache->probe(a,1u<<port.size,v,port.write);
                    port.read=v;
                    port.error=port.ready && deny!=~Word(0) && (a>>3)==(deny>>3);
                }
                d.eval();
                for(auto& port:s.pins.data) if(port.valid && port.ready && !port.error)
                    cache->accept(port.addr,1u<<port.size,port.write,port.data);
            } else
#endif
            s.pins.read(soc,deny);
#ifdef TERRACE
            for(auto& e:s.pins.events) if(e.valid) {
                // Front.Decoded currently forces FENCE.I to the precise path.
                // Make a change to that contract visible to the cache test.
                check((e.bits&0x707f)!=0x100f,"wide FENCE.I requires front-end invalidation");
                roi.event(cycle,h,e.mode,e.pc);
            }
#endif
            s.pins.step(soc,ref,cycle,s,cycle>=logFrom && cycle<logTo?events:nullptr,exitval);
#endif
            s.stalls+=(d.io_fetch_valid && !d.io_fetch_ready) || (d.io_mem_valid && !d.io_mem_ready);
            s.imiss+=d.io_itlbMiss; s.dmiss+=d.io_dtlbMiss; s.walk+=d.io_walking;
            if (d.io_mem_ready && !d.io_mem_error) {
                check(d.io_mem_valid && ma==d.io_mem_address,"unstable bus");
                if (!d.io_walking) check(d.io_retire_valid,"uncommitted access");
#ifdef TERRACE
                if(cd)cache->accept(ma,mn,d.io_mem_write,d.io_mem_data);
#endif
                soc.accept(ma,mn,d.io_mem_write,d.io_mem_data);
                if (d.io_mem_write) {
                    s.stores++;
                    if (harts==2 && dram(ma,mn)) {
                        ctx[h^1].snoop=true; ctx[h^1].addr=ma;
                    }
                    if (soc.tohost && ma==soc.tohost) exitval=soc.load(ma,8);
                } else s.loads++;
            }
#ifdef TERRACE
            l2hit+=d.io_secondHit;walkStart+=d.io_startWalk;
            if(roi.live && h==roi.hart) {
                roi.miss+=d.io_secondHit;roi.walk+=d.io_startWalk;roi.steps+=d.io_walking;
            }
            if(d.io_retire_valid) {
                if((d.io_retire_insn&0x707f)==0x100f)fence|=1u<<h;
                roi.event(cycle,h,d.io_retire_mode,d.io_retire_pc);
            }
#endif
            if (d.io_retire_valid) {
                ++s.retired;
                ref.consume(d.io_retire_mode,d.io_retire_pc,d.io_retire_insn,d.io_retire_fp,d.io_retire_rd,d.io_retire_data);
                if (events && cycle>=logFrom && cycle<logTo)
                    fprintf(events,"%lu %u %u %016lx %08x %c%u %016lx %02x\n",
                        cycle,h,d.io_retire_mode,d.io_retire_pc,d.io_retire_insn,
                        d.io_retire_fp?'f':'x',d.io_retire_rd,d.io_retire_data,d.io_retire_flags);
            }
            if (d.io_trap_valid && s.traps++<traplog)
                fprintf(stderr,"trap cycle=%lu hart=%u pc=%lx cause=%lx tval=%lx\n",
                    cycle,h,d.io_trap_pc,d.io_trap_cause,d.io_trap_tval);
            if (progress && !(cycle%progress))
                fprintf(stderr,"progress %lu h%u pc=%lx retired=%lu traps=%lu\n",
                    cycle,h,d.io_pc,s.retired,s.traps);
            d.clock=1; d.eval();
        }
#ifdef TERRACE
        if(cache) {
            cache->track=in || roi.live;
            if(!in && roi.live) {
                // Include request activity on the edge containing the
                // first retirement, even when it also retires setup.
                cache->region.edgeDelta(prior,cache->totals);
            }
            cache->finish(fence);
            cache->track=roi.live; // exclude probes on the first post-stop edge
        }
#endif
        ++cycle;
    }
    if (ref.stream) { fprintf(stderr,"matched=%lu\n",ref.count); fclose(ref.stream); }
    if (events) check(!fclose(events),"close trace");
#ifdef TERRACE
    if(cache) {
        cache->totals.print("hierarchy");
        if(roi.done) cache->region.print("timedHierarchy");
    }
    fprintf(stderr,"l2tlb=%lu walks=%lu\n",l2hit,walkStart);
    roi.report();
#endif
    if (sig) soc.signature(sig);
    for (unsigned h=0;h<harts;h++) {
        auto& s=ctx[h];
        fprintf(stderr,"hart=%u cycles=%lu retired=%lu traps=%lu itlb=%lu dtlb=%lu walk=%lu "
                "reads=%lu writes=%lu waits=%lu last=%lx state=%u exit=%lx stopped=%u\n",
                h,cycle,s.retired,s.traps,s.imiss,s.dmiss,s.walk,s.loads,s.stores,s.stalls,
                s.cpu.io_pc,s.cpu.io_state,exitval,soc.done);
#ifdef PARALLEL
        s.stats.report();
#endif
        s.cpu.final();
    }
    return exitval==1 || soc.done ? 0:1;
} catch (const std::exception& e) {
    fprintf(stderr,"error %s\n",e.what()); return 2;
}
