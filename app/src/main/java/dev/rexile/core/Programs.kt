package dev.rexile.core

/** How the app names and draws a program. Colors run from the top left to the bottom right. */
data class Program(val name: String, val glyph: String, val from: Long, val to: Long, val agent: Boolean = false)

object Programs {
    val shell = Program("Shell", "❯", 0xFF3A4750, 0xFF1D262C)
    private val unknown = Program("", "▪", 0xFF6C7A86, 0xFF434E57)

    private val byName: Map<String, Program> = buildMap {
        fun add(p: Program, vararg names: String) = names.forEach { put(it, p) }
        add(Program("Claude Code", "✳", 0xFFE58A5E, 0xFFC2522B, agent = true), "claude", "claude-code")
        add(Program("Codex", "◎", 0xFF5B6470, 0xFF23292F, agent = true), "codex")
        add(Program("Gemini", "✦", 0xFF6FA8FF, 0xFF8A5CF0, agent = true), "gemini")
        add(Program("OpenCode", "◧", 0xFF8B8378, 0xFF3D3833, agent = true), "opencode")
        add(Program("Cursor Agent", "◆", 0xFF6D7480, 0xFF2B3038, agent = true), "cursor-agent", "agent")
        add(Program("Amp", "⚡", 0xFFFF7A59, 0xFFD8372F, agent = true), "amp")
        add(Program("Copilot", "◉", 0xFF8C6BF2, 0xFF4B32B8, agent = true), "copilot")
        add(Program("Aider", "◬", 0xFF3FC389, 0xFF1A7F57, agent = true), "aider")
        add(Program("Grok", "✕", 0xFF5A5F66, 0xFF1F2226, agent = true), "grok")
        add(shell, "bash", "zsh", "fish", "sh", "nu", "pwsh", "dash", "ksh", "elvish", "xonsh", "login", "powershell")
        add(Program("Neovim", "N", 0xFF55B7D8, 0xFF2E7F4F), "nvim")
        add(Program("Vim", "V", 0xFF3FA96B, 0xFF1D6B40), "vim", "vi")
        add(Program("Helix", "H", 0xFF9A7BE8, 0xFF5B3DB3), "hx", "helix")
        add(Program("Emacs", "E", 0xFFA56DE0, 0xFF6A34A8), "emacs")
        add(Program("Nano", "n", 0xFF7C8AE8, 0xFF4250B5), "nano", "micro")
        add(Program("Git", "±", 0xFF4CCB6B, 0xFF1F8F45), "git", "lazygit", "gitui", "tig", "delta")
        add(Program("GitHub", "⎇", 0xFF6A737D, 0xFF24292E), "gh")
        add(Program("Node.js", "JS", 0xFF7CC36A, 0xFF3C8A34), "node", "nodejs")
        add(Program("Bun", "B", 0xFFF3D9B1, 0xFFC79A62), "bun")
        add(Program("Deno", "D", 0xFF59636C, 0xFF262C31), "deno")
        add(Program("pnpm", "P", 0xFFF9B13B, 0xFFD98A0B), "pnpm")
        add(Program("npm", "n", 0xFFE8605A, 0xFFB92F2C), "npm", "npx", "yarn")
        add(Program("Turborepo", "◍", 0xFFFF5FA2, 0xFF5B6CFF), "turbo")
        add(Program("Vite", "V", 0xFFA974FF, 0xFFFFB02E), "vite")
        add(Program("Python", "Py", 0xFF5B9BD5, 0xFFE3B23C), "python", "python3", "ipython", "uv")
        add(Program("Ruby", "Rb", 0xFFE4605E, 0xFF9E1F2A), "ruby", "irb", "rails")
        add(Program("Go", "Go", 0xFF5DC9E2, 0xFF1C8FB0), "go")
        add(Program("Cargo", "R", 0xFFE0925A, 0xFF9C4F22), "cargo", "rustc")
        add(Program("Docker", "▤", 0xFF4AA8F0, 0xFF1668B8), "docker", "docker-compose", "lazydocker", "podman")
        add(Program("Kubernetes", "K", 0xFF6A93F2, 0xFF2B55C4), "kubectl", "k9s", "helm")
        add(Program("Monitor", "▂▅", 0xFF5FD0A8, 0xFF1F7F78), "htop", "btop", "top", "nvtop", "glances")
        add(Program("SSH", "⇄", 0xFF7E8CA0, 0xFF3F4B5C), "ssh", "mosh", "mosh-client")
        add(Program("tmux", "▦", 0xFF61C46A, 0xFF27823A), "tmux", "tmux: client", "zellij", "screen")
        add(Program("PostgreSQL", "◗", 0xFF6C9BD2, 0xFF2F5E94), "psql", "pgcli")
        add(Program("SQLite", "▥", 0xFF63B7E6, 0xFF1F6C9C), "sqlite3")
        add(Program("Make", "⚒", 0xFFB59A78, 0xFF77583A), "make", "just", "ninja", "cmake")
        add(Program("Terraform", "◮", 0xFF9B7BF0, 0xFF5A3BC2), "terraform", "tofu")
        add(Program("Pager", "¶", 0xFF9AA5AE, 0xFF5B666F), "less", "more", "man", "bat")
        add(Program("Files", "▣", 0xFFF2C14E, 0xFFC98A12), "yazi", "ranger", "nnn", "lf")
    }

    fun find(info: BlockInfo?): Program {
        info ?: return shell
        info.status?.app?.let { lookup(it)?.let { p -> return p } }
        val p = info.process ?: return shell
        // An interpreter says less than the script it runs, as with an npm-installed agent.
        p.script?.substringAfterLast('/')?.substringBeforeLast('.')?.let { lookup(it)?.let { q -> return q } }
        lookup(p.name)?.let { return it }
        val name = p.name.ifEmpty { p.path.substringAfterLast('/') }
        return if (name.isEmpty()) shell else unknown.copy(name = name, glyph = name.take(1).uppercase())
    }

    private fun lookup(s: String) = byName[s.lowercase().removePrefix("-").removeSuffix(".exe")]
}

fun activityLabel(s: ActivityState, kind: String? = null): String = when (s) {
    ActivityState.Working -> "Working"
    ActivityState.Blocked -> when (kind) {
        "permission" -> "Needs approval"
        "question" -> "Has a question"
        "auth" -> "Needs sign-in"
        else -> "Waiting on you"
    }
    ActivityState.Done -> "Done"
    ActivityState.Error -> "Failed"
    ActivityState.Idle -> "Idle"
}

fun ago(at: Long, now: Long = System.currentTimeMillis()): String {
    if (at <= 0) return ""
    val s = (now - at) / 1000
    return when {
        s < 60 -> "now"
        s < 3600 -> "${s / 60}m"
        s < 86400 -> "${s / 3600}h"
        else -> "${s / 86400}d"
    }
}
