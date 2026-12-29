package dev.rexile

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.rexile.data.Settings
import dev.rexile.net.Tailscale
import dev.rexile.ts.tsbridge.Tsbridge
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Exercise the packaged Go library with throwaway state and an unreachable local control server. */
@RunWith(AndroidJUnit4::class)
class BridgeTest {
    @Test fun offlineNodeStartsStopsAndKeepsItsProxyLocal() = runBlocking {
        val app: Context = ApplicationProvider.getApplicationContext()
        assumeFalse(app.graph.settings.value.tailscaleEnabled || app.graph.tailscale.state.value.running)
        val root = File(app.cacheDir, UUID.randomUUID().toString())
        val node = Tailscale(object : ContextWrapper(app) { override fun getFilesDir() = root })
        try {
            repeat(2) {
                node.start(Settings(tailscaleHostname = "test", tailscaleControlUrl = "http://127.0.0.1:1"))
                assertTrue(node.state.value.error, node.state.value.running)
                assertTrue(Tsbridge.proxyAddr().startsWith("127.0.0.1:"))
                assertTrue(Tsbridge.proxyPassword().isNotEmpty())
                assertTrue(Tsbridge.statusJSON().contains("\"peers\""))
                node.networkChanged()
                node.stop()
                assertEquals("", Tsbridge.proxyAddr())
                assertEquals("", Tsbridge.proxyPassword())
            }
        } finally {
            node.stop()
            root.deleteRecursively()
        }
    }
}
