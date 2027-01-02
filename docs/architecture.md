# Architecture

The Rex server owns sessions, layouts, terminal sizes and history. Rexile keeps the state needed
to render each Android window. The [control connection](#two-connections) tracks changes while
[data streams](#from-bytes-to-pixels) supply terminal output, files and tunnels.

```mermaid
flowchart TB
    subgraph app["Rexile"]
        ui["<b>ui</b><br>Compose screens, Controller"]
        term["<b>term</b><br>TerminalView, painter, themes"]
        core["<b>core</b><br>HostHub, TerminalSession"]
        net["<b>net</b><br>Router: direct, Tailscale, SSH"]
        data["<b>data</b><br>Hosts, settings, secrets"]
        cpp["<b>cpp</b><br>JNI bridge, libghostty-vt"]
        ts["<b>tsbridge</b><br>Embedded Tailscale node"]
    end
    server[("Rex server")]

    ui --> core
    ui --> term
    ui --> data
    term --> cpp
    core --> term
    core --> net
    net --> ts
    net --> data
    net <--> server
    ts <--> server
```

## Where things live

| Path | What's there | Start with |
| --- | --- | --- |
| `app/src/main/java/dev/rexile` | The app, its long-lived objects and alerts | `RexApp.kt` (`Graph`), `Notifier.kt`, `AlertActions.kt` |
| `…/core` | The Rex protocol, session state, transfers, layouts, keymap and program detection | `HostHub.kt`, `TerminalSession.kt` |
| `…/net` | Addresses, routes, sign-ins and the check for updates | `Router.kt`, `Ssh.kt`, `Tailscale.kt`, `Updates.kt` |
| `…/term` | The terminal view, painter, box drawing, fonts and themes | `TerminalView.kt`, `NativeTerminal.kt` |
| `…/ui` | Screens, components, motion and every action | `Controller.kt`, `Theme.kt` |
| `…/data` | What's saved | `Store.kt`, `Models.kt` |
| `app/src/main/cpp` | The bridge to `libghostty-vt`: snapshots, stream filtering, cell export | `rexterm.cpp` |
| `tsbridge` | The Go library around Tailscale's `tsnet` | `tsbridge.go` |

## The main objects

- **`Graph`** owns process-wide services and manages connection lifetimes. `PortForwards` keeps the open ports for it, and
  `RexTheme` follows a computer's theme.
- **`HostHub`** is everything the app knows about one server, kept live over one control connection. It publishes an
  immutable `HostState` as a `StateFlow`, and reconnects by itself. `HostMirror` fills that state from reads and events, and
  `HostCommands.kt` has what the app asks a server to do.
- **`TerminalSession`** shows one block: its output stream, its size and the input that goes to it.
- **`NativeTerminal`** wraps one Ghostty terminal.
- **`TerminalView`** draws a terminal and scrolls it. What has a state of its own is next to it: `TerminalKeys`, `MouseInput`,
  `SelectionMenu`, `CursorPainter`, `PlacedImages` and `ScrollBar`.
- **`Controller`** has the navigation and every action that the palette, menus, key bindings and other devices can run.
  An action exists once, in `ActionCatalog.kt`, and each way to start it leads there.

### Command palette

[PalettePages.kt](../app/src/main/java/dev/rexile/ui/PalettePages.kt) builds the visible sections from the
current pane, enabled actions and recent activity. `PaletteFrame.kt` draws them. An empty search in **All** shows a short list.
Typing or selecting a filter opens the wider catalog.

[PaletteNavigation.kt](../app/src/main/java/dev/rexile/ui/PaletteNavigation.kt) keeps remote paths
separate from local searches and tracks a selection by entry key. A status update can reorder rows
between a keypress and the next frame. Resolving the entry on Enter keeps the action tied to the
user’s selection. See the [interaction rules](design.md#search-and-selection).

## Two connections

A Rex server speaks over WebSockets. [Protocol notes](protocol.md) has the details that its own guide leaves out.

| | Control | Data |
| --- | --- | --- |
| Protocol | `rex.control.v1` | `rex.data.terminal.v1`, `rex.data.bytes.v1` |
| Carries | JSON requests, answers and events | Terminal output, files and tunnels |
| How many | One for each host | One for each open terminal or transfer |
| After a drop | A new socket, and a fresh read of the state | Resumes where it stopped, or starts from a snapshot |

```mermaid
sequenceDiagram
    participant H as HostHub
    participant S as Rex server
    participant T as TerminalSession
    participant N as NativeTerminal

    H->>S: Open the control connection
    S-->>H: Welcome, with the API revision
    H->>S: Ask for layouts and data tickets
    S-->>H: Layouts and tickets, in one trip
    T->>S: Open a data connection, HELLO with a ticket
    S-->>T: Welcome, then a snapshot and live output
    T->>N: Feed the bytes
    Note over T,S: The network drops
    T->>S: RESUME with the token and the bytes received
    alt The server still has the rest
        S-->>T: The missing output
    else It doesn't
        T->>S: HELLO with a new ticket
        S-->>T: A fresh snapshot
    end
```

## Routes

[`Router`](../app/src/main/java/dev/rexile/net/Router.kt) builds an OkHttp client for each route.
The transport label describes what Rexile opens. Android can route the underlying connection through a VPN.
Direct connections send small messages at once (`TCP_NODELAY`), as JSch does for SSH. Otherwise a held key would wait for
the acknowledgment of the one before it, which takes a round trip.

- **Direct** uses Android networking and DNS. This includes the Tailscale app’s VPN when it routes
  the destination for Rexile. A tailnet URL can therefore appear as **Direct** in Diagnostics.
- **Built-in Tailscale** uses an authenticated loopback SOCKS5 proxy provided by `tsbridge`.
  Rexile requests it for recognized tailnet addresses, including fully qualified `.ts.net` names
  and Tailscale IPs. If the proxy is unavailable, the router uses Android networking.
- **SSH** opens a channel to the remote Rex socket. [Channels share one login](#ssh-channels). The SSH transport can use either the phone’s
  VPN or the built-in proxy. Diagnostics labels the route **SSH** in both cases.

See [Tailscale setup](getting-started.md#with-tailscale) for the two device identities.

### SSH channels

The control connection and every stream are channels of one SSH login, which JSch serves from one thread. By itself JSch gives
each channel a fixed window of 128 KiB and renews it when it hands the bytes on, whether or not anyone has read them. A reader
that stopped then held up that thread, and with it every other channel. [`ChannelInput`](../app/src/main/java/dev/rexile/net/ChannelInput.kt)
takes the window over:

- **The server may send more only once something has been read.** All that it may send fits in the channel’s buffer, so JSch’s thread never waits.
- **The window grows from 128 KiB to 2 MiB,** doubling while most of it is read within each round trip, twice in a row. On a slow
  network it stays small, because more would only put old output ahead of an echo.

[`ChannelWindow`](../app/src/main/java/com/jcraft/jsch/ChannelWindow.kt) is in JSch’s own package to reach two of its fields. Check
it when JSch is updated: `SshTest#aStalledStreamDoesNotHoldUpTheLogin` fails if JSch renews windows by itself again.

### The local network permission

Android 17 keeps an app without `ACCESS_LOCAL_NETWORK` off the local network. While Rexile targets API 36, Android grants
it without asking, but the person can take it back. A blocked TCP connection gets no error: it times out, like one to a
computer that's off. [`LocalNetwork`](../app/src/main/java/dev/rexile/net/LocalNetwork.kt) tells the two apart once an
attempt has failed. It blames Android only if all of this is true:

- The permission is missing, on a version that has it.
- Nothing came back. A refused connection, a wrong key or a bad certificate means that the packets got through.
- What the phone itself dials is on its Wi-Fi or Ethernet network, going by the ranges that Android documents. That's the proxy or the first jump host if there is one.
  Tailnet addresses, addresses that a VPN takes and anything over mobile data don't count.

The result goes through the same errors as any other, so a test of an address, the host's status, Diagnostics and the
connection history agree. It never stops an attempt, and attempts go on, so a permission that comes back works without a
tap. Nothing asks for the permission yet. [Releasing](releasing.md#moving-to-api-37) has what raising the target takes.

### Starting a stopped server

After an SSH login, [`lookForRex`](../app/src/main/java/dev/rexile/net/SocketDiscovery.kt) runs
`rex --autostart=false whoami`. Without the flag, any `rex` command starts a temporary server by itself. Only "no Rex
server is running", with exit status 4, counts as stopped. Anything else is an error to show, because `rex server start`
next to a server whose socket can't be opened takes that socket away from it.

[`RexStarts`](../app/src/main/java/dev/rexile/net/RexStarts.kt) decides what happens to a stopped one:

- The question, or the host's `startServer`, has to allow it, with the app on screen. A test of an address never starts anything.
- All logins to the same server take turns. The first one asks and starts, and the others look again when it's their turn.
- A no, a failure or a timeout counts until someone taps **Try again** or a server turns up. Automatic reconnects only look.
- An attempt has 45 seconds. If its login is lost, the next one waits for what's left of them instead of sending it again.
- A host with `startServer` gets one start in ten minutes without a question, so a server that keeps ending doesn't loop.

A path in the address is tried first and is the only one used. The login shell is only asked when nothing answers there,
and the server is only started if that's where it would listen.

## Keeping work bounded

| Resource | How Rexile controls it |
| --- | --- |
| Control events | A 256-event queue preserves order and slows the socket reader when full. Handle events without waiting for another control reply. |
| Layout and pane reads | Up to 64 initial layouts at once, 16 concurrent layout refreshes and 24 metadata calls per host. Large hosts show the first 64 layouts before the rest finish. A full refresh has at most 12 pane workers. A repeated layout change during a read marks that layout for one more pass. |
| Terminal and transfer data | Each socket queues 16 immutable chunks of up to 64 KiB plus the current WebSocket message. The native terminal accepts at most 512 KiB of unread input at a time. |
| SSH socket search | One command per login, or one at a time while a server starts, with at most 64 KiB of output read and 20 seconds in all. Its errors are discarded. The channels that carry data have none of these limits. |
| Terminal history | Restored page by page behind the first screen, and compressed as it arrives. The server's own limit of about 64 MiB of pages applies here too. Each screen keeps its newest 48 MiB of images, and older ones are skipped without storing them. |
| SSH channels | A window of 128 KiB to 2 MiB each, renewed as it’s read. See [SSH channels](#ssh-channels). |
| Forwarded ports | Up to 128 threads of their own for local clients, so that a page with many connections can’t take those of the terminals. |
| Terminal screen | It follows the blocks of its own session with `watchSession`. Other sessions change several times a second while agents work. |
| Session list | Keep one previous snapshot per displayed host. Rebuild a tab when it or any of its panes changes. Forget rows when their tabs leave the list. |
| Cached resources | Eight terminal font families, 4 MiB of notification artwork and up to six warm terminals (two on low-RAM devices). Active panes stay open. Android trim callbacks release idle terminals and cached artwork. Closing terminals that received 1 MiB or more between them also asks malloc for its free memory, which jemalloc keeps. |

Keep all bytes, key events and requests that change server state in order. Combine disposable updates
such as redraws, transfer progress and animated titles. A fresh connection reads authoritative state.
Responses from an old connection must never replace a more recent layout or restore a removed agent.
During cold restore, the first bootstrap includes the saved session to fetch its layout and ticket
before its view exists. Opening the stream still requires a live consumer. Only a mounted view or a
deliberate preload can keep the terminal active.

## Typing through an outage

Keys and pastes wait in `HostHub` for up to 12 seconds, in one [`TypeAhead`](../app/src/main/java/dev/rexile/core/TypeAhead.kt)
queue per block. The next control connection reads the block's process, status and screen before anything goes out.
Then all of it goes out in order, or none of it does, because the end of a line can mean something else without its start.

| Typed while the connection is away | What happens |
| --- | --- |
| Text, Enter, other keys and pastes, with the same process and the same screen | Sent once, in order |
| The same for an agent that reports its status and isn't asking anything | Sent, even if its screen has moved on |
| Anything, when the program, the screen or the question has changed | Not sent. The text becomes a draft in the composer. |
| Anything over 12 seconds old or past 500 keys and pastes in one block | The whole queue becomes a draft |
| Anything after keys that the server never confirmed | Text is sent. Enter, a paste or any other key stays behind, with all that follows it. |
| An answer to a reported question, a menu or a `[y/N]` prompt, or a password | Never waits, and says so at once |
| Taps and scrolling sent to the program | Dropped |
| Anything, when the pane has closed | Dropped with a message |

The queue belongs to the block, so closing and reopening its view changes nothing. Answer buttons, Stop, the composer
and alerts never use it. They work on the connection that they were tapped on or not at all.

A plain program doesn't say when it asks something else. If the same words come back in the same place, from
the same process, nothing tells the two apart. Keys typed before the app notices a dead connection are lost. They
aren't sent again, because some may have arrived.

## What counts as sending

An Enter from the key bar or Android's keyboard can send a message, start a line, answer a question or do something else.
[`EnterRole`](../app/src/main/java/dev/rexile/core/EnterRole.kt) is the one place that tells them apart. The first row
that fits applies.

| Enter | Role | Why |
| --- | --- | --- |
| With Shift, Alt, Ctrl or Super, held or latched on the bar | `NewLine` | Agents start a line with it. A chord never counts as a send, even where a program sends with one. |
| At a reported or numbered question, a `[y/N]` or a hidden password | `Answer` | Another question often follows. These are the same prompts that [never wait](#typing-through-an-outage). |
| In a full-screen program that isn't a known agent, or before there's a screen | `Program` | vim breaks the line and less scrolls. |
| Anywhere else: an agent, a shell or a program that reads lines | `Send` | The message or the line is done. |

**Hide Keyboard After Sending** acts on `Send` alone, and only if the key went out at once. One that waits for the
connection may come back as a draft, so the keyboard stays, and it doesn't fold later either. The composer's send button
counts too, unless it leaves out Return. Hardware keyboards, pastes, remote control and keys that a binding takes don't.

Keyboards press Enter in three ways: as an editor action, as a key event or as a typed line break, which is what Gboard
does. All three become the same key, with the bar's latched modifiers. Text with a line break inside it is a paste.

Some things can't be told apart. A menu without numbers, a plain question such as `Name:` and a shell line that goes on
after `\` look like any other line, and so does an agent inside tmux look like any full-screen program.
## Connection history

Each `HostHub` has a [`History`](../app/src/main/java/dev/rexile/core/History.kt) for Diagnostics, with its last 100 events.
`Graph` reports changes of network. `HostHub` and `TerminalSession` report where a connection or stream breaks or comes back.
Output, keys and frames never get there, and nothing runs to keep it.

- **One outage is one entry.** Retries raise the count of an entry, until the network changes or the app comes or goes.
  A stream that breaks again within a minute counts the same way.
- **Switching tabs isn't an event,** unless the server refuses to resume the stream.
- **An event can't hold text.** `Trouble` reduces an error to a fixed list and a number. Add a kind there instead of keeping
  a message, because people paste the report into public issues.
- **It's lost with the process.** Saving it would write to disk in the background and keep a diary of when the phone was used.
  The report says when the history began, which shows that Android ended the app.

### When Return starts a line

**Return Starts a New Line** swaps the two actions in Codex, Claude Code, OpenCode and Pi. A Return from the key bar or
Android's keyboard whose role is `Send` goes out as `EnterRole.lineKey`, which is Ctrl+J in all four. It has no role, so
the keyboard stays up. A key on the bar sends a plain Enter, which is a `Send` as always.

- Only `TerminalView.pressReturn` and key events from Android's keyboard can become a line. An Enter in a suggested key,
  someone's own shortcut, the composer, an answer or a hardware keyboard is what it says.
- Bindings see Enter, not Ctrl+J, and they see it first.
- Every other role keeps Enter: answers, passwords, chords and other programs. A menu without numbers looks like a message.
  Ctrl+J does nothing in the ones that were tried, and the key that sends confirms them.
- Before adding an agent, check the key in the program. Alt+Enter starts a line in three of these and sends in Pi.

## What the keyboard is asked for

**Autocorrect** has three choices (`Settings.textInput`), saved as two switches so that an older version reads **Literal** as off.

| Choice | Input type | Composed words | Kept for corrections |
| --- | --- | --- | --- |
| On | Text with `AUTO_CORRECT` | Wait until they're accepted | Up to 512 units of the line |
| Off, and secret prompts unless **Literal** is on | Text with `NO_SUGGESTIONS` | Wait until they're accepted | Nothing |
| Literal, secret prompts included | `VISIBLE_PASSWORD` with `NO_SUGGESTIONS` | [Go out as they change](#composed-scripts) | Nothing |

- **Changing it restarts the keyboard**, which can forget the word it was composing. `TerminalInput` holds that word, shows it and
  sends it right before whatever comes next, so it's neither lost, sent twice nor sent early.
- **`TYPE_NULL` isn't used.** Gboard and Samsung Keyboard sent the same characters for it. It would also turn letters into
  key events, which say less than text.
- **Android doesn't take the terminal for a password.** Autofill, screenshots and accessibility go by the view, which isn't one.
  Only the keyboard sees the input type.
- **At a secret prompt** every choice also sets `NO_PERSONALIZED_LEARNING`, as **Incognito Keyboard** does everywhere.

What keyboards did in December 2026, typing by touch on their real keys:

| Keyboard | On | Off | Literal |
| --- | --- | --- | --- |
| Gboard, Android 16 | Sends each letter and corrects at the space. Two spaces become a full stop. | No corrections. Two spaces still become a full stop. After `/a` or `"a` it adds a space and takes it back by position, which nothing here can follow: `/a.b` arrives as `/a .b`. | As pressed |
| Gboard, Android 13 | The same | No corrections. Two spaces become a full stop. | As pressed |
| Gboard, Android 10 | Composes each word. `ls` became `lá` in Portuguese. | Composes, and leaves words and spaces alone. After a `/` it goes back to text by position too: `/me` can arrive as `/e`. | As pressed |
| Samsung Keyboard, Android 13 | Composes each word. After a full stop or an apostrophe it opens the word again to add a letter. | Composes, and leaves words and spaces alone | As pressed |

Swiping in literal input types one wrong letter on both. Accents from a long press work. Gboard on Android 16 hides its
microphone, emoji and clipboard there and adds a row of numbers.

Samsung Keyboard finds the word to open again by the extracted text. Without an answer it takes the start of the line, and
`a.b` arrived as `a.a.b`. With **On** it now gets the text that's kept, the same as `getTextBeforeCursor` gives. **Off**,
**Literal** and secret prompts still answer that there's none.

### Composed scripts

What's being composed is drawn at the cursor and stays on the device until the keyboard accepts it. A word that's opened
again was already sent, so only what changes in it waits: the program loses the old end at once and gets the new one when
it's accepted. Leaving the pane, a key from the bar and closing the keyboard accept it as it's written, so half of a pinyin
word goes to the prompt where it was typed. A lost connection doesn't touch it.

Gboard on Android 16 was tried on its real keys with pinyin, Zhuyin, Japanese in romaji and Hangul, with **On** and **Off**:
candidates whole and in parts, taking letters back, cancelling, and changing panes. For pinyin and Zhuyin **Inline
Composing** was on in Gboard. Without it, which is its default, it says nothing until a candidate is chosen. Other keyboards and
converting accepted text again are only covered by made-up calls in `TerminalInputTest`.

**Literal** sends composition as it changes, and erases what the next step replaces. That's right for a mode whose promise is
that nothing waits here, and the last text is the same. It rarely matters: in a password that shows, Gboard gives Chinese,
Japanese and Korean a keyboard of Latin letters and composes nothing. The setting says that these scripts may be left out.

### Deleting

Keyboards count what to delete in code units, in code points or by pressing Backspace. Programs count in their own way:

| Backspaces that erase | 😀 你 한 𠮷 | ❤️ | 👍🏽 🇧🇷 | 👩‍💻 | e with a separate accent |
| --- | --- | --- | --- | --- | --- |
| Neovim, Claude Code, Codex | 1 | 1 | 1 | 1 | 1 |
| Bash, and zsh with `COMBINING_CHARS` | 1 | 1 | 2 | 2 | 1 |
| Zsh, Python, Node and a script's `read` | 1 | 2 | 2 | 3 | 2 |

Nothing tells which one is listening, so each visible character is erased with one backspace, however the keyboard counts.
That's never too many: at worst a part of the emoji stays on the screen for the next press. One for each code point ate the
letters before it. Half of a surrogate pair is never sent.

Gboard remembers an emoji that it typed and deletes all of its units at once even when it can't read any text. With **Off** and
**Literal**, `TerminalInput` therefore keeps the size of the last 512 characters, but not the characters.

## Ctrl+C from the screen

**Hold to Send Ctrl+C** asks for a hold of 0.6 seconds, or Android's own long press if that's longer.
[`Interrupt`](../app/src/main/java/dev/rexile/core/Interrupt.kt) decides when, each time a finger comes down. It reads what's
already known about the block and never the screen, so it can't tell an empty prompt from a full one.

| In front | Ctrl+C |
| --- | --- |
| A shell at its prompt, or an agent that isn't working | Held |
| A shell's script, an agent that reports work or shows it, or any other program | At once |
| A program that reads lines, such as `psql` or `python`, or that can have another prompt inside, such as `ssh`, `tmux`, `docker` or `sudo` | Held, unless it reports progress |
| Nothing known yet, or the program has ended | Held |

A server on Linux doesn't name the script that a shell runs. While a shell below the pane's own is in front, `TellScripts`
asks for the terminal's `input_mode` each time output goes quiet: a prompt that edits its line turns whole lines off, and a
script leaves them on. That says nothing about other programs, since `sqlite3` can leave them on at its prompt.

In doubt it's held. That costs half a second where something runs, and a cleared prompt doesn't come back.

| Way to send it | Covered | Why |
| --- | --- | --- |
| Sliding up on Escape, a suggested **^C**, someone's own key or a shortcut with Ctrl+C in it | Yes | One touch is enough to slip |
| **Stop**, in the dock, in the tab overview or next to the suggested keys | No | It's only there while an agent reports work, and it checks that this is still so |
| Ctrl latched on the bar, then C | No | That's two touches, and Android's keyboard doesn't say how long one lasts |
| A hardware keyboard, a key binding or remote control | No | Nobody slips there |

[`InterruptGuard`](../app/src/main/java/dev/rexile/ui/InterruptGuard.kt) remembers the connection and the program that a press
began with, and sends nothing if either has changed by its end. Leaving the pane or losing the key bar cancels the press.
With the option on, `HostHub.typeNow` sends these keys, held or not. They never wait for a connection like
[other typing](#typing-through-an-outage), and don't overtake text that does.

## Working an agent's menu

**Model and Effort** drives the menu that an agent draws for itself. [`AgentMenu`](../app/src/main/java/dev/rexile/core/AgentMenu.kt)
reads it from the screen, and [`AgentMenus`](../app/src/main/java/dev/rexile/ui/AgentMenus.kt) presses its keys, one at a time.

- **Reading.** The menu has to be the last thing on the screen, with one marked line, unique names and the program's own hint
  of what its keys do. The hint picks the key: `s` for this session, or Enter only where it says that it leads on or
  that the option is the default already. With another hint, a rebound key or no room for the hint, there's no menu.
- **Before each key** it checks the connection, the pane, the program, its reported status and the screen, which has to
  show the same menu with the same line marked as after the last key. The key goes out with `callNow` on the connection
  it began with. It never waits, and doesn't go out while other typing waits.
- **After each key** it reads until the screen shows what that key does, twice in a row. A key is never sent again.
- **Anything else ends it.** Nothing is undone, so the menu stays in the terminal for someone to finish. Closing the sheet
  sends Escape for each step, but only to the menu that was read. Anywhere else Escape can stop a turn or clear a prompt.
- **What's in use** is what the menu marks, and the result is what the program says after a choice. If it says nothing new,
  so does Rexile.

There's a moment between a check and its key in which the screen can still change. That's why the last key is a letter
where there's one: at a prompt it would only be typed.

Claude Code opens the menu with Alt+P and keeps what's in its prompt. Codex only has `/model`, so its prompt must be empty.
An empty one shows a faint hint, and that's how it's told from text. Return follows only once the prompt holds the command
and nothing else.

To add a program, try its menu first. It needs a marked line that text can show, a hint, a choice for the session and
a message that confirms it. [Coverage](compatibility.md#model-and-effort-menus) has why others are missing.

## From bytes to pixels

1. The data connection hands over bytes. Its queue is limited, so a slow phone slows the server down instead of filling
   the memory.
2. Each active terminal has a decoder thread. It feeds Ghostty up to 8 KiB at a time during a burst and
   waits for queued UI calls between slices. A parked terminal releases its decoder thread and input
   buffers once the server's resume window expires. Its last screen is still available.
3. The UI thread calls `update()`, which copies the visible cells to a shared buffer with a fingerprint for each row.
4. `TerminalView` records visible rows on demand. It reuses a drawing when a fingerprint matches
   and moves its RenderNode only when the row changes position.
   In stationary scrollback it checks the visible rows and screen metadata before scheduling a draw.
   Only dirty flags and the hidden scrollbar can change without a redraw. Selection, search, images,
   shared views and a visible scrollbar use the normal drawing path.

A terminal is `Live` while its stream is connected and the screen comes from that stream. A resume in the middle of
a snapshot waits for the new screen. One that's already on screen is live as soon as the server accepts the resume,
even if its history is still loading. Nothing says how much output the server has yet to resend, so for a moment
the screen can be behind. Keys follow the control connection and don't wait for `Live`. See
[Typing through an outage](#typing-through-an-outage).

The view is a classic Android `View` inside Compose, because it needs control over drawing, touch and the keyboard.
It reuses row recordings, sizes row metadata by height and releases offscreen image references. PNG decoding
copies Android bitmap rows into Ghostty's storage without an intermediate Java array of all the pixels.

### For a screen reader

[`ScreenReader`](../app/src/main/java/dev/rexile/term/ScreenReader.kt) hands each row with something on it to Android as an
item inside the terminal, from the last frame that was drawn. Nothing is computed until a service asks.

With touch exploration on, which TalkBack does, it also says that the lines changed, at most every 400 ms. With
**Read New Output** on, it compares the screen each time output has paused for 600 ms, and at most every three seconds:

| What changed | Read out |
| --- | --- |
| Up to 8 lines and 500 characters | All of it |
| More | How many lines, and the last one |
| Output that doesn't pause | Nothing until it does |
| Only the line with the cursor, or the rest of a command on it | Nothing. That's typing, and a pasted command can hold a secret. |
| The size of the terminal, as when the keyboard opens | Nothing |
| A working agent, a full-screen program, a hidden prompt, earlier output in view or a terminal that isn't in use | Nothing, also not later |

A line that a program wraps is two items, and a selection can't be adjusted without touch.

### Room for the keyboard

The keyboard makes `TerminalView` shorter. By default the grid follows once: `planHeight` tells the view where the slide
ends, so a terminal that shrinks waits for the end and one that grows asks at the start. What's laid over a terminal,
such as the composer, counts as `covered` and never changes the grid.

A pane that keeps its size (`Settings.steadyPanes`) counts the keyboard as covered too, along with the height that the
header and the row over the keys give up for it. The sum stays the same through the slide, so `setGrid` sees nothing new
and no resize goes out. In a split, each pane counts its share. [`KeptView`](../app/src/main/java/dev/rexile/term/KeptView.kt)
decides which rows show: down to the end of the output in a shell, around the cursor in a full-screen program, or
wherever a finger moved them until someone types.

The choice only changes the size this screen would ask for. Ownership is separate: `hold` claims a block, and
`setGrid` sends nothing for a block that this app doesn't own.

**Hide Key Bar** takes the row of keys out of both sums, so the grid is asked for its new size once, before the row has
finished sliding. The row counts as hidden for as long as a keyboard is connected, even while the one on the screen brings
it back, so a steady pane doesn't notice that one here either. `Configuration` says whether there's a keyboard, as for the
shortcuts in menus. One that goes counts for half a second more, because wireless ones come and go while they connect. It
can't tell a keyboard from a mouse receiver or a scanner that claims to be one, so hiding is a choice and undone in a tap.

Battery Saver and severe thermal pressure pause decorative motion, double the interval for overview
previews and target about 30 frames per second for continuous output. The view reserves the next
redraw before accepting another notification from the decoder. For a second after a key it doesn't wait, because the
output is probably the echo. Touch and keyboard input still request frames directly. Reduced motion on its own
leaves terminal output at its normal cadence.

### When the window changes

A turn, a fold, a split screen and a second display all arrive as another size. `MainActivity` handles those changes itself, so
the activity stays. In `Root`, screens keep one place in the composition at every width, with or without the list at the side.
Composing them somewhere else would start the terminal over: the composer closes, and the next letters go to the shell.

- **Panes do change places** when a tab goes from one pane at a time to its split, at 600 dp. The new view takes over the
  terminal, and a word that the old one was composing goes out as it leaves. A view that's `leaving` asks for no size.
- **A window passes through sizes that aren't its own** while it turns. `TerminalView` waits 70 ms for the last one. The
  keyboard can close and open again and system bars can move, which takes a resize each.
- **A size that changes offline** is sent again once the control connection is back.
- **Android can still make the activity again,** for a change that the manifest doesn't list or to free memory.
  [`Unfinished`](../app/src/main/java/dev/rexile/ui/Unfinished.kt) belongs to the window instead. It has the drafts, the messages and files
  on their way, and photos that wait for a choice. It's in memory only, so it goes with the window or the process.
  An open search, dialog or menu closes.

### Keeping the screen on

With `Settings.keepScreenOn`, each `PaneView` sets `keepScreenOn` on its own `TerminalView` through
[`KeepScreenOn`](../app/src/main/java/dev/rexile/ui/ScreenOn.kt). Android combines the views of a window and counts
only windows in view, so tabs, other hosts and a second window need no bookkeeping here. A wake lock would need its own
release on every way out and a permission. The flag can't turn a screen on, and the person's usual timeout starts
over when it goes.

| Situation | Screen |
| --- | --- |
| `BlockInfo.working`: a reported or inferred status, or a progress report | On, until the limit |
| Waiting for an answer, done, failed, or progress that's paused | Android decides |
| The control connection or the pane's stream isn't live | Android decides, because the status may be old |
| Battery Saver, or the device is severely hot | Android decides |
| No touch, key or return to the window for `screenOnMinutes` | Android decides until the next one. New work alone doesn't count. |

`Attention` holds that last moment for each window. A touch only writes the time, and a single timer for each working
pane reads it when it runs out. Android doesn't tell a window about typing on the soft keyboard, so
`TerminalView.Host.onTyping` does. Typing in the composer and touches in a dialog aren't seen. Both still hold off
Android's own timeout, and sending is a touch again.

When a layout contains more panes than fit in the cache, wait for Compose to register the new views
before evicting idle terminals. Recheck the limit when the last view releases a pane. A second window
keeps its own reference so switching layouts in one window cannot evict the other window's terminal.

### Following the computer

A session has [one focus](protocol.md#focus) for all its clients. [`FocusTrail`](../app/src/main/java/dev/rexile/core/FocusTrail.kt)
finds the pane to show from the layouts of the host on screen. Within a session the focus itself is enough, so a change
missed offline is caught up. Another session counts only after its focus moves on a live connection, from a pane that’s
still there, and not at this app’s request.

[`FollowFocus`](../app/src/main/java/dev/rexile/ui/Following.kt) decides when to go. It never calls `focus_block`,
`own_block` or `resize`, so it can’t start a loop between clients. Keep it that way: `switchTo` with `chosen = false`
changes only this screen. A view or a pager that settles by itself isn’t a choice either, and must not move the focus.

While following is on, panes start without a claim, even with **Fit Terminals to This Screen**. **Fit here** makes the one
claim, and pauses following. Resuming gives it back.

## In the background

Off screen, streams pause at once and only the control connection stays. With Keep Connected, a foreground service keeps
it alive, and an alarm checks on it about every 15 minutes while the phone sleeps. Without it, the app disconnects after
20 seconds.

The control connection carries every event of every session, because the server can't leave a kind out and alerts need
them. Titles are most of it. Everything else that can wait is only noted, and read once someone looks. An alert reads the
end of a terminal, so `readEnd` asks for little of its start. [`BackgroundTrafficTest`](testing.md#background-traffic)
counts all this by kind of message. Run it after a change to what the app asks for off screen.

## What's saved

Each kind of data has a JSON file in the app's private storage. Existing files load synchronously so the
first screen sees the saved settings. A new install defers serializer setup until an edit. Each store's
writer starts on the first change, waits for 150 ms of quiet (at most one second) and streams the latest value through
`AtomicFile`. It retries a failed write after two seconds and again on the next edit. A file that can't be
read is kept as `.bad`. If that copy fails, leave the original in place. Secrets are encrypted with a key
in Android Keystore. See [Privacy](privacy.md).

### SSH keys

| What | Where |
| --- | --- |
| Private halves and passphrases | `secrets.json`, as `ssh-key:ID` and `ssh-passphrase:ID` |
| Names and public halves, for showing | `ssh_keys.json` |
| Which keys a host gets | `ssh.keys` of the host, with `device` for the one in Android Keystore |

A sign-in only needs the host and the secret. The list can be missing or out of date, and `AppStore.readKeys` completes
it from the secrets whenever a screen shows it. It only adds, so it can stop anywhere and run again.

The key from before there was a library keeps its old place, `ssh-key` and `ssh-passphrase`, under the id `imported`.
Nothing copies, moves or deletes it until someone removes that key, and an older version still finds it there. A host
without `ssh.keys` goes on with the device key and that one. Don't give new hosts a null there.

Downloads go straight to a pending MediaStore entry or a private file for sharing. Publish only after the
stream closes cleanly and size or archive checks pass. Stage external upload sources whose size can be
unreliable. Use the existing private file for camera and clipboard images.

[Photos.kt](../app/src/main/java/dev/rexile/ui/Photos.kt) makes JPEG copies of large and HEIC photos. `jpegHeader` and
`heicHeader` read the format and the size from the first bytes, `smallerCopy` and `heicCopy` decide whether a copy is worth
offering, and `writeJpeg` turns anything that Android can decode into an upright sRGB JPEG without metadata. It decodes
one picture at a time, whole or at 1/2, 1/4 or 1/8, and never more than 16 million pixels. A copy that can't be made stops
the message. The original may hold a location, so it only goes out when someone chooses it.

Android decodes all of a HEIC whatever the sample, so `heicCopy` counts that and the result against 32 million pixels.
That covers photos of 24 megapixels, not of 48, and grew the app by 190 MiB at most on a phone with 4 GB. In tests, Android 10
and 13 ignored the mirroring of a HEIC and Android 16 applied it, so before 16 a mirrored one gets no copy. The server puts each upload in a folder of its own, so equal names in a batch don't collide.
