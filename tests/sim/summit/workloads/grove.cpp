// Cold correct-path branch model, not a cycle simulator. Consume bound.cpp output.
#include <array>
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>
#include <algorithm>
using Hist = unsigned __int128;
using Addr = uint64_t;
using Count = unsigned long long;

static unsigned fold(Hist h, unsigned len, unsigned bits) {
    unsigned z=0;
    h &= (Hist(1)<<len)-1;
    while(h) { z ^= unsigned(h); h >>= bits; }
    return z & ((1u<<bits)-1);
}
static int train(int x, bool taken, int a, int b) {
    return std::max(a,std::min(b,x+(taken?1:-1)));
}
struct Entry {
    int tag=-1,ctr=0;
    bool useful=false;
};

struct Model {
    unsigned bits;
    std::array<unsigned,4> hist;
    std::vector<std::vector<Entry>> table;
    std::vector<std::vector<int>> sc;
    Count n=0, tagged=0, agreements=0, useAlt=0, allocated=0, errors=0,
          scErrors=0, fixes=0, harms=0, hits[4]={}, fallback=0;
    Model(unsigned b,std::array<unsigned,4> s):bits(b),hist(s),
        table(4,std::vector<Entry>(1<<b)),sc(3,std::vector<int>(1<<b)) {}
    void event(unsigned pc, Hist h, bool local, bool outcome, bool timed) {
        auto p=pc^(pc>>bits);
        int provider=-1;
        bool answer=local,alternate=local;
        unsigned indexes[4], tags[4];
        for(unsigned j=0;j<4;j++) {
            indexes[j]=(p^fold(h,hist[j],bits))&((1<<bits)-1);
            tags[j]=((pc>>bits)^pc^fold(h,hist[j],10)^(fold(h,hist[j],9)<<1))&1023u;
            auto& e=table[j][indexes[j]];
            if(e.tag==int(tags[j])) {
                alternate=answer;
                answer=e.ctr>=4;
                provider=int(j);
            }
        }
        Entry *e=provider<0?nullptr:&table[provider][indexes[provider]];
        bool weak=!e || (e->ctr==3 || e->ctr==4);
        bool choose=e && weak && !e->useful;
        bool guess=choose?alternate:answer;
        unsigned where[3];
        int sum=(guess?1:-1)*(weak?2:8);
        for(unsigned j=0;j<3;j++) {
            where[j]=(p^fold(h,hist[j],bits)^unsigned(guess))&((1u<<bits)-1);
            sum+=sc[j][where[j]];
        }
        bool corrected=std::abs(sum)>=5 ? sum>0:guess;
        if(timed) {
            ++n;
            if(provider>=0) ++hits[provider];
            tagged+=e!=nullptr; useAlt+=choose; agreements+=guess==local;
            errors+=guess!=outcome; scErrors+=corrected!=outcome;
            fixes+=corrected==outcome && guess!=outcome;
            harms+=corrected!=outcome && guess==outcome;
        }
        if(corrected!=outcome || std::abs(sum)<12) {
            for(unsigned j=0;j<3;j++) {
                auto& c=sc[j][where[j]];
                c=train(c,outcome,-16,15);
            }
        }
        if(e) {
            e->ctr=train(e->ctr,outcome,0,7);
            if(answer!=alternate) e->useful=answer==outcome;
        }
        if(guess!=outcome && provider<3) {
            bool added=false;
            for(int j=provider+1;j<4;j++) {
                auto& a=table[j][indexes[j]];
                if(!a.useful) {
                    a={int(tags[j]),outcome?4:3,false};
                    added=true;
                    allocated+=timed;
                    break;
                }
            }
            if(!added) {
                for(int j=provider+1;j<4;j++) table[j][indexes[j]].useful=false;
                fallback+=timed;
            }
        }
    }
};
int main(int argc, char **argv) {
    if(argc!=4) return 1;
    const Count count=std::strtoull(argv[1],nullptr,10),
        start=std::strtoull(argv[2],nullptr,10), stop=std::strtoull(argv[3],nullptr,10);
    std::vector<Model> models;
    for(unsigned b=7;b<=10;b++) {
        models.emplace_back(b,std::array<unsigned,4>{2,6,18,54});
        models.emplace_back(b,std::array<unsigned,4>{4,12,36,108});
    }
    unsigned local[512]={},base[2048];
    for(unsigned i=0;i<2048;i++) base[i]=(i&1)?2:1;
    Hist h=0;
    char line[1024]; Addr last=0;
    unsigned insn=0;
    Count errors=0,jumps=0,indirect=0,conds=0,taken=0;
    bool entry=false,exit=false;
    for(Count i=0;i<count;i++) {
        if(!std::fgets(line,sizeof line,stdin) || std::strncmp(line,"core   0: 3 0x",14)) return 2;
        char *end=nullptr;
        Addr pc=std::strtoull(line+14,&end,16);
        if(std::strncmp(end," (0x",4))return 3;
        if(i==start) entry=pc==0x800016f4;
        if(i==stop) exit=pc==0x800054b0 && last==0x800016fa;
        unsigned op=insn&127, q=insn&3, f=insn>>13;
        bool timed=i>start && i<=stop;
        if(op==99 || (q==1 && (f==6||f==7))) {
            bool outcome=pc!=last+(q==3?4:2);
            auto a=(last>>1)&0x7fffffffu;
            auto idx=(a^(a>>9))&511;
            auto k=((idx^(local[idx]&511)^(local[idx]>>3))<<2)|(local[idx]&3);
            bool guess=base[k]>=2;
            for(auto& m:models)m.event(a,h,guess,outcome,timed);
            if(timed) { ++conds;errors+=guess!=outcome;taken+=outcome; }
            local[idx]=((local[idx]<<1)|outcome)&1023;
            base[k]=train(base[k],outcome,0,3);
            h=(h<<1)|outcome;
        } else if(timed) {
            jumps+=op==111 || (q==1 && f==5);
            indirect+=op==103 || (q==2 && f==4 && (insn&124)==0 && (insn&3968));
        }
        last=pc;
        insn=std::strtoul(end+4,nullptr,16);
    }
    if(!entry || !exit || std::fgets(line,sizeof line,stdin)) return 4;
    std::puts("retired,conditional,taken,direct,indirect,localErrors,entries,histories,providers,alternate,allocated,decays,tageErrors,scErrors,fixes,harms,shortest,short,medium,long");
    for(const auto& m:models) {
        assert(m.n==conds && m.errors+m.harms==m.scErrors+m.fixes);
        std::printf("%llu,%llu,%llu,%llu,%llu,%llu,%u,%u/%u/%u/%u,%llu,%llu,%llu,%llu,%llu,%llu,%llu,%llu,%llu,%llu,%llu,%llu\n",
          stop-start,conds,taken,jumps,indirect,errors,1u<<m.bits,m.hist[0],m.hist[1],m.hist[2],m.hist[3],m.tagged,
          m.useAlt,m.allocated,m.fallback,m.errors,m.scErrors,m.fixes,m.harms,m.hits[0],m.hits[1],m.hits[2],m.hits[3]);
    }
}
