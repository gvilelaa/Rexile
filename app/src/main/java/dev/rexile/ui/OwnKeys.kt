package dev.rexile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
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
    val feel = LocalFeel.current
    fun add() {
        if (item == null) return
        val to = if (everywhere) EVERY_PROGRAM else id
        feel(Feel.Confirm)
        change { it + (to to it[to].orEmpty() + item) }
        keys = ""
        label = ""
    }
    val mine = listOf(id to name, EVERY_PROGRAM to "All programs").flatMap { (scope, where) -> all[scope].orEmpty().mapIndexed { i, k -> Triple(scope to i, where, k) } }
    RexSheet(onClose, "Your keys", "They come first in the row over the keyboard") {
        // The key as it will be in the bar, on the terminal's own background.
        val ink = LocalTermTheme.current.background.let { b -> remember(b) { Ink(Color(b)) } }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(ink.back).heightIn(min = 64.dp).padding(horizontal = 14.dp), Arrangement.Center, Alignment.CenterVertically) {
            Swap(item, from = 0.8f) { i ->
                if (i == null) Text("Your key shows here", style = MaterialTheme.typography.bodyMedium, color = ink.faint)
                else Row(verticalAlignment = Alignment.CenterVertically) {
                    SmallKey(Suggestion(i.label, emptyList()), ink) {}
                    Text(says(i), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodySmall, color = ink.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        RexField("Keys", keys, { keys = it }, Modifier.padding(top = 10.dp), "ctrl+x m, esc esc or \"yes\"", error = "Rexile doesn’t know that key".takeIf { keys.isNotBlank() && item == null }, mono = true, action = ImeAction.Next, container = rx.control)
        RexField("Name (optional)", label, { label = it }, Modifier.padding(top = 8.dp), action = ImeAction.Done, onAction = ::add, container = rx.control)
        Row(Modifier.padding(top = 10.dp)) { Segments(listOf(false to (if (name == "this program") "This program" else name), true to "All programs"), everywhere, { everywhere = it }) }
        BigButton("Add key", ::add, Modifier.fillMaxWidth().padding(top = 12.dp), Glyphs.Plus, enabled = item != null)
        if (mine.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(top = 16.dp).clip(RoundedCornerShape(20.dp)).background(rx.control.copy(alpha = 0.5f))) {
            mine.forEachIndexed { n, (at, where, k) ->
                if (n > 0) RowDivider()
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(k.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (k.label == k.send) where else "${k.send} · $where", color = rx.secondary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconTap(Glyphs.Trash, "Remove ${k.label}", { feel(Feel.Off); change { it + (at.first to it[at.first].orEmpty().filterIndexed { i, _ -> i != at.second }) } }, size = 18.dp)
                }
            }
        }
    }
}

private fun says(i: ShortcutItem) = if (!i.text) "Presses ${i.send.split(' ').joinToString(", then ")}" else if (i.enter) "Types it and presses Return" else "Types it"
