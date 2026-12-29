package dev.rexile.ui

import dev.rexile.core.ServerOs

/**
 * Rows for command-line programs that aren't agents. The most used key comes first, because only the first few fit
 * on a phone without scrolling. Nothing here deletes, pushes or applies with one tap.
 */
internal object ToolKeys {
    private val stop = key("^C", "ctrl+c", note = "stop")
    private val eof = key("^D", "ctrl+d", note = "exit")
    private val clear = key("^L", "ctrl+l", note = "clear")
    private val again = key("↑↵", "up", "enter", note = "again")
    private val quit = text("q", note = "quit")
    private val enter = key("↵", "enter")
    private val esc = key("esc", "escape")
    private val space = key("space", "space")
    private val help = text("?", note = "help")

    /** Something is running and reading little: stop it, pause it or answer it. */
    val running = listOf(stop, text("y"), text("n"), enter, key("^Z", "ctrl+z", note = "pause"), key("^D", "ctrl+d", note = "EOF"), quit, clear)

    // The shell. These are readline's combos, which bash, zsh and fish share.

    private val interruptKey = key("^C", "ctrl+c")
    private val search = key("^R", "ctrl+r", note = "history")
    private val shellMarks = listOf(text("|"), text("-"), text("/"), text("~"), text(" && ", "&&"))
    private val shellEditing = listOf(
        key("^A", "ctrl+a", note = "start"), key("^E", "ctrl+e", note = "end"), key("^W", "ctrl+w", note = "del word"), key("^U", "ctrl+u", note = "del line"),
        key("^K", "ctrl+k", note = "del rest"), key("^Y", "ctrl+y", note = "yank"), key("M-.", "alt+.", note = "last arg"), key("^L", "ctrl+l", note = "clear"),
        key("^D", "ctrl+d", note = "exit"), key("^Z", "ctrl+z", note = "pause"),
    )

    // PowerShell has no ^A to the start of the line, ^E, ^U or ^D, and Escape clears the line. Older ones lack &&.
    private val powershell = listOf(
        key("^R", "ctrl+r", note = "history"), key("^C", "ctrl+c"), key("esc", "escape", note = "clear"), text("|"), text("~"), text("\\"), text("-"), text("; ", ";"),
        key("^L", "ctrl+l"), key("^W", "ctrl+w"),
    )

    /** The keys of a shell. [atPrompt] is false for a script, or a shell on the far side of ssh. */
    fun shell(os: ServerOs, atPrompt: Boolean): List<Suggestion> = when {
        os == ServerOs.Windows -> if (atPrompt) powershell.take(2) + again + powershell.drop(2) else powershell
        atPrompt -> listOf(interruptKey, again, search) + shellMarks + shellEditing
        else -> listOf(interruptKey, search) + shellMarks + shellEditing
    }

    // Git.

    /** git itself is in front when it asks about each hunk, or while it talks to a remote. */
    private val git = listOf(text("y", note = "yes"), text("n", note = "no"), text("q", note = "quit"), text("a", note = "all"), text("d", note = "skip file"), text("s", note = "split"), text("e", note = "edit"), help, enter, stop)
    private val lazygit = listOf(
        space.copy(note = "stage"), text("c", note = "commit"), text("a", note = "all"), text("P", note = "push"), text("p", note = "pull"), enter, esc,
        text("["), text("]"), text("z", note = "undo"), help, quit,
    )
    private val tig = listOf(quit, enter, text("/"), text("n"), text("s", note = "status"), text("u", note = "stage"), text("!", note = "revert"), text("R", note = "refresh"), help)
    private val gitui = listOf(enter, esc, key("tab", "tab"), text("1"), text("2"), text("3"), text("4"), text("5"), quit)
    private val gh = listOf(enter, text("y"), text("n"), space.copy(note = "select"), esc, stop, quit)

    // Editors. Escape comes first in the modal ones, so a command works from insert mode too.

    private fun vi(t: String, note: String? = null) = Suggestion(t, listOf(Suggestion.Press("escape"), Suggestion.Type(t)) + if (t.startsWith(":")) listOf(Suggestion.Press("enter")) else emptyList(), note)

    private val vim = listOf(
        vi(":w"), vi(":wq"), vi(":q"), vi("u", "undo"), vi(":q!"), vi("/"), key("^R", "ctrl+r", note = "redo"), vi("gg"), vi("G"), vi("dd"), vi("yy"), vi("p"),
        vi(":cq", "abort"), key("^W", "ctrl+w"),
    )
    private val helix = listOf(vi(":w"), vi(":wq"), vi(":q"), vi("u", "undo"), vi(":q!"), vi("/"), vi("U", "redo"), vi("gg"), vi("ge", "end"), vi(":cq!", "abort"))
    private val nano = listOf(
        key("^O", "ctrl+o", note = "save"), key("^X", "ctrl+x", note = "exit"), key("^W", "ctrl+w", note = "find"), key("^K", "ctrl+k", note = "cut"),
        key("^U", "ctrl+u", note = "paste"), key("M-U", "alt+u", note = "undo"), key("^\\", "ctrl+\\", note = "replace"), key("^G", "ctrl+g", note = "help"),
    )
    private val emacs = listOf(
        key("C-x C-s", "ctrl+x", "ctrl+s", note = "save"), key("C-g", "ctrl+g", note = "cancel"), key("C-x C-c", "ctrl+x", "ctrl+c", note = "exit"), key("C-/", "ctrl+/", note = "undo"), key("C-s", "ctrl+s", note = "find"),
        key("M-x", "alt+x"), key("C-k", "ctrl+k"), key("C-y", "ctrl+y"), key("C-x C-f", "ctrl+x", "ctrl+f", note = "open"),
    )
    private val micro = listOf(
        key("^S", "ctrl+s", note = "save"), key("^Q", "ctrl+q", note = "quit"), key("^Z", "ctrl+z", note = "undo"), key("^Y", "ctrl+y", note = "redo"),
        key("^F", "ctrl+f", note = "find"), key("^K", "ctrl+k", note = "cut line"), key("^E", "ctrl+e", note = "command"),
    )

    // Viewers, files and monitors.

    private val pager = listOf(quit, space, text("/"), text("n"), text("b", note = "back"), text("G", note = "end"), text("g", note = "top"), text("N"), text("F", note = "follow"))
    private val yazi = listOf(quit, enter, space.copy(note = "select"), text("y", note = "copy"), text("x", note = "cut"), text("p", note = "paste"), text("a", note = "create"), text("r", note = "rename"), text("."), text("/"), help)
    private val ranger = listOf(quit, space.copy(note = "select"), text("yy", note = "copy"), text("dd", note = "cut"), text("pp", note = "paste"), text("zh", note = "hidden"), text("/"), text("i", note = "view"), help)
    private val files = listOf(quit, enter, space.copy(note = "select"), text("."), text("/"), help)

    private val htop = listOf(quit, key("F6", "f6", note = "sort"), key("F4", "f4", note = "filter"), key("F3", "f3", note = "find"), key("F5", "f5", note = "tree"), key("F9", "f9", note = "kill"), text("u", note = "user"), space.copy(note = "tag"), help)
    private val btop = listOf(quit, text("f", note = "filter"), text("e", note = "tree"), key("esc", "escape", note = "menu"), text("1"), text("2"), text("3"), text("4"), text("p", note = "preset"), text("+"), text("-"), help)
    private val top = listOf(quit, text("M", note = "memory"), text("P", note = "cpu"), text("1", note = "cores"), text("c", note = "command"), text("H", note = "threads"), text("k", note = "kill"), text("h", note = "help"))
    private val monitor = listOf(quit, text("h", note = "help"), stop)
    private val k9s = listOf(
        text(":"), text("/"), enter, key("esc", "escape", note = "back"), text("l", note = "logs"), text("d", note = "describe"), text("y", note = "yaml"),
        text("s", note = "shell"), text("0", note = "all ns"), help, line(":q", note = "quit"),
    )
    private val lazydocker = listOf(enter, esc, text("["), text("]"), text("x", note = "menu"), text("/"), quit)

    // Multiplexers, each with its own prefix.

    private val tmux = listOf("n" to "next", "[" to "scroll", "c" to "new", "d" to "detach", "p" to "previous", "z" to "zoom", "%" to "split →", "\"" to "split ↓", "o" to "pane", "w" to "list")
        .map { (k, note) -> key("^B $k", "ctrl+b", k, note = note) }
    private val screen = listOf("n" to "next", "[" to "scroll", "c" to "new", "d" to "detach", "p" to "previous", "\"" to "list").map { (k, note) -> key("^A $k", "ctrl+a", k, note = note) }
    private val zellij = listOf(
        key("^P", "ctrl+p", note = "panes"), key("^T", "ctrl+t", note = "tabs"), key("^S", "ctrl+s", note = "scroll"), key("^O", "ctrl+o", note = "session"),
        key("^N", "ctrl+n", note = "resize"), key("^G", "ctrl+g", note = "lock"), text("n", note = "new"), text("d", note = "down/detach"), enter, esc,
    )

    // Databases and languages that read a line at a time. Only their own short commands, which work like shortcuts.

    private val lineKeys = listOf(key("^R", "ctrl+r", note = "history"), stop, key("^D", "ctrl+d", note = "exit"), key("^L", "ctrl+l", note = "clear"))
    private val psql = listOf(line("\\dt", note = "tables"), text("\\d ", note = "describe")) + lineKeys + listOf(line("\\x", note = "expanded"), line("\\l", note = "databases"), line("\\q", note = "quit"))
    private val sqlite = listOf(line(".tables"), text(".schema ", ".schema"), line(".quit")) + lineKeys
    private val mysql = listOf(text(";"), text("\\G", note = "vertical"), text("\\c", note = "cancel")) + lineKeys
    private val pythonRepl = listOf(text("    ", "⇥4", "indent")) + lineKeys
    private val ipython = listOf(text("?", note = "docs"), key("M-↵", "alt+enter", note = "run")) + lineKeys
    private val nodeRepl = listOf(line(".editor"), line(".break"), line(".exit")) + lineKeys
    private val iex = listOf(key("^C ^C", "ctrl+c", "ctrl+c", note = "quit"), key("^L", "ctrl+l", note = "clear"))
    private val ghci = listOf(line(":r", note = "reload"), text(":t ", note = "type"), line(":q", note = "quit")) + lineKeys
    private val julia = listOf(text("?", note = "help"), text("]", note = "packages"), text(";", note = "shell")) + lineKeys
    private val chat = listOf(text("\"\"\"", note = "multiline"), stop, key("^D", "ctrl+d", note = "exit"), line("/?", note = "help"), line("/bye", note = "exit"))

    // Dev servers, test watchers and builds.

    /** What Vite reads, a letter and Return. */
    private val vite = listOf(line("r", "r ↵", "restart"), line("o", "o ↵", "open"), stop, line("u", "u ↵", "urls"), line("c", "c ↵", "clear"), line("h", "h ↵", "help"), line("q", "q ↵", "quit"))
    private val server = listOf(stop, enter, clear)
    private val testWatch = listOf(text("a", note = "all"), text("f", note = "failed"), enter.copy(note = "rerun"), text("p", note = "file"), text("t", note = "name"), text("u", note = "snapshots"), quit, stop)
    private val flutter = listOf(text("r", note = "reload"), text("R", note = "restart"), text("q", note = "quit"), text("p", note = "paint"), text("o", note = "platform"), text("c", note = "clear"), text("h", note = "help"), text("d", note = "detach"))
    private val expo = listOf(text("r", note = "reload"), text("a", note = "Android"), text("i", note = "iOS"), text("w", note = "web"), text("m", note = "menu"), text("j", note = "debugger"), help, stop)
    private val wrangler = listOf(text("b", note = "browser"), text("d", note = "devtools"), text("c", note = "clear"), text("x", note = "exit"), stop)

    // Tools that run for a while and may ask before they act. A "yes" is typed and left for Return to confirm.

    private val install = listOf(stop, text("y", note = "yes"), text("n", note = "no"), enter.copy(note = "default"), key("↓", "down"), space.copy(note = "select"))
    private val plan = listOf(text("yes"), text("no"), enter, stop, key("↑", "up"), key("↓", "down"))
    private val docker = listOf(stop, key("^P ^Q", "ctrl+p", "ctrl+q", note = "detach"), eof, enter, key("^L", "ctrl+l", note = "clear"))
    private val remote = listOf(stop, eof, enter, key("^L", "ctrl+l", note = "clear"))
    /** ssh reads ~. only at the start of a line, so a Return goes first. */
    private val disconnect = Suggestion("~.", listOf(Suggestion.Press("enter"), Suggestion.Type("~.")), "disconnect")

    /** The row for [command], which is one of the programs that [logo] names. [repl] means it was started without a script. */
    fun of(logo: String?, command: String?, task: String?, repl: Boolean, os: ServerOs): List<Suggestion> {
        when (task) {
            "test" -> return testWatch
            "dev", "start", "serve", "preview", "watch" -> return server
        }
        return when (logo) {
            "git" -> when (command) {
                "lazygit" -> lazygit
                "tig" -> tig
                "gitui" -> gitui
                else -> git
            }
            "github", "gitlab" -> gh
            "gitchanges", "hunk", "butler", "jj" -> pager
            "vim", "neovim" -> vim
            "helix", "kakoune" -> helix
            "nano" -> nano
            "emacs" -> emacs
            "micro" -> micro
            "pager", "bat", "delta", "log" -> pager
            "yazi" -> yazi
            "files" -> when (command) {
                "ranger" -> ranger
                else -> files
            }
            "htop" -> htop
            "btop" -> btop
            "top" -> top
            "monitor" -> monitor
            "k9s" -> k9s
            "docker", "podman" -> if (command == "lazydocker") lazydocker else docker
            "tmux" -> when (command) {
                "zellij" -> zellij
                "screen" -> screen
                else -> tmux
            }
            "ssh" -> shell(os, atPrompt = false) + disconnect
            "android", "kubernetes" -> remote
            "postgres" -> if (command == "postgres") server else psql
            "sqlite", "duckdb" -> sqlite
            "mysql", "mariadb" -> if (command == "mariadbd") server else mysql
            "redis" -> if (command == "redis-server") server else lineKeys
            "mongodb" -> if (command == "mongod") server else lineKeys
            "python" -> if (command == "ipython") ipython else if (repl) pythonRepl else running
            "node" -> if (repl) nodeRepl else running
            "ruby" -> if (command == "irb" || repl && command == "ruby") lineKeys else running
            "rubyonrails" -> lineKeys
            "elixir" -> if (command == "iex" || command == "mix") iex else running
            "haskell" -> if (command == "cabal") running else ghci
            "julia" -> if (repl) julia else running
            "ollama", "llama-cpp" -> if (command == "llama-server") server else chat
            "vite", "vite-plus" -> vite
            "jest", "vitest" -> testWatch
            "next", "nuxt", "astro", "angular", "svelte", "storybook", "webpack", "nginx", "caddy", "grafana", "prometheus", "minio" -> server
            "flutter" -> flutter
            "expo" -> expo
            "cloudflare" -> wrangler
            "npm", "pnpm", "yarn", "bun", "homebrew", "uv", "composer", "poetry", "anaconda", "pixi" -> install
            "terraform", "opentofu", "pulumi" -> plan
            else -> running
        }
    }
}
