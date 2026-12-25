// Licensed under the Solderpad Hardware License v 2.1
#include <stdint.h>

// Keep each read and every partial sum observable. This small diagnostic
// uses the same word-aligned memory contract on all the older adapters.
static const volatile int32_t x[] = {2, -3, 4, 9, 12, -7, 8, -5, 0, 5, 19, -6, 2, 17, -1, 3};
static const volatile int32_t y[] = {7, 3, 5, 1, 4, 8, 10, 2, 9, 3, 15, 7, 13, 9, 10, 4};
extern volatile int32_t begin_signature[];

void dot(void) {
    int32_t sum = 0;
    for (unsigned i = 0; i < 16; ++i) {
        sum += x[i] * y[i];
        begin_signature[i] = sum;
    }
}
