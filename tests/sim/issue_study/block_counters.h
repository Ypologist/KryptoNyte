// Licensed under the Solderpad Hardware License v 2.1
// Passive observations on four banks, eight physical ROB rows. Count each
// dispatched control through its WB edge. A row has at most one predicted exit.
struct BlockCounters {
  uint32_t pending = 0, exits = 0;
  uint64_t multi = 0, multiTaken = 0, retry = 0, follow = 0, fetch = 0, words = 0;
  uint64_t none = 0, constrained = 0, active = 0, push = 0, allocations = 0;
  unsigned peak = 0, peakTaken = 0;
  uint64_t grants[5]{};

#ifdef D7_PROBE
  uint64_t loads = 0, safe = 0, offered = 0, delivered = 0, useful = 0, lead = 0;
  uint64_t since[32]{};
  uint32_t value[32]{}, address[32]{};

  void peek(VScalar& cpu, unsigned h) {
    const unsigned l = cpu.rootp->RiscvSpeculative__DOT__loadNames_watchLoad;
    if (cpu.preview && (cpu.io_mem_valid || cpu.io_mem_mask ||
        (cpu.io_mem_addr >> 22) != 0x200))
      throw std::logic_error("unsafe scratch preview");
    if (h & 16) {
      std::fill_n(since, 32, 0);
      return;
    }
    loads += __builtin_popcount(l >> 15);
    safe += __builtin_popcount((l >> 11) & 15);
    offered += (l >> 10) & 1;
    if ((l >> 9) & 1) {
      ++delivered;
      const unsigned k = (l >> 4) & 31;
      if (since[k] || !cpu.preview) throw std::logic_error("stale or duplicate preview");
      since[k] = active + 1;
      address[k] = cpu.io_mem_addr;
      value[k] = cpu.io_mem_rdata;
    }
    for (unsigned i = 0; i < 4; ++i) {
      const unsigned k = 4 * (h & 7) + i;
      if ((l & (1 << i)) && since[k]) {
        if (!cpu.io_mem_valid || !cpu.io_mem_ready || cpu.io_mem_error ||
            cpu.io_mem_mask || cpu.io_mem_addr != address[k] || cpu.io_mem_rdata != value[k])
          throw std::logic_error("scratch reread mismatch");
        ++useful;
        lead += active + 1 - since[k];
        since[k] = 0;
      }
      if ((h & 8) && since[k]) throw std::logic_error("lost preview");
    }
  }
#endif

  void sample(VScalar& cpu) {
    const auto& s = *cpu.rootp;
    const unsigned f = s.RiscvSpeculative__DOT__watchFront;
    const unsigned p = s.RiscvSpeculative__DOT__watchPush;
    const unsigned w = s.RiscvSpeculative__DOT__watchWrite;
    const unsigned h = s.RiscvSpeculative__DOT__watchPop;
    const unsigned eligible = __builtin_popcount(s.RiscvSpeculative__DOT__watchReady);
    const unsigned issued = cpu.io_issued;
    ++grants[issued];
#ifdef D7_PROBE
    peek(cpu, h);
#endif
    if (h & 16) { pending = exits = 0; return; }
    ++active;
    retry += f >> 6;
    follow += (f >> 5) & 1;
    fetch += (f >> 4) & 1;
    words += __builtin_popcount(f & 15);
    none += !eligible;
    if (std::min(4u, eligible) > issued)
      constrained += std::min(4u, eligible) - issued;
    const unsigned n = __builtin_popcount(pending), t = __builtin_popcount(exits);
    multi += n >= 2;
    multiTaken += t >= 2;
    peak = std::max(peak, n);
    peakTaken = std::max(peakTaken, t);
    for (unsigned i = 0; i < 4; ++i)
      if ((w >> (12 + i)) & 1)
        pending &= ~(1u << (4 * ((w >> (3 * i)) & 7) + i));
    if (h & 8) pending &= ~(15u << (4 * (h & 7)));
    exits &= pending;
    if (p >> 15) {
      ++push;
      allocations += __builtin_popcount(p & 15);
      const unsigned offset = 4 * ((p >> 12) & 7);
      pending |= ((p >> 4) & 15) << offset;
      exits |= ((p >> 8) & (p >> 4) & 15) << offset;
    }
  }

  void report(std::ostream& o) const {
#ifdef D7_PROBE
    o << "peekable=" << loads << " storeClear=" << safe << " offers=" << offered
      << " previews=" << delivered << " rereads=" << useful << " lead=" << lead << ' ';
#endif
    o << "multi=" << multi << " multiTaken=" << multiTaken << " peakControls=" << peak
      << " peakTaken=" << peakTaken << " retry=" << retry << " follow=" << follow
      << " fetch=" << fetch << " words=" << words << " active=" << active
      << " noReady=" << none << " constrained=" << constrained << " pushed=" << push
      << " dispatched=" << allocations << ' ';
    for (unsigned i = 0; i <= 4; ++i) o << "grant" << i << '=' << grants[i] << ' ';
  }
};
