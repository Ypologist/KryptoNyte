// Local harness for one RV64 functional iteration. A fixed timer cannot
// establish a benchmark score. Treat its diagnostic separately from CRCs.
#include <stdarg.h>
#include <stdint.h>

static unsigned seen, bad;

static int starts(const char *p, const char *prefix) {
    while (*prefix) if (*p++ != *prefix++) return 0;
    return 1;
}

static void check(unsigned bit, int got, int expected) {
    if ((seen & bit) || got != expected) bad = 1;
    seen |= bit;
}

// The pinned port passes one context number before each kernel checksum.
// Consume the actual arguments. Do not substitute a success return for them.
int ee_printf(const char *format, ...) {
    va_list args;
    va_start(args, format);
    if (starts(format, "seedcrc")) {
        check(1, va_arg(args, int), 0xe9f5);
    } else if (starts(format, "[%d]crc")) {
        if (va_arg(args, int) != 0) bad = 1;
        int crc = va_arg(args, int);
        const char *name = format + 7;
        if (starts(name, "list")) check(2, crc, 0xe714);
        else if (starts(name, "matrix")) check(4, crc, 0x1fd7);
        else if (starts(name, "state")) check(8, crc, 0x8e3a);
        else if (starts(name, "final")) check(16, crc, 0xe714);
        else bad = 1;
    } else if (starts(format, "ERROR! Must execute")) {
        seen |= 32;
    } else if (starts(format, "ERROR") || starts(format, "[%u]ERROR")) {
        bad = 1;
    }
    va_end(args);
    return 0;
}

int summit_crc_check(void) {
    return bad || seen != 63;
}
