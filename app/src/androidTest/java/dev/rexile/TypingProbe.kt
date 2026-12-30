package dev.rexile

import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.FrameMetrics
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewTreeObserver
import android.view.Window
import dev.rexile.core.KeyInput
import dev.rexile.core.TerminalSession
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * A program that answers keys with how many bytes it has read and their checksum, in the first row. One answer proves
 * that everything before it arrived once and in order, and no log ever holds what was typed. It needs Python on the
 * computer.
 */
object EchoProgram {
    private const val SCRIPT = """
import os,sys,select,time,tty,termios,zlib
mode=sys.argv[1]
C,R=os.get_terminal_size()
old=termios.tcgetattr(0)
tty.setraw(0)
n=c=k=0
def w(s):
    b=s.encode()
    while b: b=b[os.write(1,b):]
def mark(): w('\x1b[1;1H<%08d:%08x>\x1b[3;%dH'%(n,c,n%40+1))
w('\x1b[2J')
if mode in ('flood','endless'): w('\x1b[5;%dr'%R)
mark()
due=0
while 1:
    wait=None if mode=='rest' else max(0,due-time.monotonic())
    if select.select([0],[],[],wait)[0]:
        d=os.read(0,4096)
        if not d or b'\x04' in d: break
        n+=len(d)
        c=zlib.crc32(d,c)
        mark()
    elif mode=='busy':
        k+=1
        due=time.monotonic()+1/30
        w(''.join('\x1b[%d;1H\x1b[4%dm\x1b[3%dm row %3d of frame %5d some text here \x1b[0m'%(y,(k+y)%8,(k+y+4)%8,y,k) for y in range(5,min(R,34)+1))+'\x1b[3;%dH'%(n%40+1))
    else:
        due=time.monotonic()+(mode=='flood')*0.004
        w('\x1b[%d;1H'%R+''.join('\r\nflood %d and the rest of a line of output'%(k+i) for i in range(40))+'\x1b[3;%dH'%(n%40+1))
        k+=40
w('\x1b[r\x1b[2J\x1b[H')
termios.tcsetattr(0,termios.TCSANOW,old)
"""

    /**
     * The shell's line that starts it, with [output] `rest`, `busy` (a screen of colors 30 times a second), `flood` (up to
     * 10,000 lines a second) or `endless`, as fast as it can.
     */
    fun line(output: String) = " python3 -c \"\$(echo ${Base64.encodeToString(SCRIPT.trim().toByteArray(), Base64.NO_WRAP)} | base64 -d)\" $output"

    const val END = "\u0004"
    private val mark = Regex("<(\\d{8}):([0-9a-f]{8})>")

    /** The bytes read and their checksum, from the text of the first row. */
    fun read(row: String): Pair<Int, Long>? = mark.find(row)?.destructured?.let { (n, sum) -> n.toInt() to sum.toLong(16) }

    /** What the program should say once it has read [bytes]. */
    fun answer(bytes: ByteArray, count: Int = bytes.size) = count to CRC32().apply { update(bytes, 0, count) }.value
}

/** What the terminal sends for the keys that the measurements use. */
fun KeyInput.bytes(): ByteArray = when (key) {
    "arrow_up" -> "\u001b[A"
    "arrow_down" -> "\u001b[B"
    "arrow_right" -> "\u001b[C"
    "arrow_left" -> "\u001b[D"
    else -> text
}.toByteArray()

/**
 * Follows keys through the app, from the event to the end of the first frame with their echo, by the one clock that the
 * relay, the app and Android's frames share. It asks nothing of the app: the relay sees the sockets, and the rest is where
 * the terminal's view already reports to.
 */
class TypingProbe(private val view: TerminalView, private val window: Window, private val net: BadNetwork, private val frames: Handler) {
    /** The first moment at which something was known about all bytes up to [bytes]. */
    private class Seen(val bytes: Int, val at: Long)
    private class Drawn(val bytes: Int, val vsyncMs: Long, val readyAt: Long)

    private val accepted = ArrayList<Pair<Long, KeyInput>>()
    private val arrived = ArrayList<Long>()
    private val composed = ArrayList<Long>()
    private val sent = ArrayList<Long>()
    private val echoed = ArrayList<Seen>()
    private val applied = ArrayList<Long>()
    private val drawn = ArrayList<Drawn>()
    private val finished = ConcurrentHashMap<Long, Long>()

    /** Bytes and checksums that the program answered with, to be compared with what was typed. */
    private val answers = LinkedHashMap<Int, Long>()

    private fun field(name: String) = TerminalView::class.java.getDeclaredField(name).apply { isAccessible = true }
    private val shown = field("frame").get(view) as NativeTerminal.Frame
    private val watcher = field("watcher").get(view) as TerminalSession.Watcher
    private val session = view.session()!!
    private val host = view.host!!
    private val main = Handler(Looper.getMainLooper())

    private val outputs = object : TerminalSession.Watcher by watcher {
        override fun onOutput() {
            synchronized(applied) { applied += System.nanoTime() }
            watcher.onOutput()
        }
    }

    private val keys = object : TerminalView.Host by host {
        override fun onKey(k: KeyInput): Boolean {
            accepted += System.nanoTime() to k
            return host.onKey(k)
        }

        override fun onTyping() {
            composed += System.nanoTime()
            host.onTyping()
        }
    }

    // The view reads the terminal while it draws, so what the frame shows is known right after it.
    private val draws = ViewTreeObserver.OnDrawListener {
        main.postAtFrontOfQueue { drawn += Drawn(answer()?.first ?: 0, view.drawingTime, System.nanoTime()) }
    }

    // Android delivers a key or a touch here first.
    private val callback = window.callback
    private val arrivals = object : Window.Callback by callback {
        override fun dispatchKeyEvent(e: KeyEvent): Boolean {
            if (e.action == KeyEvent.ACTION_DOWN) arrived += System.nanoTime()
            return callback.dispatchKeyEvent(e)
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_UP) arrived += System.nanoTime()
            return callback.dispatchTouchEvent(e)
        }
    }

    private val metrics = Window.OnFrameMetricsAvailableListener { _, m, _ ->
        finished[m.getMetric(FrameMetrics.VSYNC_TIMESTAMP) / 1_000_000] = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP) + m.getMetric(FrameMetrics.TOTAL_DURATION)
    }

    /** What the program says in the last frame. On the main thread. */
    fun answer(): Pair<Int, Long>? {
        if (shown.cols < 19 || shown.rows < 1) return null
        return EchoProgram.read(String(CharArray(19) { x -> shown.cells.get(shown.index(x, 0)).toChar() }))
    }

    /** Reads the server's WebSocket messages far enough to find the program's answers in them. */
    private inner class Stream {
        private var rest = ByteArray(0)
        private var tail = ""
        private val inflater = Inflater(true)
        private val piece = ByteArray(64 * 1024)

        fun add(data: ByteArray, now: Long) {
            rest += data
            while (rest.size >= 2) {
                val short = rest[1].toInt() and 127
                val head = when (short) { 126 -> 4; 127 -> 10; else -> 2 }
                if (rest.size < head) return
                val size = if (short < 126) short else (2 until head).fold(0L) { v, i -> (v shl 8) or (rest[i].toLong() and 255) }.toInt()
                if (rest.size < head + size) return
                if (rest[0].toInt() and 15 <= 2) text(if (rest[0].toInt() and 0x40 != 0) inflate(head, size) else String(rest, head, size, Charsets.ISO_8859_1), now)
                rest = rest.copyOfRange(head + size, rest.size)
            }
        }

        private fun inflate(from: Int, size: Int): String {
            inflater.reset()
            inflater.setInput(rest.copyOfRange(from, from + size) + byteArrayOf(0, 0, -1, -1))
            val out = ByteArrayOutputStream()
            while (true) { val n = inflater.inflate(piece); if (n == 0) break; out.write(piece, 0, n) }
            return out.toString("ISO-8859-1")
        }

        private fun text(s: String, now: Long) {
            val all = tail + s
            var at = all.indexOf("\u001b[1;1H<")
            while (at >= 0) {
                EchoProgram.read(all.substring(at, minOf(all.length, at + 25)))?.let { (n, sum) -> synchronized(echoed) { echoed += Seen(n, now); answers[n] = sum } }
                at = all.indexOf("\u001b[1;1H<", at + 1)
            }
            tail = all.takeLast(24)
        }
    }

    /** On the main thread, with the program at its start. */
    fun start() {
        val stream = Stream()
        net.onSent = { if (it == "client.key") { val now = System.nanoTime(); synchronized(sent) { sent += now } } }
        // The frames can begin in the middle of a message only if something is on its way, and nothing is.
        net.onStream = { data -> stream.add(data, System.nanoTime()) }
        session.unwatch(watcher)
        session.watch(outputs)
        view.host = keys
        window.callback = arrivals
        view.viewTreeObserver.addOnDrawListener(draws)
        window.addOnFrameMetricsAvailableListener(metrics, frames)
    }

    fun stop() {
        net.onSent = null
        net.onStream = null
        session.unwatch(outputs)
        session.watch(watcher)
        view.host = host
        window.callback = callback
        view.viewTreeObserver.removeOnDrawListener(draws)
        window.removeOnFrameMetricsAvailableListener(metrics)
    }

    val sentKeys get() = synchronized(sent) { sent.size }
    val composedAt: List<Long> get() = composed

    /** When the first frame that began after [at] was done. */
    fun frameAfter(at: Long): Long? = drawn.firstOrNull { it.readyAt > at }?.let { finished[it.vsyncMs] }

    /**
     * Compares [pressed], each key's bytes, with every answer, and gives the times of each part. [events] has when each
     * key was pressed, or nothing if the app made them itself, as a held key does.
     */
    fun report(pressed: List<ByteArray>, events: List<Long>): String {
        val all = ByteArrayOutputStream().apply { pressed.forEach { write(it) } }.toByteArray()
        val wrong = synchronized(echoed) { answers.count { (n, sum) -> n > all.size || EchoProgram.answer(all, n).second != sum } }
        val whole = wrong == 0 && answers.keys.lastOrNull() == all.size && sent.size == pressed.size
        val stages = LinkedHashMap<String, ArrayList<Double>>()
        fun add(name: String, from: Long, to: Long) { stages.getOrPut(name) { ArrayList() } += (to - from) / 1e6 }
        var bytes = 0
        var missed = 0
        for ((i, key) in pressed.withIndex()) {
            bytes += key.size
            val left = sent.getOrNull(i) ?: continue
            val back = echoed.firstOrNull { it.bytes >= bytes }?.at ?: continue
            val frame = drawn.firstOrNull { it.bytes >= bytes }
            val done = frame?.let { finished[it.vsyncMs] }
            if (frame == null || done == null) { missed++; continue }
            val ready = synchronized(applied) { applied.firstOrNull { it > back } } ?: back
            val event = events.getOrNull(i)
            val taken = accepted.getOrNull(i)?.first
            if (event != null && taken != null) {
                // Only for keys and touches from the system, which one event each stands for.
                val at = arrived.getOrNull(i)?.takeIf { arrived.size == pressed.size }
                if (at != null) add("arrive", event, at)
                add("accept", at ?: event, taken)
                add("send", taken, left)
            }
            add("network", left, back)
            add("apply", back, ready)
            add("wait", ready, frame.vsyncMs * 1_000_000)
            add("frame", frame.vsyncMs * 1_000_000, done)
            val began = event ?: left
            stages.getOrPut("local") { ArrayList() } += (left - began + done - back) / 1e6
            add("total", began, done)
        }
        // Keys that share a frame are fine on their own, and a sign of delay when they were typed far apart.
        val shared = pressed.size - drawn.map { it.bytes }.distinct().count { it > 0 }
        return "keys=${pressed.size} ${if (whole) "all once in order" else "LOST OR OUT OF ORDER wrong=$wrong read=${answers.keys.lastOrNull()} of ${all.size} sent=${sent.size}"} untimed=$missed shared=$shared " +
            stages.entries.joinToString(" ") { (name, v) -> "$name=${v.at(0.5)}/${v.at(0.95)}" }
    }

    companion object {
        fun List<Double>.at(p: Double) = if (isEmpty()) "-" else "${(sorted()[(ceil(size * p).toInt() - 1).coerceAtLeast(0)] * 10).roundToInt() / 10.0}"
    }
}
