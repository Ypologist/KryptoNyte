// A single, short, freestanding serial job. No filesystem, host console,
// exception unwinding or concurrent allocation. The graph is checked in main.
#include <chrono>
#include <cstddef>
#include <cstdint>
extern "C" [[noreturn]] void _exit(int);
static uintptr_t bump=0x81000000;
void *operator new[](size_t n) {
  if (n>0x1000000 || bump+n>0x82000000) _exit(2);
  auto p=bump; bump+=(n+15)&~size_t(15); return (void*)p;
}
void operator delete[](void*) noexcept {}
void operator delete[](void*,size_t) noexcept {}
extern "C" void *memset(void *p,int c,size_t n) {
  for (size_t i=0;i<n;i++) ((unsigned char*)p)[i]=c;
  return p;
}
extern "C" void *memcpy(void *p,const void *q,size_t n) {
  for (size_t i=0;i<n;i++) ((unsigned char*)p)[i]=((const unsigned char*)q)[i];
  return p;
}
// GAPBS logging is disabled. Wall time is never used for control or scoring.
std::chrono::system_clock::time_point std::chrono::system_clock::now() noexcept {
  return time_point{};
}
