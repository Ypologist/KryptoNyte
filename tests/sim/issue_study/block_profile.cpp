// Licensed under the Solderpad Hardware License v 2.1
// Correct-path reference upper opportunity. No wrong-path rows, finite
// training delay, stalls, direction predictor or hardware time in this scan.
#include <array>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <stdexcept>
struct Word {uint32_t pc, inst, rd, value, address, mask, data;};
static_assert(sizeof(Word)==28);
struct Route {uint32_t key=0, target=0;};
int main(int argc, char** argv){
  if (argc!=2) return 2;
  FILE *f=fopen(argv[1],"rb");
  if (!f) return 2;
  std::array<std::array<Route,128>,4> t{};
  uint64_t words=0, packets=0, exits=0, hit[4]{}, waste[4]{};
  Word w{},x{};
  int n=0; uint32_t pc=0;
  while (fread(&x,sizeof x,1,f)==1){
    ++words;
    if(n){
      bool exit=x.pc!=w.pc+4;
      if(exit || n==4){
        ++packets; exits+=exit;
        for(int k=0;k<4;++k){
          auto &r=t[k][(pc>>2)&((16u<<k)-1)];
          if(r.key==pc){
            hit[k]+=exit && r.target==x.pc;
            waste[k]+=!exit;
          }
          if(exit) r={pc,x.pc};
          else if(r.key==pc) r={};
        }
        n=0;
      }
    }
    if(!n) pc=x.pc;
    ++n;w=x;
  }
  if(ferror(f)||!words) throw std::runtime_error("bad retirement stream");
  printf("%llu,%llu,%llu",(unsigned long long)words,(unsigned long long)packets,(unsigned long long)exits);
  for(int k=0;k<4;++k) printf(",%llu,%llu",(unsigned long long)hit[k],(unsigned long long)waste[k]);
  puts("");
}
