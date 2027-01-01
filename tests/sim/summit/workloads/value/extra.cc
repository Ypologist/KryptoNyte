// DeltaStep also uses std::vector. Share the checked, single-job arena.
// Only the unreachable exception paths are replaced by failure exits.
#include <cstddef>
extern "C" [[noreturn]] void _exit(int);
void *operator new(std::size_t n) { return ::operator new[](n); }
void operator delete(void*) noexcept {}
void operator delete(void*, std::size_t) noexcept {}
namespace std {
[[noreturn]] void __throw_length_error(const char*) { _exit(1); }
[[noreturn]] void __throw_bad_array_new_length() { _exit(1); }
[[noreturn]] void __throw_bad_alloc() { _exit(1); }
}
extern "C" void *memmove(void *to, const void *from, std::size_t n) {
  auto p = static_cast<unsigned char*>(to);
  auto q = static_cast<const unsigned char*>(from);
  if (p > q) while (n) { --n; p[n] = q[n]; }
  else for (std::size_t i = 0; i < n; i++) p[i] = q[i];
  return to;
}
