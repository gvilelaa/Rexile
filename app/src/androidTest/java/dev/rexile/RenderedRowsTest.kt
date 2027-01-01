package dev.rexile

import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.media.ImageReader
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.rexile.data.Settings
import dev.rexile.term.Fonts
import dev.rexile.term.NativeTerminal
import dev.rexile.term.TerminalView
import dev.rexile.term.Themes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.zip.CRC32

/** Compare the hardware output of reused rows to a fresh view of exactly the same terminal. */
@RunWith(AndroidJUnit4::class)
class RenderedRowsTest {
    @Test fun reusedRowsMatchFreshDrawings() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val settings = Settings()
        val faces = Fonts.load(context, context.cacheDir, settings.font)
        val theme = Themes.builtIn.first()
        val t = NativeTerminal()
        val width = 617
        val height = 743
        try {
            assertTrue(t.openLocal(57, 29))
            t.setTheme(theme)
            instrumentation.runOnMainSync {
                fun view() = TerminalView(context).apply {
                    configure(settings, theme, faces)
                    showPreview(t)
                    layout(0, 0, width, height)
                }
                val cached = view()
                val root = RenderNode("rows").apply { setPosition(0, 0, width, height) }
                val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
                val renderer = HardwareRenderer()
                try {
                    renderer.setSurface(reader.surface)
                    renderer.setContentRoot(root)
                    fun pixels(v: TerminalView): ByteArray {
                        v.scrollLines(0)
                        v.draw(root.beginRecording())
                        root.endRecording()
                        renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                        return checkNotNull(reader.acquireLatestImage()).use { image ->
                            val plane = image.planes.single()
                            assertEquals(4, plane.pixelStride)
                            val buffer = plane.buffer
                            val bytes = ByteArray(width * height * 4)
                            for (y in 0 until height) {
                                buffer.position(y * plane.rowStride)
                                buffer.get(bytes, y * width * 4, width * 4)
                            }
                            bytes
                        }
                    }
                    val checks = mutableSetOf<Long>()
                    fun checkRows() {
                        val actual = pixels(cached)
                        val fresh = pixels(view())
                        assertTrue("Incorrect cached pixels on step $checks", actual.contentEquals(fresh))
                        checks.add(CRC32().apply { update(actual) }.value)
                    }
                    val rows = listOf("same", "", "same", "\u001b[44m色 e\u0301\u001b[0m", "")
                    t.writeLocal(List(45) { rows[it % rows.size] }.joinToString("\r\n").encodeToByteArray())
                    checkRows()
                    t.writeLocal("\r\nnext\r\nsame".encodeToByteArray())
                    checkRows()
                    t.scroll(-6)
                    checkRows()
                    t.scrollToBottom()
                    t.writeLocal("\u001b[4;1Hedited".encodeToByteArray())
                    checkRows()
                    assertEquals(4, checks.size)
                    // Scroll a highlighted message to the top of an alternate screen.
                    t.writeLocal(("\u001b[?1049h\u001b[2;1H\u001b[48;2;72;72;72m" + " ".repeat(57) +
                        "\u001b[0m\u001b[3;1Hresponse").encodeToByteArray())
                    checkRows()
                    t.writeLocal("\u001b[1S".encodeToByteArray())
                    checkRows()
                    assertEquals(theme.background, cached.displayedBackground)
                    Log.i("COST", "hardware row checksums $checks")
                } finally {
                    renderer.destroy()
                    reader.close()
                }
            }
        } finally {
            t.free()
        }
    }
}
