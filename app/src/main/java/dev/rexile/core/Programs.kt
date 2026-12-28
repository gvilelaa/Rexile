package dev.rexile.core

/** How the app names and draws a program. Colors run from the top left to the bottom right. */
data class Program(
    val name: String, val glyph: String, val from: Long, val to: Long, val agent: Boolean = false,
    /** The mark to draw in place of the glyph, by its name in Logos. */
    val logo: String? = null,
)

object Programs {
    val shell = Program("Shell", "❯", 0xFF4A505A, 0xFF22262D)
    private val unknown = Program("", "▪", 0xFF6C7A86, 0xFF434E57)

    private val byName: Map<String, Program> = buildMap {
        fun add(p: Program, vararg names: String) = names.forEach { put(it, p) }
        add(Program("Claude Code", "✳", 0xFFE8805A, 0xFFD0572C, agent = true, logo = "claude"), "claude", "claude-code")
        add(Program("Codex", "◎", 0xFF5B6470, 0xFF23292F, agent = true), "codex")
        add(Program("Gemini", "✦", 0xFF5B8DF6, 0xFF7B5BE8, agent = true, logo = "gemini"), "gemini")
        add(Program("OpenCode", "◧", 0xFF4A4744, 0xFF23211F, agent = true, logo = "opencode"), "opencode")
        add(Program("Cursor Agent", "◆", 0xFF3B3F47, 0xFF17191D, agent = true, logo = "cursor"), "cursor-agent", "agent")
        add(Program("Amp", "⚡", 0xFFFF6A4A, 0xFFD8372F, agent = true, logo = "amp"), "amp")
        add(Program("Copilot", "◉", 0xFF8C6BF2, 0xFF4B32B8, agent = true, logo = "copilot"), "copilot")
        add(Program("Aider", "◬", 0xFF3FC389, 0xFF1A7F57, agent = true), "aider")
        add(Program("Grok", "✕", 0xFF3E4248, 0xFF131518, agent = true, logo = "grok"), "grok")
        add(shell, "bash", "zsh", "fish", "sh", "nu", "pwsh", "dash", "ksh", "elvish", "xonsh", "login", "powershell")
        add(Program("Neovim", "N", 0xFF1BA9DC, 0xFF0C7FB3, logo = "neovim"), "nvim")
        add(Program("Vim", "V", 0xFF2FA35C, 0xFF157A3C, logo = "vim"), "vim", "vi")
        add(Program("Helix", "H", 0xFF8C6CE0, 0xFF5B3DB3, logo = "helix"), "hx", "helix")
        add(Program("Emacs", "E", 0xFF9A63D8, 0xFF6A34A8, logo = "emacs"), "emacs")
        add(Program("Nano", "n", 0xFF7C5CE0, 0xFF4B2FB0, logo = "nano"), "nano", "micro")
        add(Program("Git", "±", 0xFFF4633F, 0xFFD63F20, logo = "git"), "git", "lazygit", "gitui", "tig", "delta")
        add(Program("GitHub", "⎇", 0xFF4A5159, 0xFF1F2429, logo = "github"), "gh")
        add(Program("Node.js", "JS", 0xFF62B34E, 0xFF2F7D32, logo = "node"), "node", "nodejs")
        add(Program("Bun", "B", 0xFFF2A5C4, 0xFFD9709C, logo = "bun"), "bun")
        add(Program("Deno", "D", 0xFF3E444C, 0xFF15181C, logo = "deno"), "deno")
        add(Program("pnpm", "P", 0xFFF9AD00, 0xFFE08A00, logo = "pnpm"), "pnpm")
        add(Program("npm", "n", 0xFFE04A47, 0xFFB5201F, logo = "npm"), "npm", "npx")
        add(Program("Turborepo", "◍", 0xFFF0408A, 0xFFA22FD8, logo = "turborepo"), "turbo")
        add(Program("Vite", "V", 0xFF8F63FF, 0xFF5E35E0, logo = "vite"), "vite")
        add(Program("Python", "Py", 0xFF4B8BC8, 0xFF2C5F96, logo = "python"), "python", "python3", "ipython")
        add(Program("Ruby", "Rb", 0xFFE0504A, 0xFFA31C1C, logo = "ruby"), "ruby", "irb", "rails")
        add(Program("Go", "Go", 0xFF2BBCE0, 0xFF0088B5, logo = "go"), "go")
        add(Program("Cargo", "R", 0xFFD9743F, 0xFF9C4418, logo = "rust"), "cargo", "rustc")
        add(Program("Docker", "▤", 0xFF3FA2FF, 0xFF0F66E8, logo = "docker"), "docker", "docker-compose", "lazydocker", "podman")
        add(Program("Kubernetes", "K", 0xFF5A8BF0, 0xFF2C5CD6, logo = "kubernetes"), "kubectl", "k9s")
        add(Program("htop", "▂▅", 0xFF3FAF6B, 0xFF14703A, logo = "htop"), "htop")
        add(Program("Vercel", "▲", 0xFF3A3D42, 0xFF0C0D0F, logo = "vercel"), "vercel")
        add(Program("Next.js", "N", 0xFF3A3D42, 0xFF0C0D0F, logo = "next"), "next", "next-server")
        add(Program("uv", "uv", 0xFF9E5BE8, 0xFF5B2BB0, logo = "uv"), "uv", "uvx")
        add(Program("Redis", "R", 0xFFFF5A4A, 0xFFC92A1C, logo = "redis"), "redis-cli", "redis-server")
        add(Program("MySQL", "M", 0xFF4F93B8, 0xFF1F5F86, logo = "mysql"), "mysql", "mariadb")
        add(Program("Zig", "Z", 0xFFF7A83F, 0xFFD97A0A, logo = "zig"), "zig")
        add(Program("Swift", "S", 0xFFFF7A4D, 0xFFE8431F, logo = "swift"), "swift")
        add(Program("PHP", "P", 0xFF8A92C8, 0xFF565E9A, logo = "php"), "php", "composer")
        add(Program("Java", "J", 0xFFE0823F, 0xFFB0501A, logo = "java"), "java")
        add(Program("Gradle", "G", 0xFF3A6A78, 0xFF0F3440, logo = "gradle"), "gradle", "gradlew")
        add(Program("Helm", "H", 0xFF4A62D8, 0xFF1F2F9A, logo = "helm"), "helm")
        add(Program("Ansible", "A", 0xFFF0504A, 0xFFB81410, logo = "ansible"), "ansible", "ansible-playbook")
        add(Program("Just", "j", 0xFF4A4F57, 0xFF1D2024, logo = "just"), "just")
        add(Program("CMake", "C", 0xFF4A8AD0, 0xFF1C4F92, logo = "cmake"), "cmake")
        add(Program("Yarn", "y", 0xFF4FA3D0, 0xFF1F6FA0, logo = "yarn"), "yarn")
        add(Program("Monitor", "▂▅", 0xFF5FD0A8, 0xFF1F7F78), "btop", "top", "nvtop", "glances")
        add(Program("SSH", "⇄", 0xFF7E8CA0, 0xFF3F4B5C), "ssh", "mosh", "mosh-client")
        add(Program("tmux", "▦", 0xFF4DBB5A, 0xFF1E8A33, logo = "tmux"), "tmux", "tmux: client", "zellij", "screen")
        add(Program("PostgreSQL", "◗", 0xFF5A8FC8, 0xFF2F5E94, logo = "postgres"), "psql", "pgcli")
        add(Program("SQLite", "▥", 0xFF3FA3DC, 0xFF0F6AA3, logo = "sqlite"), "sqlite3")
        add(Program("Make", "⚒", 0xFFA98A66, 0xFF6F5236, logo = "make"), "make", "ninja")
        add(Program("Terraform", "◮", 0xFF9468EC, 0xFF5C35C8, logo = "terraform"), "terraform", "tofu")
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
