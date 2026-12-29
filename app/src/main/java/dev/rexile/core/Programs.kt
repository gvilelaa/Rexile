package dev.rexile.core

import dev.rexile.R

/** How the app names and draws a program. Colors run from the top left to the bottom right. */
data class Program(
    val name: String, val glyph: String, val from: Long, val to: Long, val agent: Boolean = false,
    /** Stable program identifier. Also names the vector in Logos for programs without a tile. */
    val logo: String? = null,
    val tile: Int? = null,
)

object Programs {
    val shell = Program("Shell", "❯", 0xFF4A505A, 0xFF22262D, tile = R.drawable.program_shell)
    private val unknown = Program("", "▪", 0xFF6C7A86, 0xFF434E57)

    private val byName: Map<String, Program> = buildMap {
        fun add(p: Program, vararg names: String) = names.forEach { put(it, p) }
        fun tile(name: String, id: String, drawable: Int, vararg aliases: String, agent: Boolean = false) {
            add(Program(name, "", shell.from, shell.to, agent, id, drawable), *aliases)
        }
        tile("Pi", "pi", R.drawable.program_pi, "pi", "pi-coding-agent", "pi-agent", agent = true)
        tile("Claude Code", "claude", R.drawable.program_claude_code, "claude-code", "claude code", "@anthropic-ai/claude-code", agent = true)
        tile("Codex", "codex", R.drawable.program_codex, "codex", "codex-cli", "openai-codex", "openai.codex", "@openai/codex", agent = true)
        tile("Gemini", "gemini", R.drawable.program_gemini, "gemini", "gemini-cli", agent = true)
        tile("OpenCode", "opencode", R.drawable.program_opencode, "opencode", "opencode-ai", agent = true)
        tile("Cursor Agent", "cursor", R.drawable.program_cursor, "cursor-agent", "agent", "cursor", agent = true)
        tile("Amp", "amp", R.drawable.program_amp, "amp", "amp-cli", agent = true)
        tile("Copilot", "copilot", R.drawable.program_copilot, "copilot", "github-copilot", "github-copilot-cli", "copilot-cli", "gh-copilot", agent = true)
        add(Program("Aider", "◬", 0xFF3FC389, 0xFF1A7F57, agent = true, logo = "aider"), "aider", "aider-chat")
        tile("Grok", "grok", R.drawable.program_grok, "grok", agent = true)
        add(shell, "shell", "sh", "pwsh", "dash", "ksh", "elvish", "xonsh", "login", "powershell")
        tile("Neovim", "neovim", R.drawable.program_neovim, "nvim", "neovim")
        tile("Vim", "vim", R.drawable.program_vim, "vim", "vi")
        tile("Helix", "helix", R.drawable.program_hx, "hx", "helix")
        tile("Emacs", "emacs", R.drawable.program_emacs, "emacs", "emacsclient")
        tile("Nano", "nano", R.drawable.program_nano, "nano")
        tile("Git", "git", R.drawable.program_git, "git", "git-remote-https", "git-remote-http", "git-upload-pack", "git-receive-pack", "lazygit", "gitui", "tig")
        tile("GitHub", "github", R.drawable.program_github, "gh", "github", "github-cli")
        tile("Node.js", "node", R.drawable.program_node, "node", "nodejs")
        tile("Bun", "bun", R.drawable.program_bun, "bun")
        add(Program("Deno", "D", 0xFF3E444C, 0xFF15181C, logo = "deno"), "deno")
        tile("pnpm", "pnpm", R.drawable.program_pnpm, "pnpm", "pnpx")
        add(Program("npm", "n", 0xFFE04A47, 0xFFB5201F, logo = "npm"), "npm", "npx", "npm-cli", "npx-cli")
        tile("Turborepo", "turborepo", R.drawable.program_turborepo, "turbo", "turborepo")
        tile("Vite", "vite", R.drawable.program_vite, "vite")
        tile("Python", "python", R.drawable.program_python, "python", "python3", "ipython")
        tile("Ruby", "ruby", R.drawable.program_ruby, "ruby", "irb", "gem", "bundle")
        tile("Go", "go", R.drawable.program_go, "go", "golang")
        tile("Cargo", "rust", R.drawable.program_rust, "cargo", "rustc", "rust", "rustup")
        tile("Docker", "docker", R.drawable.program_docker, "docker", "docker-compose", "lazydocker")
        tile("Kubernetes", "kubernetes", R.drawable.program_kube, "kubectl", "kube", "minikube", "k3s")
        tile("htop", "htop", R.drawable.program_htop, "htop")
        tile("Vercel", "vercel", R.drawable.program_vercel, "vercel")
        add(Program("Next.js", "N", 0xFF3A3D42, 0xFF0C0D0F, logo = "next"), "next", "next-server")
        tile("uv", "uv", R.drawable.program_uv, "uv", "uvx")
        tile("Redis", "redis", R.drawable.program_redis, "redis-cli", "redis-server", "redis")
        add(Program("MySQL", "M", 0xFF4F93B8, 0xFF1F5F86, logo = "mysql"), "mysql")
        tile("Zig", "zig", R.drawable.program_zig, "zig")
        tile("Swift", "swift", R.drawable.program_swift, "swift")
        tile("PHP", "php", R.drawable.program_php, "php")
        add(Program("Java", "J", 0xFFE0823F, 0xFFB0501A, logo = "java"), "java")
        tile("Gradle", "gradle", R.drawable.program_gradle, "gradle", "gradlew")
        add(Program("Helm", "H", 0xFF4A62D8, 0xFF1F2F9A, logo = "helm"), "helm")
        add(Program("Ansible", "A", 0xFFF0504A, 0xFFB81410, logo = "ansible"), "ansible", "ansible-playbook")
        add(Program("Just", "j", 0xFF4A4F57, 0xFF1D2024, logo = "just"), "just")
        add(Program("CMake", "C", 0xFF4A8AD0, 0xFF1C4F92, logo = "cmake"), "cmake")
        add(Program("Yarn", "y", 0xFF4FA3D0, 0xFF1F6FA0, logo = "yarn"), "yarn", "yarnpkg")
        add(Program("Monitor", "▂▅", 0xFF5FD0A8, 0xFF1F7F78, logo = "monitor"), "nvtop", "glances")
        add(Program("SSH", "⇄", 0xFF7E8CA0, 0xFF3F4B5C, logo = "ssh"), "ssh", "mosh", "mosh-client")
        add(Program("tmux", "▦", 0xFF4DBB5A, 0xFF1E8A33, logo = "tmux"), "tmux", "tmux: client", "zellij", "screen")
        tile("PostgreSQL", "postgres", R.drawable.program_postgres, "psql", "pgcli", "postgres")
        tile("SQLite", "sqlite", R.drawable.program_sqlite, "sqlite3", "sqlite")
        add(Program("Make", "⚒", 0xFFA98A66, 0xFF6F5236, logo = "make"), "make", "ninja")
        tile("Terraform", "terraform", R.drawable.program_terraform, "terraform")
        add(Program("Pager", "¶", 0xFF9AA5AE, 0xFF5B666F, logo = "pager"), "less", "more", "man")
        add(Program("Files", "▣", 0xFFF2C14E, 0xFFC98A12, logo = "files"), "ranger", "nnn", "lf")
        tile("Elixir", "elixir", R.drawable.program_elixir, "elixir", "iex", "mix")
        tile("Nextflow", "nextflow", R.drawable.program_nextflow, "nextflow")
        tile("Ollama", "ollama", R.drawable.program_ollama, "ollama")
        add(Program("Cline", "C", 0xFF454850, 0xFF32353A, agent = true, logo = "cline"), "cline")
        add(Program("Qwen", "Q", 0xFF082DFF, 0xFF0621BA, agent = true, logo = "qwen"), "qwen", "qwen-code")
        add(Program("Windsurf", "W", 0xFF454850, 0xFF32353A, agent = true, logo = "windsurf"), "windsurf")
        add(Program("Zed", "Z", 0xFF084CCF, 0xFF063797, logo = "zedindustries"), "zed", "zeditor")
        tile("GitLab", "gitlab", R.drawable.program_gitlab, "glab", "gitlab")
        tile("Homebrew", "homebrew", R.drawable.program_brew, "brew")
        add(Program("Composer", "C", 0xFF885630, 0xFF633F23, logo = "composer"), "composer")
        tile("Podman", "podman", R.drawable.program_podman, "podman", "podman-compose")
        add(Program("MariaDB", "M", 0xFF003545, 0xFF002732, logo = "mariadb"), "mariadb", "mariadbd")
        add(Program("Ruby on Rails", "R", 0xFFD30001, 0xFF9A0001, logo = "rubyonrails"), "rails")
        add(Program("TypeScript", "T", 0xFF3178C6, 0xFF245891, logo = "typescript"), "tsc", "tsserver", "ts-node", "tsx")
        add(Program("Angular", "A", 0xFF454850, 0xFF32353A, logo = "angular"), "ng")
        add(Program("Astro", "A", 0xFFBC52EE, 0xFF893CAE, logo = "astro"), "astro")
        add(Program("Nuxt", "N", 0xFF00CA77, 0xFF009357, logo = "nuxt"), "nuxt", "nuxi")
        add(Program("Svelte", "S", 0xFFFF3E00, 0xFFBA2D00, logo = "svelte"), "svelte-kit")
        add(Program("Storybook", "S", 0xFFFF4785, 0xFFBA3461, logo = "storybook"), "storybook")
        add(Program("Webpack", "W", 0xFF6BA3BE, 0xFF4E778A, logo = "webpack"), "webpack", "webpack-cli")
        add(Program("Jest", "J", 0xFFC21325, 0xFF8E0E1B, logo = "jest"), "jest")
        add(Program("Vitest", "V", 0xFF00CD5D, 0xFF009544, logo = "vitest"), "vitest")
        add(Program("Biome", "B", 0xFF5EA1F4, 0xFF4576B2, logo = "biome"), "biome")
        add(Program("ESLint", "E", 0xFF4B32C3, 0xFF37248E, logo = "eslint"), "eslint")
        add(Program("Prettier", "P", 0xFFC89632, 0xFF926D25, logo = "prettier"), "prettier")
        add(Program("esbuild", "e", 0xFFC19D00, 0xFF8D7200, logo = "esbuild"), "esbuild")
        add(Program("n8n", "n", 0xFFE5829A, 0xFFA75F71, logo = "n8n"), "n8n")
        tile("Flutter", "flutter", R.drawable.program_flutter, "flutter")
        tile("Dart", "dart", R.drawable.program_dart, "dart")
        tile("Android", "android", R.drawable.program_android, "adb", "fastboot", "android")
        tile("Jupyter", "jupyter", R.drawable.program_jupyter, "jupyter", "jupyter-lab", "jupyter-notebook")
        add(Program("Anaconda", "A", 0xFF44A833, 0xFF327B25, logo = "anaconda"), "conda")
        add(Program("Poetry", "P", 0xFF5EA1F4, 0xFF4576B2, logo = "poetry"), "poetry")
        add(Program("Pytest", "P", 0xFF0A9EDC, 0xFF0773A1, logo = "pytest"), "pytest", "py.test")
        add(Program("Lua", "L", 0xFF000080, 0xFF00005D, logo = "lua"), "lua", "luajit")
        add(Program("Haskell", "H", 0xFF5D4F85, 0xFF443A61, logo = "haskell"), "ghc", "ghci", "cabal")
        add(Program("OCaml", "O", 0xFFEC6813, 0xFFAC4C0E, logo = "ocaml"), "ocaml", "ocamlc")
        tile("Julia", "julia", R.drawable.program_julia, "julia")
        add(Program("Kotlin", "K", 0xFF7F52FF, 0xFF5D3CBA, logo = "kotlin"), "kotlin", "kotlinc")
        add(Program("Scala", "S", 0xFFDC322F, 0xFFA12422, logo = "scala"), "scala", "scalac")
        add(Program("Clojure", "C", 0xFF5881D8, 0xFF405E9E, logo = "clojure"), "clojure", "clj")
        tile(".NET", "dotnet", R.drawable.program_dotnet, "dotnet")
        add(Program("FFmpeg", "F", 0xFF007808, 0xFF005806, logo = "ffmpeg"), "ffmpeg", "ffprobe", "ffplay")
        add(Program("curl", "c", 0xFF073551, 0xFF05273B, logo = "curl"), "curl")
        add(Program("NGINX", "N", 0xFF009639, 0xFF006E2A, logo = "nginx"), "nginx")
        tile("Caddy", "caddy", R.drawable.program_caddy, "caddy")
        add(Program("Grafana", "G", 0xFFF46800, 0xFFB24C00, logo = "grafana"), "grafana", "grafana-server")
        add(Program("Prometheus", "P", 0xFFE6522C, 0xFFA83C20, logo = "prometheus"), "prometheus")
        add(Program("MongoDB", "M", 0xFF47A248, 0xFF347635, logo = "mongodb"), "mongosh", "mongo", "mongod")
        add(Program("MinIO", "M", 0xFFC72E49, 0xFF912235, logo = "minio"), "minio")
        tile("Tailscale", "tailscale", R.drawable.program_tailscale, "tailscale", "tailscaled")
        add(Program("Wireshark", "W", 0xFF1679A7, 0xFF10587A, logo = "wireshark"), "tshark", "wireshark")
        add(Program("OpenTofu", "O", 0xFFB89D11, 0xFF86730D, logo = "opentofu"), "tofu")
        tile("Cloudflare", "cloudflare", R.drawable.program_cloudflare, "wrangler", "cloudflared", "cloudflare")
        add(Program("Google Cloud", "G", 0xFF4285F4, 0xFF3061B2, logo = "googlecloud"), "gcloud", "gsutil")
        add(Program("Firebase", "F", 0xFFDD2C00, 0xFFA12000, logo = "firebase"), "firebase")
        tile("Railway", "railway", R.drawable.program_railway, "railway")
        add(Program("Supabase", "S", 0xFF38B87F, 0xFF29875C, logo = "supabase"), "supabase")
        tile("Packer", "packer", R.drawable.program_packer, "packer")
        add(Program("Pulumi", "P", 0xFF8A3391, 0xFF65256A, logo = "pulumi"), "pulumi")
        tile("Vagrant", "vagrant", R.drawable.program_vagrant, "vagrant")
        tile("NixOS", "nixos", R.drawable.program_nix, "nix", "nix-shell", "nix-env", "nix-build", "nixos-rebuild")
        tile("Hugging Face", "huggingface", R.drawable.program_hugging_face, "hf", "huggingface-cli", "hugging-face")
        tile("Claude Code", "claude", R.drawable.program_claude, "claude", agent = true)
        tile("Antigravity", "antigravity", R.drawable.program_antigravity, "antigravity", "agy", "antigravity-cli", agent = true)
        tile("Apple Container", "apple-container", R.drawable.program_apple_container, "apple-container", "container")
        tile("Azure", "azure", R.drawable.program_azure, "azure", "az")
        tile("Shell", "bash", R.drawable.program_bash, "bash")
        tile("Bat", "bat", R.drawable.program_bat, "bat", "batcat")
        tile("Bazel", "bazel", R.drawable.program_bazel, "bazel", "bazelisk")
        tile("Boundary", "boundary", R.drawable.program_boundary, "boundary")
        tile("Browser", "browser", R.drawable.program_browser, "browser")
        tile("btop", "btop", R.drawable.program_btop, "btop")
        tile("Buck", "buck", R.drawable.program_buck, "buck", "buck2")
        tile("Buildkite", "buildkite", R.drawable.program_buildkite, "buildkite", "buildkite-agent")
        tile("Git Butler", "butler", R.drawable.program_butler, "butler", "gitbutler", "git-butler")
        tile("Caffeinate", "caffeinate", R.drawable.program_caffeinate, "caffeinate")
        tile("Charm", "charm", R.drawable.program_charm, "charm")
        tile("Clang", "clang", R.drawable.program_clang, "clang", "clang++", "cc", "c++")
        tile("Coder", "coder", R.drawable.program_coder, "coder")
        tile("Consul", "consul", R.drawable.program_consul, "consul")
        tile("Crush", "crush", R.drawable.program_crush, "crush", agent = true)
        tile("D2", "d2", R.drawable.program_d2, "d2")
        tile("Datadog", "datadog", R.drawable.program_datadog, "datadog", "datadog-agent")
        tile("DBCLI", "dbcli", R.drawable.program_dbcli, "dbcli")
        tile("Delta", "delta", R.drawable.program_delta, "delta")
        tile("Depot", "depot", R.drawable.program_depot, "depot")
        tile("Devin", "devin", R.drawable.program_devin, "devin", agent = true)
        tile("Droid", "droid", R.drawable.program_droid, "droid", agent = true)
        tile("DuckDB", "duckdb", R.drawable.program_duckdb, "duckdb", "duck")
        tile("E2B", "e2b", R.drawable.program_e2b, "e2b")
        tile("Expo", "expo", R.drawable.program_expo, "expo", "expo-cli")
        tile("Shell", "fish", R.drawable.program_fish, "fish")
        tile("Foundation Models", "fm", R.drawable.program_fm, "fm")
        tile("Fx", "fx", R.drawable.program_fx, "fx")
        tile("Git Changes", "gitchanges", R.drawable.program_gitchanges, "gitchanges", "git-changes")
        tile("Gnu", "gnu", R.drawable.program_gnu, "gnu")
        tile("Goose", "goose", R.drawable.program_goose, "goose", "goose-cli", agent = true)
        tile("Hermes", "hermes", R.drawable.program_hermes, "hermes", "hermes-agent", agent = true)
        tile("Heroku", "heroku", R.drawable.program_heroku, "heroku")
        tile("Homey", "homey", R.drawable.program_homey, "homey")
        tile("Hunk", "hunk", R.drawable.program_hunk, "hunk")
        tile("IBM Bob", "ibm-bob", R.drawable.program_ibm_bob, "ibm-bob", "bob")
        tile("Inspector", "inspector", R.drawable.program_inspector, "inspector")
        tile("JJ", "jj", R.drawable.program_jj, "jj", "jujutsu")
        tile("Junie", "junie", R.drawable.program_junie, "junie", agent = true)
        tile("K9s", "k9s", R.drawable.program_k9s, "k9s")
        tile("Kakoune", "kakoune", R.drawable.program_kakoune, "kakoune", "kak")
        tile("Kiro", "kiro", R.drawable.program_kiro, "kiro", "kiro-cli", "kiro-cli-chat", agent = true)
        tile("llama.cpp", "llama-cpp", R.drawable.program_llama_cpp, "llama-cpp", "llama-cli", "llama-server", "llama.cpp", "llamacpp")
        tile("Log", "log", R.drawable.program_log, "log")
        tile("Maki", "maki", R.drawable.program_maki, "maki")
        tile("Mastra", "mastra", R.drawable.program_mastra, "mastra", "mastracode", agent = true)
        tile("Meta", "meta", R.drawable.program_meta, "meta")
        tile("Micro", "micro", R.drawable.program_micro, "micro")
        tile("Minimal", "minimal", R.drawable.program_minimal, "minimal")
        tile("Mise", "mise", R.drawable.program_mise, "mise")
        tile("Mistral", "mistral", R.drawable.program_mistral, "mistral", "vibe", "mistral-vibe", agent = true)
        tile("Modal", "modal", R.drawable.program_modal, "modal")
        tile("Mole", "mole", R.drawable.program_mole, "mole")
        tile("Moon", "moon", R.drawable.program_moon, "moon")
        tile("Nomad", "nomad", R.drawable.program_nomad, "nomad")
        tile("Shell", "nushell", R.drawable.program_nushell, "nushell", "nu")
        tile("Oh My Pi", "omp", R.drawable.program_omp, "omp", "oh-my-pi", agent = true)
        tile("OpenClaw", "openclaw", R.drawable.program_openclaw, "openclaw", agent = true)
        tile("Opscope", "opscope", R.drawable.program_opscope, "opscope")
        tile("OrbStack", "orbstack", R.drawable.program_orbstack, "orbstack", "orb")
        tile("Oxide", "oxide", R.drawable.program_oxide, "oxide")
        tile("Pack", "pack", R.drawable.program_pack, "pack")
        tile("Pixi", "pixi", R.drawable.program_pixi, "pixi")
        tile("Placeholder", "placeholder", R.drawable.program_placeholder, "placeholder")
        tile("Poolside", "poolside-icon", R.drawable.program_poolside_icon, "poolside-icon", "poolside", "pool", agent = true)
        tile("Porter", "porter", R.drawable.program_porter, "porter")
        tile("Prime Agent", "prime-agent", R.drawable.program_prime_agent, "prime-agent", agent = true)
        tile("Proto", "proto", R.drawable.program_proto, "proto")
        tile("Proton Drive", "proton-drive", R.drawable.program_proton_drive, "proton-drive")
        tile("Proton Pass", "proton-pass", R.drawable.program_proton_pass, "proton-pass")
        tile("rclone", "rclone", R.drawable.program_rclone, "rclone")
        tile("Render", "render", R.drawable.program_render, "render")
        tile("Rex", "rex", R.drawable.program_rex, "rex", "rex-cli", "rex-server")
        tile("Sail", "sail", R.drawable.program_sail, "sail")
        tile("Sanity", "sanity", R.drawable.program_sanity, "sanity")
        tile("Shell Container", "shell-container", R.drawable.program_shell_container, "shell-container")
        tile("Shopify", "shopify", R.drawable.program_shopify, "shopify")
        tile("Sleep", "sleep", R.drawable.program_sleep, "sleep")
        tile("Snowflake", "snowflake", R.drawable.program_snowflake, "snowflake")
        tile("Sofka", "sofka", R.drawable.program_sofka, "sofka")
        tile("Stripe", "stripe", R.drawable.program_stripe, "stripe")
        tile("Task", "task", R.drawable.program_task, "task")
        tile("Terminal", "terminal", R.drawable.program_terminal, "terminal")
        tile("top", "top", R.drawable.program_top, "top")
        tile("Unreal Engine", "unreal-engine", R.drawable.program_unreal_engine, "unreal-engine")
        tile("Vakna", "vakna", R.drawable.program_vakna, "vakna")
        tile("Vault", "vault", R.drawable.program_vault, "vault")
        tile("Vite+", "vite-plus", R.drawable.program_vite_plus, "vite-plus", "vp")
        tile("Waypoint", "waypoint", R.drawable.program_waypoint, "waypoint")
        tile("Xcode", "xcode", R.drawable.program_xcode, "xcode", "xcrun", "xcodebuild")
        tile("Yazi", "yazi", R.drawable.program_yazi, "yazi")
        tile("Shell", "zsh", R.drawable.program_zsh, "zsh")
    }

    internal val catalog get() = byName.values.distinct()
    internal fun named(name: String): Program = byName.values.first { it.name == name }

    fun find(info: BlockInfo?): Program = info?.program ?: shell

    /**
     * The executable behind [BlockInfo.program], such as lazygit or zellij, which share a program with git and tmux.
     * Null when the program is known only from what it reported.
     */
    fun command(info: BlockInfo?): String? {
        val p = info?.process ?: return null
        val logo = info.program.logo
        val found = listOfNotNull(p.script, p.argv0, p.invokedPath, p.name, p.path).firstOrNull { c -> lookup(c)?.logo == logo } ?: p.name
        return found.trim().lowercase().replace('\\', '/').substringAfterLast('/').removePrefix("-").substringBefore(' ').replace(scriptExtension, "").ifEmpty { null }
    }

    /** The package script that npm and its peers name themselves after, such as dev in "npm run dev". */
    fun task(info: BlockInfo?): String? {
        val p = info?.process ?: return null
        return listOfNotNull(p.argv0, p.name).firstNotNullOfOrNull { packageTask.find(it)?.groupValues?.get(1)?.lowercase() }
    }

    internal fun match(info: BlockInfo): Program {
        // Rex uses the green prompt for shell panes even when the catalog has a shell-specific tile.
        val program = resolve(info)
        return when (program.logo) {
            "zsh", "bash", "fish", "nushell" -> shell
            else -> program
        }
    }

    private fun resolve(info: BlockInfo?): Program {
        info ?: return shell
        val p = info.process
        val foreground = p?.let {
            val candidates = listOfNotNull(it.script, it.argv0, it.invokedPath, it.name, it.path).mapNotNull(::lookup)
            candidates.firstOrNull { app -> app.agent } ?: when {
                npmTask.containsMatchIn(it.argv0.orEmpty()) || npmTask.containsMatchIn(it.name) -> byName["node"]
                else -> candidates.firstOrNull()
            }
        }
        // Embedded agents report activity, but the pane still belongs to their editor or multiplexer.
        if (foreground != null && foreground.logo in containers) return foreground
        info.status?.app?.let { lookup(it)?.let { app -> return app } }
        if (foreground?.agent == true) return foreground
        // An idle agent launched via an interpreter can lack a recognizable executable.
        if (foreground == null || foreground.logo in interpreters) {
            info.statuses.values.maxByOrNull { it.updatedAt }?.app?.let { lookup(it)?.let { app -> return app } }
        }
        if (foreground != null) return foreground
        val name = p?.name.orEmpty().ifEmpty { p?.path.orEmpty().replace('\\', '/').substringAfterLast('/') }
        return if (name.isEmpty()) shell else unknown.copy(name = name, glyph = name.take(1).uppercase())
    }

    private val containers = setOf("tmux", "neovim", "vim", "emacs", "helix")
    private val interpreters = setOf("node", "bun", "deno", "python")
    private val npmTask = Regex("""^npm(?:\.cmd)?\s+(?:run(?:-script)?|start|test)(?:\s|$)""", RegexOption.IGNORE_CASE)
    private val packageTask = Regex("""^(?:npm|pnpm|yarn|bun)(?:\.cmd)?\s+(?:run(?:-script)?\s+)?(dev|start|serve|preview|watch|test)(?=$|[\s:])""", RegexOption.IGNORE_CASE)
    private val scriptExtension = Regex("""\.(exe|cmd|bat|js|cjs|mjs|py)$""")
    private val nativeAgent = Regex("""^(codex|claude|claude-code|opencode|pi|copilot|cursor-agent|amp|gemini|qwen|droid)-(?:x86_64|aarch64|arm64|x64|darwin|linux|windows|win32)(?:-.*)?$""")
    private val packageName = Regex("""(?:^|/)node_modules/(?:@[^/]+/)?([^/]+)""")

    private fun lookup(s: String): Program? {
        val path = s.trim().lowercase().replace('\\', '/')
        byName[path]?.let { return it }
        val name = path.substringAfterLast('/').removePrefix("-").replace(scriptExtension, "")
        byName[name]?.let { return it }
        nativeAgent.matchEntire(name)?.let { return byName[it.groupValues[1]] }
        // Node often reports a package's cli.js, index.js or bin.js.
        if ("node_modules/" in path) {
            val pkg = packageName.findAll(path).lastOrNull()?.groupValues?.get(1)
            if (pkg != null) {
                byName[pkg]?.let { return it }
                nativeAgent.matchEntire(pkg)?.let { return byName[it.groupValues[1]] }
            }
        }
        // Package managers can replace argv[0] with a task title, e.g. "npm run dev".
        return when (val command = name.substringBefore(' ')) {
            "npm", "pnpm", "yarn", "bun", "next-server" -> byName[command]
            else -> null
        }
    }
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

/** A number with its noun: "1 drop", "2 drops". */
fun count(n: Int, noun: String) = "$n $noun${if (n == 1) "" else "s"}"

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
