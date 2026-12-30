// JNI bridge between libghostty-vt and the Android renderer.
//
// One Term follows one Rex terminal stream: a Ghostty snapshot, then live VT
// output with Rex's own APC messages mixed in. A dedicated Kotlin thread calls
// pump(), which blocks for bytes and applies them. The UI thread calls update()
// to copy the visible cells into a direct buffer.

#include <android/bitmap.h>
#include <ghostty/vt.h>
#include <jni.h>
#include <malloc.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

namespace {

// Bits that pump() returns. Keep in step with NativeTerminal.kt.
constexpr jint kEvClosed = -1;
constexpr jint kEvFailed = -2;
constexpr jint kEvOutput = 1;
constexpr jint kEvReady = 2;
constexpr jint kEvResized = 4;
constexpr jint kEvExited = 8;
constexpr jint kEvBell = 16;

// Cell flags. The low byte matches GhosttyStyleFlags.
// Bits 8 to 10 hold the underline style.
constexpr uint32_t kWide = 1u << 12;
constexpr uint32_t kSpacer = 1u << 13;
constexpr uint32_t kSelected = 1u << 14;
constexpr uint32_t kLink = 1u << 15;
constexpr uint32_t kGrapheme = 1u << 16;

// Programs mark the cells of an image with this character. It isn't text.
constexpr uint32_t kImagePlaceholder = 0x10EEEE;

// How much image data each screen may hold. Older images go first.
constexpr uint64_t kImageLimit = 48u << 20;

// What nPlacements() writes for each image on screen. Keep in step with NativeTerminal.kt.
constexpr int kPlacementLongs = 14;

constexpr int kCellInts = 4;
constexpr int kMetaInts = 24;

// A row's fingerprint, so that the UI can reuse a drawing wherever the row
// moves to. Zero means the row has nothing to draw.
constexpr uint64_t kHashSeed = 0x9E3779B97F4A7C15ull;
uint64_t mixHash(uint64_t h, uint64_t v) {
  h ^= v;
  h *= 0xFF51AFD7ED558CCDull;
  return h ^ (h >> 32);
}

uint32_t argb(GhosttyColorRgb c) {
  return 0xFF000000u | (uint32_t(c.r) << 16) | (uint32_t(c.g) << 8) | c.b;
}
GhosttyColorRgb rgb(jint v) {
  return {uint8_t(v >> 16), uint8_t(v >> 8), uint8_t(v)};
}

GhosttyColorRgb mix(GhosttyColorRgb a, GhosttyColorRgb b, double t) {
  auto f = [t](uint8_t x, uint8_t y) { return uint8_t(x + (y - x) * t + 0.5); };
  return {f(a.r, b.r), f(a.g, b.g), f(a.b, b.b)};
}

// Moves fg toward black or white until it reads against bg, as far as that can be done.
GhosttyColorRgb ensureContrast(GhosttyColorRgb fg, GhosttyColorRgb bg, double min) {
  if (ghostty_color_contrast(&fg, &bg) >= min) return fg;
  const GhosttyColorRgb white{255, 255, 255}, black{0, 0, 0};
  // Light text on a color in the middle stays light, unless even white can't be read there.
  const bool lighter = ghostty_color_luminance(&fg) >= ghostty_color_luminance(&bg);
  const double onWhite = ghostty_color_contrast(&white, &bg), onBlack = ghostty_color_contrast(&black, &bg);
  const double same = lighter ? onWhite : onBlack, other = lighter ? onBlack : onWhite;
  const GhosttyColorRgb target = (same >= std::min(min, 3.0) || same >= other) == lighter ? white : black;
  if (ghostty_color_contrast(&target, &bg) <= min) return target;
  // No further than it takes, so that the color stays close to the theme's.
  double lo = 0, hi = 1;
  for (int i = 0; i < 6; i++) {
    const double t = (lo + hi) / 2;
    const GhosttyColorRgb c = mix(fg, target, t);
    (ghostty_color_contrast(&c, &bg) >= min ? hi : lo) = t;
  }
  return mix(fg, target, hi);
}

// Shapes that programs draw with, whose colors have to meet those of the cells beside them.
bool isShape(uint32_t cp) {
  return (cp >= 0x2500 && cp <= 0x259F) || (cp >= 0xE0B0 && cp <= 0xE0D7) || (cp >= 0x1FB00 && cp <= 0x1FBFF);
}

bool jsonInt(const std::string& s, const char* key, long* out) {
  std::string k = std::string("\"") + key + "\":";
  size_t i = s.find(k);
  if (i == std::string::npos) return false;
  char* end = nullptr;
  long v = std::strtol(s.c_str() + i + k.size(), &end, 10);
  if (end == s.c_str() + i + k.size()) return false;
  *out = v;
  return true;
}

uint64_t nowMs() {
  using namespace std::chrono;
  return uint64_t(duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count());
}

struct Theme {
  bool set = false;
  GhosttyColorRgb fg{}, bg{}, cursor{};
  GhosttyColorRgb palette[256]{};
};

struct Term {
  std::mutex mu;  // guards the terminal and the render state
  std::condition_variable uiFirst;
  std::atomic<int> uiWaits{0};  // callers from the app that want mu
  GhosttyTerminal term = nullptr;
  GhosttyRenderState rs = nullptr;
  GhosttyRenderStateRowIterator rows = nullptr;
  GhosttyRenderStateRowCells cells = nullptr;
  GhosttyRenderStateImageIterator images = nullptr;
  uint64_t placementsSeen = 0, storageSeen = 0;
  jint imageChanges = 0;  // goes up whenever the images on screen change
  uint32_t cellW = 0, cellH = 0;  // of the device that sized the terminal
  bool restoring = false;  // the decoder owns the terminal between READY and FINISH
  bool forceFull = true;
  bool bell = false;
  Theme theme;
  bool boldBright = false;
  bool forcePalette = false;
  double minContrast = 1.0;
  std::vector<std::string> graphemes;
  GhosttySearch search = nullptr;
  // Indexed like the frame, including both overscan rows. 0 = plain, 1 = match, 2 = chosen.
  std::vector<uint8_t> hits;
  bool indexed = false;  // covers the whole screen, not just the current viewport
  size_t hitOffset = 0;
  struct Highlight { GhosttyColorRgb fg, bg; } highlight[3]{};

  // Bytes from the network, handed from the socket thread to pump().
  std::mutex qmu;
  std::condition_variable qcv;
  std::string queue;
  size_t head = 0;
  uint64_t received = 0;
  bool closed = false;

  // Only pump() touches these.
  GhosttySnapshotDecoder decoder = nullptr;
  int phase = 0;  // 0 snapshot, 1 history, 2 live
  std::string served;
  size_t servedTotal = 0;
  size_t unread = 0;  // at the end of served, not yet with the decoder
  std::string pending;
  std::string prefix;

  ~Term() {
    if (search) ghostty_search_free(search);
    if (decoder) ghostty_snapshot_decoder_free(decoder);
    if (images) ghostty_render_state_image_iterator_free(images);
    if (cells) ghostty_render_state_row_cells_free(cells);
    if (rows) ghostty_render_state_row_iterator_free(rows);
    if (rs) ghostty_render_state_free(rs);
    if (term) ghostty_terminal_free(term);
  }

  bool initRender() {
    if (ghostty_render_state_new(nullptr, &rs) != GHOSTTY_SUCCESS) return false;
    GhosttyRenderStateOverscan over{1, 1};
    ghostty_render_state_set(rs, GHOSTTY_RENDER_STATE_OPT_OVERSCAN, &over);
    return ghostty_render_state_row_iterator_new(nullptr, &rows) == GHOSTTY_SUCCESS &&
           ghostty_render_state_row_cells_new(nullptr, &cells) == GHOSTTY_SUCCESS &&
           ghostty_render_state_image_iterator_new(nullptr, &images) == GHOSTTY_SUCCESS;
  }

  void applyTheme() {
    if (!term || !theme.set) return;
    indexed = false;
    ghostty_terminal_set(term, GHOSTTY_TERMINAL_OPT_COLOR_FOREGROUND, &theme.fg);
    ghostty_terminal_set(term, GHOSTTY_TERMINAL_OPT_COLOR_BACKGROUND, &theme.bg);
    ghostty_terminal_set(term, GHOSTTY_TERMINAL_OPT_COLOR_CURSOR, &theme.cursor);
    ghostty_terminal_set(term, GHOSTTY_TERMINAL_OPT_COLOR_PALETTE, theme.palette);
    forceFull = true;
  }

  void adopt(GhosttyTerminal t) {
    term = t;
    ghostty_terminal_set(term, GHOSTTY_TERMINAL_OPT_USERDATA, this);
    GhosttyTerminalBellFn onBell = [](GhosttyTerminal, void* ud) { static_cast<Term*>(ud)->bell = true; };
    ghostty_terminal_set(term, GHOSTTY_TERMINAL_OPT_BELL, reinterpret_cast<const void*>(onBell));
    ghostty_terminal_set(term, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_STORAGE_LIMIT, &kImageLimit);
    applyTheme();
  }

  // Blocks until there are bytes. Returns false once the stream is closed.
  bool take(std::string* out, size_t cap) {
    std::unique_lock<std::mutex> l(qmu);
    qcv.wait(l, [this] { return closed || head < queue.size(); });
    const size_t available = queue.size() - head;
    if (!available) return false;
    received += std::min(cap, available);
    if (head == 0 && available <= cap) {
      out->swap(queue);
      queue.clear();
    } else {
      const size_t count = std::min(cap, available);
      out->assign(queue, head, count);
      head += count;
      if (head == queue.size()) {
        queue.clear();
        head = 0;
      }
    }
    qcv.notify_one();
    return true;
  }

  static bool readSnapshot(void* ud, uint8_t* buf, size_t cap, size_t* n) {
    auto* self = static_cast<Term*>(ud);
    // The decoder skips an image that doesn't fit a byte at a time. Only a refill may touch the queue and its lock,
    // or tens of megabytes of old images freeze the screen for minutes.
    if (!self->unread) {
      // Reuse the live scratch buffer during restore.
      auto& chunk = self->pending;
      if (!self->take(&chunk, 64u << 10)) return false;
      // Keep a tail only, to recover bytes the decoder read past FINISH.
      if (self->served.size() > (2u << 20)) self->served.erase(0, self->served.size() - (1u << 20));
      self->served += chunk;
      self->servedTotal += chunk.size();
      self->unread = chunk.size();
    }
    *n = std::min(cap, self->unread);
    memcpy(buf, self->served.data() + self->served.size() - self->unread, *n);
    self->unread -= *n;
    return true;
  }

  // Only the bytes ahead of the decoder can belong to live output. A long history usually
  // consumes a page at a time. Don't retain megabytes from every concurrent restore.
  void discardConsumed() {
    if (served.size() < (64u << 10)) return;
    size_t offset = 0;
    if (ghostty_snapshot_decoder_get(decoder, GHOSTTY_SNAPSHOT_DECODER_DATA_SOURCE_OFFSET, &offset) != GHOSTTY_SUCCESS) return;
    const size_t start = servedTotal - served.size();
    if (offset > start && offset <= servedTotal) served.erase(0, offset - start);
  }

  jint pump() {
    if (phase == 0) return decodeReady();
    if (phase == 1) return decodeHistory();
    return live();
  }

  jint decodeReady() {
    GhosttyReader reader{&Term::readSnapshot, this};
    if (ghostty_snapshot_decoder_new(nullptr, &decoder, reader) != GHOSTTY_SUCCESS) return kEvFailed;
    bool compress = true;
    ghostty_snapshot_decoder_set(decoder, GHOSTTY_SNAPSHOT_DECODER_OPT_COMPRESS_HISTORY, &compress);
    ghostty_snapshot_decoder_set(decoder, GHOSTTY_SNAPSHOT_DECODER_OPT_KITTY_IMAGE_STORAGE_LIMIT, &kImageLimit);
    GhosttyTerminal t = nullptr;
    if (ghostty_snapshot_decoder_ready(decoder, &t) != GHOSTTY_SUCCESS) return isClosed() ? kEvClosed : kEvFailed;
    discardConsumed();
    std::lock_guard<std::mutex> l(mu);
    adopt(t);
    // Capture one frame now. The UI draws it while history arrives, without
    // touching the terminal that the decoder is still writing to.
    ghostty_render_state_update(rs, term);
    restoring = true;
    phase = 1;
    return kEvReady | kEvResized | kEvOutput;
  }

  jint decodeHistory() {
    GhosttyResult r;
    while ((r = ghostty_snapshot_decoder_next(decoder)) == GHOSTTY_SUCCESS) {
      discardConsumed();
    }
    if (r != GHOSTTY_NO_VALUE) return isClosed() ? kEvClosed : kEvFailed;
    size_t offset = servedTotal;
    ghostty_snapshot_decoder_get(decoder, GHOSTTY_SNAPSHOT_DECODER_DATA_SOURCE_OFFSET, &offset);
    size_t extra = servedTotal > offset ? servedTotal - offset : 0;
    if (extra > served.size()) return kEvFailed;
    pending.assign(served, served.size() - extra, extra);
    served = std::string();
    std::unique_lock<std::mutex> l(mu);
    ghostty_snapshot_decoder_free(decoder);
    decoder = nullptr;
    restoring = false;
    forceFull = true;
    phase = 2;
    return drain(&l);
  }

  jint live() {
    // Ping-pong the two allocations on ordinary output. Only a split APC needs an append.
    if (pending.empty()) {
      if (!take(&pending, 256 << 10)) return kEvClosed;
    } else {
      std::string chunk;
      if (!take(&chunk, 256 << 10)) return kEvClosed;
      pending += chunk;
    }
    std::unique_lock<std::mutex> l(mu);
    return drain(&l);
  }

  bool isClosed() {
    std::lock_guard<std::mutex> l(qmu);
    return closed;
  }

  void write(const char* p, size_t n) {
    indexed = false;
    if (n) ghostty_terminal_vt_write(term, reinterpret_cast<const uint8_t*>(p), n);
  }

  // Writes a piece at a time and lets the screen in between, so that a flood of output never holds up a frame.
  void write(const char* p, size_t n, std::unique_lock<std::mutex>* l) {
    constexpr size_t kSlice = 8 << 10;
    while (n) {
      const size_t k = std::min(n, kSlice);
      write(p, k);
      p += k;
      n -= k;
      if (n && uiWaits.load(std::memory_order_relaxed) > 0) {
        // Release the lock and sleep until queued UI callers have had a turn.
        uiFirst.wait(*l, [this] { return uiWaits.load(std::memory_order_relaxed) == 0; });
      }
    }
  }

  // Feeds pending bytes to the terminal, lifting out Rex's own messages.
  jint drain(std::unique_lock<std::mutex>* l) {
    jint ev = kEvOutput;
    size_t pos = 0;
    while (pos < pending.size()) {
      size_t at = pending.find(prefix, pos);
      if (at == std::string::npos) {
        // Hold back a tail that could be the start of a message.
        size_t keep = std::min(prefix.size() - 1, pending.size() - pos);
        while (keep && pending.compare(pending.size() - keep, keep, prefix, 0, keep) != 0) keep--;
        write(pending.data() + pos, pending.size() - pos - keep, l);
        pos = pending.size() - keep;
        break;
      }
      write(pending.data() + pos, at - pos, l);
      size_t body = at + prefix.size();
      size_t end = pending.find("\x1b\\", body);
      if (end == std::string::npos) {
        // This is a Rex control record with our nonce, never terminal text or a Kitty image.
        // An unterminated record would otherwise consume all future output and grow forever.
        if (pending.size() - body > (1u << 20)) return kEvFailed;
        pos = at;
        break;
      }
      ev |= message(pending.substr(body, end - body));
      pos = end + 2;
    }
    pending.erase(0, pos);
    if (bell) {
      bell = false;
      ev |= kEvBell;
    }
    return ev;
  }

  jint message(const std::string& json) {
    if (json.find("\"type\":\"resize\"") != std::string::npos) {
      long cols = 0, rowsN = 0, cw = 0, ch = 0;
      if (!jsonInt(json, "cols", &cols) || !jsonInt(json, "rows", &rowsN)) return 0;
      jsonInt(json, "cell_width_px", &cw);
      jsonInt(json, "cell_height_px", &ch);
      if (cols < 1 || rowsN < 1 || cols > 65535 || rowsN > 65535) return 0;
      cellW = uint32_t(std::max(cw, 1L));
      cellH = uint32_t(std::max(ch, 1L));
      indexed = false;
      ghostty_terminal_resize(term, uint16_t(cols), uint16_t(rowsN), cellW, cellH);
      forceFull = true;
      return kEvResized;
    }
    if (json.find("\"type\":\"child_exited\"") != std::string::npos) return kEvExited;
    return 0;  // The app draws with its own theme, so it skips "theme".
  }

  GhosttyColorRgb nearestAnsi(const GhosttyColorRgb* palette, GhosttyColorRgb c) {
    int best = 0;
    long bestD = 1L << 30;
    for (int i = 0; i < 16; i++) {
      long dr = palette[i].r - c.r, dg = palette[i].g - c.g, db = palette[i].b - c.b;
      long d = 2 * dr * dr + 4 * dg * dg + 3 * db * db;
      if (d < bestD) bestD = d, best = i;
    }
    return palette[best];
  }

  // Paint each match once instead of scanning all the matches at every cell.
  void locateHits(uint16_t cols, uint16_t rowCount, const GhosttyRenderStateColors& colors) {
    GhosttyTerminalScrollbar bar{};
    ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar);
    const bool fits = cols && bar.total >= rowCount && bar.offset <= bar.total - rowCount &&
                      bar.total <= std::min<uint64_t>(8u * rowCount, (1u << 20) / cols);
    if (indexed && fits && hits.size() == (bar.total + 2) * cols) {
      hitOffset = bar.offset * cols;
      return;
    }
    indexed = false;
    hitOffset = 0;
    hits.clear();
    ghostty_search_feed(search);
    // Completed searches can scroll without another feed. Bound both the index
    // and the temporary selection buffer. Longer histories use viewport pages.
    GhosttySearchStatus status{};
    size_t total = 0;
    const bool whole = fits &&
        ghostty_search_get(search, GHOSTTY_SEARCH_DATA_STATUS, &status) == GHOSTTY_SUCCESS &&
        status == GHOSTTY_SEARCH_STATUS_COMPLETE &&
        ghostty_search_get(search, GHOSTTY_SEARCH_DATA_TOTAL_MATCHES, &total) == GHOSTTY_SUCCESS && total <= 32768;
    const auto source = whole ? GHOSTTY_SEARCH_DATA_MATCHES : GHOSTTY_SEARCH_DATA_VIEWPORT_MATCHES;
    GhosttySelectionBuffer q{};
    ghostty_search_get(search, source, &q);
    if (q.len == 0) return;
    std::vector<GhosttySelection> found(q.len);
    q.ptr = found.data();
    q.cap = found.size();
    if (ghostty_search_get(search, source, &q) != GHOSTTY_SUCCESS) return;

    const auto yellow = colors.palette[3];
    const auto bg = mix(colors.background, yellow, 0.34);
    highlight[1] = {ensureContrast(colors.foreground, bg, 3.0), bg};
    highlight[2] = {ensureContrast(colors.background, yellow, 3.0), yellow};
    indexed = whole;
    hitOffset = whole ? bar.offset * cols : 0;
    hits.resize(size_t(cols) * ((whole ? bar.total : rowCount) + 2));
    const int64_t top = whole ? 0 : int64_t(bar.offset);
    auto position = [&](const GhosttyGridRef& ref, int64_t& index) {
      GhosttyPointCoordinate p{};
      if (ghostty_terminal_point_from_grid_ref(term, &ref, GHOSTTY_POINT_TAG_SCREEN, &p) != GHOSTTY_SUCCESS) return false;
      index = (int64_t(p.y) - top + 1) * cols + p.x;
      return true;
    };
    GhosttySelection sel{};
    int64_t chosen = 0;
    const bool selected = ghostty_search_get(search, GHOSTTY_SEARCH_DATA_SELECTED_MATCH, &sel) == GHOSTTY_SUCCESS &&
                          position(sel.start, chosen);
    for (size_t i = 0; i < q.len; i++) {
      int64_t start, end;
      if (!position(found[i].start, start) || !position(found[i].end, end)) continue;
      // Page boundaries can put either end outside the viewport. First match wins on overlap.
      const uint8_t mark = selected && start == chosen ? 2 : 1;
      end = std::min(end, int64_t(hits.size()) - 1);
      for (int64_t j = std::max<int64_t>(start, 0); j <= end; j++)
        if (!hits[j]) hits[j] = mark;
    }
  }

  // Copies dirty rows into buf and describes the frame in meta. Returns the
  // number of ints that buf needs when it's too small, else 0.
  jint update(int32_t* buf, jlong bufInts, uint8_t* dirtyRows, jlong dirtyCap, uint64_t* hashes, jint* meta) {
    if (!term) return -1;
    if (search && !restoring) forceFull = true;
    jint nextFrame = 0;
    if (!restoring) {
      if (GhosttyKittyGraphics g = storage()) {
        // Frames move on before the render state looks at them.
        const uint64_t now = nowMs();
        uint64_t next = 0;
        if (ghostty_kitty_graphics_animation_tick(g, now, &next) == GHOSTTY_SUCCESS)
          nextFrame = jint(std::clamp<int64_t>(int64_t(next) - int64_t(now), 16, 60000));
      }
      ghostty_render_state_update(rs, term);
      uint64_t placed = 0, stored = 0;
      ghostty_render_state_get(rs, GHOSTTY_RENDER_STATE_DATA_IMAGE_PLACEMENTS_GENERATION, &placed);
      if (GhosttyKittyGraphics g = storage()) ghostty_kitty_graphics_get(g, GHOSTTY_KITTY_GRAPHICS_DATA_GENERATION, &stored);
      if (placed != placementsSeen || stored != storageSeen || nextFrame) imageChanges++;
      placementsSeen = placed;
      storageSeen = stored;
    }
    uint16_t cols = 0, rowCount = 0;
    ghostty_render_state_get(rs, GHOSTTY_RENDER_STATE_DATA_COLS, &cols);
    ghostty_render_state_get(rs, GHOSTTY_RENDER_STATE_DATA_ROWS, &rowCount);
    // Direct byte buffers have signed 32-bit capacities.
    const int64_t required = int64_t(cols) * (rowCount + 2) * kCellInts;
    if (required > INT32_MAX / int64_t(sizeof(int32_t))) return -1;
    const jint need = jint(required);
    if (need > bufInts || rowCount + 2 > dirtyCap) {
      forceFull = true;
      meta[1] = rowCount;
      return need;
    }
    GhosttyRenderStateDirty dirty = GHOSTTY_RENDER_STATE_DIRTY_FULL;
    ghostty_render_state_get(rs, GHOSTTY_RENDER_STATE_DATA_DIRTY, &dirty);
    if (forceFull) dirty = GHOSTTY_RENDER_STATE_DIRTY_FULL;
    forceFull = false;

    GhosttyRenderStateColors colors = GHOSTTY_INIT_SIZED(GhosttyRenderStateColors);
    ghostty_render_state_get(rs, GHOSTTY_RENDER_STATE_DATA_COLORS, &colors);
    if (search && !restoring) locateHits(cols, rowCount, colors);
    memset(dirtyRows, 0, rowCount + 2);
    if (dirty != GHOSTTY_RENDER_STATE_DIRTY_FALSE) {
      if (dirty == GHOSTTY_RENDER_STATE_DIRTY_FULL) graphemes.clear();
      if (graphemes.size() > 20000) {
        graphemes.clear();
        dirty = GHOSTTY_RENDER_STATE_DIRTY_FULL;
      }
      ghostty_render_state_get(rs, GHOSTTY_RENDER_STATE_DATA_ROW_ITERATOR, &rows);
      while (ghostty_render_state_row_iterator_next(rows)) {
        bool rowDirty = false;
        ghostty_render_state_row_get(rows, GHOSTTY_RENDER_STATE_ROW_DATA_DIRTY, &rowDirty);
        if (!rowDirty && dirty != GHOSTTY_RENDER_STATE_DIRTY_FULL) continue;
        int32_t y = 0;
        ghostty_render_state_row_get(rows, GHOSTTY_RENDER_STATE_ROW_DATA_VIEWPORT_Y, &y);
        if (y < -1 || y > rowCount) continue;
        const size_t offset = size_t(y + 1) * cols;
        auto* out = buf + offset * kCellInts;
        hashes[y + 1] = hits.empty() ? copyRow<false>(out, cols, colors, nullptr)
                                    : copyRow<true>(out, cols, colors, hits.data() + hitOffset + offset);
        dirtyRows[y + 1] = 1;
      }
      ghostty_render_state_clean(rs);
    }

    GhosttyRenderStateCursor cur = GHOSTTY_INIT_SIZED(GhosttyRenderStateCursor);
    ghostty_render_state_get(rs, GHOSTTY_RENDER_STATE_DATA_CURSOR, &cur);
    GhosttyRenderStateOverscan over{0, 0};
    ghostty_render_state_get(rs, GHOSTTY_RENDER_STATE_DATA_OVERSCAN, &over);
    meta[0] = cols;
    meta[1] = rowCount;
    meta[2] = dirty;
    meta[3] = over.above;
    meta[4] = over.below;
    meta[5] = cur.viewport_has_value ? cur.viewport_x - (cur.wide_tail ? 1 : 0) : -1;
    meta[6] = cur.viewport_has_value ? cur.viewport_y : -1;
    meta[7] = cur.visual_style;
    meta[8] = cur.visible;
    meta[9] = cur.blinking;
    meta[10] = jint(argb(colors.cursor_has_value ? colors.cursor : colors.foreground));
    meta[11] = jint(argb(colors.background));
    meta[12] = jint(argb(colors.foreground));
    if (!restoring) {
      GhosttyTerminalScrollbar bar{};
      ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar);
      meta[13] = jint(bar.total);
      meta[14] = jint(bar.offset);
      meta[15] = jint(bar.len);
      GhosttyTerminalScreen screen = GHOSTTY_TERMINAL_SCREEN_PRIMARY;
      ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &screen);
      meta[16] = screen == GHOSTTY_TERMINAL_SCREEN_ALTERNATE;
      bool mouse = false;
      ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_MOUSE_TRACKING, &mouse);
      meta[17] = mouse;
      GhosttyTerminalModeConfig mode{GHOSTTY_MODE_MOUSE_ALTERNATE_SCROLL, false};
      ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_MODE, &mode);
      meta[18] = mode.value;
      GhosttySelection sel{};
      meta[19] = ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_SELECTION, &sel) == GHOSTTY_SUCCESS;
    }
    meta[20] = restoring;
    meta[21] = cur.password_input;
    meta[22] = imageChanges;
    meta[23] = nextFrame;
    return 0;
  }

  // What a cell looks like before the selection and search matches are laid over it. Neighbours are mostly alike,
  // so this is worked out once for each run of equal cells, and its colors once for each run of one style.
  struct Look {
    GhosttyColorRgb fg{}, bg{}, shape{};  // shape is fg before its contrast was improved
    bool hasBg = false;
    uint32_t flags = 0;
  };

  Look styled(const GhosttyRenderStateColors& colors) {
    Look k;
    GhosttyStyle style{};
    ghostty_render_state_row_cells_get(cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_STYLE, &style);
    k.fg = colors.foreground;
    k.hasBg = ghostty_render_state_row_cells_get(cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_BG_COLOR, &k.bg) == GHOSTTY_SUCCESS;
    if (!k.hasBg) k.bg = colors.background;
    if (ghostty_render_state_row_cells_get(cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_FG_COLOR, &k.fg) != GHOSTTY_SUCCESS)
      k.fg = colors.foreground;
    else if (forcePalette && (style.fg_color.tag == GHOSTTY_STYLE_COLOR_RGB ||
                              (style.fg_color.tag == GHOSTTY_STYLE_COLOR_PALETTE && style.fg_color.value.palette > 15)))
      k.fg = nearestAnsi(colors.palette, k.fg);
    if (boldBright && (style.flags & GHOSTTY_STYLE_FLAG_BOLD) && style.fg_color.tag == GHOSTTY_STYLE_COLOR_PALETTE &&
        style.fg_color.value.palette < 8)
      k.fg = colors.palette[style.fg_color.value.palette + 8];
    if (style.flags & GHOSTTY_STYLE_FLAG_INVERSE) {
      std::swap(k.fg, k.bg);
      k.hasBg = true;
    }
    k.shape = k.fg;
    if (minContrast > 1.0) k.fg = ensureContrast(k.fg, k.bg, minContrast);
    if (style.flags & GHOSTTY_STYLE_FLAG_FAINT) k.fg = mix(k.fg, k.bg, 0.5), k.shape = mix(k.shape, k.bg, 0.5);
    k.flags = style.flags & 0x7FFu;
    return k;
  }

  // Packed cells repeat across lines. Only cache fields of the value itself:
  // the same style ID or grapheme can mean something different on another row.
  struct Decoded {
    GhosttyCell raw;
    uint32_t codepoint, flags;
    GhosttyStyleId style;
    GhosttyCellContentTag tag;
  } decoded[256]{};

  const Decoded& decode(GhosttyCell raw) {
    auto& d = decoded[(raw * kHashSeed) >> 56];
    if (d.raw == raw) return d;
    d.raw = raw;
    GhosttyCellWide wide = GHOSTTY_CELL_WIDE_NARROW;
    bool link = false;
    ghostty_cell_get(raw, GHOSTTY_CELL_DATA_CONTENT_TAG, &d.tag);
    ghostty_cell_get(raw, GHOSTTY_CELL_DATA_CODEPOINT, &d.codepoint);
    ghostty_cell_get(raw, GHOSTTY_CELL_DATA_STYLE_ID, &d.style);
    ghostty_cell_get(raw, GHOSTTY_CELL_DATA_WIDE, &wide);
    ghostty_cell_get(raw, GHOSTTY_CELL_DATA_HAS_HYPERLINK, &link);
    d.flags = link ? kLink : 0;
    if (wide == GHOSTTY_CELL_WIDE_WIDE) d.flags |= kWide;
    if (wide == GHOSTTY_CELL_WIDE_SPACER_TAIL || wide == GHOSTTY_CELL_WIDE_SPACER_HEAD) d.flags |= kSpacer;
    return d;
  }

  // Keep the normal rendering loop free of search work.
  template <bool finding>
  uint64_t copyRow(int32_t* out, uint16_t cols, const GhosttyRenderStateColors& colors, const uint8_t* marks) {
    uint64_t hash = kHashSeed;
    bool blank = true;
    GhosttyRenderStateRowSelection sel = GHOSTTY_INIT_SIZED(GhosttyRenderStateRowSelection);
    bool hasSel = ghostty_render_state_row_get(rows, GHOSTTY_RENDER_STATE_ROW_DATA_SELECTION, &sel) == GHOSTTY_SUCCESS;
    ghostty_render_state_row_get(rows, GHOSTTY_RENDER_STATE_ROW_DATA_CELLS, &cells);
    GhosttyCellsView view{};
    if (ghostty_render_state_row_get(rows, GHOSTTY_RENDER_STATE_ROW_DATA_CELLS_RAW, &view) != GHOSTTY_SUCCESS) view.len = 0;

    GhosttyCell last = 0;
    bool known = false;  // whether base and cp describe last
    Look base, style;
    GhosttyStyleId styleId = 0;
    bool styleKnown = false;
    uint32_t cp = 0;
    bool cluster = false;

    for (uint16_t x = 0; x < cols; x++, out += kCellInts) {
      if (x >= view.len) {
        out[0] = out[1] = out[2] = out[3] = 0;
        continue;
      }
      const GhosttyCell raw = view.ptr[x];
      if (!known || raw != last) {
        known = true;
        last = raw;
        cp = 0;
        cluster = false;
        if (raw == 0) {
          // Nothing was ever written here.
          base = Look{colors.foreground, colors.background, colors.foreground, false, 0};
          if (minContrast > 1.0) base.fg = ensureContrast(base.fg, base.bg, minContrast);
        } else {
          const auto& d = decode(raw);
          cp = d.codepoint;
          cluster = d.tag == GHOSTTY_CELL_CONTENT_CODEPOINT_GRAPHEME;
          const bool text = cluster || d.tag == GHOSTTY_CELL_CONTENT_CODEPOINT;
          // A cell without text can carry a background color of its own, outside its style.
          if (!text || !styleKnown || d.style != styleId) {
            ghostty_render_state_row_cells_select(cells, x);
            const Look k = styled(colors);
            if (text) style = k, styleId = d.style, styleKnown = true;
            base = k;
          } else {
            base = style;
          }
          base.flags |= d.flags;
          if (isShape(cp)) base.fg = base.shape;
          if ((base.flags & GHOSTTY_STYLE_FLAG_INVISIBLE) || cp == kImagePlaceholder) cp = 0;
        }
      }

      GhosttyColorRgb fg = base.fg, bg = base.bg;
      bool hasBg = base.hasBg;
      uint32_t flags = base.flags;
      if (hasSel && x >= sel.start_x && x <= sel.end_x) flags |= kSelected;
      if (finding && marks[x]) {
        const auto& color = highlight[marks[x]];
        hasBg = true;
        bg = color.bg;
        fg = color.fg;
      }

      uint32_t shown = cp;
      uint64_t text = cp;
      if (cp && cluster) {
        uint8_t utf8[256];
        GhosttyBuffer gb{utf8, sizeof(utf8), 0};
        ghostty_render_state_row_cells_select(cells, x);
        if (ghostty_render_state_row_cells_get(cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_GRAPHEMES_UTF8, &gb) == GHOSTTY_SUCCESS) {
          for (size_t i = 0; i < gb.len; i++) text = mixHash(text, utf8[i]);
          shown = uint32_t(graphemes.size());
          graphemes.emplace_back(reinterpret_cast<char*>(utf8), gb.len);
          flags |= kGrapheme;
        }
      }
      out[0] = int32_t(shown);
      out[1] = int32_t(argb(fg));
      out[2] = hasBg ? int32_t(argb(bg)) : 0;
      out[3] = int32_t(flags);
      if ((text > 0x20) || hasBg || (flags & ~kSpacer)) blank = false;
      hash = mixHash(hash, (text << 32) ^ uint32_t(out[1]));
      hash = mixHash(hash, (uint64_t(uint32_t(out[2])) << 32) ^ flags);
    }
    return blank ? 0 : (hash ? hash : 1);
  }

  bool refAt(int x, int y, GhosttyGridRef* ref) {
    if (!term || restoring) return false;
    GhosttyPoint p{};
    p.tag = GHOSTTY_POINT_TAG_VIEWPORT;
    p.value.coordinate = {uint16_t(std::max(x, 0)), uint32_t(std::max(y, 0))};
    return ghostty_terminal_grid_ref(term, p, ref) == GHOSTTY_SUCCESS;
  }

  // The images of the active screen. Only good until the terminal changes.
  GhosttyKittyGraphics storage() {
    GhosttyKittyGraphics g = nullptr;
    if (!term || ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_KITTY_GRAPHICS, &g) != GHOSTTY_SUCCESS) return nullptr;
    return g;
  }

  std::vector<jlong> placements() {
    std::vector<jlong> out;
    if (!term || restoring) return out;
    if (ghostty_render_state_get(rs, GHOSTTY_RENDER_STATE_DATA_IMAGE_ITERATOR, &images) != GHOSTTY_SUCCESS) return out;
    while (ghostty_render_state_image_iterator_next(images)) {
      GhosttyImageProtocol protocol = GHOSTTY_IMAGE_PROTOCOL_KITTY;
      ghostty_render_state_image_get(images, GHOSTTY_RENDER_STATE_IMAGE_DATA_PROTOCOL, &protocol);
      if (protocol != GHOSTTY_IMAGE_PROTOCOL_KITTY) continue;
      auto u32 = [&](GhosttyRenderStateImageData d) {
        uint32_t v = 0;
        ghostty_render_state_image_get(images, d, &v);
        return jlong(v);
      };
      auto i32 = [&](GhosttyRenderStateImageData d) {
        int32_t v = 0;
        ghostty_render_state_image_get(images, d, &v);
        return jlong(v);
      };
      uint64_t generation = 0;
      ghostty_render_state_image_get(images, GHOSTTY_RENDER_STATE_IMAGE_DATA_IMAGE_GENERATION, &generation);
      GhosttyImageLayer layer = GHOSTTY_IMAGE_LAYER_ABOVE_TEXT;
      ghostty_render_state_image_get(images, GHOSTTY_RENDER_STATE_IMAGE_DATA_LAYER, &layer);
      const jlong p[kPlacementLongs] = {
          u32(GHOSTTY_RENDER_STATE_IMAGE_DATA_IMAGE_ID),       jlong(generation),
          jlong(layer),                                        i32(GHOSTTY_RENDER_STATE_IMAGE_DATA_Z),
          i32(GHOSTTY_RENDER_STATE_IMAGE_DATA_VIEWPORT_COL),   i32(GHOSTTY_RENDER_STATE_IMAGE_DATA_VIEWPORT_ROW),
          u32(GHOSTTY_RENDER_STATE_IMAGE_DATA_CELL_OFFSET_X),  u32(GHOSTTY_RENDER_STATE_IMAGE_DATA_CELL_OFFSET_Y),
          u32(GHOSTTY_RENDER_STATE_IMAGE_DATA_PIXEL_WIDTH),    u32(GHOSTTY_RENDER_STATE_IMAGE_DATA_PIXEL_HEIGHT),
          u32(GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_X),       u32(GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_Y),
          u32(GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_WIDTH),   u32(GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_HEIGHT)};
      out.insert(out.end(), p, p + kPlacementLongs);
    }
    return out;
  }

  void select(const GhosttySelection* s) {
    ghostty_terminal_set(term, GHOSTTY_TERMINAL_OPT_SELECTION, s);
    forceFull = true;
  }
};

JavaVM* vm = nullptr;
jclass terminalClass = nullptr;
jmethodID decodeMethod = nullptr;

jmethodID recycleMethod = nullptr;
bool decodePng(void*, const GhosttyAllocator* allocator, const uint8_t* data, size_t len, GhosttySysImage* out) {
  JNIEnv* env = nullptr;
  // Images arrive on the threads that feed terminals, which are Java's own.
  if (!vm || vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || len > (64u << 20)) return false;
  jbyteArray in = env->NewByteArray(jsize(len));
  if (!in) {
    env->ExceptionClear();
    return false;
  }
  env->SetByteArrayRegion(in, 0, jsize(len), reinterpret_cast<const jbyte*>(data));
  jobject bitmap = env->CallStaticObjectMethod(terminalClass, decodeMethod, in);
  env->DeleteLocalRef(in);
  if (env->ExceptionCheck()) env->ExceptionClear(), bitmap = nullptr;
  if (!bitmap) return false;
  AndroidBitmapInfo info{};
  void* pixels = nullptr;
  bool ok = false;
  if (AndroidBitmap_getInfo(env, bitmap, &info) == ANDROID_BITMAP_RESULT_SUCCESS &&
      info.format == ANDROID_BITMAP_FORMAT_RGBA_8888 &&
      AndroidBitmap_lockPixels(env, bitmap, &pixels) == ANDROID_BITMAP_RESULT_SUCCESS) {
    const size_t row = size_t(info.width) * 4;
    const size_t len = row * info.height;
    if (uint8_t* rgba = ghostty_alloc(allocator, len)) {
      for (size_t y = 0; y < info.height; ++y)
        memcpy(rgba + y * row, static_cast<uint8_t*>(pixels) + y * info.stride, row);
      out->width = info.width;
      out->height = info.height;
      out->data = rgba;
      out->data_len = len;
      ok = true;
    }
    AndroidBitmap_unlockPixels(env, bitmap);
  }
  if (env->ExceptionCheck()) env->ExceptionClear();
  env->CallVoidMethod(bitmap, recycleMethod);
  if (env->ExceptionCheck()) env->ExceptionClear();
  env->DeleteLocalRef(bitmap);
  return ok;
}

Term* T(jlong h) { return reinterpret_cast<Term*>(h); }

// Holds mu for a caller from the app, which goes ahead of the thread that feeds the terminal.
class Hold {
 public:
  explicit Hold(Term* t) : t_(t) {
    t_->uiWaits.fetch_add(1, std::memory_order_relaxed);
    t_->mu.lock();
    if (t_->uiWaits.fetch_sub(1, std::memory_order_relaxed) == 1) t_->uiFirst.notify_one();
  }
  ~Hold() { t_->mu.unlock(); }
  Hold(const Hold&) = delete;
  Hold& operator=(const Hold&) = delete;

 private:
  Term* t_;
};

jbyteArray bytes(JNIEnv* env, const uint8_t* p, size_t n) {
  jbyteArray a = env->NewByteArray(jsize(n));
  if (a) env->SetByteArrayRegion(a, 0, jsize(n), reinterpret_cast<const jbyte*>(p));
  return a;
}

}  // namespace

#define JNI(ret, name) extern "C" JNIEXPORT ret JNICALL Java_dev_rexile_term_NativeTerminal_##name

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* java, void*) {
  JNIEnv* env = nullptr;
  if (java->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass c = env->FindClass("dev/rexile/term/NativeTerminal");
  if (!c) return JNI_ERR;
  decodeMethod = env->GetStaticMethodID(c, "decodePng", "([B)Landroid/graphics/Bitmap;");
  if (!decodeMethod) return JNI_ERR;
  jclass bitmap = env->FindClass("android/graphics/Bitmap");
  if (!bitmap) return JNI_ERR;
  recycleMethod = env->GetMethodID(bitmap, "recycle", "()V");
  if (!recycleMethod) return JNI_ERR;
  terminalClass = static_cast<jclass>(env->NewGlobalRef(c));
  vm = java;
  ghostty_sys_set(GHOSTTY_SYS_OPT_DECODE_PNG, reinterpret_cast<const void*>(&decodePng));
  return JNI_VERSION_1_6;
}

// The images on screen, kPlacementLongs each, after the cell size they were measured with.
JNI(jlongArray, nPlacements)(JNIEnv* env, jobject, jlong h) {
  auto* t = T(h);
  std::vector<jlong> v;
  {
    Hold l(t);
    v = t->placements();
    v.insert(v.begin(), {jlong(t->cellW), jlong(t->cellH)});
  }
  jlongArray a = env->NewLongArray(jsize(v.size()));
  if (a) env->SetLongArrayRegion(a, 0, jsize(v.size()), v.data());
  return a;
}

// The size of an image, or nothing once a program has replaced or deleted it.
JNI(jboolean, nImageSize)(JNIEnv* env, jobject, jlong h, jlong id, jlong generation, jintArray out) {
  auto* t = T(h);
  Hold l(t);
  if (t->restoring) return false;
  GhosttyKittyGraphicsImage image = ghostty_kitty_graphics_image(t->storage(), uint32_t(id));
  uint64_t g = 0;
  uint32_t w = 0, hh = 0;
  if (!image || ghostty_kitty_graphics_image_get(image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_GENERATION, &g) != GHOSTTY_SUCCESS || g != uint64_t(generation)) return false;
  ghostty_kitty_graphics_image_get(image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_WIDTH, &w);
  ghostty_kitty_graphics_image_get(image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_HEIGHT, &hh);
  const jint v[2] = {jint(w), jint(hh)};
  env->SetIntArrayRegion(out, 0, 2, v);
  return w > 0 && hh > 0;
}

// Copies an image into a bitmap of its size, with the colors multiplied by alpha as Android wants them.
JNI(jboolean, nImagePixels)(JNIEnv* env, jobject, jlong h, jlong id, jlong generation, jobject bitmap) {
  AndroidBitmapInfo info{};
  void* target = nullptr;
  if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return false;
  if (AndroidBitmap_lockPixels(env, bitmap, &target) != ANDROID_BITMAP_RESULT_SUCCESS) return false;
  bool ok = false;
  auto* t = T(h);
  {
    Hold l(t);
    GhosttyKittyGraphicsImage image = t->restoring ? nullptr : ghostty_kitty_graphics_image(t->storage(), uint32_t(id));
    uint64_t g = 0;
    uint32_t w = 0, hh = 0;
    GhosttyKittyImageFormat format = GHOSTTY_KITTY_IMAGE_FORMAT_RGBA;
    GhosttyString px{};
    if (image && ghostty_kitty_graphics_image_get(image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_GENERATION, &g) == GHOSTTY_SUCCESS && g == uint64_t(generation) &&
        ghostty_kitty_graphics_image_get(image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_PIXELS, &px) == GHOSTTY_SUCCESS) {
      ghostty_kitty_graphics_image_get(image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_WIDTH, &w);
      ghostty_kitty_graphics_image_get(image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_HEIGHT, &hh);
      ghostty_kitty_graphics_image_get(image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_FORMAT, &format);
      const size_t bpp = format == GHOSTTY_KITTY_IMAGE_FORMAT_RGBA         ? 4
                         : format == GHOSTTY_KITTY_IMAGE_FORMAT_RGB        ? 3
                         : format == GHOSTTY_KITTY_IMAGE_FORMAT_GRAY_ALPHA ? 2
                         : format == GHOSTTY_KITTY_IMAGE_FORMAT_GRAY       ? 1
                                                                           : 0;
      if (bpp && w == info.width && hh == info.height && px.len >= size_t(w) * hh * bpp) {
        for (uint32_t y = 0; y < hh; y++) {
          const uint8_t* s = px.ptr + size_t(y) * w * bpp;
          uint8_t* d = static_cast<uint8_t*>(target) + size_t(y) * info.stride;
          for (uint32_t x = 0; x < w; x++, s += bpp, d += 4) {
            const uint32_t a = bpp == 4 ? s[3] : bpp == 2 ? s[1] : 255;
            auto mul = [a](uint32_t c) { return uint8_t((c * a + 127) / 255); };
            d[0] = mul(s[0]);
            d[1] = mul(bpp >= 3 ? s[1] : s[0]);
            d[2] = mul(bpp >= 3 ? s[2] : s[0]);
            d[3] = uint8_t(a);
          }
        }
        ok = true;
      }
    }
  }
  AndroidBitmap_unlockPixels(env, bitmap);
  return ok;
}

JNI(jlong, nCreate)(JNIEnv*, jobject) {
  auto* t = new Term();
  if (!t->initRender()) {
    delete t;
    return 0;
  }
  return reinterpret_cast<jlong>(t);
}

// Makes an empty terminal for previews, which has no Rex stream.
JNI(jboolean, nOpenLocal)(JNIEnv*, jobject, jlong h, jint cols, jint rows) {
  auto* t = T(h);
  Hold l(t);
  GhosttyTerminal term = nullptr;
  if (t->term || ghostty_terminal_new(nullptr, &term, uint16_t(cols), uint16_t(rows)) != GHOSTTY_SUCCESS) return false;
  t->adopt(term);
  t->cellW = 10;
  t->cellH = 20;
  ghostty_terminal_resize(term, uint16_t(cols), uint16_t(rows), t->cellW, t->cellH);
  t->phase = 2;
  return true;
}

// Reflow a private snapshot. Resizing the stream terminal ahead of its APC would apply
// in-flight cursor movements and writes to the wrong grid. Bound work even with a long history.
JNI(jboolean, nReflow)(JNIEnv*, jobject, jlong h, jlong dest, jint cols, jint rows) {
  auto* src = T(h);
  auto* dst = T(dest);  // freshly allocated, not shared with any other thread
  if (cols < 2 || rows < 2 || cols > 1024 || rows > 1024 || dst->term) return false;
  std::vector<uint8_t> data;
  GhosttyWriter writer{
      [](void* ud, const uint8_t* p, size_t len) {
        auto& buf = *static_cast<std::vector<uint8_t>*>(ud);
        if (len > (256u << 10) - buf.size()) return false;
        buf.insert(buf.end(), p, p + len);
        return true;
      },
      &data};
  GhosttyResult encoded;
  {
    std::unique_lock<std::mutex> l(src->mu, std::try_to_lock);
    if (!l || !src->term || src->restoring) return false;
    dst->theme = src->theme;
    dst->cellW = std::max(1u, src->cellW);
    dst->cellH = std::max(1u, src->cellH);
    dst->minContrast = src->minContrast;
    dst->forcePalette = src->forcePalette;
    dst->boldBright = src->boldBright;
    encoded = ghostty_snapshot_encode(src->term, writer);
  }
  // READY precedes the history, so even a bounded prefix may have a complete screen.
  if (data.empty()) return false;
  GhosttySnapshotDecoder decoder = nullptr;
  if (ghostty_snapshot_decoder_new_buf(nullptr, &decoder, data.data(), data.size()) != GHOSTTY_SUCCESS) return false;
  GhosttyTerminal copy = nullptr;
  auto result = encoded == GHOSTTY_SUCCESS ? ghostty_snapshot_decoder_decode(decoder, &copy)
                                           : ghostty_snapshot_decoder_ready(decoder, &copy);
  ghostty_snapshot_decoder_free(decoder);
  if (result != GHOSTTY_SUCCESS) return false;
  dst->adopt(copy);
  dst->phase = 2;
  return ghostty_terminal_resize(copy, uint16_t(cols), uint16_t(rows), dst->cellW, dst->cellH) == GHOSTTY_SUCCESS;
}

JNI(void, nWriteLocal)(JNIEnv* env, jobject, jlong h, jbyteArray data) {
  auto* t = T(h);
  jsize n = env->GetArrayLength(data);
  std::string s(size_t(n), '\0');
  env->GetByteArrayRegion(data, 0, n, reinterpret_cast<jbyte*>(s.data()));
  Hold l(t);
  if (t->term) t->write(s.data(), s.size());
}

JNI(void, nFree)(JNIEnv*, jobject, jlong h) {
  // What the terminals closed since the last purge had received. Several modest ones leave as much behind as a large one.
  static std::atomic<uint64_t> closed{0};
  static std::mutex purging;
  const uint64_t received = T(h)->received;
  delete T(h);
  // Android 10 and some later phones keep what was freed for the next allocation, which can be all the images of a closed
  // pane. Previews and other copies receive nothing, so the UI thread never waits here.
  if (received && closed.fetch_add(received) + received >= (1u << 20)) {
    // jemalloc ignores a purge during another, and would keep what this thread has just freed.
    std::lock_guard<std::mutex> l(purging);
    closed = 0;
    mallopt(M_PURGE, 0);
  }
}

JNI(void, nSetNonce)(JNIEnv* env, jobject, jlong h, jstring nonce) {
  const char* c = env->GetStringUTFChars(nonce, nullptr);
  T(h)->prefix = std::string("\x1b_rex1;") + c + ";";
  env->ReleaseStringUTFChars(nonce, c);
}

JNI(void, nFeed)(JNIEnv* env, jobject, jlong h, jbyteArray data, jint offset, jint count) {
  auto* t = T(h);
  constexpr size_t limit = 512u << 10;
  // One producer, one decoder. Block only the IO producer, never the UI.
  std::unique_lock<std::mutex> l(t->qmu);
  while (count > 0) {
    t->qcv.wait(l, [t] { return t->closed || t->queue.size() - t->head < limit; });
    if (t->closed) return;
    // Compact occasionally instead of shifting a whole snapshot after every read.
    if (t->head >= limit / 2) {
      t->queue.erase(0, t->head);
      t->head = 0;
    }
    const size_t old = t->queue.size();
    const jint n = std::min(count, jint(limit - (old - t->head)));
    t->queue.resize(old + n);
    env->GetByteArrayRegion(data, offset, n, reinterpret_cast<jbyte*>(t->queue.data() + old));
    offset += n;
    count -= n;
    t->qcv.notify_one();
  }
}

JNI(void, nCloseInput)(JNIEnv*, jobject, jlong h) {
  std::lock_guard<std::mutex> l(T(h)->qmu);
  T(h)->closed = true;
  T(h)->qcv.notify_all();
}

JNI(jint, nPump)(JNIEnv*, jobject, jlong h) {
  auto* t = T(h);
  const jint ev = t->pump();
  if (ev < 0) {
    // A parked view can outlive its stream. None of this scratch storage is
    // needed to draw, select or search the retained terminal.
    t->pending = std::string();
    t->served = std::string();
    t->unread = 0;
    std::lock_guard<std::mutex> l(t->qmu);
    t->closed = true;
    t->head = 0;
    t->queue = std::string();
    t->qcv.notify_all();
  }
  return ev;
}

JNI(jint, nUpdate)(JNIEnv* env, jobject, jlong h, jobject buf, jobject dirty, jobject hashes, jintArray meta) {
  auto* t = T(h);
  jint m[kMetaInts] = {};
  jint r;
  {
    Hold l(t);
    // Both arrive as ByteBuffers, so their capacities are in bytes.
    r = t->update(static_cast<int32_t*>(env->GetDirectBufferAddress(buf)), env->GetDirectBufferCapacity(buf) / jlong(sizeof(int32_t)),
                  static_cast<uint8_t*>(env->GetDirectBufferAddress(dirty)), env->GetDirectBufferCapacity(dirty),
                  static_cast<uint64_t*>(env->GetDirectBufferAddress(hashes)), m);
  }
  if (r >= 0) env->SetIntArrayRegion(meta, 0, kMetaInts, m);
  return r;
}

JNI(jbyteArray, nGrapheme)(JNIEnv* env, jobject, jlong h, jint i) {
  auto* t = T(h);
  Hold l(t);
  if (i < 0 || size_t(i) >= t->graphemes.size()) return nullptr;
  auto& s = t->graphemes[size_t(i)];
  return bytes(env, reinterpret_cast<const uint8_t*>(s.data()), s.size());
}

JNI(void, nSetTheme)(JNIEnv* env, jobject, jlong h, jint fg, jint bg, jint cursor, jintArray palette) {
  auto* t = T(h);
  jint a[256];
  env->GetIntArrayRegion(palette, 0, 256, a);
  Hold l(t);
  t->theme.set = true;
  t->theme.fg = rgb(fg);
  t->theme.bg = rgb(bg);
  t->theme.cursor = rgb(cursor);
  ghostty_color_palette_default(t->theme.palette);
  for (int i = 0; i < 256; i++)
    if (a[i]) t->theme.palette[i] = rgb(a[i]);
  if (!t->restoring) t->applyTheme();
}

JNI(void, nSetTextOptions)(JNIEnv*, jobject, jlong h, jboolean boldBright, jboolean forcePalette, jdouble contrast) {
  auto* t = T(h);
  Hold l(t);
  t->boldBright = boldBright;
  t->forcePalette = forcePalette;
  t->minContrast = contrast;
  t->forceFull = true;
}

// kind: 0 by lines, 1 to the end, 2 to the start, 3 to a row, 4 by prompts.
JNI(void, nScroll)(JNIEnv*, jobject, jlong h, jint kind, jint value) {
  auto* t = T(h);
  Hold l(t);
  if (!t->term || t->restoring) return;
  GhosttyTerminalScrollViewport v{};
  switch (kind) {
    case 1: v.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_BOTTOM; break;
    case 2: v.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_TOP; break;
    case 3:
      v.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_ROW;
      v.value.row = size_t(std::max(value, 0));
      break;
    case 4:
      v.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA_PROMPT;
      v.value.delta_prompt = value;
      break;
    default:
      v.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA;
      v.value.delta = value;
  }
  ghostty_terminal_scroll_viewport(t->term, v);
}

// The nearest viewport row with a prompt, from y on in steps of 1 or -1.
JNI(jint, nPromptRow)(JNIEnv*, jobject, jlong h, jint y, jint step) {
  auto* t = T(h);
  Hold l(t);
  if (step == 0) return -1;
  GhosttyGridRef ref{};
  for (; y >= 0 && t->refAt(0, y, &ref); y += step) {
    GhosttyRow row{};
    GhosttyRowSemanticPrompt prompt = GHOSTTY_ROW_SEMANTIC_NONE;
    if (ghostty_grid_ref_row(&ref, &row) == GHOSTTY_SUCCESS &&
        ghostty_row_get(row, GHOSTTY_ROW_DATA_SEMANTIC_PROMPT, &prompt) == GHOSTTY_SUCCESS &&
        prompt == GHOSTTY_ROW_SEMANTIC_PROMPT)
      return y;
  }
  return -1;
}

// Looks for text, or stops looking when it's empty.
JNI(void, nFind)(JNIEnv* env, jobject, jlong h, jbyteArray needle) {
  auto* t = T(h);
  jsize n = env->GetArrayLength(needle);
  std::string s(size_t(n), '\0');
  env->GetByteArrayRegion(needle, 0, n, reinterpret_cast<jbyte*>(s.data()));
  Hold l(t);
  t->forceFull = true;
  if (!t->term || t->restoring) return;
  t->indexed = false;
  if (s.empty()) {
    if (t->search) ghostty_search_free(t->search);
    t->search = nullptr;
    std::vector<uint8_t>().swap(t->hits);
    return;
  }
  if (!t->search && ghostty_search_new(nullptr, &t->search, t->term) != GHOSTTY_SUCCESS) return;
  GhosttyString str{reinterpret_cast<const uint8_t*>(s.data()), s.size()};
  ghostty_search_set(t->search, GHOSTTY_SEARCH_OPT_NEEDLE, &str);
}

// Searches a little more. Writes the matches so far and the chosen one, or -1. True while there's more to read.
JNI(jboolean, nFindMore)(JNIEnv* env, jobject, jlong h, jintArray out) {
  auto* t = T(h);
  Hold l(t);
  jint v[2] = {0, -1};
  bool more = false;
  if (t->search && t->term && !t->restoring) {
    GhosttySearchStatus st = GHOSTTY_SEARCH_STATUS_FEED_REQUIRED;
    ghostty_search_feed(t->search);
    // Bounded, so that output and drawing never wait long for a big history.
    for (int i = 0; i < 64; i++) {
      if (ghostty_search_tick(t->search, &st) != GHOSTTY_SUCCESS || st == GHOSTTY_SEARCH_STATUS_COMPLETE) break;
      if (st == GHOSTTY_SEARCH_STATUS_FEED_REQUIRED) ghostty_search_feed(t->search);
    }
    more = st != GHOSTTY_SEARCH_STATUS_COMPLETE;
    size_t total = 0, at = 0;
    ghostty_search_get(t->search, GHOSTTY_SEARCH_DATA_TOTAL_MATCHES, &total);
    v[0] = jint(total);
    if (ghostty_search_get(t->search, GHOSTTY_SEARCH_DATA_SELECTED_INDEX, &at) == GHOSTTY_SUCCESS) v[1] = jint(at);
  }
  env->SetIntArrayRegion(out, 0, 2, v);
  return more;
}

// The viewport row that the selected match starts on.
JNI(jint, nFindRow)(JNIEnv*, jobject, jlong h) {
  auto* t = T(h);
  Hold l(t);
  if (!t->search || !t->term || t->restoring) return -1;
  GhosttySelection sel{};
  GhosttyPointCoordinate p{};
  if (ghostty_search_get(t->search, GHOSTTY_SEARCH_DATA_SELECTED_MATCH, &sel) != GHOSTTY_SUCCESS ||
      ghostty_terminal_point_from_grid_ref(t->term, &sel.start, GHOSTTY_POINT_TAG_SCREEN, &p) != GHOSTTY_SUCCESS)
    return -1;
  GhosttyTerminalScrollbar bar{};
  ghostty_terminal_get(t->term, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar);
  return jint(int64_t(p.y) - int64_t(bar.offset));
}

// Chooses the next match toward older output, or toward newer, and scrolls to it.
JNI(jboolean, nFindStep)(JNIEnv*, jobject, jlong h, jboolean older) {
  auto* t = T(h);
  Hold l(t);
  if (!t->search || !t->term || t->restoring) return false;
  t->forceFull = true;
  t->indexed = false;
  return (older ? ghostty_search_select_next(t->search) : ghostty_search_select_prev(t->search)) == GHOSTTY_SUCCESS;
}

JNI(void, nInvalidate)(JNIEnv*, jobject, jlong h) {
  Hold l(T(h));
  T(h)->forceFull = true;
}

// kind: 0 word at the point, 1 line at the point, 2 everything, 3 clear, 4 only the cell at the point, 5 a rectangle from it.
JNI(jboolean, nSelect)(JNIEnv*, jobject, jlong h, jint kind, jint x, jint y) {
  auto* t = T(h);
  Hold l(t);
  if (!t->term || t->restoring) return false;
  if (kind == 3) {
    t->select(nullptr);
    return true;
  }
  GhosttySelection s{};
  GhosttyResult r = GHOSTTY_NO_VALUE;
  if (kind == 2) {
    r = ghostty_terminal_select_all(t->term, &s);
  } else {
    GhosttyGridRef ref{};
    if (!t->refAt(x, y, &ref)) return false;
    if (kind >= 4) {
      s.start = s.end = ref;
      s.rectangle = kind == 5;
      r = GHOSTTY_SUCCESS;
    } else if (kind == 0) {
      GhosttyTerminalSelectWordOptions o = GHOSTTY_INIT_SIZED(GhosttyTerminalSelectWordOptions);
      o.ref = ref;
      r = ghostty_terminal_select_word(t->term, &o, &s);
    } else {
      GhosttyTerminalSelectLineOptions o = GHOSTTY_INIT_SIZED(GhosttyTerminalSelectLineOptions);
      o.ref = ref;
      r = ghostty_terminal_select_line(t->term, &o, &s);
    }
    if (r != GHOSTTY_SUCCESS) {  // A blank cell still starts a selection.
      s.start = s.end = ref;
      r = GHOSTTY_SUCCESS;
    }
  }
  if (r != GHOSTTY_SUCCESS) return false;
  t->select(&s);
  return true;
}

// Moves the start (0) or the end (1) of the selection to a viewport cell. A mouse (2) moves the end that isn't where
// it was pressed, even past the other one.
JNI(void, nSelectDrag)(JNIEnv*, jobject, jlong h, jint which, jint x, jint y) {
  auto* t = T(h);
  Hold l(t);
  GhosttySelection s{}, o{};
  GhosttyGridRef ref{};
  if (!t->refAt(x, y, &ref)) return;
  if (ghostty_terminal_get(t->term, GHOSTTY_TERMINAL_DATA_SELECTION, &s) != GHOSTTY_SUCCESS) return;
  if (which == 2 || ghostty_terminal_selection_ordered(t->term, &s, GHOSTTY_SELECTION_ORDER_FORWARD, &o) != GHOSTTY_SUCCESS) o = s;
  (which == 0 ? o.start : o.end) = ref;
  t->select(&o);
}

// Writes the ordered selection as viewport cells: x0, y0, x1, y1.
JNI(jboolean, nSelectionBounds)(JNIEnv* env, jobject, jlong h, jintArray out) {
  auto* t = T(h);
  Hold l(t);
  if (!t->term || t->restoring) return false;
  GhosttySelection s{}, o{};
  if (ghostty_terminal_get(t->term, GHOSTTY_TERMINAL_DATA_SELECTION, &s) != GHOSTTY_SUCCESS) return false;
  if (ghostty_terminal_selection_ordered(t->term, &s, GHOSTTY_SELECTION_ORDER_FORWARD, &o) != GHOSTTY_SUCCESS) return false;
  GhosttyTerminalScrollbar bar{};
  ghostty_terminal_get(t->term, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar);
  GhosttyPointCoordinate a{}, b{};
  if (ghostty_terminal_point_from_grid_ref(t->term, &o.start, GHOSTTY_POINT_TAG_SCREEN, &a) != GHOSTTY_SUCCESS ||
      ghostty_terminal_point_from_grid_ref(t->term, &o.end, GHOSTTY_POINT_TAG_SCREEN, &b) != GHOSTTY_SUCCESS)
    return false;
  jint v[4] = {a.x, jint(int64_t(a.y) - int64_t(bar.offset)), b.x, jint(int64_t(b.y) - int64_t(bar.offset))};
  env->SetIntArrayRegion(out, 0, 4, v);
  return true;
}

JNI(jbyteArray, nSelectionText)(JNIEnv* env, jobject, jlong h) {
  auto* t = T(h);
  Hold l(t);
  if (!t->term || t->restoring) return nullptr;
  GhosttySelection s{};
  if (ghostty_terminal_get(t->term, GHOSTTY_TERMINAL_DATA_SELECTION, &s) != GHOSTTY_SUCCESS) return nullptr;
  GhosttyFormatter f = nullptr;
  if (ghostty_formatter_terminal_new(nullptr, &f, t->term) != GHOSTTY_SUCCESS) return nullptr;
  bool yes = true;
  ghostty_formatter_set(f, GHOSTTY_FORMATTER_OPT_UNWRAP, &yes);
  ghostty_formatter_set(f, GHOSTTY_FORMATTER_OPT_TRIM, &yes);
  ghostty_formatter_set(f, GHOSTTY_FORMATTER_OPT_SELECTION, &s);
  uint8_t* p = nullptr;
  size_t n = 0;
  jbyteArray r = nullptr;
  if (ghostty_formatter_format_alloc(f, nullptr, &p, &n) == GHOSTTY_SUCCESS) {
    r = bytes(env, p, n);
    ghostty_free(nullptr, p, n);
  }
  ghostty_formatter_free(f);
  return r;
}

JNI(jbyteArray, nHyperlink)(JNIEnv* env, jobject, jlong h, jint x, jint y) {
  auto* t = T(h);
  Hold l(t);
  GhosttyGridRef ref{};
  if (!t->refAt(x, y, &ref)) return nullptr;
  uint8_t buf[4096];
  size_t n = 0;
  if (ghostty_grid_ref_hyperlink_uri(&ref, buf, sizeof(buf), &n) != GHOSTTY_SUCCESS || n == 0) return nullptr;
  return bytes(env, buf, n);
}

// action: 0 press, 1 release, 2 motion. button: 0 none, 1 left, 2 right, 3 middle, 4 wheel up, 5 wheel down.
JNI(jbyteArray, nEncodeMouse)(JNIEnv* env, jobject, jlong h, jint action, jint button, jfloat px, jfloat py, jint cellW,
                              jint cellH, jint screenW, jint screenH) {
  auto* t = T(h);
  Hold l(t);
  if (!t->term || t->restoring) return nullptr;
  GhosttyMouseEncoder enc = nullptr;
  GhosttyMouseEvent ev = nullptr;
  jbyteArray out = nullptr;
  if (ghostty_mouse_encoder_new(nullptr, &enc) == GHOSTTY_SUCCESS && ghostty_mouse_event_new(nullptr, &ev) == GHOSTTY_SUCCESS) {
    ghostty_mouse_encoder_set_from_terminal(enc, t->term);
    GhosttyMouseEncoderSize size = GHOSTTY_INIT_SIZED(GhosttyMouseEncoderSize);
    size.screen_width = uint32_t(screenW);
    size.screen_height = uint32_t(screenH);
    size.cell_width = uint32_t(cellW);
    size.cell_height = uint32_t(cellH);
    ghostty_mouse_encoder_set(enc, GHOSTTY_MOUSE_ENCODER_OPT_SIZE, &size);
    ghostty_mouse_event_set_action(ev, action == 0   ? GHOSTTY_MOUSE_ACTION_PRESS
                                       : action == 1 ? GHOSTTY_MOUSE_ACTION_RELEASE
                                                     : GHOSTTY_MOUSE_ACTION_MOTION);
    if (button == 0) {
      ghostty_mouse_event_clear_button(ev);
    } else {
      ghostty_mouse_event_set_button(ev, button == 4   ? GHOSTTY_MOUSE_BUTTON_FOUR
                                         : button == 5 ? GHOSTTY_MOUSE_BUTTON_FIVE
                                         : button == 2 ? GHOSTTY_MOUSE_BUTTON_RIGHT
                                         : button == 3 ? GHOSTTY_MOUSE_BUTTON_MIDDLE
                                                       : GHOSTTY_MOUSE_BUTTON_LEFT);
    }
    ghostty_mouse_event_set_position(ev, GhosttyMousePosition{px, py});
    uint8_t buf[128];
    size_t n = 0;
    if (ghostty_mouse_encoder_encode(enc, ev, buf, sizeof(buf), &n) == GHOSTTY_SUCCESS && n) out = bytes(env, buf, n);
  }
  if (ev) ghostty_mouse_event_free(ev);
  if (enc) ghostty_mouse_encoder_free(enc);
  return out;
}
