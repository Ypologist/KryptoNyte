// One serial invocation of GAPBS upstream, with the same CSR used by BFS.
// The host validates and exports the complete result for the RV64 program.
#define main gapbs_cli
#if defined(PR)
#include "pr.cc"
using Elt = NodeID;
using Input = Graph;
#else
#include "sssp.cc"
using Elt = WNode;
using Input = WGraph;
#endif
#undef main
#include "graph.inc"
#ifdef GUEST
#include "answer.inc"
#endif

int main() {
  Elt *edges = new Elt[countE];
  Elt **rows = new Elt*[countV+1];
  for (int u = 0; u < countV; u++)
    for (unsigned e = offsets[u]; e < offsets[u+1]; e++) {
      unsigned v = neighbors[e];
#if defined(PR)
      edges[e] = v;
#else
      // Same positive integer for both orientations of each edge.
      unsigned a = u < v ? u : v;
      unsigned b = u < v ? v : u;
      edges[e] = WNode(v, 1 + ((a*53u + b*97u) % 31u));
#endif
    }
  for (int i = 0; i <= countV; i++) rows[i] = edges + offsets[i];
  Input graph(countV, rows, edges);
#ifdef GUEST
  asm volatile(".globl roi_begin\nroi_begin:" ::: "memory");
#endif
#if defined(PR)
  auto result = PageRankPullGS(graph, 20, 1e-4, false);
#else
  auto result = DeltaStep(graph, 0, 8, false);
#endif
#ifdef GUEST
  asm volatile(".globl roi_end\nroi_end:" ::: "memory");
#else
#if defined(PR)
  if (!PRVerifier(graph, result, 1e-4)) return 1;
#else
  if (!SSSPVerifier(graph, 0, result)) return 1;
#endif
  FILE *out = fopen("answer.inc", "w");
  if (!out) return 2;
  fputs("static unsigned int expected[]={", out);
#endif
  for (int i = 0; i < countV; i++) {
    unsigned bits;
    static_assert(sizeof(result[i]) == sizeof(bits));
    __builtin_memcpy(&bits, &result[i], sizeof(bits));
#ifdef GUEST
    if (bits != expected[i]) return 1;
#else
    fprintf(out, "%uu,", bits);
#endif
  }
#ifndef GUEST
  fputs("};\n", out);
  return fclose(out) != 0;
#else
  return 0;
#endif
}
