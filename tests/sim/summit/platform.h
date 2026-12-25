// SummitNyte simulation bus. DRAM transactions are indivisible at acceptance.
// The interrupt inputs are levels. A stalled access has no device side effects.
#pragma once
#include <elf.h>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

using Word = uint64_t;
static constexpr Word base = 0x80000000, bytes = 1ul << 28;
inline bool dram(Word a, Word n) { return n <= bytes && a-base <= bytes-n; }
inline void check(bool b, const std::string& s) { if (!b) throw std::runtime_error(s); }
struct File {
    std::vector<unsigned char> b;
    explicit File(const std::string& path) {
        std::ifstream in(path, std::ios::ate|std::ios::binary);
        check(in.good() && in.tellg() > 0 && Word(in.tellg()) <= bytes, path);
        b.resize(in.tellg());
        check(bool(in.seekg(0).read(reinterpret_cast<char*>(b.data()), b.size())), path);
    }
    template<class T> T item(Word off) const {
        check(off <= b.size() && sizeof(T) <= b.size()-off, "truncated ELF");
        T result; memcpy(&result, b.data()+off, sizeof(T)); return result;
    }
};

struct Platform {
    std::unique_ptr<unsigned char[],decltype(&free)> ram{static_cast<unsigned char*>(calloc(1,bytes)),&free};
    Word rom[5] = {0x0202859300000297,0x0182b283f1402573,0x00028067,base,0x8f000000};
    Word tohost=0, begin=0, end=0, mtime=0, cmp[2]={~0ul,~0ul}, ipi[2]={};
    Word priority=0, enable[4]={}, threshold[4]={};
    int claim=-1;
    unsigned char uart[8]={}, divisor[2]={};
    std::string tail, stop, input, trigger, script;
    bool tx=false, done=false;
    void raw(const std::string& path, Word address) {
        File f(path);
        check(dram(address, f.b.size()),"image exceeds RAM");
        memcpy(ram.get()+(address-base), f.b.data(), f.b.size());
    }
    void elf(const std::string& path) {
        File f(path);
        auto h = f.item<Elf64_Ehdr>(0);
        check(!memcmp(h.e_ident, ELFMAG, SELFMAG) && h.e_ident[EI_CLASS]==ELFCLASS64 &&
              h.e_ident[EI_DATA]==ELFDATA2LSB && h.e_machine==EM_RISCV &&
              h.e_type==ET_EXEC && dram(h.e_entry,2), "expected bare RV64 little-endian executable");
        rom[3]=h.e_entry;
        for (unsigned n=0;n<h.e_phnum;n++) {
            auto p=f.item<Elf64_Phdr>(h.e_phoff+n*sizeof(Elf64_Phdr));
            if (p.p_type!=PT_LOAD || !p.p_memsz) continue;
            check(dram(p.p_paddr,p.p_memsz) && p.p_filesz<=p.p_memsz &&
                  p.p_offset<=f.b.size() && p.p_filesz<=f.b.size()-p.p_offset,"bad load segment");
            memcpy(ram.get()+(p.p_paddr-base),f.b.data()+p.p_offset,p.p_filesz);
        }
        for (unsigned n=0;n<h.e_shnum;n++) {
            auto t=f.item<Elf64_Shdr>(h.e_shoff+n*sizeof(Elf64_Shdr));
            if (t.sh_type!=SHT_SYMTAB) continue;
            auto s=f.item<Elf64_Shdr>(h.e_shoff+t.sh_link*sizeof(Elf64_Shdr));
            check(s.sh_offset<=f.b.size() && s.sh_size<=f.b.size()-s.sh_offset &&
                  t.sh_size<=f.b.size(),"bad symbol table");
            for (Word k=0;k<t.sh_size;k+=sizeof(Elf64_Sym)) {
                auto sym=f.item<Elf64_Sym>(t.sh_offset+k);
                check(sym.st_name<s.sh_size,"bad string index");
                const char* name=reinterpret_cast<const char*>(f.b.data()+s.sh_offset+sym.st_name);
                check(memchr(name,0,s.sh_size-sym.st_name),"unterminated name");
                if (!strcmp(name,"tohost")) tohost=sym.st_value;
                if (!strcmp(name,"begin_signature")) begin=sym.st_value;
                if (!strcmp(name,"end_signature")) end=sym.st_value;
            }
        }
        check(dram(tohost,8),"missing tohost");
    }
    void boot(const char* fw,const char* image,const char* dt) {
        rom[0]=0xf140257300000297; rom[1]=0x0182b2830202b583;
        raw(fw,base); raw(image,base+0x200000); raw(dt,rom[4]);
    }
    Word load(Word a, unsigned n) const {
        Word d=0;
        if (dram(a,n)) memcpy(&d,ram.get()+(a-base),n);
        else if (a>=0x1000 && a<=0x1000+sizeof rom-n)
            memcpy(&d,reinterpret_cast<const unsigned char*>(rom)+(a-0x1000),n);
        return d;
    }
    void signature(const char* dest) const {
        check(end>begin && dram(begin,end-begin),"signature range");
        FILE* out=fopen(dest,"w"); check(out,"signature output");
        for (Word a=begin;a<end;a+=8) fprintf(out,"%016lx\n",load(a,std::min<Word>(8,end-a)));
        check(!fclose(out),"signature close");
    }
    bool rx() const { return !input.empty() && (uart[1]&1); }
    bool irq(unsigned c) const {
        return claim<0 && (rx() || tx) && (enable[c]&1024) && priority>threshold[c];
    }
    Word pending(unsigned h) const {
        return ((ipi[h]&1)<<3) | ((mtime>=cmp[h])<<7) | (irq(2*h)<<11) | (irq(2*h+1)<<9);
    }
    // Peek is pure. Side effects happen once in accept, after combinational settling.
    bool device(Word a) const {
        return (a>=0x2000000 && a<0x2010000) || (a>=0xc000000 && a<0x10000100);
    }
    Word peek(Word a,unsigned n) const {
        if (!device(a)) return load(a,n);
        if (a>=0x10000000) {
            unsigned i=a&7;
            if (i<2 && (uart[3]&128)) return divisor[i];
            if (!i) return input.empty()?0:input.front();
            if (i==2) return rx()?4:tx?2:1;
            if (i==5) return 0x60 | !input.empty();
            if (i==6) return 0xb0;
            return uart[i];
        }
        if (a>=0xc000000) {
            unsigned r=a-0xc000000, c=(r-0x200000)>>12;
            if (r==40) return priority;
            if (r==4096) return claim<0 && (rx() || tx) ? 1024:0;
            if (r>=0x2000 && r<0x2200 && !(r&127)) return enable[(r-0x2000)>>7];
            if (c<4 && !(r&4095)) return threshold[c];
            if (c<4 && (r&4095)==4) return irq(c)?10:0;
            return 0;
        }
        if (a<0x2000008) return ipi[(a>>2)&1];
        Word v=a>=0x2004000 && a<0x2004010 ? cmp[(a>>3)&1] : (a&~7ul)==0x200bff8 ? mtime:0;
        return (v>>((a&7)*8)) & (~0ul>>((8-n)*8));
    }
    void accept(Word a,unsigned n,bool write,Word v) {
        if (dram(a,n)) {
            if (write) memcpy(ram.get()+(a-base),&v,n);
            return;
        }
        if (!device(a)) return;
        if (a>=0x10000000) {
            unsigned i=a&7;
            if (i<2 && (uart[3]&128)) { if (write) divisor[i]=v; return; }
            if (!write) {
                if (!i && !input.empty()) input.erase(0,1);
                if (i==2 && !rx()) tx=false;
                return;
            }
            if (!i) {
                putchar(v&255); fflush(stdout);
                tail+=char(v);
                if (tail.size()>256) tail.erase(0,1);
                if (!stop.empty() && tail.find(stop)!=std::string::npos) done=true;
                if (!trigger.empty() && tail.find(trigger)!=std::string::npos) {
                    input=script; trigger.clear();
                }
                tx=uart[1]&2;
            } else {
                if (i==1) tx=v&2;
                uart[i]=v;
            }
        } else if (a>=0xc000000) {
            unsigned r=a-0xc000000, c=(r-0x200000)>>12;
            if (write && r==40) priority=v&7;
            if (write && r>=0x2000 && r<0x2200 && !(r&127)) enable[(r-0x2000)>>7]=v;
            if (c<4 && !(r&4095) && write) threshold[c]=v&7;
            if (c<4 && (r&4095)==4) {
                if (!write && irq(c)) claim=c;
                if (write && v==10 && claim==int(c)) claim=-1;
            }
        } else if (write) {
            if (a<0x2000008) ipi[(a>>2)&1]=v&1;
            if (a>=0x2004000 && a<0x2004010)
                memcpy(reinterpret_cast<unsigned char*>(cmp)+(a-0x2004000),&v,n);
        }
    }
};
