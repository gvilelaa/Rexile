package dev.rexile.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.rexile.data.EVERY_PROGRAM
import dev.rexile.data.ShortcutItem

private typealias OwnKeys = Map<String, List<ShortcutItem>>

/** Adds and removes the keys that someone put in the suggested row of the program called [name]. */
@Composable
fun OwnKeysDialog(all: OwnKeys, id: String, name: String, change: ((OwnKeys) -> OwnKeys) -> Unit, onClose: () -> Unit) {
    var keys by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var everywhere by remember { mutableStateOf(false) }
    val item = ShortcutItem.parse(keys, label.trim())
    fun add() {
        val to = if (everywhere) EVERY_PROGRAM else id
        change { it + (to to it[to].orEmpty() + (item ?: return@change it)) }
        keys = ""
        label = ""
    }
    AlertDialog(
        onClose, title = { Text("Your keys") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                listOf(id to name, EVERY_PROGRAM to "All programs").forEach { (scope, where) ->
                    all[scope].orEmpty().forEachIndexed { i, k ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                                Text(k.label)
                                Text(if (k.label == k.send) where else "${k.send} · $where", color = rx.secondary, style = MaterialTheme.typography.bodySmall)
                            }
                            IconTap(Glyphs.Close, "Remove ${k.label}", { change { it + (scope to it[scope].orEmpty().filterIndexed { n, _ -> n != i }) } }, size = 16.dp)
                        }
                    }
                }
                Field("Keys", keys, { keys = it }, "ctrl+x m, esc esc or \"yes\"", error = "Rexile doesn’t know that key".takeIf { keys.isNotBlank() && item == null })
                Field("Name (optional)", label, { label = it })
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Show in all programs", Modifier.weight(1f))
                    Switch(everywhere, { everywhere = it })
                }
            }
        },
        confirmButton = { TextButton(::add, enabled = item != null) { Text("Add") } },
        dismissButton = { TextButton(onClose) { Text("Done") } },
    )
}
