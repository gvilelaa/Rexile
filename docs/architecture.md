# Architecture

Rexile is a client. Sessions, layouts, sizes and history belong to the Rex server, and the app keeps a live copy of what
it needs to show.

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
| `…/net` | Addresses, routes and sign-ins | `Router.kt`, `Ssh.kt`, `Tailscale.kt` |
| `…/term` | The terminal view, painter, box drawing, fonts and themes | `TerminalView.kt`, `NativeTerminal.kt` |
| `…/ui` | Screens, components, motion and every action | `Controller.kt`, `Theme.kt` |
| `…/data` | What's saved | `Store.kt`, `Models.kt` |
| `app/src/main/cpp` | The bridge to `libghostty-vt`: snapshots, stream filtering, cell export | `rexterm.cpp` |
| `tsbridge` | The Go library around Tailscale's `tsnet` | `tsbridge.go` |

## The main objects

- **`Graph`** holds what lives as long as the process, and decides when to be connected. There's no dependency injection
  framework.
- **`HostHub`** is everything the app knows about one server, kept live over one control connection. It publishes an
  immutable `HostState` as a `StateFlow`, and reconnects by itself.
- **`TerminalSession`** shows one block: its output stream, its size and the input that goes to it.
- **`NativeTerminal`** wraps one Ghostty terminal.
- **`Controller`** has the navigation and every action that the palette, menus, key bindings and other devices can run.
  An action exists once, and each way to start it leads there.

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

`Router` turns an address into a `Route`: a URL and an OkHttp client that knows how to get there. The code above it never
learns which kind it has.

- **Direct** uses the phone's own network.
- **Built-in Tailscale** goes through a SOCKS5 proxy that `tsbridge` opens on loopback, with credentials. It never touches
  Android's VPN or routes.
- **SSH** opens a channel to the Rex socket and presents it to OkHttp as a socket. It can go through the built-in
  Tailscale too.

Names are resolved on the far side, because a tailnet or SSH name means nothing on the phone.

## From bytes to pixels

1. The data connection hands over bytes. Its queue is limited, so a slow phone slows the server down instead of filling
   the memory.
2. One thread for each terminal calls `pump()`, which feeds Ghostty a piece at a time and lets the screen draw in between.
3. The UI thread calls `update()`, which copies the visible cells to a shared buffer with a fingerprint for each row.
4. `TerminalView` reuses the drawing of any row whose fingerprint it knows, wherever the row moved to.

The view is a classic Android `View` inside Compose, because it needs control over drawing, touch and the keyboard.

## In the background

Off screen, streams pause at once and only the control connection stays. With Keep Connected, a foreground service keeps
it alive, and an alarm checks on it about every 15 minutes while the phone sleeps. Without it, the app disconnects after
20 seconds. [Performance](performance.md) has the measurements.

## What's saved

Each kind of data has a JSON file in the app's private storage, written atomically. A file that can't be read is kept as
`.bad` instead of being overwritten. Secrets are encrypted with a key in Android Keystore. See [Privacy](privacy.md).
