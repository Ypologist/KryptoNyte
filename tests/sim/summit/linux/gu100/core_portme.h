#ifndef CORE_PORTME_H
#define CORE_PORTME_H
#include <stddef.h>
#define HAS_FLOAT 0
#define HAS_TIME_H 0
#define USE_CLOCK 0
#define HAS_STDIO 0
#define HAS_PRINTF 0
#define MEM_LOCATION "STATIC"
#define COMPILER_VERSION "riscv64-unknown-elf-gcc 14.2.0"
#define COMPILER_FLAGS "-O3 -funroll-loops -march=rv64gc -mabi=lp64d -mcmodel=medany"
typedef signed short ee_s16;
typedef unsigned short ee_u16;
typedef signed int ee_s32;
typedef double ee_f32;
typedef unsigned char ee_u8;
typedef unsigned int ee_u32;
typedef __UINTPTR_TYPE__ ee_ptr_int;
typedef size_t ee_size_t;
#define NULL ((void *)0)
#define align_mem(x) (void *)(4 + (((ee_ptr_int)(x)-1) & ~3))
#define CORETIMETYPE ee_u32
typedef ee_u32 CORE_TICKS;
typedef ee_u32 secs_ret;
#define SEED_METHOD SEED_VOLATILE
#define MEM_METHOD MEM_STATIC
#define MULTITHREAD 1
#define USE_PTHREAD 0
#define USE_FORK 0
#define USE_SOCKET 0
#define MAIN_HAS_NOARGC 1
#define MAIN_HAS_NORETURN 0
#ifndef ITERATIONS
#define ITERATIONS 100
#endif
#ifndef TOTAL_DATA_SIZE
#define TOTAL_DATA_SIZE 2000
#endif
#if COREMARK_VALIDATION
#define VALIDATION_RUN 1
#else
#define PERFORMANCE_RUN 1
#endif
extern ee_u32 default_num_contexts;
typedef struct { ee_u8 portable_id; } core_portable;
void portable_init(core_portable *, int *, char *[]);
void portable_fini(core_portable *);
void start_time(void);
void stop_time(void);
CORE_TICKS get_time(void);
secs_ret time_in_secs(CORE_TICKS);
int ee_printf(const char *, ...);
#endif
