package dev.rexile.term

/** Modifier keys tapped on the key bar. One tap applies to the next key, and a locked one to every key. */
class StickyMods {
    enum class Hold { Off, Once, Locked }

    private val holds = arrayOf(Hold.Off, Hold.Off, Hold.Off)
    var onChange: (() -> Unit)? = null

    val ctrl get() = holds[CTRL] != Hold.Off
    val alt get() = holds[ALT] != Hold.Off
    val shift get() = holds[SHIFT] != Hold.Off
    val any get() = holds.any { it != Hold.Off }

    operator fun get(which: Int) = holds[which]
    operator fun set(which: Int, h: Hold) {
        holds[which] = h
        onChange?.invoke()
    }

    /** Lets go of all of them, for when there's nothing left on screen that shows them. */
    fun release() {
        if (!any) return
        holds.fill(Hold.Off)
        onChange?.invoke()
    }

    /** Ctrl, Alt and Shift for the key being sent. */
    fun take(): Triple<Boolean, Boolean, Boolean> {
        val t = Triple(ctrl, alt, shift)
        if (holds.any { it == Hold.Once }) {
            for (i in holds.indices) if (holds[i] == Hold.Once) holds[i] = Hold.Off
            onChange?.invoke()
        }
        return t
    }

    companion object {
        const val CTRL = 0
        const val ALT = 1
        const val SHIFT = 2
    }
}
