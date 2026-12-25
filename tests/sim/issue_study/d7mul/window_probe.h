// Licensed under the Solderpad Hardware License v 2.1
#pragma once

#include "VScalar___024root.h"
#include <ostream>
#include <stdexcept>

// Simulation-only, using the same Verilator 5.032 model as the program run.
// The names here deliberately bind to this elaboration. A change of generated
// hierarchy must fail the probe build rather than silently produce zeros.
// Only for the four private lanes. In the shared-unit control a ready
// bank can lose arbitration, so this identity would not apply there.
#if !defined(SPECULATIVE) || ISSUE_WIDTH != 4 || !defined(REGISTERED_RECOVERY)
#error "Expected the four-lane Flow or Pair model"
#endif
inline void observeWindow(std::ostream& out, const VScalar& cpu) {
    const auto& r = *cpu.rootp;
#define WIRE(x) r.RiscvSpeculative__DOT__##x
    const unsigned pending[] = {WIRE(pending_0), WIRE(pending_1), WIRE(pending_2), WIRE(pending_3)};
    const unsigned awake[] = {WIRE(sampled_REG), WIRE(sampled_REG_1),
                              WIRE(sampled_REG_2), WIRE(sampled_REG_3)};
    const unsigned ready[] = {WIRE(ready_0_layerCapture), WIRE(ready_1_layerCapture),
                              WIRE(ready_2_layerCapture), WIRE(ready_3_layerCapture)};
    const bool flush = WIRE(flush_layerCapture);
    const auto& free = WIRE(free);
#undef WIRE
    unsigned names = 0, waiting = 0, sampled = 0, eligible = 0, mask = 0;
    for (unsigned i = 0; i < sizeof(free) / sizeof(free[0]); ++i)
        names += __builtin_popcount(free[i]);
    for (unsigned i = 0; i < 4; ++i) {
        waiting += __builtin_popcount(pending[i]);
        const unsigned live = pending[i] & awake[i];
        if (ready[i] & ~live) throw std::runtime_error("stale ready bit");
        if (flush) continue;
        sampled += __builtin_popcount(live);
        eligible += __builtin_popcount(ready[i]);
        if (ready[i]) mask |= 1u << i;
    }
    unsigned joined = 0, committed = 0;
#ifdef PRODUCT_PAIR
    joined = cpu.events_pairGrant;
    committed = cpu.events_pairRetire;
#endif
    if (waiting != cpu.events_pending || (mask & cpu.events_issueMask) != mask ||
        __builtin_popcount(mask) + joined != cpu.io_issued)
        throw std::runtime_error("window observer disagrees with grants");
    out << std::dec << ' ' << unsigned(cpu.events_blockedRob) << ' ' << unsigned(cpu.events_blockedPrf)
        << ' ' << names << ' ' << flush << ' ' << sampled << ' ' << eligible
        << ' ' << __builtin_popcount(mask) << ' ' << joined << ' ' << committed;
}
