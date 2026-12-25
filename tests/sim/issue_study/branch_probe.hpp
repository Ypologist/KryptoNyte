// Host-side observer for the fixed four-bank Verilator model.
// q is the retirement probe's dispatch history, sampled BEFORE any
// simultaneous tail insertion. No DUT ports or timing exceptions.
struct BranchProbe {
  uint64_t unresolved[33]{}, resolved[5]{}, underHint = 0, cleanup = 0;
  void sample(VScalar &cpu) {
    if (cpu.events_redirect) {
      ++cleanup;
      return;
    }
    const unsigned l[] = FOUR(live), c[] = FOUR(complete), valid[] = FOUR(wbValid);
    const unsigned row[] = {R(atWb_0_row), R(atWb_1_row), R(atWb_2_row), R(atWb_3_row)};
    unsigned inFlight = 0, finishes = 0;
    for (unsigned i = 0; i < 4; ++i) {
      // Count conditional and indirect controls through the WB comparison.
      // Include speculative paths. Direct JAL has no unresolved direction
      // or register target and is reported only in the issue histogram.
      for (unsigned bits = l[i] & ~c[i]; bits; bits &= bits - 1) {
        unsigned j = __builtin_ctz(bits);
        unsigned op = obs.q[i][j].op & 127;
        if (op != 99 && op != 103) continue;
        ++inFlight;
        if (valid[i] && j == row[i]) ++finishes;
      }
    }
    ++unresolved[inFlight];
    ++resolved[finishes];
    underHint += cpu.events_earlyParked && inFlight > 1;
  }

  void finish() {
    std::ofstream file(getenv("PROBE"), std::ios::app);
    CHECK(file);
    for (unsigned n = 0; n <= 32; ++n) file << "unresolved" << n << '=' << unresolved[n] << '\n';
    for (unsigned n = 0; n <= 4; ++n) file << "resolved" << n << '=' << resolved[n] << '\n';
    file << "underHint=" << underHint << "\ncleanup=" << cleanup << '\n';
  }
} branchesObserved;
