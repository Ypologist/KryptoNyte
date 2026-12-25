#pragma once
#include "VSummitSystem.h"
#include "trace.h"
#include <algorithm>
#include <array>
using Engine = VSummitSystem;
struct Counters {
    Word floating[9]={},dispatch[9]={},issue[9]={},retire[9]={},load[5]={},store[3]={},mul[3]={},branch[5]={};
    Word paired=0;
    Word checked=0,discard=0,learned=0,stale=0;
    Word postHost=0,fast=0, redirects=0,precise=0,cycles=0,rob=0,iq=0,lsq=0,banks=0,empty=0;
    unsigned maxRows=0,maxControl=0,wraps=0;
    void report() {
        fprintf(stderr,"postHost=%lu\n",postHost);
        fprintf(stderr,"active=%lu fast=%lu corrections=%lu precise=%lu maxRows=%u maxControl=%u "
                "wrap=%u robFull=%lu iqFull=%lu lsqFull=%lu banks=%lu empty=%lu\n",cycles,fast,
                redirects,precise,maxRows,maxControl,wraps,rob,iq,lsq,banks,empty);
        fprintf(stderr,"checked=%lu discard=%lu learned=%lu stale=%lu\n",checked,discard,learned,stale);
        fprintf(stderr,"paired=%lu\n",paired);
        auto hist=[](const char* label,auto& row){
            fprintf(stderr,"%s",label);
            for (auto v:row) fprintf(stderr," %lu",v);
            fputc('\n',stderr);
        };
        hist("dispatch",dispatch); hist("issue",issue); hist("retire",retire);
        hist("floating",floating); hist("multiply",mul); hist("branch",branch); hist("load",load); hist("store",store);
    }
};
// Table of named Chisel pins. Each returned value is right-justified to
// its addressed byte. The backend enforces age, per-type and bank limits.
#define DATA(i) {d.wide_data_##i##_valid,d.wide_data_##i##_write,d.wide_data_##i##_address, \
                 d.wide_data_##i##_size,d.wide_data_##i##_data,d.wide_data_##i##_read, \
                 d.wide_data_##i##_ready,d.wide_data_##i##_error}
#define COMMIT(i) {d.wide_commits_##i##_valid,d.wide_commits_##i##_pc,d.wide_commits_##i##_insn, \
                   d.wide_commits_##i##_mode,d.wide_commits_##i##_rd,d.wide_commits_##i##_data, d.wide_commits_##i##_fp,d.wide_commits_##i##_flags}
struct Pins {
    struct Data { CData &valid,&write; QData &addr; CData &size; QData &data,&read; CData &ready,&error; };
    struct Event { CData &valid; QData &pc; IData &bits; CData &mode,&rd; QData &data; CData &fp,&flags; };
    Engine& d;
    Data data[8]={DATA(0),DATA(1),DATA(2),DATA(3),DATA(4),DATA(5),DATA(6),DATA(7)};
    Event events[8]={COMMIT(0),COMMIT(1),COMMIT(2),COMMIT(3),COMMIT(4),COMMIT(5),COMMIT(6),COMMIT(7)};
    void drive(Word cycle,unsigned wait,bool enable) {
        d.wide_enable=enable;
        d.wide_fetch_ready=!wait || (cycle%(wait+1)==0);
        unsigned index=0;
        for (auto& port:data) {
            port.ready=!wait || (cycle+index++)%(wait+1)==0;
            port.error=0;
        }
    }
    void read(const Platform& soc,Word deny) {
        if (d.wide_fetch_valid && d.wide_fetch_ready) {
            auto a=d.wide_fetch_address;
            if (dram(a,32)) memcpy(d.wide_fetch_bits.data(),soc.ram.get()+(a-base),32);
            else for (unsigned i=0;i<8;i++) {
                d.wide_fetch_bits[i]=soc.load(a+4*i,2) | (soc.load(a+4*i+2,2)<<16);
            }
        }
        if (d.wide_stats_running) {
            for (auto& port:data) if (port.valid && port.ready) {
                check(dram(port.addr,1u<<port.size),"non-DRAM wide access");
                port.error=deny!=~Word(0) && (port.addr>>3)==(deny>>3);
                port.read=soc.load(port.addr,1u<<port.size);
            }
            d.eval();
        }
    }
    template<class T> void step(Platform& soc,Reference& ref,Word cycle,T& s,FILE* log,Word& exitval) {
        auto& c=s.stats;
        unsigned width=0,loads=0,stores=0;
        for (unsigned j=0;j<8;j++) {
            auto& e=events[j];
            auto& p=data[j];
            // Stop comparisons at the exact HTIF store, even if a following
            // polling jump retires on this same edge. Permit no later effect.
            if (exitval && e.valid) {
                check(!p.valid && !e.rd && !e.fp && ((e.bits&0xe003)==0xa001 || (e.bits&0xfff)==0x6f),
                      "side effect after mailbox in the same group");
                ++c.postHost;
                continue;
            }
            if (p.valid && p.ready && p.error) {
                check(!e.valid,"failed access retired");
                fprintf(stderr,"replay cycle=%lu slot=%u addr=%lx write=%d\n",cycle,j,p.addr,p.write);
            }
            if (p.valid && p.ready && !p.error) {
                check(e.valid,"wide access without retirement");
                if (p.write) {
                    soc.accept(p.addr,1u<<p.size,true,p.data);
                    ++s.stores; ++stores;
                    if (p.addr==soc.tohost) exitval=soc.load(p.addr,8);
                } else { ++s.loads; ++loads; }
            }
            if (e.valid) {
                ++s.retired; ++c.fast; ++width;
                ref.consume(e.mode,e.pc,e.bits,e.fp,e.rd,e.data);
                if (log) fprintf(log,"%lu 0 %u %016lx %08x %c%u %016lx %02x\n",
                                 cycle,e.mode,e.pc,e.bits,e.fp?'f':'x',e.rd,e.data,e.flags);
            }
        }
#ifdef SPLIT
        c.checked+=d.wide_stats_checked;
        c.discard+=d.wide_stats_discard;
        c.learned+=d.wide_stats_learned;
        c.stale+=d.wide_stats_learned && d.wide_stats_discard;
        check(!d.wide_stats_discard || d.wide_stats_checked,"unvalidated packet discard");
#endif
#ifdef PAIRED
        c.paired+=d.wide_stats_paired;
#endif
        ++c.floating[__builtin_popcount(d.wide_stats_floating)];
        ++c.dispatch[__builtin_popcount(d.wide_stats_dispatch)];
        ++c.issue[__builtin_popcount(d.wide_stats_issue)];
        ++c.retire[width+d.io_retire_valid];
        const unsigned mult=__builtin_popcount(d.wide_stats_multiply);
        const unsigned br=__builtin_popcount(d.wide_stats_branches);
        check(mult<=2 && br<=4 && stores<=2 && loads<=4,"execution resource overflow");
        ++c.load[loads]; ++c.store[stores]; ++c.mul[mult]; ++c.branch[br];
        c.cycles+=d.wide_stats_running;
        c.redirects+=d.wide_stats_redirect;
        c.precise+=d.wide_stats_precise;
        c.maxRows=std::max<unsigned>(c.maxRows,d.wide_stats_rows);
        c.maxControl=std::max<unsigned>(c.maxControl,d.wide_stats_checkpoints);
        c.wraps+=d.wide_stats_wrap;
        c.rob+=d.wide_stats_robFull; c.iq+=d.wide_stats_iqFull;
        c.lsq+=d.wide_stats_lsqFull; c.banks+=d.wide_stats_memory;
        c.empty+=d.wide_stats_starvation;
    }
};
#undef DATA
#undef COMMIT
