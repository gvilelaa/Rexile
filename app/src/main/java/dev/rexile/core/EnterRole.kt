package dev.rexile.core

/**
 * What an Enter from the screen does where it lands. Whatever depends on having sent something asks here, so that the key
 * bar and Android's keyboard can't disagree. Only [Send] is a send. When in doubt it's another one, because an Enter that's
 * wrongly taken for a send does more harm than one that isn't.
 */
enum class EnterRole {
    /** Hands an agent its message, or a line to a shell or another program that reads lines. */
    Send,

    /** With a modifier. Agents start a new line with it, and nothing says what other programs do. */
    NewLine,

    /** Answers a question, a menu or a password prompt. Another one often follows. */
    Answer,

    /** It's up to a full-screen program: vim breaks the line and less scrolls. */
    Program,
    ;

    companion object {
        /**
         * The role of [k] in a block that runs what [info] says and shows [screen], or null if it isn't a press of Enter.
         * A terminal with no [screen] yet can't have asked for a message. [fullScreen] is the alternate screen, which
         * some agents use too.
         */
        fun of(k: KeyInput, info: BlockInfo?, screen: Shown?, fullScreen: Boolean): EnterRole? = when {
            k.key != "enter" || k.action != "press" -> null
            k.ctrl || k.alt || k.shift || k.meta -> NewLine
            TypeAhead.asks(info, screen) -> Answer
            screen == null || fullScreen && info?.program?.agent != true -> Program
            else -> Send
        }

        /** Agents that start a line with Ctrl+J by default. Each was checked in the program itself, since Alt+Enter sends in Pi. */
        private val lineAgents = setOf("codex", "claude", "opencode", "pi")

        /**
         * What starts a line in the message that someone writes to the agent in [info]. Null where Return has to stay as
         * it is: in other programs, whose key for it isn't known, and while the agent asks something or signs in.
         */
        fun lineKey(info: BlockInfo?): KeyInput? {
            if (info == null || info.program.logo !in lineAgents) return null
            if (info.status?.state == ActivityState.Blocked || info.status?.kind == "auth") return null
            return KeyInput.text("j", ctrl = true)
        }
    }
}
