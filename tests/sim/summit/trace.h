// Check a machine-mode ELF against a Spike --log-commits stream. Valid only
// for deterministic runs without MMIO, timer reads, interrupts or exceptions.
#pragma once
#include "platform.h"
#include <charconv>
struct Reference {
    FILE* stream=nullptr;
    Word count=0;
    void start(const char* filename) {
        stream=fopen(filename,"r");
        check(stream,"cannot open reference");
    }
    static Word number(const char* s) {
        Word v=0;
        auto result=std::from_chars(s,s+strcspn(s," )\n"),v,16);
        check(result.ec==std::errc(),"bad Spike number");
        return v;
    }
    void consume(unsigned mode,Word pc,unsigned insn,bool fp,unsigned rd,Word data) {
        char line[1024];
        if (!stream) return;
        ++count;
        check(fgets(line,sizeof line,stream) && !strncmp(line,"core   0: ",10),"Spike event expected");
        const char* i=strstr(line,"(0x");
        const char* a=strstr(line," 0x");
        check(i && a && strchr(i,')'),"bad Spike event");
        unsigned dest=0;
        Word value=0;
        for (const char* p=strchr(i,')'); *p; ++p) {
            if (*p!=' ' || (p[1]!='x' && p[1]!='f') || p[2]<'0' || p[2]>'9') continue;
            dest=(p[1]=='f'?32:0)+atoi(p+2);
            auto hex=strstr(p,"0x");
            check(hex,"missing value");
            value=number(hex+2);
            break;
        }
        if (unsigned(line[10]-'0')!=mode || number(a+3)!=pc || number(i+3)!=insn ||
            dest!=unsigned(32*fp+rd) || value!=data) {
            fprintf(stderr,"mismatch retirement %lu: mode=%u %lx %08x %c%u %016lx\n%s",
                    count,mode,pc,insn,fp?'f':'x',rd,data,line);
            throw std::runtime_error("architectural mismatch");
        }
    }
};
