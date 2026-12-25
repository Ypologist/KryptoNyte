// A deterministic Linux user-mode workload. Structured row/column sums
// give an independent exact answer for each FP result, including negatives.
typedef unsigned long word;
enum { N = 32 };
static volatile double a[N][N], b[N][N], c[N][N];
static long sys(long n, long x, long y, long z) {
    register long a7 __asm__("a7") = n;
    register long a0 __asm__("a0") = x;
    register long a1 __asm__("a1") = y;
    register long a2 __asm__("a2") = z;
    __asm__ volatile ("ecall" : "+r"(a0) : "r"(a7), "r"(a1), "r"(a2) : "memory");
    return a0;
}
static int check(int cpu) {
    word mask = 1UL << cpu;
    unsigned actual = 99;
    if (sys(122, 0, sizeof(mask), (long)&mask)) return 1;
    for (int i=0; i<N; ++i) {
        for (int j=0; j<N; ++j) {
            a[i][j] = i + j + cpu;
            b[i][j] = i - j;
        }
    }
    for (int i=0; i<N; ++i) {
        for (int j=0; j<N; ++j) {
            double sum = 0;
            for (int k=0; k<N; ++k) sum += a[i][k] * b[k][j];
            c[i][j] = sum;
        }
    }
    const int linear = N * (N-1) / 2, square = N * (N-1) * (2*N-1) / 6;
    for (int i=0; i<N; ++i)
        for (int j=0; j<N; ++j)
            if (c[i][j] != square + (i+cpu-j)*linear - N*j*(i+cpu)) return 2;
    return sys(168, (long)&actual, 0, 0) || actual != (unsigned)cpu;
}
__attribute__((noreturn)) void enter(long *sp) {
    int cpu = sp[0]==2 ? *(char*)sp[2] - '0' : -1;
    sys(93, cpu<0 || cpu>1 ? 3 : check(cpu), 0, 0);
    __builtin_unreachable();
}
__asm__(".global _start\n_start:\n mv a0,sp\n tail enter\n");
