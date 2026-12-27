// The oracle computes signed division in 128 bits. Even INT64_MIN/-1
// is representable. Only the final bit pattern is narrowed.
#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <deque>
#include <random>
#include <stdexcept>
#ifdef TEST_DIV
# ifdef RAPIDS
#  include "VRapidsDivide.h"
using Dut=VRapidsDivide;
# else
#  include "VQuotientLane.h"
using Dut=VQuotientLane;
# endif
#else
# ifdef RAPIDS
#  include "VRapidsProduct.h"
using Dut=VRapidsProduct;
static constexpr unsigned depth=2;
# else
#  include "VProductLane.h"
using Dut=VProductLane;
static constexpr unsigned depth=4;
# endif
#endif
using U=uint64_t;
using I=__int128;
static void require(bool x,const char *msg) {
    if(!x) throw std::runtime_error(msg);
}
static void tick(Dut &d) {
    d.clock=0;d.eval();d.clock=1;d.eval();d.clock=0;d.eval();
}
static I integer(U x,bool word,bool positive) {
    if(positive) return word?I(uint32_t(x)):I(x);
    return word?I(int32_t(x)):I(int64_t(x));
}
static const std::array<U,17> edges={0,1,2,3,15,16,17,0x7fffffff,0x80000000,0xffffffff,
    0x100000000,0x12345678ffffffff,0xfedcba9880000000,~U(0)>>1,U(1)<<63,~U(1),~U(0)};
int main() {
    Dut d;
    std::mt19937_64 random(314159);
    d.io_kill=0;d.reset=1;tick(d);d.reset=0;
    unsigned checked=0,canceled=0;
#ifdef TEST_DIV
    unsigned low[2]={999,999},high[2]={};
    auto trial=[&](U a,U b,unsigned op,unsigned cancel=0) {
        bool word=op&4,uns=op&1,rem=op&2;
        I x=integer(a,word,uns),y=integer(b,word,uns);
        U want=U(y?(rem?x%y:x/y):(rem?x:I(-1)));
        if(word)want=U(int32_t(want));
        require(!d.io_busy && !d.io_out_valid,"old divide");
        d.io_a=a;d.io_b=b;d.io_narrow=word;d.io_unsigned=uns;d.io_rem=rem;d.io_start=1;
        tick(d);d.io_start=0;
        unsigned spacing=1;
        while(d.io_busy) {
            if(cancel==spacing) {
                d.io_kill=1;d.eval();require(!d.io_out_valid,"killed division visible");
                tick(d);d.io_kill=0;d.eval();
                require(!d.io_busy && !d.io_out_valid,"kill did not release divider");
                canceled++;return;
            }
            if(d.io_out_valid) {
                require(d.io_out_bits==want,"integer quotient or remainder");
                tick(d);spacing++;
                require(!d.io_busy && !d.io_out_valid,"duplicate result");
                low[word]=std::min(spacing,low[word]);high[word]=std::max(spacing,high[word]);
                checked++;return;
            }
            tick(d);
            require(++spacing<=66,"divider stuck");
        }
        throw std::runtime_error("dropped divider result");
    };
    for(unsigned k=0;k<8;k++)for(U a:edges)for(U b:edges)trial(a,b,k);
    for(unsigned j=0;j<32000;j++) {
        U a=random(),b=random();
        if(j%3==0)b>>=j%64;
        trial(a,b,j%8);
    }
    for(unsigned j=1;j<=19;j++) {
        trial(~U(1),3,1,j);
        trial(101,7,2);
    }
    require(canceled==19,"not all divider kill positions exercised");
#ifdef RAPIDS
    require(low[0]==5 && low[1]==5 && high[0]==20 && high[1]==12,"variable divider intervals");
#else
    require(low[0]==65 && high[0]==65 && low[1]==33 && high[1]==33,"legacy divider intervals");
#endif
    std::printf("divide PASS %u completed %u kills, launch spacing X %u..%u W %u..%u\n",
                checked,canceled,low[0],high[0],low[1],high[1]);
#else
    struct Answer { bool valid; unsigned tag; U data; };
    std::deque<Answer> due(depth-1);
    unsigned tag=0;
    auto edge=[&](U a,U b,unsigned op,bool valid=true,bool kill=false) {
        bool word=op==4;
        // The unsigned high case needs all 128 bits. Work modulo 2^128.
        using P=unsigned __int128;
        P p=P(integer(a,false,op==3))*P(integer(b,false,op==2 || op==3));
        U want=word?U(int32_t(p)):U(op?p>>64:p);
        d.io_a=a;d.io_b=b;d.io_func=op&3;d.io_narrow=word;
        d.io_valid=valid;d.io_kill=kill;d.io_tag=tag;
        if(kill) {
            for(auto& x:due){canceled+=x.valid;x.valid=false;}
        }
        due.push_back({valid && !kill,tag,want});
        tag=(tag+1)%512;
        tick(d);
        auto r=due.front();due.pop_front();
        require(bool(d.io_out_valid)==r.valid,"product validity");
        if(r.valid) {
            require(d.io_dest==r.tag && d.io_out_bits==r.data,"product tag/data");
            checked++;
        }
    };
    for(unsigned op=0;op<5;op++)for(U a:edges)for(U b:edges)edge(a,b,op);
    for(unsigned j=0;j<32000;j++) {
        U a=random(),b=random();
        edge(a,b,j%5,j%31!=0,j%71==0);
    }
    for(unsigned j=0;j<depth;j++)edge(0,0,0,false);
    require(canceled>400,"not enough cancellations");
    std::printf("product PASS %u completed %u kills, %u registered edges\n",checked,canceled,depth);
#endif
    d.final();
}
