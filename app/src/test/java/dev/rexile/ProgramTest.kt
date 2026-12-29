package dev.rexile

import dev.rexile.core.BlockInfo
import dev.rexile.core.ProcessInfo
import dev.rexile.core.Programs
import dev.rexile.core.RexJson
import dev.rexile.core.parseProcess
import dev.rexile.core.parseProgramStatus
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ProgramTest {
    private fun program(process: String, status: String? = null): String? {
        val p = parseProcess(RexJson.parseToJsonElement(process).jsonObject)
        val statuses = status?.let { mapOf("a" to parseProgramStatus(RexJson.parseToJsonElement(it).jsonObject)) }.orEmpty()
        return Programs.find(BlockInfo(process = p, statuses = statuses)).logo
    }

    @Test fun shellPanesUseTheSamePrompt() {
        for (name in listOf("sh", "-zsh", "/bin/zsh", "bash", "/usr/bin/fish", "nu", "nushell", "pwsh.exe")) {
            val process = ProcessInfo(name, name, name, null, null)
            assertEquals(name, Programs.shell, Programs.find(BlockInfo(process = process)))
        }
    }

    @Test fun resolvesCliLaunchersAndAliases() {
        assertEquals("pi", program("""{"name":"node","script":"/lib/node_modules/@mariozechner/pi-coding-agent/dist/cli.js"}"""))
        assertEquals("pi", program("""{"name":"node","invoked_path":"/usr/local/bin/pi"}"""))
        assertEquals("claude", program("""{"name":"node","script":"/opt/node_modules/@anthropic-ai/claude-code/cli.js"}"""))
        assertEquals("npm", program("""{"name":"node","script":"C:\\npm\\bin\\npm-cli.js"}"""))
        assertEquals("node", program("""{"name":"node","argv0":"npm run dev","script":"/bin/npm-cli.js"}"""))
        assertEquals("node", program("""{"name":"npm run dev"}"""))
        assertEquals("npm", program("""{"name":"node","argv0":"npm install","script":"/bin/npm-cli.js"}"""))
        assertEquals("pnpm", program("""{"name":"pnpm","argv0":"pnpm run dev"}"""))
        assertEquals("git", program("""{"name":"git-remote-https"}"""))
        assertEquals("node", program("""{"name":"node","script":"/projects/pi/app.js"}"""))
    }

    @Test fun statusesRespectTheForegroundProgram() {
        val codex = """{"state":"working","effective_app":"codex"}"""
        assertEquals("codex", program("""{"name":"node"}""", codex))
        assertEquals("neovim", program("""{"name":"nvim"}""", codex))
        assertEquals("pi", program("""{"name":"node"}""", """{"state":"idle","app":"pi"}"""))
    }

    @Test fun agentVariants() {
        fun logo(name: String, script: String? = null, path: String = "") =
            Programs.find(BlockInfo(process = ProcessInfo(name, path, null, script, null))).logo
        assertEquals("codex", logo("codex-aarch64-apple-darwin"))
        assertEquals("codex", logo("node", "/opt/bin/codex.js"))
        assertEquals("claude", logo("", path = "C:\\bin\\claude.exe"))
        assertEquals("claude", logo("claude", "/bin/node.js"))
        assertEquals("opencode", logo("node", "/opt/node_modules/opencode-ai/bin/cli.js"))
        assertEquals("gemini", logo("node", "/opt/node_modules/@google/gemini-cli/dist/index.js"))
        assertEquals("copilot", logo("node", "/opt/node_modules/@github/copilot-linux-x64/bin/cli.js"))
        assertEquals("codex", logo("codex-x86_64-unknown-linux-musl"))
        assertEquals("kiro", logo("kiro-cli-chat"))
        assertEquals("qwen", logo("node", "/opt/node_modules/@qwen-code/qwen-code/cli.js"))
        assertEquals("claude", logo("claude-code-linux-arm64"))
        assertEquals("cursor", logo("cursor-agent-win32-x64.exe"))
        assertEquals("hermes", logo("hermes-agent"))
        assertEquals("aider", logo("aider-chat"))
        assertEquals("goose", logo("goose-cli"))
    }
}
