    // Signature tests use the exact host loop from their recorded Spike trace.
    // This observer neither drives any port nor ends the clock loop early.
    struct Loop {
        Word base=0, high=0, reg=0, store=0, jump=0, address=0, seen=0;
        void start(const char* path, Word host) {
            FILE *f=fopen(path, "r");check(f,"missing reference loop");
            check(fscanf(f,"%lx%lx%lx%lx%lx%lx",&base,&high,&reg,&store,&jump,&address)==6,"malformed loop");
            fclose(f);
            check(address==host && (high&0xfff)==0x397 && (store&0x1fff07f)==0x13a023 &&
                  (jump==0xff9ff06f || jump==0xbfe5),"unexpected signature epilogue");
        }
        void consume(const Commit &c) {
            check(!c.fp && c.mode==3,"host mode");
            switch (seen++%3) {
              case 0: check(c.store && !c.rd && c.pc==base+4 && c.bits==store &&
                            c.addr==address && c.value==1,"host store");break;
              case 1: check(!c.store && !c.rd && c.pc==base+8 && c.bits==jump,"host jump");break;
              case 2: check(!c.store && c.rd==7 && c.pc==base && c.bits==high && c.data==reg,"host AUIPC");break;
            }
        }
    } loop;
    const char *record=std::getenv("MATCHED_ACT3_EXIT");
    if (record) {
        check(THREADS==1 && harts==1 && sig && !ref.stream,"signature mode only");
        loop.start(record,soc.tohost);
    }
    struct Pending { bool live=false; Word addr=0, value=0; } pending[8];
    Word mailbox=0;
    auto needs_ack=[&](){
        for (auto &b:pending) if (b.live && b.addr!=soc.tohost) return true;
        return false;
    };
