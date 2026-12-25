// Cycle-settled activity on a flat map. See graph.py for gate semantics.
// No event timing, glitches, or clock-tree model. Fail on any RTL port mismatch.
#include <algorithm>
#include <array>
#include <cstdint>
#include <fstream>
#include <functional>
#include <iostream>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

struct Port {
  std::string name, direction;
  std::vector<int> bits;
};
struct Gate {
  int out;
  uint32_t table;
  std::array<int,5> x{};
};
struct Driver {
  std::string name;
  int id;
  bool input;
};
struct Flop { int qn, d; };

int main() try {
  std::ifstream graph("graph.txt"), frames("ports.bin", std::ios::binary);
  graph.exceptions(std::ios::badbit | std::ios::failbit);
  int count, peak = 1;
  graph >> count;
  std::vector<Port> ports(count);
  std::vector<Driver> drivers;
  for (auto& p : ports) {
    int width;
    graph >> p.name >> p.direction >> width;
    p.bits.resize(width);
    for (int i = 0; i < width; ++i) {
      graph >> p.bits[i];
      peak = std::max(peak, p.bits[i]);
      if (p.direction == "input" && p.name != "clock") {
        auto suffix = width > 1 ? "[" + std::to_string(i) + "]" : "";
        drivers.push_back({p.name + suffix, p.bits[i], true});
      }
    }
  }
  graph.exceptions(std::ios::badbit);
  std::string line;
  std::getline(graph, line);
  std::vector<Gate> gates, sorted;
  std::vector<Flop> flops;
  while (std::getline(graph,line)) {
    std::istringstream in(line);
    std::string name;
    int y, a;
    int64_t table;
    if (!(in >> name >> y >> table >> a)) throw std::runtime_error("bad gate: " + line);
    drivers.push_back({name, y, false});
    peak = std::max({peak, y, a});
    if (table == -1) flops.push_back({y, a});
    else {
      Gate g{y, uint32_t(table), {a}};
      int used = 1;
      while (in >> a) {
        g.x.at(used++) = a;
        peak = std::max(peak,a);
      }
      gates.push_back(g);
    }
  }
  // Sort once. Inputs, flops and constants are sources.
  std::vector<int> byId(peak+1, -1);
  std::vector<uint8_t> mark(peak+1);
  mark[0] = mark[1] = 2;
  auto define = [&](int id, int gate) {
    if (mark[id] || byId[id] != -1) throw std::runtime_error("multiple drivers");
    byId[id] = gate;
    if (gate < 0) mark[id] = 2;
  };
  for (const auto& p : ports) if (p.direction == "input")
    for (int id : p.bits) define(id, -1);
  for (auto ff : flops) define(ff.qn, -1);
  for (size_t i = 0; i < gates.size(); ++i) define(gates[i].out, int(i));
  std::function<void(int)> visit = [&](int id) {
    if (mark[id] == 2) return;
    if (mark[id] || byId[id] < 0) throw std::runtime_error("loop or undriven wire");
    mark[id] = 1;
    auto g = gates[byId[id]];
    for (int a : g.x) visit(a);
    sorted.push_back(g);
    mark[id] = 2;
  };
  for (auto g : gates) visit(g.out);
  for (auto ff : flops) visit(ff.d);
  for (const auto& p : ports) for (int id : p.bits) visit(id);

  std::vector<uint8_t> v(peak+1), previous(peak+1), next(flops.size());
  std::vector<uint32_t> frame(count), ones(peak+1), toggles(peak+1);
  v[1] = 1;
  for (auto ff : flops) v[ff.qn] = 1;
  int resets = 0, cycles = 0;
  const auto bytes = std::streamsize(sizeof(uint32_t) * frame.size());
  while (frames.read(reinterpret_cast<char*>(frame.data()), bytes)) {
    bool reset = false;
    for (int i = 0; i < count; ++i) {
      const auto& p = ports[i];
      if (p.direction != "input") continue;
      if (p.name == "reset") reset = frame[i];
      for (size_t j = 0; j < p.bits.size(); ++j) v[p.bits[j]] = (frame[i] >> j) & 1;
    }
    for (const auto& g : sorted) {
      auto& x = g.x;
      int row = v[x[0]] | v[x[1]] << 1 | v[x[2]] << 2 | v[x[3]] << 3 | v[x[4]] << 4;
      v[g.out] = (g.table >> row) & 1;
    }
    if (reset) {
      if (cycles) throw std::runtime_error("unexpected reset");
      ++resets;
    } else {
      if (resets != 2) throw std::runtime_error("expected two reset frames");
      for (int i = 0; i < count; ++i) {
        const auto& p = ports[i];
        if (p.direction != "output") continue;
        uint32_t actual = 0;
        for (size_t j = 0; j < p.bits.size(); ++j) actual |= uint32_t(v[p.bits[j]]) << j;
        if (actual != frame[i]) {
          std::cerr << "cycle " << cycles+1 << " " << p.name << " mapped=" << std::hex
                    << actual << " RTL=" << frame[i] << std::endl;
          throw std::runtime_error("port mismatch");
        }
      }
      for (int id = 2; id <= peak; ++id) {
        ones[id] += v[id];
        if (cycles) toggles[id] += previous[id] ^ v[id];
      }
      previous = v;
      ++cycles;
    }
    for (size_t i = 0; i < flops.size(); ++i) next[i] = 1 ^ v[flops[i].d];
    for (size_t i = 0; i < flops.size(); ++i) v[flops[i].qn] = next[i];
  }
  if (!frames.eof() || frames.gcount() || !cycles) throw std::runtime_error("bad port stream");
  std::ofstream output;
  output.exceptions(std::ios::failbit | std::ios::badbit);
  output.open("activity.txt");
  output << cycles << " " << drivers.size() << "\n";
  for (auto& d : drivers)
    output << (d.input ? "input" : "pin") << " " << d.name << " " << toggles[d.id]
           << " " << ones[d.id] << "\n";
  output.close();
  std::cout << "All outputs matched on " << cycles << " cycles, "
            << drivers.size() << " data drivers, " << flops.size() << " flops\n";
} catch (const std::exception& e) {
  std::cerr << e.what() << std::endl;
  return 1;
}
