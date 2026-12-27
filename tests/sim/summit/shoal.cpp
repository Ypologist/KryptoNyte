// Check bit-exact results and flags at the promised clock edges. Simultaneous
// completions deliberately include younger short and older long operations.
#include "VShoalElement.h"
#include <array>
#include <algorithm>
#include <cstdint>
#include <fstream>
#include <random>
#include <stdexcept>
#include <vector>

using Word=uint64_t;
struct Case {
    unsigned inst;
    Word a,b,c,value;
    unsigned flags;
    unsigned port() const {
        if((inst&127)!=83)return 2;
        unsigned fun=inst>>27;
        return fun<2?0:fun==2?1:(inst>>25&1)?4:3;
    }
};
struct Pending {
    bool live;
    unsigned tag;
    Case op;
};
static void check(bool good,const char* text) {
    if(!good)throw std::runtime_error(text);
}

int main(int argc,char** argv) try {
    check(argc==2,"expected Spike corpus");
    std::vector<Case> corpus;
    std::ifstream source(argv[1]);
    Case op{};
    while(source>>std::hex>>op.inst>>op.a>>op.b>>op.c>>op.value>>op.flags)corpus.push_back(op);
    check(source.eof() && corpus.size()>=5000,"incomplete corpus");
    Verilated::threadContextp()->threads(1);
    VShoalElement d;
    constexpr unsigned latency[]={2,3,4,8,13};
    std::array<std::array<Pending,5>,16> schedule{};
    d.io_valid=d.io_cancel=d.clock=0;
    d.reset=1;d.eval();d.clock=1;d.eval();d.reset=0;
    std::mt19937 gen(83453);
    for(unsigned round=0;round<3;round++) {
        if(round) std::shuffle(corpus.begin(),corpus.end(),gen);
        unsigned checked[5]={},accepted=0,lost=0,multiple=0,peak=0;
        for(unsigned i=0;i<corpus.size()+16;i++) {
            const bool kill=round==2 && i%113==72;
            if(kill)for(auto& at:schedule)for(auto& r:at) {
                lost+=r.live;r.live=false;
            }
            d.clock=0;
            d.io_cancel=kill;
            d.io_valid=i<corpus.size();
            if(d.io_valid) {
                const auto& o=corpus[i];
                auto port=o.port();
                unsigned tag=i&4095;
                d.io_tag=tag;
                d.io_a=o.a;d.io_b=o.b;d.io_c=o.c;
                d.io_frm=(o.inst>>12)&7;
                d.io_inst=round?o.inst|0x7000:o.inst;
                if(!kill) {
                    ++accepted;
                    auto& f=schedule[(i+latency[port]-1)%16][port];
                    check(!f.live,"duplicate result slot");
                    f={true,tag,o};
                }
            }
            d.eval();
            d.clock=1;d.eval();
            unsigned complete=0;
            auto verify=[&](unsigned port,bool valid,unsigned tag,Word data,unsigned flags) {
                auto& r=schedule[i%16][port];
                check(valid==r.live,"early, lost or uncanceled operation");
                if(!valid)return;
                const auto& o=r.op;
                if(tag!=r.tag || data!=o.value || flags!=o.flags) {
                    fprintf(stderr,"round=%u edge=%u port=%u tag=%u/%u op=%08x a=%016lx "
                        "b=%016lx c=%016lx expected=%016lx/%02x got=%016lx/%02x\n",
                        round,i,port,tag,r.tag,o.inst,o.a,o.b,o.c,o.value,o.flags,data,flags);
                    throw std::runtime_error("tag, result or flags");
                }
                ++checked[port];++complete;r.live=false;
            };
#define RETURN(p) verify(p,d.io_result_##p##_valid,d.io_result_##p##_bits_tag, \
                           d.io_result_##p##_bits_data,d.io_result_##p##_bits_flags)
            RETURN(0);RETURN(1);RETURN(2);RETURN(3);RETURN(4);
#undef RETURN
            multiple+=complete>1;peak=std::max(peak,complete);
        }
        check(!round || multiple>0,"no overlapping returns");
        check(round!=2 || lost>0,"no cancellation");
        unsigned n=0;
        for(auto count:checked){check(count>0,"missing class");n+=count;}
        check(n+lost==accepted,"completion accounting");
        fprintf(stderr,"round=%u accepted=%u checked=%u canceled=%u simultaneous=%u peak=%u "
            "add=%u mul=%u fma=%u sp=%u dp=%u\n",round,accepted,n,lost,multiple,peak,
            checked[0],checked[1],checked[2],checked[3],checked[4]);
    }
    d.final();
    return 0;
} catch(const std::exception& e) {
    fprintf(stderr,"error %s\n",e.what());return 1;
}
