// What this library holds at this moment, for TerminalMemoryTest. Only debug builds have this file. The linker sends
// each call below through here (see CMakeLists.txt), so rexterm.cpp and Ghostty run the same code as in a release.

#include <ghostty/vt.h>
#include <jni.h>
#include <malloc.h>
#include <sys/mman.h>

#include <atomic>
#include <chrono>
#include <cstdarg>
#include <cstdlib>
#include <iterator>

namespace {

using Count = std::atomic<int64_t>;

// Once a stream has stopped, only an image is a single block this large. Its buffers can be until then.
constexpr size_t kLarge = 1u << 20;

Count terminals, decoders, screens, searches, blocks, bytes, largeBlocks, largeBytes, mapped, purgeCount, purgeNs;
std::atomic<bool> purges{true};

void* took(void* p) {
  if (!p) return p;
  const auto n = int64_t(malloc_usable_size(p));
  blocks++, bytes += n;
  if (size_t(n) >= kLarge) largeBlocks++, largeBytes += n;
  return p;
}

// From its size, because after a realloc the old block can't be asked.
void gave(int64_t n) {
  blocks--, bytes -= n;
  if (size_t(n) >= kLarge) largeBlocks--, largeBytes -= n;
}

template <typename H>
GhosttyResult made(Count& c, GhosttyResult r, H* out) {
  if (r == GHOSTTY_SUCCESS && out && *out) c++;
  return r;
}

}  // namespace

#define WRAP(ret, name, params) \
  ret __real_##name params;     \
  ret __wrap_##name params

extern "C" {

WRAP(void*, malloc, (size_t n)) { return took(__real_malloc(n)); }
WRAP(void*, calloc, (size_t k, size_t n)) { return took(__real_calloc(k, n)); }
WRAP(int, posix_memalign, (void** out, size_t align, size_t n)) {
  const int r = __real_posix_memalign(out, align, n);
  if (r == 0) took(*out);
  return r;
}
WRAP(void*, aligned_alloc, (size_t align, size_t n)) { return took(__real_aligned_alloc(align, n)); }
WRAP(void*, realloc, (void* p, size_t n)) {
  const auto old = int64_t(p ? malloc_usable_size(p) : 0);
  void* q = __real_realloc(p, n);
  if (p && (q || n == 0)) gave(old);
  return took(q);
}
WRAP(void, free, (void* p)) {
  if (p) gave(int64_t(malloc_usable_size(p)));
  __real_free(p);
}

// Ghostty maps the pages of a screen itself, so malloc doesn't know about them.
WRAP(void*, mmap64, (void* at, size_t n, int prot, int flags, int fd, off64_t off)) {
  void* p = __real_mmap64(at, n, prot, flags, fd, off);
  if (p != MAP_FAILED) mapped += int64_t(n);
  return p;
}
WRAP(int, munmap, (void* p, size_t n)) {
  const int r = __real_munmap(p, n);
  if (r == 0) mapped -= int64_t(n);
  return r;
}
void* __real_mremap(void* p, size_t old, size_t n, int flags, ...);
void* __wrap_mremap(void* p, size_t old, size_t n, int flags, ...) {
  va_list v;
  va_start(v, flags);
  void* q = (flags & MREMAP_FIXED) ? __real_mremap(p, old, n, flags, va_arg(v, void*)) : __real_mremap(p, old, n, flags);
  va_end(v);
  if (q != MAP_FAILED) mapped += int64_t(n) - int64_t(old);
  return q;
}

// A terminal counts from the moment that the app owns it. Until READY it's part of its decoder.
WRAP(GhosttyResult, ghostty_terminal_new, (const GhosttyAllocator* a, GhosttyTerminal* out, uint16_t cols, uint16_t rows)) {
  return made(terminals, __real_ghostty_terminal_new(a, out, cols, rows), out);
}
WRAP(GhosttyResult, ghostty_snapshot_decoder_ready, (GhosttySnapshotDecoder d, GhosttyTerminal* out)) {
  return made(terminals, __real_ghostty_snapshot_decoder_ready(d, out), out);
}
WRAP(GhosttyResult, ghostty_snapshot_decoder_decode, (GhosttySnapshotDecoder d, GhosttyTerminal* out)) {
  return made(terminals, __real_ghostty_snapshot_decoder_decode(d, out), out);
}
WRAP(void, ghostty_terminal_free, (GhosttyTerminal t)) { terminals -= t != nullptr; __real_ghostty_terminal_free(t); }

WRAP(GhosttyResult, ghostty_snapshot_decoder_new, (const GhosttyAllocator* a, GhosttySnapshotDecoder* out, GhosttyReader r)) {
  return made(decoders, __real_ghostty_snapshot_decoder_new(a, out, r), out);
}
WRAP(GhosttyResult, ghostty_snapshot_decoder_new_buf, (const GhosttyAllocator* a, GhosttySnapshotDecoder* out, const uint8_t* p, size_t n)) {
  return made(decoders, __real_ghostty_snapshot_decoder_new_buf(a, out, p, n), out);
}
WRAP(void, ghostty_snapshot_decoder_free, (GhosttySnapshotDecoder d)) { decoders -= d != nullptr; __real_ghostty_snapshot_decoder_free(d); }

// Every Term has one of these for as long as it lives, with a terminal in it or not.
WRAP(GhosttyResult, ghostty_render_state_new, (const GhosttyAllocator* a, GhosttyRenderState* out)) {
  return made(screens, __real_ghostty_render_state_new(a, out), out);
}
WRAP(void, ghostty_render_state_free, (GhosttyRenderState s)) { screens -= s != nullptr; __real_ghostty_render_state_free(s); }

WRAP(GhosttyResult, ghostty_search_new, (const GhosttyAllocator* a, GhosttySearch* out, GhosttyTerminal t)) {
  return made(searches, __real_ghostty_search_new(a, out, t), out);
}
WRAP(void, ghostty_search_free, (GhosttySearch s)) { searches -= s != nullptr; __real_ghostty_search_free(s); }

WRAP(int, mallopt, (int what, int value)) {
  if (what != M_PURGE) return __real_mallopt(what, value);
  if (!purges) return 1;
  const auto at = std::chrono::steady_clock::now();
  const int r = __real_mallopt(what, value);
  purgeCount++, purgeNs += (std::chrono::steady_clock::now() - at).count();
  return r;
}

// Their Kotlin side is in the tests: NativeCounts.kt.
JNIEXPORT jlongArray JNICALL Java_dev_rexile_NativeCounts_read(JNIEnv* env, jobject) {
  const jlong v[] = {screens, terminals, decoders, searches, blocks, bytes, largeBlocks, largeBytes, mapped, purgeCount, purgeNs / 1000};
  jlongArray a = env->NewLongArray(std::size(v));
  if (a) env->SetLongArrayRegion(a, 0, std::size(v), v);
  return a;
}

// Whether closing terminals asks malloc for their memory back, as it always does in a release.
JNIEXPORT void JNICALL Java_dev_rexile_NativeCounts_purges(JNIEnv*, jobject, jboolean on) { purges = on; }

JNIEXPORT jint JNICALL Java_dev_rexile_NativeCounts_mallopt(JNIEnv*, jobject, jint what, jint value) { return __real_mallopt(what, value); }

}  // extern "C"
