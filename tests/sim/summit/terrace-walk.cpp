// Four clients in one address space. A flush is a barrier after all four
// clients have consumed their responses. There is no speculative A/D write.
#include "VTerraceMmu.h"
#include "terrace.h"
#include <algorithm>
#include <array>
#include <cstdio>
#include <map>
#include <stdexcept>
using U = uint64_t;
static constexpr U R=2,W=4,X=8,User=16,A=64,D=128,root=0x81000000;
static constexpr U S=(U(8)<<60) | (root>>12);
struct Client {
    CData &request,&exec,&store,&mode,&flush,&ad;
    QData &va,&status,&satp;
    CData &valid,&wr,&ack,&error,&ready,&pf,&af,&working,&l2,&start;
    QData &addr,&wd,&rd,&pa;
    bool busy=false,inject=false,expectPF=false,expectAF=false;
    unsigned wait=0;
    U beat=0,expect=0;
};
#define CLIENT(i) {d.io_##i##_valid,d.io_##i##_exec,d.io_##i##_store,d.io_##i##_mode, \
 d.io_##i##_flush,d.io_##i##_adUpdate,d.io_##i##_address,d.io_##i##_status,d.io_##i##_satp, \
 d.io_##i##_mem_valid,d.io_##i##_mem_write,d.io_##i##_mem_ready,d.io_##i##_mem_error, \
 d.io_##i##_ready,d.io_##i##_pageFault,d.io_##i##_accessFault,d.io_##i##_walking, \
 d.io_##i##_secondHit,d.io_##i##_startWalk,d.io_##i##_mem_address,d.io_##i##_mem_data, \
 d.io_##i##_mem_read,d.io_##i##_addressOut}
struct Fixture {
    VTerraceMmu d;
    Client p[4]={CLIENT(0),CLIENT(1),CLIENT(2),CLIENT(3)};
    std::map<U,U> ram;
    Platform memory;
    std::unique_ptr<Terrace> cache;
    unsigned deniedBank=0;
    unsigned ticks=0,reads=0,writes=0,l2=0,started=0,overlap=0;
    Fixture() {
        for(auto& x:p) {x.satp=S;x.request=x.flush=x.ack=x.error=0;}
        d.reset=1;step();step();d.reset=0;
    }
    static U slot(U va) {return 0x81400000+((va>>21)&511)*4096+((va>>12)&511)*8;}
    void map(U va,U flags) {
        check(va<(U(1)<<30),"fixture uses VPN2=0");
        ram[root]=(0x81200000>>2)|1;
        ram[0x81200000+((va>>21)&511)*8]=((slot(va)&~U(4095))>>2)|1;
        ram[slot(va)]=(((va&~U(4095))+0x80000000)>>2)|flags|1;
    }
    void connect() {
        for(auto [a,v]:ram) memory.accept(a,8,true,v);
        cache=std::make_unique<Terrace>(memory);
    }
    void issue(unsigned i,U va,bool exec=false,bool store=false,U status=0,
               bool fault=false,bool denied=false,bool update=true) {
        auto& x=p[i];check(!x.request,"port is occupied");
        x.va=va;x.exec=exec;x.store=store;x.mode=1;x.ad=update;x.status=status;x.request=1;
        x.expect=va+0x80000000;x.expectPF=fault;x.inject=x.expectAF=denied;
    }
    void step() {
        d.clock=0;
        for(auto& x:p) {x.ack=x.error=0;}
        d.eval();
        unsigned simultaneous=0,mask=0,grants=0;
        for(unsigned i=0;i<4;i++) {
            auto& x=p[i];
            if(!x.valid) {check(!x.busy,"abandoned page walk");continue;}
            if(!x.busy) {x.busy=true;x.beat=x.addr;x.wait=(ticks+i*3)%5;}
            check(x.addr==x.beat,"stalled address changed");
            simultaneous++;
            if(x.wait) {--x.wait;continue;}
            // A read can become an atomic PTE update once its data returns.
            // Serialize same-bank contenders, including identical PTEs.
            if(cache) {
                unsigned bit=1u<<Terrace::bank(x.addr);
                if(mask&bit) {++deniedBank;continue;}
                mask|=bit;
                Word value;
                if(!cache->probe(x.addr,8,value,false))continue;
                check(value==ram[x.addr],"cached PTE disagrees with oracle");
                x.rd=value;
            } else x.rd=ram[x.addr];
            x.ack=1;x.error=x.inject;x.busy=false;
        }
        overlap=std::max(overlap,simultaneous);
        d.eval();
        bool complete[4]={};
        for(int i=0;i<4;i++) {
            auto& x=p[i];
            if(x.ack) {
                reads++;
                if(!x.error && x.wr && ++grants>2)throw std::runtime_error("more than two PTE stores");
                if(cache && !x.error) {
                    cache->accept(x.addr,8,x.wr,x.wd);
                    if(x.wr)memory.accept(x.addr,8,true,x.wd);
                }
                if(x.wr && !x.error) {
                    check(x.wd==(ram[x.addr]|A|(x.store?D:0)),"unexpected A/D modification");
                    ++writes;ram[x.addr]=x.wd;
                }
            }
            started+=x.start;l2+=x.l2;
            if(!(x.request && x.ready))continue;
            check(x.pf==x.expectPF && x.af==x.expectAF,"unexpected exception");
            check(x.pf || x.af || x.pa==x.expect,"translation payload");
            complete[i]=true;
        }
        if(cache)cache->finish();
        d.clock=1;d.eval();++ticks;
        for(int i=0;i<4;i++) if(complete[i])p[i].request=0;
    }
    void drain() {
        for(unsigned n=0;n<5000;n++) {
            step();bool done=true;for(auto& x:p)done&=!x.request;
            if(done)return;
        }
        throw std::runtime_error("translation timeout");
    }
    template<class... T> void get(T... args) {issue(args...);drain();}
    void fence() {
        for(auto& x:p)check(!x.request && !x.busy,"barrier before drain");
        p[0].flush=1;step();p[0].flush=0;
    }
};
void exercise(bool banked) {
    Fixture b;
    constexpr U test=0x2108030,u=0x32000,x=0x43000,bad=0x54000,shared=0x622000;
    auto leaf=[](U i){return (1+i)*0x200000+32768*i+0x18;};
    auto collide=[](U i){return 0x18000000+0x200000*i;};
    for(unsigned i=0;i<4;i++)b.map(leaf(i),R|W|X|A|D);
    b.map(test,R|W|X);
    b.map(shared,R|W);
    b.map(u,R|X|A|D|User);
    b.map(x,X|A);
    for(unsigned i=0;i<113;i++)b.map(0x20000000+i*4096,R|W|X|A|D);
    for(unsigned i=0;i<7;i++)b.map(collide(i),R|X|A);
    if(banked)b.connect();
    for(unsigned i=0;i<4;i++)b.issue(i,leaf(i),i==0,i==1);
    b.drain();
    check(b.overlap==4 && b.started==4 && b.reads==12,"four independent three-level walks");
    b.get(0,test,true);
    check(b.writes==1 && (b.ram[b.slot(test)]&(A|D))==A,"A bit");
    unsigned hits=b.l2;
    b.get(1,test);
    check(b.l2==hits+1,"split I/D, unified second TLB");
    b.get(1,test);
    check(b.l2==hits+1,"expected D hit");
    b.get(2,test,false,true,0,true,false,false);
    check(b.writes==1,"no ADUE means no write");
    b.get(2,test,false,true);
    check(b.writes==2 && (b.ram[b.slot(test)]&D),"store retry and D bit");
    for(unsigned j=0;j<113;j++) {
        U a=0x20000000+j*4096;
        b.get(1,a);
    }
    hits=b.l2;unsigned reads=b.reads;
    b.get(2,test);
    check(b.reads==reads && b.l2==hits+1,"D eviction did not recover from L2");
    b.fence();
    for(unsigned i=0;i<65;i++)b.get(0,0x20000000+i*4096,true);
    hits=b.l2;reads=b.reads;
    b.get(0,0x20000000,true);
    check(b.l2==hits+1 && b.reads==reads,"65th instruction page must evict from I only");
    b.fence();
    for(unsigned i=0;i<6;i++)b.get(0,collide(i),true);
    hits=b.l2;reads=b.reads;
    b.get(1,collide(5));
    check(b.l2==hits+1 && b.reads==reads,"sixth way missing");
    b.get(0,collide(6),true);
    reads=b.reads;
    b.get(1,collide(0));
    check(b.reads==reads+3,"seventh way must displace first translation");
    b.fence();
    b.get(0,u,false,false,0,true);
    b.get(0,u,false,false,U(1)<<18);
    b.get(1,u,true,false,U(1)<<18,true);
    b.get(2,x,false,false,0,true);
    b.get(2,x,false,false,U(1)<<19);
    b.get(1,x,false,false,0,true);
    b.fence();reads=b.reads;
    b.get(0,test,true);check(b.reads==reads+3,"stale translation after fence");
    b.get(0,bad,false,false,0,true);
    b.get(3,x,false,false,0,false,true);
    b.get(0,U(1)<<39,false,false,0,true);
    if(banked) {
        b.fence();
        b.issue(0,shared);b.issue(1,shared,false,true);b.drain();
        check((b.ram[b.slot(shared)]&(A|D))==(A|D),"same-PTE access lost dirty bit");
        check(b.deniedBank>0 && b.cache->totals.src[0]>0,"no bank arbitration or RAM reads");
        printf("walker conflicts=%u cold=%lu\n",b.deniedBank,b.cache->totals.src[0]);
    }
    printf("PASS memory=%s concurrent=%u walks=%u pteBeats=%u adWrites=%u l2Hits=%u\n",
      banked?"terrace":"direct",b.overlap,b.started,b.reads,b.writes,b.l2);
}
int main() try {
    Verilated::threadContextp()->threads(1);
    exercise(false);exercise(true);
    return 0;
} catch(const std::exception& e) {fprintf(stderr,"%s\n",e.what());return 2;}
