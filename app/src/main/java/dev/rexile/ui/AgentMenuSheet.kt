package dev.rexile.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.rexile.core.AgentMenu
import dev.rexile.core.AgentOption
import dev.rexile.core.Program
import dev.rexile.core.Programs
import dev.rexile.core.StreamState
import kotlinx.coroutines.flow.first

/** What someone sees when the menu can't go on, and what they can do about it. */
private fun Halt.words(program: String): Pair<String, String> = when (this) {
    Halt.Away -> "The connection changed" to "Nothing more was sent. The menu may still be open in the terminal."
    Halt.Elsewhere -> "The terminal changed" to "Nothing more was sent. The menu may still be open in the terminal."
    Halt.Busy -> "$program is working" to "Wait for it to finish, or stop it first."
    Halt.Draft -> "There’s text in the prompt" to "$program opens this menu with a command, and that needs an empty prompt. Send or clear the text first."
    Halt.NoPrompt -> "$program isn’t at its prompt" to "Go back to the prompt in the terminal, then try again."
    Halt.Unread -> "Can’t read the menu" to "It may need more room or be from another version. Choose in the terminal, or press Escape there to leave it."
    Halt.Changed -> "The menu changed" to "Someone else may be using it, or $program asks something. Nothing more was sent. Go on in the terminal."
    Halt.Unconfirmed -> "$program didn’t confirm it" to "Check the terminal. It may ask something else first."
}

/** The model and effort menu of the agent at [at], with its options within a thumb's reach. The program's own menu stays open behind it. */
@Composable
internal fun AgentMenuSheet(c: Controller, at: Screen.Terminal) {
    val hub = c.graph.hub(at.hostId) ?: return LaunchedEffect(Unit) { c.agentMenu = null }
    val program = remember(at) { Programs.find(hub.state.value.blocks[at.blockId]) }
    val session = remember(at) { c.graph.terminal(hub, at.sessionId, at.blockId) }
    val menus = remember(at) { AgentMenus(program.logo.orEmpty(), PaneMenuIo(session) { c.current == at }) }
    var view by remember(at) { mutableStateOf<AgentMenus.View?>(null) }
    var halt by remember(at) { mutableStateOf<Halt?>(null) }
    var busy by remember(at) { mutableStateOf(true) }
    val feel = LocalFeel.current

    fun leave() { if (c.agentMenu == at) c.agentMenu = null }
    fun work(first: Boolean = false, f: suspend () -> Unit) {
        if (busy && !first) return
        busy = true
        c.attempt {
            try {
                f()
            } catch (e: Halted) {
                feel(Feel.Reject)
                halt = e.why
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(at) {
        c.terminal?.hideKeyboard()
        work(first = true) { view = menus.open() }
    }
    // The pane that was in front has the menu. Another one must never get its keys.
    LaunchedEffect(c.current) {
        if (c.current != at) {
            leave()
            if (view != null) c.toast("The menu is still open in the other pane.")
        }
    }
    VisibleEffect(session, view != null) {
        if (view == null) return@VisibleEffect
        session.output.whenQuiet(quietMs = 150, maxMs = 1_000) {
            session.state.first { it == StreamState.Live }
            if (busy || halt != null) return@whenQuiet
            try {
                menus.refresh()?.let { view = it }
            } catch (e: Halted) {
                if (!busy) halt = e.why
            }
        }
    }
    RexSheet(
        {
            leave()
            // Closing it from here leaves the menu too, but only if it's still the one on screen.
            if (halt == null) c.attempt { try { menus.close() } catch (_: Halted) {} }
        },
        "Model and effort", "${program.name}, for this session only", lead = { ProgramTile(program, 38.dp, behind = rx.raised) },
    ) {
        val hide = LocalSheet.current
        val shown = view
        val why = halt
        when {
            why != null -> Stopped(why, program, ::leave)
            shown == null -> Row(Modifier.fillMaxWidth().heightIn(min = 96.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, Arrangement.Center, Alignment.CenterVertically) {
                Spinner(Modifier.size(18.dp), rx.accent, 2.dp)
                Text("Opening the menu in the terminal…", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
            }
            else -> {
                fun take(label: String) = work {
                    when (val r = menus.take(label)) {
                        is AgentMenus.Result.Next -> view = r.view
                        is AgentMenus.Result.Done -> {
                            feel(Feel.Confirm)
                            c.toast("${program.name} says: " + listOfNotNull(r.said, r.effort?.let { "$it effort" }).joinToString(", "))
                            hide {}
                        }
                    }
                }
                // Claude Code has both on one page, so a tap only highlights. Elsewhere it's the choice.
                val page = program.logo == "claude"
                Text(if (page) "Model" else shown.menu.title, Modifier.padding(start = 4.dp, bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall, color = rx.secondary)
                shown.menu.note?.let { Text(it, Modifier.padding(start = 4.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall, color = rx.warning) }
                Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(rx.control.copy(alpha = 0.5f))) {
                    if (!shown.first) More("Show the ones before these", !busy) { work { view = menus.all() } }
                    shown.options.forEachIndexed { i, o ->
                        if (i > 0) RowDivider()
                        Option(o, (o.label == shown.menu.highlighted.label).takeIf { page }, shown.menu.step == AgentMenu.Step.Model && !page, !busy) {
                            if (page) work { view = menus.move(o.label) } else take(o.label)
                        }
                    }
                    if (!shown.last) More("Show more", !busy) { work { view = menus.all() } }
                }
                if (page) {
                    shown.menu.effort?.let { level -> Effort(level, shown.menu.adjusts, !busy) { up -> work { view = menus.adjust(up) } } }
                    BigButton("Use for this session", { take(shown.menu.highlighted.label) }, Modifier.fillMaxWidth().padding(top = 14.dp), busy = busy)
                }
            }
        }
    }
}

@Composable
private fun Stopped(why: Halt, program: Program, onDone: () -> Unit) {
    val (title, text) = why.words(program.name)
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = rx.secondary)
    }
    val hide = LocalSheet.current
    BigButton("Go to the terminal", { hide(onDone) }, Modifier.fillMaxWidth().padding(top = 16.dp), main = false)
}

@Composable
private fun Option(o: AgentOption, highlighted: Boolean?, leads: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val press = if (highlighted != null) Modifier.selectable(highlighted, source, LocalIndication.current, enabled, Role.RadioButton, onClick)
        else Modifier.clickable(source, LocalIndication.current, enabled, role = Role.Button, onClick = onClick)
    Row(press.fillMaxWidth().semantics { if (o.current) stateDescription = if (highlighted == true) "Selected, in use" else "In use" }.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(o.label, style = MaterialTheme.typography.bodyLarge)
            if (o.detail != null) Text(o.detail, Modifier.padding(top = 1.dp), style = MaterialTheme.typography.bodySmall, color = rx.secondary)
        }
        if (o.current) Box(Modifier.padding(start = 10.dp)) { Pill("In use", rx.accent, rx.accentSoft) }
        if (highlighted != null) Box(Modifier.padding(start = 12.dp).size(19.dp)) { Tick(highlighted) }
        if (leads) Icon(Glyphs.ChevronRight, null, Modifier.padding(start = 6.dp).size(17.dp), tint = rx.tertiary)
    }
}

@Composable
private fun More(title: String, enabled: Boolean, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = rx.accent)
    }

/** The program only shows the level that it's at, so this goes one step at a time and says where that led. */
@Composable
private fun Effort(level: String, adjusts: Boolean, enabled: Boolean, onStep: (more: Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Text("Effort", style = MaterialTheme.typography.bodySmall, color = rx.secondary)
            Text(level, style = MaterialTheme.typography.bodyLarge)
        }
        if (adjusts) {
            RoundButton(Glyphs.Minus, "Less effort", { if (enabled) onStep(false) }, size = 48.dp, container = rx.control)
            Spacer(Modifier.width(8.dp))
            RoundButton(Glyphs.Plus, "More effort", { if (enabled) onStep(true) }, size = 48.dp, container = rx.control)
        }
    }
