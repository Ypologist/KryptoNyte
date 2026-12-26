// Shared-bank experiments. Every RAM write is a delayed, already-retired
// store. The precise path also carries serialized device and atomic requests.
#include "VSpatial.h"
#include "trace.h"
#ifdef DEMAND_METER
#include "demand.h"
#endif
#include <algorithm>
#include <array>

struct Bus {
    CData &valid,&write;
    QData &address,&data;
    CData &size;
    QData &read;
    CData &ready,&error;
};
struct Bank {
    CData &load,&store,&hit,&fill,&l2,&forward,&full,&outstanding,&stalled,&extra;
};
struct Commit {
    CData &valid,&mode,&fp,&rd;
    QData &pc,&data;
    IData &bits;
    CData &flags,&store;
    QData &addr,&value;
    CData &size;
};
#define BUS(p) {d.p##_valid,d.p##_write,d.p##_address,d.p##_data,d.p##_size,d.p##_read,d.p##_ready,d.p##_error}
#define BANK(i) {d.io_bank_##i##_load,d.io_bank_##i##_store,d.io_bank_##i##_hit,d.io_bank_##i##_fill, \
    d.io_bank_##i##_l2,d.io_bank_##i##_forward,d.io_bank_##i##_full,d.io_bank_##i##_outstanding, \
    d.io_bank_##i##_stalled,d.io_bank_##i##_extra}
#define COMMIT(i) {d.io_commits_##i##_valid,d.io_commits_##i##_mode,d.io_commits_##i##_fp, \
    d.io_commits_##i##_rd,d.io_commits_##i##_pc,d.io_commits_##i##_data,d.io_commits_##i##_insn, \
    d.io_commits_##i##_flags,d.io_writes_##i##_valid,d.io_writes_##i##_addr,d.io_writes_##i##_data,d.io_writes_##i##_size}
#define FETCH(i) if (d.io_fetch_##i##_ready && d.io_fetch_##i##_valid) { \
    Word addr=d.io_fetch_##i##_address; \
    for (unsigned j=0;j<16;j++) { \
        Word a=addr+j*4; d.io_fetch_##i##_bits[j]=soc.load(a,2) | (soc.load(a+2,2)<<16); \
    } }
#define TRAP(i) if (d.io_trap_##i##_valid && traps[i]++<traplog) \
    fprintf(stderr,"trap h%d cycle=%lu pc=%lx cause=%lx tval=%lx\n", i,cycles,d.io_trap_##i##_pc, \
        d.io_trap_##i##_cause,d.io_trap_##i##_tval)
#ifndef BANKS
#define BANKS 8
#endif
#ifndef RECORDS
#define RECORDS 16
#endif
#ifndef THREADS
#define THREADS 2
#endif
int main(int argc,char** argv) try {
    constexpr unsigned width=8/THREADS;
    unsigned harts=THREADS,wait=0,latency=1,tick=1,traplog=20;
    bool boot=false;
    Word limit=10000000,progress=0;
    Platform soc;
    Reference ref;
    const char* sig=nullptr;
    FILE* log=nullptr;
    for (int i=1;i<argc;i++) {
        std::string key=argv[i];
        auto arg=[&](){check(++i<argc,key+" needs value");return argv[i];};
        auto num=[&](){return strtoul(arg(),nullptr,0);};
        if (key=="--elf") soc.elf(arg());
        else if (key=="--boot") {
            auto fw=arg(); auto image=arg(); auto dt=arg();
            soc.boot(fw,image,dt); boot=true;
        } else if (key=="--initrd") soc.raw(arg(),base+0x8000000);
        else if (key=="--on") { soc.trigger=arg(); soc.script=arg(); }
        else if (key=="--until") soc.stop=arg();
        else if (key=="--tick") tick=num();
        else if (key=="--traps") traplog=num();
        else if (key=="--harts") harts=num();
        else if (key=="--wait") wait=num();
        else if (key=="--latency") latency=num();
        else if (key=="--cycles") limit=num();
        else if (key=="--progress") progress=num();
        else if (key=="--spike") ref.start(arg());
        else if (key=="--signature") sig=arg();
        else if (key=="--trace") { log=fopen(arg(),"w"); check(log,"trace output"); }
        else check(false,"unexpected option "+key);
    }
    check(harts>=1 && harts<=THREADS && latency && wait<1024 && tick && (boot != bool(soc.tohost)),"settings");
    check(!ref.stream || harts==1,"use an independent reference for a single stream");
#ifdef PACKED
    const bool replayLog=std::getenv("SUMMIT_REPLAY_LOG")!=nullptr;
#endif
    Verilated::threadContextp()->threads(1);
    VSpatial d;
#ifdef DEMAND_METER
    DemandMeter meter;
    Word invalidated=0,l1Lost=0,l2Lost=0;
#endif
    Bus bus[]={BUS(io_ram_0),BUS(io_ram_1),BUS(io_ram_2),BUS(io_ram_3),
#if BANKS==8
               BUS(io_ram_4),BUS(io_ram_5),BUS(io_ram_6),BUS(io_ram_7),
#endif
               BUS(io_precise)};
    Bank bank[]={BANK(0),BANK(1),BANK(2),BANK(3)
#if BANKS==8
                 ,BANK(4),BANK(5),BANK(6),BANK(7)
#endif
    };
    static_assert(sizeof(bank)/sizeof(Bank)==BANKS);
    // One store buffer per bank. A completed bank transfer consumes
    // exactly one earlier retirement, even if its replacement arrives
    // on the same clock. Observe byte width and all store data bits.
    struct Pending { bool valid; Word addr, value; unsigned size; };
    Pending pending[BANKS]={};
    Word backingWrites=0,extras=0;
    Commit commit[]={COMMIT(0),COMMIT(1),COMMIT(2),COMMIT(3),COMMIT(4),COMMIT(5),COMMIT(6),COMMIT(7)};
    Word iFills=0,iSplits=0,fpFull=0,fpMixed=0,fp[2]={};
    Word cycles=0,exitval=0,count[2]={},traps[2]={},issued[2]={},mixed=0,combined=0;
    Word hits=0,loads=0,stores=0,forward=0,fill=0,l2=0,conflict=0,full=0,stalls=0;
    Word request[BANKS+1]={},stable[BANKS+1]={},done[2]={},visible=0;
    unsigned maxOutstanding=0,peakL=0,peakS=0;
    d.io_enable=(1<<harts)-1;
#ifdef PACKED
    d.io_deviceWord=soc.tohost>>3;
#endif
    d.io_resetPc_0=0x1000;
#if THREADS==2
    d.io_resetPc_1=0x1000;
#endif
    d.reset=1;d.clock=0;d.eval();d.clock=1;d.eval();d.reset=0;
    while (cycles<limit && !visible && !soc.done) {
        d.clock=0;
        d.io_time=soc.mtime=cycles/tick;
        d.io_pending_0=soc.pending(0);
        d.io_fetch_0_ready=!(cycles%(wait+1));
#if THREADS==2
        d.io_fetch_1_ready=harts==2 && !((cycles+1)%(wait+1));
        d.io_pending_1=soc.pending(1);
#endif
        for (auto& p:bus) { p.ready=0;p.error=0; }
        d.eval();
        FETCH(0)
#if THREADS==2
        FETCH(1)
#endif
        for (unsigned j=0;j<=BANKS;j++) {
            auto& p=bus[j];
            if (!p.valid) { check(request[j]==0,"lost backing request"); continue; }
            if (!request[j]) {
                request[j]=cycles+(j==BANKS?1:latency)+((cycles*17+j*23)%(wait+1));
                stable[j]=p.address;
            }
            check(stable[j]==p.address,"changed stalled backing address");
            const unsigned size=1u<<p.size;
            p.ready=(cycles+1==request[j]);
            p.read=soc.peek(p.address,size);
            p.error=!(dram(p.address,size) || soc.device(p.address) ||
                      (!p.write && p.address>=0x1000 && p.address<=0x1028-size));
        }
        d.eval();
        for (unsigned j=0;j<=BANKS;j++) {
            auto& p=bus[j];
            if (j<BANKS) {
                auto& last=pending[j];
                check(last.valid==bool(p.valid && p.write),"buffered store lost or duplicated");
                if (last.valid) {
                    check(last.addr==p.address && last.value==p.data && last.size==p.size,
                          "changed write while waiting for backing RAM");
                    if (p.ready) {
                        check(!p.error,"backing write error");
                        last.valid=false;
                        ++backingWrites;
                    }
                }
            }
            if (!p.ready) continue;
            check(p.valid && p.address==stable[j],"response ownership");
            request[j]=0;
            if (p.error) continue;
            soc.accept(p.address,1u<<p.size,p.write,p.data);
            if (!boot && p.write && p.address==soc.tohost) {
                visible=soc.load(soc.tohost,8);
                if (j==BANKS) exitval=visible;
            }
        }
        iFills+=__builtin_popcount(d.io_icFill);iSplits+=__builtin_popcount(d.io_icSplit);
#ifdef PACKED
        // Short shared-load replay fixture. Log accepted data probes
        // separately from reads by the precise, serial path.
        if (log && replayLog) {
            if (d.io_internal_0_detail_probe && !d.io_internal_0_detail_retry)
                fprintf(stderr,"early h0 cycle=%lu mask=%u\n",cycles,d.io_internal_0_detail_probe);
            if (d.io_internal_0_precise)
                fprintf(stderr,"step h0 cycle=%lu\n",cycles);
            auto& serial=bus[BANKS];
            if (serial.valid && serial.ready && !serial.write && !d.io_owner)
                fprintf(stderr,"read h0 cycle=%lu addr=%lx value=%lx\n",cycles,serial.address,serial.read);
        }
#endif
#ifdef DEMAND_METER
        const Word samples[]={d.io_meter_0,d.io_meter_1,d.io_meter_2,d.io_meter_3,
                             d.io_meter_4,d.io_meter_5,d.io_meter_6,d.io_meter_7};
        for(unsigned j=0;j<8;j++) if(samples[j]>>52) {
            auto t=samples[j];
            meter.observe(j/width,cycles,t&((Word(1)<<50)-1),(t>>51)&1,(t>>50)&1);
        }
        for(auto v:{d.io_erased_0,d.io_erased_1,d.io_erased_2,d.io_erased_3,
                    d.io_erased_4,d.io_erased_5,d.io_erased_6,d.io_erased_7}) {
            invalidated+=v>>16;l1Lost+=(v>>8)&255;l2Lost+=v&255;
        }
#endif
        TRAP(0);
        unsigned i0=__builtin_popcount(d.io_internal_0_issue);
        unsigned i1=0;
#if THREADS==2
        TRAP(1);
#endif
        unsigned f0=__builtin_popcount(d.io_internal_0_floating);
        unsigned f1=0;
#if THREADS==2
        f1=__builtin_popcount(d.io_internal_1_floating);
        check(f0<=3 && f1<=3,"FP partition");
        i1=__builtin_popcount(d.io_internal_1_issue);
#endif
        fp[0]+=f0; fp[1]+=f1; fpMixed+=f0 && f1; fpFull+=f0+f1==6;
        issued[0]+=i0;issued[1]+=i1;mixed+=i0&&i1;combined+=(i0+i1)==8;
        unsigned outstanding=0,ld=0,st=0;
        for (auto& k:bank) {
            check(k.hit+k.forward==k.load && k.extra<=k.hit && !(k.store && k.load),"read ports");
            extras+=k.extra;
            ld+=k.load; st+=k.store;forward+=k.forward;hits+=k.hit;fill+=k.fill;l2+=k.l2;
            full+=k.full;outstanding+=k.outstanding;stalls+=k.stalled;
        }
        conflict+=__builtin_popcount(d.io_conflict);
        maxOutstanding=std::max(maxOutstanding,outstanding);
        peakL=std::max(peakL,ld);peakS=std::max(peakS,st);
        check(ld<=4 && st<=2 && outstanding<=RECORDS,"bandwidth cap");
        loads+=ld;stores+=st;
        for (unsigned j=0;j<8;j++) {
            auto& c=commit[j];
            if (!c.valid) continue;
            unsigned h=j/width;
            if (done[h]) {
                check(!c.rd && !c.store && ((c.bits&0xe003)==0xa001 || (c.bits&0xfff)==0x6f ||
                      (c.bits&0x7f)==0x17),"post-host effect");
                continue;
            }
            if (c.store) {
                auto& next=pending[(c.addr>>3)&(BANKS-1)];
                check(!next.valid,"overwrote unacknowledged bank store");
                next={true,c.addr,c.value,c.size};
            }
            ++count[h];
            ref.consume(c.mode,c.pc,c.bits,c.fp,c.rd,c.data);
            if (log) fprintf(log,"%lu %u %u %016lx %08x %c%u %016lx %02x\n",
                cycles,h,c.mode,c.pc,c.bits,c.fp?'f':'x',c.rd,c.data,c.flags);
            if (!boot && c.store && c.addr==soc.tohost && c.value) {
                exitval=c.value;done[h]=cycles+1;
            }
        }
        if (progress && !(cycles%progress)) fprintf(stderr,
            "cycle %lu retired %lu,%lu traps %lu,%lu idle %d outstanding %u\n",
            cycles,count[0],count[1],traps[0],traps[1],d.io_idle,outstanding);
        d.clock=1;d.eval();++cycles;
    }
    if (log) fclose(log);
    if (sig) soc.signature(sig);
    if (ref.stream) { fprintf(stderr,"matched=%lu\n",ref.count);fclose(ref.stream); }
    fprintf(stderr,"cycles=%lu retired=%lu,%lu issue=%lu,%lu mixed=%lu all8=%lu traps=%lu,%lu "
            "loads=%lu stores=%lu hit=%lu forward=%lu fills=%lu l2=%lu mshr=%u full=%lu "
            "contended=%lu stalls=%lu peakLoads=%u peakStores=%u exit=%lx visible=%lx\n",
            cycles,count[0],count[1],issued[0],issued[1],mixed,combined,traps[0],traps[1],
            loads,stores,hits,forward,fill,l2,maxOutstanding,full,conflict,stalls,peakL,peakS,exitval,visible);
    unsigned remaining=0;
    for (auto& p:pending) remaining+=p.valid;
    check(stores==backingWrites+remaining,"missing bank-store acknowledgement");
    fprintf(stderr,"backingWrites=%lu pendingStores=%u\n",backingWrites,remaining);
    fprintf(stderr,"secondaryHits=%lu banks=%d records=%d\n",extras,BANKS,RECORDS);
    fprintf(stderr,"icFills=%lu splitCycles=%lu\n",iFills,iSplits);
    fprintf(stderr,"fp=%lu,%lu fpMixed=%lu fpFull=%lu\n",fp[0],fp[1],fpMixed,fpFull);
#ifdef DEMAND_METER
    meter.report(harts);
    fprintf(stderr,"clears=%lu lostL1=%lu lostL2=%lu\\n",invalidated,l1Lost,l2Lost);
#endif
    d.final();
    if (boot) return soc.done ? 0:1;
    return visible==1 && exitval==1 ? 0:1;
} catch(const std::exception& e) {
    fprintf(stderr,"error %s\n",e.what());return 2;
}
