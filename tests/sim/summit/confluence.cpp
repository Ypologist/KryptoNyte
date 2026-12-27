// One clocked SMT2 top, one shared Terrace hierarchy. RTL arbitrates
// the two windows and assigns operation classes to physical lanes.
#include "VConfluence.h"
#include "trace.h"
#include "terrace.h"
#include "demand.h"

#ifdef REACH
static constexpr unsigned W=REACH, FETCH_WORDS=16;
#else
static constexpr unsigned W=8, FETCH_WORDS=8;
#endif
#ifdef RAPIDS
static constexpr unsigned PRODUCT_BUDGET=RAPIDS;
#else
static constexpr unsigned PRODUCT_BUDGET=4;
#endif
static constexpr unsigned FETCH_BYTES=4*FETCH_WORDS;
#if REACH == 10
using LaneBits=SData;
#define FULL_SLOTS "all10"
#else
using LaneBits=CData;
#define FULL_SLOTS "all8"
#endif

struct Bus {
    CData &valid,&size,&write,&ready,&error;
    QData &addr,&data,&read;
};
struct Request {
    Bus pin;
    CData &offer,&store,&size;
    QData &addr,&token;
    bool sampled=false,hit=false;
    Word id=0;
};
struct Fetch { CData &valid,&ready; QData &address; VlWide<FETCH_WORDS>& bits; };
struct Event { CData &valid,&mode,&fp,&rd; QData &pc,&data; IData &inst; CData &flags; };
struct Status {
    LaneBits &issue,&dispatch,&fp,&mul,&br,&early,&forwarded,&retry;
    CData &redirect,&head,&precise;
    SData &rows;
    CData &trap;
    QData &pc,&cause,&tval;
};
#define BUS(p) {d.p##_valid,d.p##_size,d.p##_write,d.p##_ready,d.p##_error,d.p##_address,d.p##_data,d.p##_read}
#define FETCH(p) {d.p##_valid,d.p##_ready,d.p##_address,d.p##_bits}
#define REQ(h,j) {BUS(io_data_##h##_##j),d.io_request_##h##_##j##_valid,d.io_request_##h##_##j##_store, \
    d.io_request_##h##_##j##_size,d.io_request_##h##_##j##_addr,d.io_token_##h##_##j}
#define EVENT(h,j) {d.io_committed_##h##_##j##_valid,d.io_committed_##h##_##j##_mode, \
    d.io_committed_##h##_##j##_fp,d.io_committed_##h##_##j##_rd,d.io_committed_##h##_##j##_pc, \
    d.io_committed_##h##_##j##_data,d.io_committed_##h##_##j##_insn,d.io_committed_##h##_##j##_flags}
#define STATUS(h) {d.io_stats_##h##_issue,d.io_stats_##h##_dispatch,d.io_stats_##h##_floating, \
    d.io_stats_##h##_multiply,d.io_stats_##h##_branches,d.io_stats_##h##_detail_probe, \
    d.io_stats_##h##_detail_forwarded,d.io_stats_##h##_detail_retry,d.io_stats_##h##_redirect, \
    d.io_stats_##h##_detail_head,d.io_stats_##h##_precise,d.io_stats_##h##_rows, \
    d.io_trap_##h##_valid,d.io_trap_##h##_pc,d.io_trap_##h##_cause,d.io_trap_##h##_tval}
#if REACH == 10
#define ROW(f,h) {f(h,0),f(h,1),f(h,2),f(h,3),f(h,4),f(h,5),f(h,6),f(h,7),f(h,8),f(h,9)}
#else
#define ROW(f,h) {f(h,0),f(h,1),f(h,2),f(h,3),f(h,4),f(h,5),f(h,6),f(h,7)}

#endif

static unsigned pop(unsigned n) { return __builtin_popcount(n); }

struct Counts {
    Word total=0,traps=0,issue=0,issued[W+1]={},commits[W+1]={},zero[9]={},idle=0,maxGap=0;
    Word above=0,raced=0,checked=0,retries=0,forwards=0,redirect=0,rows=0;
    void record(Status& s,unsigned n,bool replay,bool mixed) {
        auto k=pop(s.issue);
        ++issued[k];++commits[n];total+=n;issue+=k;
        if(!n)++zero[s.head];
        if(n) idle=0; else maxGap=std::max(maxGap,++idle);
        above+=mixed && k>4;
        checked+=pop(s.early);
        raced+=replay;retries+=pop(s.retry);
        forwards+=pop(s.forwarded);redirect+=s.redirect;rows+=s.rows;
    }
    void report(unsigned h,Word clocks,bool boot=false,bool stopped=false) {
        fprintf(stderr,"hart=%u cycles=%lu retired=%lu issue=%lu traps=%lu mixedAbove4=%lu "
                "maxGap=%lu replay=%lu probes=%lu retries=%lu forwards=%lu redirects=%lu rows=%lu%s\n",
                h,clocks,total,issue,traps,above,maxGap,raced,checked,retries,forwards,redirect,rows,
                boot?(stopped?" stopped=1":" stopped=0"):"");
        auto hist=[h](const char* s,auto& row){
            fprintf(stderr,"%s%u",s,h);
            for(auto x:row)fprintf(stderr," %lu",x);
            fputc('\n',stderr);
        };
        hist("issue",issued);hist("retire",commits);hist("noCommit",zero);
    }
};

#ifdef RELAY
// The prediction switch is sampled before reset and held for the run.
// Discarded includes predictions squashed or unresolved at simulation end.
struct Predictions {
    Word value=0,rename=0,verifiedV=0,verifiedR=0,wrongV=0,wrongR=0,wrongAddr=0,consumers=0;
    void print(unsigned h, unsigned mode) const {
        check(value>=verifiedV+wrongV && rename>=verifiedR+wrongR && wrongR>=wrongAddr,
              "prediction accounting");
        fprintf(stderr,"relay h=%u policy=%u vp=%lu mr=%lu okV=%lu okR=%lu wrongV=%lu wrongR=%lu "
                "alias=%lu consumers=%lu discarded=%lu\n",h,mode,value,rename,verifiedV,verifiedR,
                wrongV,wrongR,wrongAddr,consumers,value+rename-verifiedV-verifiedR-wrongV-wrongR);
    }
};
#define ADD_STAT(h,f) pred[h].f+=d.events_##h##_##f
#define RECORD(h) do { ADD_STAT(h,value); ADD_STAT(h,rename); ADD_STAT(h,verifiedV); \
    ADD_STAT(h,verifiedR); ADD_STAT(h,wrongV); ADD_STAT(h,wrongR); \
    ADD_STAT(h,wrongAddr); ADD_STAT(h,consumers); } while(0)
#endif

#ifdef FOLD
// Count admissions and retirements separately: a move on a squashed
// path can save an issue slot without ever reaching retirement.
struct Removed {
    Word possible=0,fresh=0,unready=0,moves=0,literals=0,keptMoves=0,keptLiterals=0;
    void print(unsigned h, unsigned mode) const {
        check(possible==fresh+unready+moves && moves>=keptMoves && literals>=keptLiterals,
              "rename accounting");
        fprintf(stderr,"fold h=%u mode=%u possible=%lu fresh=%lu unready=%lu moves=%lu "
                "literals=%lu keptMoves=%lu keptLiterals=%lu\n",
                h,mode,possible,fresh,unready,moves,literals,keptMoves,keptLiterals);
    }
};
#define ADD_FOLD(h,f) folded[h].f+=d.removed_##h##_##f
#define TAKE_FOLD(h) do { ADD_FOLD(h,possible); ADD_FOLD(h,fresh); ADD_FOLD(h,unready); \
    ADD_FOLD(h,moves); ADD_FOLD(h,literals); ADD_FOLD(h,keptMoves); ADD_FOLD(h,keptLiterals); } while(0)
#endif

#ifdef GROVE
// Branch masks use retirement slots. Slice each with the exact event
// interval, including partial timer-start and timer-stop groups.
struct Directions {
    Word branches=0,taken=0,wrong=0,localWrong=0,tageWrong=0,scWrong=0;
    Word fixed=0,harmed=0,provider=0,alternate=0,trained=0,repaired=0;
    void print(unsigned h,unsigned mode,bool timed) const {
        check(branches>=taken && branches>=wrong && branches>=provider &&
              provider>=alternate && tageWrong+harmed==scWrong+fixed &&
              fixed<=tageWrong && harmed<=scWrong,"direction counts");
        fprintf(stderr,"grove h=%u policy=%u timed=%u branches=%lu taken=%lu wrong=%lu "
                "localWrong=%lu tageWrong=%lu scWrong=%lu fixed=%lu harmed=%lu "
                "provider=%lu alternate=%lu trained=%lu repaired=%lu\n",h,mode,timed,
                branches,taken,wrong,localWrong,tageWrong,scWrong,fixed,harmed,
                provider,alternate,trained,repaired);
    }
};
#define GROVE_SLOT(h,f) stats.f+=pop(d.observed_##h##_##f & mask)
#define GROVE_EDGE(h) do { GROVE_SLOT(h,branches); GROVE_SLOT(h,taken); \
    GROVE_SLOT(h,wrong); GROVE_SLOT(h,localWrong); GROVE_SLOT(h,tageWrong); \
    GROVE_SLOT(h,scWrong); GROVE_SLOT(h,fixed); GROVE_SLOT(h,harmed); \
    GROVE_SLOT(h,provider); GROVE_SLOT(h,alternate); \
    if(!slice) { stats.trained+=d.observed_##h##_trained; \
        stats.repaired+=d.observed_##h##_repaired; } } while(0)
#endif

#ifdef WEAVE
struct Combined {
    Word allocated=0,issued=0,retired=0,timed=0,stores=0,addresses=0,data=0,together=0,links=0;
    void print(unsigned h,unsigned mode) const {
        check(allocated>=issued && issued>=retired && timed<=retired &&
              (mode || allocated==0) && addresses+data==stores+together,"pair accounting");
        fprintf(stderr,"weave h=%u enabled=%u allocated=%lu issued=%lu retired=%lu timed=%lu "
                "stores=%lu addresses=%lu data=%lu together=%lu links=%lu\n",
                h,mode,allocated,issued,retired,timed,stores,addresses,data,together,links);
    }
};
#define ADD_WEAVE(h,f) pairs[h].f+=d.compound_##h##_##f
#define PAIR_EDGE(h) do { ADD_WEAVE(h,allocated); ADD_WEAVE(h,issued); ADD_WEAVE(h,stores); \
    ADD_WEAVE(h,addresses); ADD_WEAVE(h,data); ADD_WEAVE(h,together); ADD_WEAVE(h,links); \
    pairs[h].retired+=pop(d.compound_##h##_retired); \
    pairs[h].timed+=pop(selected & d.compound_##h##_retired); } while(0)
#endif

#ifdef TIDE
struct Disambiguation {
    Word unknown=0,eligible=0,started=0,probes=0,clean=0,changed=0,faults=0,waiting=0;
    void print(unsigned h,unsigned mode) const {
        check(unknown>=eligible && eligible>=started && (mode || !started) &&
              started>=clean+changed+faults && probes>=clean+changed+faults,
              "selective validation accounting");
        fprintf(stderr,"tide h=%u enabled=%u unknown=%lu eligible=%lu started=%lu probes=%lu "
                "clean=%lu changed=%lu faults=%lu abandoned=%lu waiting=%lu\n",
                h,mode,unknown,eligible,started,probes,clean,changed,faults,
                started-clean-changed-faults,waiting);
    }
};
#define ADD_TIDE(h,f) trials[h].f+=d.disambiguation_##h##_##f
#define TIDE_EDGE(h) do { ADD_TIDE(h,unknown); ADD_TIDE(h,eligible); ADD_TIDE(h,started); \
    ADD_TIDE(h,probes); ADD_TIDE(h,clean); ADD_TIDE(h,changed); ADD_TIDE(h,faults); \
    ADD_TIDE(h,waiting); } while(0)
#endif

int main(int argc,char** argv) try {
    Platform soc;
    bool linuxBoot=false;
#ifdef ATLAS
    Interval user;
    Word userWide=0,userPeak=0;
    Word translated[2][2]={},occupiedVM[2][2]={},peakVM[2][2]={};
    Word translatedReads[2]={},translatedWrites[2]={};
#endif
    Reference ref;
    unsigned harts=1,wait=0,tick=1,traplog=20;
    Word limit=10000000,progress=0,deny=~Word(0);
#ifdef TIDE
    Word revoke=~Word(0);
#endif
    bool direct=std::getenv("SUMMIT_DIRECT"),recheck=std::getenv("SUMMIT_REREAD");
    const bool replayLog=std::getenv("SUMMIT_REPLAY_LOG");
    const char *signature=nullptr;
    FILE* trace=nullptr;
    FILE* grants=nullptr;
#ifdef INLET
    FILE* vtrace=nullptr;
#endif
    for(int i=1;i<argc;i++) {
        std::string key=argv[i];
        auto arg=[&](){check(++i<argc,key+" needs value");return argv[i];};
        auto num=[&](){return strtoul(arg(),nullptr,0);};
        if(key=="--elf")soc.elf(arg());
#ifdef ATLAS
        else if(key=="--boot") {
            const auto fw=arg();const auto image=arg();const auto dt=arg();
            soc.boot(fw,image,dt);linuxBoot=true;
        }
        else if(key=="--initrd")soc.raw(arg(),base+0x8000000);
        else if(key=="--until")soc.stop=arg();
        else if(key=="--input")soc.input=arg();
        else if(key=="--on"){soc.trigger=arg();soc.script=arg();}
        else if(key=="--user-region"){user.users=true;user.firstPC=num();user.lastPC=num();}
#endif
        else if(key=="--harts")harts=num();
        else if(key=="--tick")tick=num();
        else if(key=="--traps")traplog=num();
        else if(key=="--wait")wait=num();
        else if(key=="--deny-word")deny=num();
#ifdef TIDE
        else if(key=="--revoke-after-read")revoke=num();
#endif
        else if(key=="--cycles")limit=num();
        else if(key=="--progress")progress=num();
        else if(key=="--grant-log") {
            check(!grants,"second grant log");
            grants=fopen(arg(),"wx");
            check(grants,"new grant log");
            fprintf(grants,"cycle,h0,h1,branches,complex,fp,readOffer,writeOffer,read,write,retired\n");
        }
        else if(key=="--spike")ref.start(arg());
        else if(key=="--signature")signature=arg();
#ifdef INLET
        else if(key=="--vector-log"){vtrace=fopen(arg(),"w");check(vtrace,"packed trace");}
#endif
        else if(key=="--trace"){trace=fopen(arg(),"w");check(trace,"trace output");}
        else if(key=="--direct")direct=true;
        else if(key=="--reread")recheck=true;
        else check(false,"unexpected option "+key);
    }
    check(harts>=1 && harts<=2 && tick && wait<1024 &&
          (linuxBoot?(!soc.tohost && !soc.stop.empty()):bool(soc.tohost)),"platform parameters");
    check(!ref.stream || harts==1,"use duet.py for independent references");
    check(deny==~Word(0) || (dram(deny,8) && !(deny&7)),"denied address");
#ifdef TIDE
    check(revoke==~Word(0) || (harts==1 && deny==~Word(0) &&
          dram(revoke,8) && !(revoke&7)),"revocation needs one aligned word and one hart");
#endif
    Verilated::threadContextp()->threads(1);
    VConfluence d;
    Bus serial=BUS(io_serial),fetch[]={BUS(io_fetch_0),BUS(io_fetch_1)};
    Fetch block[]={FETCH(io_block_0),FETCH(io_block_1),FETCH(io_extra_0),FETCH(io_extra_1)};
    Request ports[2][W]={ROW(REQ,0),ROW(REQ,1)};
    Event commits[2][W]={ROW(EVENT,0),ROW(EVENT,1)};
    Status st[]={STATUS(0),STATUS(1)};
    Counts c[2];
#ifdef REACH
    Word incoming[17]={},occupancy[49]={},decoded[W+1]={},allocated[W+1]={};
    Word targets[3]={},bothDecoded=0,words=0;
    struct Pressure {
        Word full=0,empty=0,lsq=0,miss=0,ready=0,iq=0,st=0,maxReady=0,checkpoints=0,peak=0;
    } pressure[2];
#endif
    DemandMeter meter;
    Interval roi[2];
    auto cache=direct?nullptr:std::make_unique<Terrace>(soc);
    const bool timed=std::getenv("TERRACE_GU");
    for(unsigned h=0;h<harts && timed;h++) {
        auto& a=roi[h];a.hart=h;a.firstPC=base+(Word(h)<<24)+0x16f4;a.lastPC=a.firstPC+6;
    }
    Word cycle=0,exitval=0,mixed=0,all=0,fpMixed=0,fpFull=0,stall=0,occupied[W+1]={},issued[W+1]={};
    Word requests=0,stores=0,samples=0;
    unsigned random=1;
    auto allow=[&](){
        if(!wait)return true;
        random=1664525*random+1013904223;
        return ((random>>8)%(wait+1))==0;
    };
    d.io_enable=(1<<harts)-1;
    d.io_recheck=recheck;
#ifdef RELAY
    Predictions pred[2];
    const char *setting=std::getenv("SUMMIT_RELAY");
    check(!setting || (setting[0]>='0' && setting[0]<='3' && !setting[1]),"SUMMIT_RELAY must be 0..3");
    d.policy=setting?setting[0]-'0':0;
#endif
#ifdef FOLD
    Removed folded[2];
    const char *fold=std::getenv("SUMMIT_FOLD");
    check(!fold || (fold[0]>='0' && fold[0]<='3' && !fold[1]),"SUMMIT_FOLD must be 0..3");
    d.erase=fold?fold[0]-'0':0;
#endif
#ifdef GROVE
    Directions dirs[2][2];
    const char *grove=std::getenv("SUMMIT_GROVE");
    check(!grove || (grove[0]>='0' && grove[0]<='2' && !grove[1]),"SUMMIT_GROVE must be 0..2");
    d.direction=grove?grove[0]-'0':0;
#ifdef CAIRN
    struct Training {
        Word edges=0, multi=0, missEdges=0, firstWrong=0, selectedWrong=0, changed=0;
    } training[2];
    d.preferError=Terrace::setting("SUMMIT_PREFER_ERROR",0,0,1);
#endif
#endif
#ifdef WEAVE
    Combined pairs[2];
    const char* weave=std::getenv("SUMMIT_WEAVE");
    check(!weave || ((weave[0]=='0' || weave[0]=='1') && !weave[1]),"SUMMIT_WEAVE must be 0 or 1");
    d.combine=weave?weave[0]-'0':0;
#endif
#ifdef TIDE
    Disambiguation trials[2];
    const char* tide=std::getenv("SUMMIT_TIDE");
    check(!tide || ((tide[0]=='0' || tide[0]=='1') && !tide[1]),"SUMMIT_TIDE must be 0 or 1");
    d.passUnknown=tide?tide[0]-'0':0;
#endif
#ifdef BROOK
    d.anticipate=Terrace::setting("SUMMIT_BROOK",0,0,3);
    check(!d.anticipate || cache,"Brook requires actual L1D");
    check(!cache || !cache->prefetch,"use separate next-line control");
    bool turn=false;
#endif
#ifdef ESTUARY
    d.advanceAcc=Terrace::setting("SUMMIT_LATE",0,0,1);
    Word lateAcc[2]={};
#endif
#ifdef FJORD
    struct FpTransfers {
        Word loads=0,stores=0,forwarded=0,replay=0;
    } fjord[2];
#endif
#ifdef HORIZON
    const unsigned stream=Terrace::setting("SUMMIT_AHEAD",0,0,2);
    d.horizons_0_enable=d.horizons_1_enable=(stream!=0);
    d.horizons_0_bypass=d.horizons_1_bypass=(stream==2);
    struct Look {
        Word enqueued=0, accepted=0, hits=0, repaired=0, clears=0;
        Word bubbles=0, full=0, peak=0, live=0, dropped=0, fallback=0;
        void observe(bool push,bool pop,bool hit,bool repair,bool restart,
                     bool empty,bool limit,unsigned before,unsigned removed,bool demand) {
            check(!demand || (!before && !pop && !push),"fallback used with queued hint");
            fallback+=demand;
            check(before==live && pop+removed<=before,"descriptor conservation");
            check((!repair && !hit) || pop,"unconsumed prediction");
            live=before+push-pop-removed;
            peak=std::max(peak,live);
            enqueued+=push; accepted+=pop; hits+=hit; repaired+=repair;
            clears+=restart; bubbles+=empty; full+=limit; dropped+=removed;
            check(enqueued==accepted+dropped+live,"fetch hints");
        }
    } ahead[2];
#endif
#ifdef BASIN
    d.limits_live=Terrace::setting("SUMMIT_WINDOW",160,1,160);
    d.limits_unfinished=Terrace::setting("SUMMIT_RESERVE",160,1,160);
    d.limits_controls=Terrace::setting("SUMMIT_BRANCHES",160,1,160);
    d.limits_loads=Terrace::setting("SUMMIT_LOADS",96,1,96);
    d.limits_stores=Terrace::setting("SUMMIT_STORES",64,1,64);
    struct Sample {
        Word clocks=0,sum=0,full=0,maximum=0;
        void edge(unsigned n,unsigned limit) {
            check(n<=limit,"admission overflow");
            clocks++;sum+=n;full+=n==limit;maximum=std::max<Word>(maximum,n);
        }
        void print(unsigned hart,const char* name,unsigned limit) const {
            fprintf(stderr,"basin h=%u resource=%s cap=%u clocks=%lu sum=%lu full=%lu peak=%lu\n",
                    hart,name,limit,clocks,sum,full,maximum);
        }
    };
    struct Budget { Sample live,unfinished,controls,loads,stores; } use[2];
#endif
    d.io_deviceWord=soc.tohost>>3;
    d.reset=1;d.clock=0;d.eval();d.clock=1;d.eval();d.reset=0;
    while(cycle<limit && !exitval && !soc.done) {
        const Word previousRequests=requests,previousStores=stores;
#ifdef ATLAS
        const bool measuring=user.live;
        const Word oldUser=user.count;
        Terrace::Stats prior{};
        if(user.users && cache && !measuring && !user.done)prior=cache->totals;
#endif
        soc.mtime=cycle/tick;
        const unsigned next0=soc.pending(0),next1=soc.pending(1);
        const bool changed=cycle==0 || next0!=d.io_pending_0 || next1!=d.io_pending_1;
        d.io_time=soc.mtime;
        d.io_pending_0=next0;d.io_pending_1=next1;
        // The rising evaluation already settled the next cycle's previews.
        // They are independent of ready and read. Refresh on IRQ changes.
        if(changed)d.eval();
        d.clock=0;
        unsigned order=d.io_phase;
        for(unsigned t=0;t<2;t++) {
            auto& b=fetch[t];
            b.ready=b.error=0;
            if(!b.valid || !allow()) continue;
            unsigned bytes=1u<<b.size;
            Word v=0;
            if(cache && dram(b.addr,bytes)) b.ready=cache->fetch(b.addr,bytes,&v);
            else {
                b.ready=1;v=soc.load(b.addr,bytes);
                b.error=!(dram(b.addr,bytes) || (b.addr>=0x1000 && b.addr<=0x1028-bytes));
            }
            b.read=v;
        }
        unsigned blocks=0;
        for(unsigned k=0;k<4;k++) {
            auto& f=block[k^order];
            f.ready=0;
            if(!f.valid || !allow())continue;
            ++blocks;
            check(dram(f.address,FETCH_BYTES),"fetch range");
            if(cache)f.ready=cache->fetch(f.address,FETCH_BYTES,f.bits.data());
            else {memcpy(f.bits.data(),soc.ram.get()+(f.address-base),FETCH_BYTES);f.ready=1;}
        }
        check(blocks<=2,"fetch width");
        serial.ready=serial.error=0;
        const bool slow=serial.valid;
        const auto sa=serial.addr;
        const auto sn=1u<<serial.size;
        const bool cacheable=slow && cache && dram(sa,sn) && ((sa>>3)!=(soc.tohost>>3));
        if(slow && allow()) {
            Word v=0;
            if(cacheable)serial.ready=cache->probe(sa,sn,v,serial.write);
            else {v=soc.peek(sa,sn);serial.ready=1;}
            serial.read=v;
            serial.error=serial.ready && ((deny>>3)==(sa>>3) ||
                !(dram(sa,sn) || soc.device(sa) || (!serial.write && sa>=0x1000 && sa<=0x1028-sn)));
        }
        unsigned rd=0,wr=0;
        for(unsigned j=0;j<W;j++)for(unsigned t=0;t<2;t++) {
            auto& a=ports[t^order][j];
            auto& b=a.pin;b.ready=b.error=0;
            a.sampled=false;
            if(!a.offer) continue;
            check(!slow && dram(a.addr,1u<<a.size),"invalid preview");
            if(a.store) ++wr; else ++rd;
            if(!allow()){++stall;continue;}
            Word v=0;
            if(cache) {
                auto tries=cache->totals.dc,hits=cache->totals.dh;
                b.ready=cache->probe(a.addr,1u<<a.size,v,a.store);
                a.sampled=cache->totals.dc!=tries;
                a.hit=cache->totals.dh!=hits;
                a.id=a.token;
                samples+=a.sampled;
            } else { b.ready=1;v=soc.load(a.addr,1u<<a.size); }
            b.read=v;
            b.error=b.ready && (a.addr>>3)==(deny>>3);
        }
        check(rd<=4 && wr<=2,"data width");
        d.eval();
        check(slow==serial.valid && (!slow || sa==serial.addr),"changed serialized address");
        unsigned fence=0,ret=0;
        const bool together=st[0].issue && st[1].issue;
        unsigned fp=pop(st[0].fp)+pop(st[1].fp);
        unsigned issue=pop(st[0].issue)+pop(st[1].issue);
        check(issue<=W && !(st[0].issue & st[1].issue) &&
              fp<=6 && pop(st[0].mul)+pop(st[1].mul)<=PRODUCT_BUDGET &&
              pop(st[0].br)+pop(st[1].br)<=4,"issue classes");
#ifdef INLET
        if(vtrace && fp) {
            const unsigned vv=pop(d.packedIssue_0)+pop(d.packedIssue_1);
            check(vv<=fp && fp<=6,"shared arithmetic issue");
            fprintf(vtrace,"G %lu %u %u\n",cycle,vv,fp-vv);
        }
#endif
#ifdef ESTUARY
        lateAcc[0]+=pop(d.fastAcc_0);
        lateAcc[1]+=pop(d.fastAcc_1);
#endif
        mixed+=together;all+=issue==W;fpMixed+=st[0].fp && st[1].fp;fpFull+=fp==6;
        ++issued[issue];
#ifdef REACH
        const auto delivered=d.delivery_admitted;
        const unsigned alloc=pop(st[0].dispatch)+pop(st[1].dispatch);
        check(delivered<=16 && d.delivery_buffered<=48 && d.delivery_decoded<=W &&
              alloc<=d.delivery_decoded && d.delivery_turns<=2,"decode budgets");
        ++incoming[delivered]; ++occupancy[d.delivery_buffered]; ++decoded[d.delivery_decoded];
        ++allocated[alloc]; ++targets[d.delivery_turns]; bothDecoded+=d.delivery_decodedBoth;
        for(auto& f:block)words+=f.valid && f.ready ? FETCH_WORDS : 0;
#define PRESSURE(h) do { auto& t=pressure[h]; \
        t.full+=d.io_stats_##h##_robFull; t.empty+=d.io_stats_##h##_starvation; \
        t.lsq+=d.io_stats_##h##_lsqFull; t.miss+=d.io_stats_##h##_discard; \
        t.ready+=d.io_stats_##h##_detail_ready; t.iq+=d.io_stats_##h##_detail_waiting; \
        t.st+=d.io_stats_##h##_detail_stores; t.checkpoints+=d.io_stats_##h##_checkpoints; \
        t.maxReady=std::max<Word>(t.maxReady,d.io_stats_##h##_detail_ready); \
        t.peak=std::max<Word>(t.peak,d.io_stats_##h##_rows); } while(0)
        PRESSURE(0);
        if(harts==2){ PRESSURE(1); }
#undef PRESSURE
#endif
#ifdef RELAY
#ifdef FOLD
        TAKE_FOLD(0);
        if(harts==2) { TAKE_FOLD(1); }
#endif
#ifdef TIDE
        TIDE_EDGE(0);
        if(harts==2) { TIDE_EDGE(1); }
#endif
        RECORD(0);
        if(harts==2) { RECORD(1); }
#endif
        for(unsigned h=0;h<harts;h++) {
            unsigned n=0;
#ifdef GROVE
            unsigned selected=0;
#endif
            auto& s=st[h];
#ifdef ATLAS
            const bool mapped=h?d.mapped_1:d.mapped_0;
            unsigned mode=0;
#endif
            for(unsigned j=0;j<W;j++) {
                auto& a=ports[h][j];auto& b=a.pin;
                const bool accepted=b.valid && b.ready;
                if(a.sampled) {
                    check(a.token==a.id && a.offer,"changed demand identity");
                    meter.observe(h,cycle,a.token,a.hit,accepted);
                }
                auto& r=commits[h][j];
                if(accepted) {
                    check(a.offer && a.addr==b.addr && a.store==b.write &&
                          a.size==b.size && (a.sampled || !cache),"lost request");
                    if(b.error)
                        fprintf(stderr,"replay cycle=%lu slot=%u addr=%lx write=%d\n",cycle,j,b.addr,b.write);
                    else {
#ifdef ATLAS
                        if(mapped)++(b.write?translatedWrites[h]:translatedReads[h]);
#endif
                        ++requests;stores+=b.write;
#ifdef TIDE
                        // Fault-injection mode. A first accepted speculative
                        // load succeeds. Deny this word beginning next edge,
                        // including any serialized retry after rollback.
                        if(!b.write && (b.addr>>3)==(revoke>>3) && deny!=revoke) {
                            deny=revoke;
                            fprintf(stderr,"revoked h=%u cycle=%lu word=%lx\n",h,cycle,deny);
                        }
#endif
                        if(cache)cache->accept(b.addr,1u<<b.size,b.write,b.data);
                        if(b.write) {
                            check(r.valid,"store before commit");
                            soc.accept(b.addr,1u<<b.size,true,b.data);
                        }
                        if(replayLog && h==0 && (s.early>>j&1))
                            fprintf(stderr,"early h0 cycle=%lu addr=%lx value=%lx\n",cycle,b.addr,b.read);
                    }
                }
                if(!r.valid)continue;
                check(j==n && !(s.trap && r.pc==s.pc),"retirement prefix");
                n++;
                if((r.inst&0x707f)==0x100f)fence=1;
#ifdef GROVE
                const auto previous=roi[h].count;
#endif
                roi[h].event(cycle,h,r.mode,r.pc);
#ifdef ATLAS
                mode=r.mode;
                const auto current=user.count;
                user.event(cycle,h,mode,r.pc);
                userWide+=(user.count!=current && mapped);
#endif
#ifdef GROVE
                if(roi[h].count!=previous)selected|=1u<<j;
#endif
#ifdef INLET
                if(vtrace) {
                    const auto op=r.inst&127,func=(r.inst>>12)&7;
                    if((op==87 && func!=7) || op==119 || (op==7 && func>=5)) {
#define VDATA(h,j) (&d.packedReadback_##h##_##j[0])
#define VPACK(h) {VDATA(h,0),VDATA(h,1),VDATA(h,2),VDATA(h,3),VDATA(h,4), \
                  VDATA(h,5),VDATA(h,6),VDATA(h,7),VDATA(h,8),VDATA(h,9)}
                        const uint32_t* rows[2][10]={VPACK(0),VPACK(1)};
                        const auto a=rows[h][j];
                        fprintf(vtrace,"R %lu %u %lx %x %u %08x%08x%08x%08x\n",cycle,h,r.pc,r.inst,
                                (r.inst>>7)&31,a[3],a[2],a[1],a[0]);
#undef VPACK
#undef VDATA
                    }
                }
#endif
                ref.consume(r.mode,r.pc,r.inst,r.fp,r.rd,r.data);
                if(trace)fprintf(trace,"%lu %u %u %016lx %08x %c%u %016lx %02x\n",cycle,h,r.mode,r.pc,
                                 r.inst,r.fp?'f':'x',r.rd,r.data,r.flags);
            }
#ifdef GROVE
#ifdef WEAVE
            if(h==0) { PAIR_EDGE(0); }
            else { PAIR_EDGE(1); }
#endif
#ifdef FJORD
#define FP_MEMORY(i) do { \
    fjord[i].loads+=d.fjord_##i##_loads; fjord[i].stores+=d.fjord_##i##_stores; \
    fjord[i].forwarded+=d.fjord_##i##_forwarded; fjord[i].replay+=d.fjord_##i##_replay; \
} while(0)
            if(h==0)FP_MEMORY(0);
            else FP_MEMORY(1);
#undef FP_MEMORY
#endif
#ifdef HORIZON
            // Descriptor ownership spans the reset-to-exit job, including
            // fetch before the first timed marker and past the last one.
#define HFIELD(i,k) d.horizons_##i##_events_##k
#define HSAMPLE(i) ahead[i].observe(HFIELD(i,ahead),HFIELD(i,accept),HFIELD(i,hit), \
              HFIELD(i,repair),HFIELD(i,restart),HFIELD(i,bubble),HFIELD(i,full), \
              HFIELD(i,saved),HFIELD(i,dropped),HFIELD(i,fallback))
            if(h==0)HSAMPLE(0);
            else HSAMPLE(1);
#undef HSAMPLE
#undef HFIELD
#endif
#ifdef BASIN
            // Sample pre-edge state once per clock, including the first and
            // last ROI edges and intervening clocks without retirement.
            if(!timed || roi[h].live || (roi[h].done && roi[h].last==cycle)) {
#define BASIN_EDGE(i,key) use[i].key.edge(d.usage_##i##_##key,d.limits_##key)
#define BASIN_SAMPLE(i) do { BASIN_EDGE(i,live); BASIN_EDGE(i,unfinished); \
        BASIN_EDGE(i,controls); BASIN_EDGE(i,loads); BASIN_EDGE(i,stores); } while(0)
                if(h==0)BASIN_SAMPLE(0);
                else BASIN_SAMPLE(1);
#undef BASIN_SAMPLE
#undef BASIN_EDGE
            }
#endif
#ifdef CAIRN
            // Independently check the one-hot writer on every retirement
            // edge, including the all-empty and control modes.
            {
                const unsigned retired=h?d.observed_1_branches:d.observed_0_branches;
                const unsigned miss=h?d.observed_1_wrong:d.observed_0_wrong;
                const unsigned writer=h?d.trainingSlot_1:d.trainingSlot_0;
                const unsigned eligible=(d.preferError && d.direction && miss)?miss:retired;
                const unsigned first=retired & -retired;
                check(!(miss & ~retired) && writer==(eligible & -eligible),"tagged training owner");
                auto& stats=training[h];
                stats.edges+=bool(retired);
                stats.multi+=pop(retired)>1;
                stats.missEdges+=bool(miss);
                stats.firstWrong+=bool(miss & first);
                stats.selectedWrong+=bool(miss & writer);
                stats.changed+=writer!=first;
            }
#endif
            for(unsigned slice=0;slice<=unsigned(timed);slice++) {
                auto& stats=dirs[h][slice];
                unsigned mask=slice?selected:(1u<<W)-1;
                if(h==0) { GROVE_EDGE(0); }
                else { GROVE_EDGE(1); }
            }
#endif
#ifdef ATLAS
            if(mapped && n) {
                check(mode<=1,"wrong translation mode");
                translated[h][mode]+=n;
                ++occupiedVM[h][mode];
                peakVM[h][mode]=std::max<Word>(peakVM[h][mode],n);
            }
#endif
            if(replayLog && !h && s.precise)fprintf(stderr,"step h0 cycle=%lu\n",cycle);
            if(s.trap && c[h].traps++<traplog)
                fprintf(stderr,"trap h%u cycle=%lu pc=%lx cause=%lx tval=%lx\n",h,cycle,s.pc,s.cause,s.tval);
            c[h].record(s,n,(d.io_replay>>h)&1,together);
            ret+=n;
        }
        check(ret<=W,"retirement width");
        ++occupied[ret];
        if(grants) {
            // Only successful packed transfers. Serial access, discarded
            // offers, faults and SQ hits do not use a successful data port.
            const Word writes=stores-previousStores;
            const Word reads=requests-previousRequests-writes;
            check(reads<=rd && writes<=wr,"transfer without a matching offer");
            fprintf(grants,"%lu,%u,%u,%u,%u,%u,%u,%u,%lu,%lu,%u\n",cycle,
                pop(st[0].issue),pop(st[1].issue),pop(st[0].br)+pop(st[1].br),
                pop(st[0].mul)+pop(st[1].mul),fp,rd,wr,reads,writes,ret);
        }
        if(slow && serial.ready && !serial.error) {
            if(cacheable)cache->accept(sa,sn,serial.write,serial.data);
            if(replayLog && !d.io_owner && !serial.write)
                fprintf(stderr,"read h0 cycle=%lu addr=%lx value=%lx\n",cycle,sa,serial.read);
            soc.accept(sa,sn,serial.write,serial.data);
            if(serial.write && sa==soc.tohost)exitval=soc.load(sa,8);
        }
#ifdef BROOK
        if(cache) {
            auto& b=cache->brook;
            b.suppressed[0]+=d.hints_0_guarded;b.collision[0]+=d.hints_0_collision;
            b.suppressed[1]+=d.hints_1_guarded;b.collision[1]+=d.hints_1_collision;
            const bool both=d.hints_0_valid && d.hints_1_valid;
            if(d.hints_1_valid && (turn || !both))
                cache->suggest(d.hints_1_address,d.hints_1_graph);
            else if(d.hints_0_valid)
                cache->suggest(d.hints_0_address,d.hints_0_graph);
            if(both) {++b.lost[!turn];turn=!turn;}
        }
#endif
#ifdef ATLAS
        if(user.users && (measuring || user.count!=oldUser)) {
            userPeak=std::max<Word>(userPeak,user.count-oldUser);
            if(cache) {
                cache->track=true;
                if(!measuring)cache->region.edgeDelta(prior,cache->totals);
            }
            const auto translation=(user.hart?d.translation_1:d.translation_0);
            user.miss+=translation&1;
            user.walk+=translation>>1&1;
            user.steps+=translation>>2&1;
        }
#endif
        if(cache)cache->finish(fence);
#ifdef ATLAS
        if(cache)cache->track=user.live;
#endif
        if(progress && !(cycle%progress))fprintf(stderr,"cycle %lu retired %lu,%lu traps %lu,%lu pc %lx,%lx\n",
              cycle,c[0].total,c[1].total,c[0].traps,c[1].traps,d.io_pc_0,d.io_pc_1);
        d.clock=1;d.eval();++cycle;
    }
#ifdef ATLAS
    for(unsigned h=0;h<harts;h++)
        fprintf(stderr,"atlas h=%u u=%lu s=%lu activeU=%lu activeS=%lu peakU=%lu peakS=%lu "
                "reads=%lu writes=%lu\n",h,translated[h][0],translated[h][1],
                occupiedVM[h][0],occupiedVM[h][1],peakVM[h][0],peakVM[h][1],
                translatedReads[h],translatedWrites[h]);
    if(user.users) {
        user.report();
        fprintf(stderr,"atlas-user wide=%lu total=%lu peak=%lu\n",userWide,user.count,userPeak);
        if(cache)cache->region.print("region");
        check(userWide && userPeak>1,"no translated wide user interval");
    }
#endif
#ifdef INLET
    if(vtrace)check(!fclose(vtrace),"vector trace close");
#endif
#ifdef ESTUARY
    fprintf(stderr,"estuary mode=%d late=%lu,%lu\n",d.advanceAcc,lateAcc[0],lateAcc[1]);
#endif
    if(trace)check(!fclose(trace),"trace close");
    if(grants)check(!fclose(grants),"grant log close");
    if(signature)soc.signature(signature);
    if(ref.stream){fprintf(stderr,"matched=%lu\n",ref.count);fclose(ref.stream);}
    if(cache) {cache->totals.print("hierarchy");meter.report(harts);}
    for(unsigned h=0;h<harts;h++) {c[h].report(h,cycle,linuxBoot,soc.done);roi[h].report();}
    fprintf(stderr,"shared mode=%s check=%d cycles=%lu retired=%lu,%lu issue=%lu,%lu mixed=%lu " FULL_SLOTS "=%lu traps=%lu,%lu "
            "exit=%lx visible=%lx fpFull=%lu fpMixed=%lu stalls=%lu requests=%lu stores=%lu sampled=%lu\n",
            direct?"direct":"terrace",recheck,cycle,c[0].total,c[1].total,c[0].issue,c[1].issue,
            mixed,all,c[0].traps,c[1].traps,exitval,exitval,fpFull,fpMixed,stall,requests,stores,samples);
    for(auto h:{issued,occupied}) {
        fprintf(stderr,"%s",h==issued?"issueTotal":"commitTotal");
        for(unsigned j=0;j<=W;j++)fprintf(stderr," %lu",h[j]);
        fputc('\n',stderr);
    }
#ifdef RELAY
    for(unsigned h=0;h<harts;h++)pred[h].print(h,d.policy);
#endif
#ifdef FOLD
    for(unsigned h=0;h<harts;h++)folded[h].print(h,d.erase);
#endif
#ifdef GROVE
    for(unsigned h=0;h<harts;h++) {
        dirs[h][0].print(h,d.direction,false);
        if(timed)dirs[h][1].print(h,d.direction,true);
    }
#endif
#ifdef REACH
    auto printHist=[](const char* name,auto& hist) {
        fprintf(stderr,"%s",name);
        for(auto v:hist)fprintf(stderr," %lu",v);
        fputc('\n',stderr);
    };
    printHist("admitted",incoming);printHist("buffered",occupancy);
    printHist("decoded",decoded);printHist("allocated",allocated);
    printHist("predictedTaken",targets);
    fprintf(stderr,"delivery bytes=%lu sharedDecode=%lu width=%u\n",4*words,bothDecoded,W);
    for(unsigned h=0;h<harts;h++) {
        const auto& p=pressure[h];
        fprintf(stderr,"window h=%u full=%lu empty=%lu lsq=%lu staleNext=%lu ready=%lu iq=%lu "
            "sq=%lu peakReady=%lu branches=%lu peak=%lu\n",
            h,p.full,p.empty,p.lsq,p.miss,p.ready,p.iq,p.st,p.maxReady,p.checkpoints,p.peak);
    }
#endif
#ifdef WEAVE
    for(unsigned h=0;h<harts;h++)pairs[h].print(h,d.combine);
#endif
#ifdef TIDE
    for(unsigned h=0;h<harts;h++)trials[h].print(h,d.passUnknown);
#endif
#ifdef BROOK
    if(cache) cache->brook.print(d.anticipate,cache->totals.pref);
#endif
#ifdef BASIN
    for(unsigned h=0;h<harts;h++) {
        if(timed)check(roi[h].done && use[h].live.clocks==roi[h].last-roi[h].first+1,"window ROI");
#define BASIN_PRINT(key) use[h].key.print(h,#key,d.limits_##key)
        BASIN_PRINT(live); BASIN_PRINT(unfinished); BASIN_PRINT(controls);
        BASIN_PRINT(loads); BASIN_PRINT(stores);
#undef BASIN_PRINT
    }
#endif
#ifdef HORIZON
    for(unsigned h=0;h<harts;h++) {
        const auto& p=ahead[h];
        fprintf(stderr,"ahead h=%u mode=%u enqueued=%lu accepted=%lu hits=%lu repaired=%lu "
                "clears=%lu bubbles=%lu full=%lu peak=%lu live=%lu dropped=%lu fallback=%lu\n",
                h,stream,p.enqueued,p.accepted,p.hits,p.repaired,p.clears,
                p.bubbles,p.full,p.peak,p.live,p.dropped,p.fallback);
    }
#endif
#ifdef FJORD
    for(unsigned h=0;h<harts;h++) {
        const auto& f=fjord[h];
        fprintf(stderr,"fjord h=%u loads=%lu stores=%lu forwarded=%lu replay=%lu\n",
                h,f.loads,f.stores,f.forwarded,f.replay);
    }
#endif
#ifdef CAIRN
    for(unsigned h=0;h<harts;h++) {
        const auto& t=training[h];
        check(t.changed<=t.multi && t.selectedWrong==t.firstWrong+t.changed,"training changes");
        fprintf(stderr,"cairn h=%u prefer=%u edges=%lu multi=%lu missEdges=%lu firstWrong=%lu "
                "selectedWrong=%lu changed=%lu\n",h,unsigned(d.preferError),t.edges,t.multi,
                t.missEdges,t.firstWrong,t.selectedWrong,t.changed);
    }
#endif
    d.final();return (linuxBoot?soc.done:exitval==1)?0:1;
} catch(const std::exception& e) {
    fprintf(stderr,"error %s\n",e.what());return 2;
}
