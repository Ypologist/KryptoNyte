// One row per live ROB slot and phase. A retry retains its allocation
// number even when a different port or lane services it. No unbounded log.
#pragma once
#include "platform.h"

struct DemandMeter {
    struct Context {
        struct Sample { Word id=0, first=0; bool finished=false; };
        struct Phase {
            Sample samples[256];
            Word first=0, hit=0, attempts=0, complete=0, service=0, longest=0;
            void observe(Word cycle, Word token, bool tagHit, bool accepted) {
                auto& slot=samples[(token>>2)&255];
                Word id=token>>10;
                check(id,"empty ROB identity");
                if(id!=slot.id) {
                    ++first;
                    hit+=tagHit;
                    slot={id,cycle,false};
                }
                ++attempts;
                if(accepted) {
                    check(!slot.finished,"duplicated accepted memory demand");
                    slot.finished=true;
                    Word clocks=1+cycle-slot.first;
                    ++complete;service+=clocks;
                    if(clocks>longest)longest=clocks;
                }
            }
        } phase[3];
    } hart[2];
    void observe(unsigned h,Word cycle,Word token,bool hit,bool accept) {
        unsigned k=token&3;
        check(h<2 && k<3,"bad phase");
        hart[h].phase[k].observe(cycle,token,hit,accept);
    }
    void report(unsigned active) const {
        for(unsigned h=0;h<active;h++) for(unsigned k=0;k<3;k++) {
            auto& p=hart[h].phase[k];
            const char *name=k==0?"early":k==1?"check":"store";
            fprintf(stderr,"demand h=%u kind=%s first=%lu tagHit=%lu tagMiss=%lu attempts=%lu "
                "accepted=%lu service=%lu longest=%lu\n",h,name,p.first,p.hit,p.first-p.hit,
                p.attempts,p.complete,p.service,p.longest);
        }
    }
};
