// Count visits and sequential incoming edges. No instruction log is retained.
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cstdlib>
#include <map>
struct Record { unsigned raw=0; unsigned long n=0, adjacent=0; };
int main(int argc,char** argv) {
    if(argc!=4)return 2;
    const auto count=strtoul(argv[1],nullptr,10);
    const auto start=strtoul(argv[2],nullptr,10), stop=strtoul(argv[3],nullptr,10);
    std::map<unsigned long,Record> rows;
    unsigned long next=0,prev=0,total=0;
    char buf[1024];
    for(unsigned long j=0;j<count;j++) {
        if(!fgets(buf,sizeof buf,stdin) || strncmp(buf,"core   0: 3 0x",14))return 3;
        char *end=nullptr;unsigned long pc=strtoul(buf+14,&end,16);
        if(strncmp(end," (0x",4))return 4;
        unsigned inst=strtoul(end+4,nullptr,16);
        if(j==start && pc!=0x800016f4)return 5;
        if(j==stop && (pc!=0x800054b0 || prev!=0x800016fa))return 6;
        if(j>=start && j<stop) {
            auto& r=rows[pc];
            if(r.n && r.raw!=inst)return 7;
            r.raw=inst;
            ++r.n; ++total;
            if(j>start && pc==next)++r.adjacent;
        }
        prev=pc;next=pc+((inst&3)==3?4:2);
    }
    if(fgets(buf,sizeof buf,stdin) || total!=stop-start)return 8;
    puts("pc,encoding,visits,sequential");
    for(auto& [pc,r]:rows)printf("%lx,%x,%lu,%lu\n",pc,r.raw,r.n,r.adjacent);
}
