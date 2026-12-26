#include "coremark.h"
#include "core_portme.h"
#include <stdarg.h>

volatile ee_s32 seed1_volatile = COREMARK_VALIDATION ? 0x3415 : 0;
volatile ee_s32 seed2_volatile = COREMARK_VALIDATION ? 0x3415 : 0;
volatile ee_s32 seed3_volatile = 0x66;
volatile ee_s32 seed4_volatile = ITERATIONS;
volatile ee_s32 seed5_volatile = 0;
ee_u32 default_num_contexts = 1;

/* Timing call sites are recorded from linked main() disassembly. */
void start_time(void) { __asm__ volatile("" ::: "memory"); }
void stop_time(void) { __asm__ volatile("" ::: "memory"); }
int linux_pin_cpu0(void) {
  unsigned long mask = 1;
  register long a0 __asm__("a0") = 0;
  register unsigned long a1 __asm__("a1") = sizeof(mask);
  register unsigned long *a2 __asm__("a2") = &mask;
  register long a7 __asm__("a7") = 122; /* sched_setaffinity */
  __asm__ volatile("ecall" : "+r"(a0) : "r"(a1), "r"(a2), "r"(a7) : "memory");
  return (int)a0;
}
CORE_TICKS get_time(void) { return 1; }
secs_ret time_in_secs(CORE_TICKS ticks) { return ticks; }
void portable_init(core_portable *p, int *argc, char *argv[]) { (void)argc; (void)argv; p->portable_id=1; }
void portable_fini(core_portable *p) { p->portable_id=0; }
void *memcpy(void *d, const void *s, size_t n) { char *a=d; const char *b=s; while(n--) *a++=*b++; return d; }
void *memset(void *d, int v, size_t n) { unsigned char *p=d; while(n--) *p++=(unsigned char)v; return d; }

static unsigned seen, bad;
static int prefix(const char *s,const char *p) { while(*p) if(*s++!=*p++) return 0; return 1; }
static void check(unsigned bit,int got,int expect) { if((seen&bit)||got!=expect) bad=1; seen|=bit; }
int ee_printf(const char *fmt, ...) {
  va_list ap; va_start(ap,fmt);
#if COREMARK_VALIDATION
  const int seed=0x18f2, list=0xe3c1, matrix=0x0747, state=0x8d84, final=0x844d;
#else
  const int seed=0xe9f5, list=0xe714, matrix=0x1fd7, state=0x8e3a, final=0x988c;
#endif
  if(prefix(fmt,"seedcrc")) check(1,va_arg(ap,int),seed);
  else if(prefix(fmt,"[%d]crc")) {
    if(va_arg(ap,int)!=0) bad=1;
    int crc=va_arg(ap,int); const char *name=fmt+7;
    if(prefix(name,"list")) check(2,crc,list);
    else if(prefix(name,"matrix")) check(4,crc,matrix);
    else if(prefix(name,"state")) check(8,crc,state);
    else if(prefix(name,"final")) check(16,crc,final);
    else bad=1;
  } else if(prefix(fmt,"ERROR! Must execute")) seen|=32;
  else if(prefix(fmt,"ERROR")||prefix(fmt,"[%u]ERROR")) bad=1;
  va_end(ap); return 0;
}
static void uart_write(const char *p, unsigned long n) {
  register long a0 __asm__("a0")=1;
  register const char *a1 __asm__("a1")=p;
  register unsigned long a2 __asm__("a2")=n;
  register long a7 __asm__("a7")=64;
  __asm__ volatile("ecall" : "+r"(a0) : "r"(a1), "r"(a2), "r"(a7) : "memory");
}
int summit_crc_check(void) {
  if (bad || seen != 63) return 1;
#if COREMARK_VALIDATION
  static const char marker[]="COREMARK_CRC seed=0x18f2 list=0xe3c1 matrix=0x0747 state=0x8d84 final=0x844d\n";
#else
  static const char marker[]="COREMARK_CRC seed=0xe9f5 list=0xe714 matrix=0x1fd7 state=0x8e3a final=0x988c\n";
#endif
  uart_write(marker,sizeof(marker)-1);
  return 0;
}
