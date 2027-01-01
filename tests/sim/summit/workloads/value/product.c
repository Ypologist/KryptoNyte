// Single serial sparse product, preserving the upstream one-based layout.
#include "npbparams.h"
extern int rowstr[], colidx[];
extern double a[], p[], gold[];
double q[NA+1];

__attribute__((noinline)) static void product(void) {
    int j, k, firstrow = 1, lastrow = NA;
    double sum;
#include "loop.inc"
}

int main(void) {
    __asm__ volatile(".globl roi_begin\nroi_begin:" ::: "memory");
    product();
    __asm__ volatile(".globl roi_end\nroi_end:" ::: "memory");
    for (int i = 1; i <= NA; i++) {
        unsigned long long x, y;
        __builtin_memcpy(&x, &q[i], sizeof x);
        __builtin_memcpy(&y, &gold[i], sizeof y);
        if (x != y) return 1;
    }
    return 0;
}
