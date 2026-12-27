// Use the upstream GAPBS serial driver kernel and verifier without editing
// its sources. Each invocation creates one fixed CSR and visits source zero.
#define main gapbs_command_line
#include "bfs.cc"
#undef main
#include "graph.inc"
#ifdef GUEST
#include "answer.inc"
#endif
int main() {
  auto edges = new NodeID[countE];
  auto list = new NodeID*[countV+1];
  for (int i=0; i<countE; i++) edges[i]=neighbors[i];
  for (int i=0; i<=countV; i++) list[i]=edges+offsets[i];
  Graph g(countV,list,edges);
#ifdef GUEST
  __asm__ volatile(".globl bfs_begin\nbfs_begin:" ::: "memory");
#endif
  auto result=DOBFS(g,0,false);
#ifdef GUEST
  __asm__ volatile(".globl bfs_end\nbfs_end:" ::: "memory");
  for (int i=0; i<countV; i++)
    if (result[i]!=expected[i]) return 1;
#else
  if (!BFSVerifier(g,0,result)) return 1;
  std::cout<<"static const int expected[]={";
  for (int i=0; i<countV; i++) std::cout<<result[i]<<",";
  std::cout<<"};\n";
#endif
  return 0;
}
