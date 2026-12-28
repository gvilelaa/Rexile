package dev.rexile

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.core.BlockInfo
import dev.rexile.core.ProcessInfo
import dev.rexile.core.Programs
import dev.rexile.term.Themes
import dev.rexile.ui.Logos
import dev.rexile.ui.ProgramTile
import dev.rexile.ui.RexileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ProgramIconTest {
    @Test fun allProgramMarksParse() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val programs = Programs.catalog
        assertEquals(155, programs.mapNotNull { it.tile }.distinct().size)
        for (program in programs) {
            val tile = program.tile
            if (tile != null) assertNotNull(program.name, context.getDrawable(tile))
            else assertNotNull(program.name, program.logo?.let(Logos::of))
        }
    }

    @Test fun foregroundTiles() {
        fun tile(name: String, argv0: String = name) =
            Programs.find(BlockInfo(process = ProcessInfo(name, "/usr/bin/$name", argv0, null, null))).tile
        assertEquals(R.drawable.program_shell, tile("zsh", "-zsh"))
        assertEquals(R.drawable.program_shell, tile("bash"))
        assertEquals(R.drawable.program_node, tile("node", "npm run dev"))
        assertEquals(R.drawable.program_pnpm, tile("pnpm", "pnpm run dev"))
        assertEquals(R.drawable.program_codex, tile("codex"))
        assertEquals(R.drawable.program_claude_code, tile("claude-code"))
        assertEquals(R.drawable.program_pi, tile("pi"))
        assertEquals(R.drawable.program_git, tile("git"))
    }

    @Test fun renderProgramTiles() {
        val run = InstrumentationRegistry.getInstrumentation()
        val context = run.targetContext
        val activity = run.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var view: ComposeView
        val ready = CountDownLatch(1)
        try {
            run.runOnMainSync {
                view = ComposeView(activity)
                activity.setContentView(view)
                view.setContent {
                    RexileTheme(Themes.builtIn[0], dark = true, tint = true) {
                        Column(Modifier.fillMaxSize().background(Color(0xff10141a)).padding(top = 48.dp, start = 12.dp)) {
                            val programs = Programs.catalog
                            Row {
                                for (name in listOf("Codex", "Claude Code", "Pi", "Git", "Node.js")) {
                                    ProgramTile(programs.first { it.name == name }, 64.dp, modifier = Modifier.padding(5.dp))
                                }
                            }
                            for (row in programs.chunked(11)) Row {
                                for (program in row) ProgramTile(program, 30.dp, modifier = Modifier.padding(2.dp))
                            }
                            Row {
                                val zsh = Programs.find(BlockInfo(process = ProcessInfo("zsh", "/bin/zsh", "-zsh", null, null)))
                                for (program in listOf(zsh) + programs.take(5)) ProgramTile(program, 44.dp, programs.takeLast(2), dot = true, modifier = Modifier.padding(6.dp))
                            }
                            SideEffect { ready.countDown() }
                        }
                    }
                }
            }
            assertTrue(ready.await(6, TimeUnit.SECONDS))
            run.waitForIdleSync()
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            run.runOnMainSync { view.draw(android.graphics.Canvas(bitmap)) }
            assertTrue(bitmap.getPixel(0, 0) == 0xff10141a.toInt())
            if (InstrumentationRegistry.getArguments().getString("captureIcons") == "true") {
                File(context.cacheDir, "programs.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            bitmap.recycle()
        } finally {
            run.runOnMainSync { activity.finish() }
        }
    }
}
