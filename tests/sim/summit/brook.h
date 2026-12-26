// Observation of allocated hints only. Never chooses an address, supplies a
// byte, or changes a tag. The key is a physical line. Both harts share L1D.
#pragma once
#include "platform.h"
#include <unordered_map>

struct BrookMeter {
    struct Stats {
        Word offered=0,busy=0,hit=0,allocated=0,useful=0,late=0,store=0;
        Word unused=0,displaced=0,dirty=0;
    } by[2];
    struct Status { bool graph,filled,seen; };
    std::unordered_map<Word,Status> outstanding;
    Word suppressed[2]={},collision[2]={},lost[2]={};
    void request(Word a,bool graph,bool busy,bool hit) {
        auto& s=by[graph];++s.offered;
        if(busy) {++s.busy;return;}
        if(hit) {++s.hit;return;}
        check(outstanding.emplace(a,Status{graph,false,false}).second,"duplicate Brook line");
        ++s.allocated;
    }
    void demand(Word a,bool write) {
        // Count first primary/secondary L1D tag access, including a speculative
        // demand. An attempt while the fill is still in flight is late.
        auto i=outstanding.find(a);
        if(i==outstanding.end() || i->second.seen)return;
        auto& s=by[i->second.graph];
        if(write)++s.store;
        else if(i->second.filled)++s.useful;
        else ++s.late;
        if(i->second.filled)outstanding.erase(i);
        else i->second.seen=true;
    }
    void fill(Word a,bool evict,Word victim,bool dirty) {
        if(evict) {
            auto i=outstanding.find(victim);
            if(i!=outstanding.end()) {
                check(i->second.filled,"evicted pending Brook line");
                ++by[i->second.graph].unused;
                outstanding.erase(i);
            }
        }
        auto i=outstanding.find(a);
        if(i!=outstanding.end()) {
            check(!i->second.filled,"duplicate Brook fill");
            i->second.filled=true;
            if(evict) {
                auto& s=by[i->second.graph];
                ++s.displaced;s.dirty+=dirty;
            }
            if(i->second.seen)outstanding.erase(i);
        }
    }
    void print(unsigned mode,Word allocated) const {
        check(allocated==by[0].allocated+by[1].allocated,"Brook issue count");
        for(unsigned k=0;k<2;k++) {
            auto& s=by[k];
            Word pending=0,resident=0;
            for(auto& i:outstanding)if(!i.second.seen && i.second.graph==bool(k))
                (i.second.filled?resident:pending)++;
            check(s.offered==s.busy+s.hit+s.allocated &&
                s.allocated==s.useful+s.late+s.store+s.unused+resident+pending,
                "Brook attribution");
            fprintf(stderr,"brook policy=%u kind=%s offers=%lu busy=%lu hit=%lu allocated=%lu "
                "useful=%lu late=%lu store=%lu evicted=%lu resident=%lu pending=%lu "
                "displaced=%lu dirty=%lu\n",mode,k?"graph":"stride",s.offered,s.busy,s.hit,
                s.allocated,s.useful,s.late,s.store,s.unused,resident,pending,s.displaced,s.dirty);
        }
        for(unsigned h=0;h<2;h++)
            fprintf(stderr,"brook h=%u guard=%lu overlap=%lu lost=%lu\n",
                    h,suppressed[h],collision[h],lost[h]);
    }
};
