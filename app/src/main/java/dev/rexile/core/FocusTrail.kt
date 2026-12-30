package dev.rexile.core

/** A pane, and where it was last seen. */
data class PanePlace(val sessionId: String, val tabId: String, val blockId: String)

/**
 * Finds the pane to show to someone who follows the computer. The server has one focus for each session, shared by every
 * client, and it names neither the client that moved it nor the session that a client is showing. So within a session
 * the focus itself is the answer, and another session only counts once its focus moves.
 */
class FocusTrail {
    /** The session whose focus moved last, if that has been seen. */
    var session: String? = null
        private set

    private var spot: PanePlace? = null

    /** Notes where the focus moved between two readings of one connection, unless this app moved it, as [own] tells. */
    fun moved(before: Map<String, SessionView>, after: Map<String, SessionView>, own: (String) -> Boolean) {
        val ids = after.values.filter { now -> before[now.id]?.let { it !== now && left(it, now) } == true }
            .filterNot { v -> v.tabs.firstOrNull { it.id == v.activeTab }?.focusedBlock?.let(own) == true }.map { it.id }
        // With two at once there's no telling which came last.
        if (ids.size == 1) session = ids.single()
    }

    /** Where to be, coming from [block], or null when there's nothing to go by. With [wide], other tabs and sessions count. */
    fun target(views: Map<String, SessionView>, block: String, wide: Boolean): PanePlace? {
        // A pane that closed leaves its tab behind, which is where the focus goes on.
        val here = find(views, block)?.also { spot = it } ?: spot?.takeIf { it.blockId == block } ?: return null
        return if (wide) (views[session] ?: views[here.sessionId])?.let(::focus)
        else views[here.sessionId]?.tabs?.firstOrNull { it.id == here.tabId }?.let { focus(here.sessionId, it) }
    }

    private companion object {
        fun find(views: Map<String, SessionView>, block: String): PanePlace? {
            for (s in views.values) for (t in s.tabs) if (t.panes.any { it.blockId == block }) return PanePlace(s.id, t.id, block)
            return null
        }

        fun focus(s: SessionView): PanePlace? = s.tabs.firstOrNull { it.id == s.activeTab }?.let { focus(s.id, it) }

        /** Files and viewers have no terminal to show, so nobody is taken there. */
        fun focus(sessionId: String, tab: Tab): PanePlace? =
            tab.panes.firstOrNull { it.blockId == tab.focusedBlock && it.isTerminal && it.unavailable == null && !it.minimized }?.let { PanePlace(sessionId, tab.id, it.blockId) }

        /** Whether the focus went from one pane to another. When a pane closes, its focus lands somewhere with nobody there. */
        fun left(before: SessionView, now: SessionView): Boolean {
            val old = before.tabs.firstOrNull { it.id == before.activeTab }?.focusedBlock ?: return false
            val new = now.tabs.firstOrNull { it.id == now.activeTab }?.focusedBlock ?: return false
            return new != old && now.tabs.any { t -> t.panes.any { it.blockId == old } }
        }
    }
}
