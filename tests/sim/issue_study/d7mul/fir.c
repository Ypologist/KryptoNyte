// A kernel with runtime coefficients. Identical source for RV32I and RV32I_Zmmul.
// The harness and the independent checker both validate every output.
static volatile int taps[4] = {2, -1, 3, -2};
static int x[1027];
volatile int y[1024];

__attribute__((noinline)) void fir(void) {
    const int a = taps[0], b = taps[1], c = taps[2], d = taps[3];
    for (int i = 0; i < 1024; i += 8) {
#define OUTPUT(k) y[i + k] = a*x[i + k + 3] + b*x[i + k + 2] + c*x[i + k + 1] + d*x[i + k]
        OUTPUT(0);
        OUTPUT(1);
        OUTPUT(2);
        OUTPUT(3);
        OUTPUT(4);
        OUTPUT(5);
        OUTPUT(6);
        OUTPUT(7);
#undef OUTPUT
    }
}

int main(void) {
    int next = 3;
    for (int i = 0; i < 1027; ++i) {
        x[i] = next;
        next = next == 53 ? 3 : next + 5;
    }
    fir();
    for (int i = 0; i < 1024; ++i)
        if (y[i] != 2*x[i+3] - x[i+2] + 3*x[i+1] - 2*x[i])
            return 1;
    return 0;
}
