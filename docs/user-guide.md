# User guide

[Sessions and agents](#sessions-and-agents) · [Terminal](#the-terminal) · [Typing](#typing-on-a-phone) ·
[Screen readers](#with-a-screen-reader) · [Windows and panes](#tabs-panes-and-windows) · [Files](#files) ·
[Alerts](#alerts) · [Connections](#connections) · [Themes](#themes-and-looks) ·
[Command palette](#key-bindings-the-palette-and-remote-control)

New to Rexile? [Connect your first host](getting-started.md). A **host** is a saved connection to a Rex server.
Each **session** contains tabs. A tab can split into several **panes**, each showing a shell or another program.

## Sessions and agents

The first screen lists the sessions of every host. Tap a count at the top to see just the tabs that need attention,
failed or are working. Tap it again to clear that filter.

- **Search and filter** accepts several words. Try a computer, a project folder and a program together. If the match
  is in another pane of a split, opening the result takes you straight to that pane. Use the up and down arrows
  to select a match. Return opens the selection, or the first match if you haven’t selected one.
- **Pin tab** is in the menu when you hold a tab. Pinned tabs stay above your sessions on this device, even if you
  move one to another session. This leaves the tab order on your computer alone. Hold a pin to remove it.

### Review pending requests

- **Pending questions** appear above the session list. When a verified choice is available, tap it to answer directly.
  Tap the agent's name to open it.
- **Agents** groups panes across computers by activity. Idle includes recognized agents with no active status.
  Choose **Next Waiting Agent** from the palette to visit pending requests in order, starting with the oldest.

### Manage tabs

- The **+** opens a menu. Drag it onto a session to open a tab there, or to the foot of the screen for a new session.
- **Swipe a tab** to the left to close it, or to the right to mark it as read or unread.
- **Pull the list down** to check the connection to every host.
- **Undo** brings back what you closed in the last minute, one after another, whole sessions included.
- **Pane details** in the terminal's menu shows the working directory, the grid size, what's running and any resume
  records. Tap the directory or the block ID to copy it.

### How Rexile reads activity

Rexile uses the status a program reports to Rex. For recognized agents that don’t report a status, it looks for
signs such as a permission menu, a progress indicator or an end-of-turn marker. Open **Pane details** to check
whether a status was detected on screen. For example, Codex and Pi can report status directly, while OpenCode can
return to idle after both a completed turn and an interruption.

A detected question needs review in the terminal. A shortcut appears there only when the visible question and
the server’s copy agree. Custom prompts and translated controls may be missed. A quiet background pane may need
to be opened to refresh its status. See [Status and progress](protocol.md#status-and-progress) for details.

## The terminal

The engine is `libghostty-vt`, the core of Ghostty. It has true color, reflow, graphemes, hyperlinks, scrollback, and
inline images and animations (Kitty graphics).

- **A question** from the program shows as a card with its answers. Swipe the card down to fold it away.
- **Find** searches the whole history. Hold a word and choose **Find** to search for it, or **Compose** to add the
  selection to a draft. Use the arrows or F3 and Shift+F3 to move between matches.
- **Scroll back** to see the history button beside the arrow to the latest output. Tap it to search, jump to the
  beginning, or move between prompts in shells that mark them. Drag the scroll bar to see your position.
- **Pinch** changes the text size, or opens the tab overview if you choose that in **Settings > Terminal**.
- **Links** are checked. Rexile asks before it opens one whose text names another site, or one that opens another app.
  `file://` links download from the server.
- **Links to `localhost`** ask before opening a TCP forward on the phone. Any app on the phone can
  use the port while it is open. A link opens it for 30 minutes, including time spent using it.
  Opening the link again during that time reuses the port without extending the deadline.
  For longer sessions, choose **Keep it forwarded** in **Listening Ports**. Use **Close Port Forward**
  to stop it early. Disabling the host or changing its address or SSH settings also closes these forwards.
  Each new forward gets a fresh loopback address and port. Use **Open here** or **Copy address**
  in **Close Port Forward** to use that address. Reopening a closed forward can require signing in again.
  Sites that require a literal `localhost` host name, a matching HTTPS certificate or fixed callback
  URLs may need a port saved in the host settings. Saved ports follow their own switches and share
  the browser’s `localhost` storage with other services on that origin.
- **With a mouse or trackpad**, drag to select, double-click a word, triple-click a line, hold Alt for a rectangle and
  Shift to extend, and right-click for a menu. Programs that use the mouse get it.
- **Keep size with the keyboard open**, in **Pane details**, leaves a terminal its rows when the keyboard comes up, and
  moves the view to the prompt instead. Full-screen programs aren't drawn again and a long answer keeps its place. Drag
  to see the rows that don't fit. The choice is for one pane on one device, until the pane closes. It never takes the
  size from another device.
- **Smooth Terminal Resizing**, in **Settings > Terminal**, previews how text will wrap while the server resizes an
  ordinary shell.
- **Keep Screen On While Working**, in **Settings > Terminal**, stops the screen from turning off while an agent or
  another program in view says that it's busy. It ends when the program finishes or asks something, when you leave the
  terminal, and 5, 15 or 30 minutes after your last touch or key. Android's own timeout then applies. A lit screen uses
  more battery, so it's off by default and does nothing in Battery Saver.

### Sharing a terminal with your computer

A terminal has one size at a time. While it's visible on the phone, Rexile takes the size back if another client opens
it. Leave the terminal or put Rexile in the background to give the computer control again.

### Following your computer

Turn on **Settings > Terminal > Follow the Computer’s Focus** to go wherever the focus goes in the tab you have open.
With **Follow Tabs and Sessions Too** the phone may also leave that tab. Terminals keep the computer’s size.

- An eye over the terminal shows that it follows. Tap it for **Fit here**, which takes the size for this screen, or to stop.
- The phone waits while the keyboard, the composer, a search, a selection or a menu is open, and while you read earlier
  output. It goes 10 seconds after your last touch or key. **Go** doesn’t wait.
- Going to another pane yourself, or tapping **Fit here**, pauses it until you tap **Resume**.
- Rex has one focus for each session, whoever moves it. A second computer, a script and a swipe on another phone count
  too. It doesn’t say which session a computer shows, so the phone changes sessions once the focus moves in the other one.

## Typing on a phone

- **The key bar** can be rearranged in **Settings > Keyboard > Key Bar Layout**. Drag the joystick for an arrow, hold to
  repeat, or tap it for navigation and editing keys. Double-tap a modifier to lock it. Slide up for the small action
  written above a key.
- **Suggested keys** follow the program on screen and match the server’s system, PowerShell included. Find model and
  effort keys for agents, and shortcuts for git tools, editors, databases and shells. Approval shortcuts stay hidden
  during authentication or when a question is inferred from a title or screen.
- **Model and effort** for Claude Code and Codex are in the terminal menu and the command palette. Rexile opens the
  agent's own menu, shows its options in a sheet and presses its keys for you. The choice counts for this session only and
  leaves the agent's default alone. Afterwards you see what the agent says it changed to. The agent has to be at rest,
  and Codex needs an empty prompt, because it opens the menu with a command. If anything else changes the menu, Rexile
  stops and you go on in the terminal. [Tested versions](compatibility.md#model-and-effort-menus)
- **Your own keys.** Tap **+** at the end of the suggested row. Write a key, several in a row such as `ctrl+x m`, or text
  in quotes.
- **The composer** floats over the terminal for long prompts and stays open after sending. While writing, use the bar
  to undo, redo, paste, move the cursor or wrap selected text in backticks. These edits stay on your phone. Close with
  the down arrow to keep the draft in that pane. A dot on the composer button marks unfinished work.
  Attach photos or files, take a picture, or reuse messages from the same pane. Hold the send button to leave out Return.
  If the connection drops during a send, check the terminal before retrying. A message can arrive before its receipt.
- **Large photos** can go as smaller copies. The composer shows both sizes to choose from. If you
  paste, drop or insert one straight into a terminal, Rexile asks first. **Original** is always the first choice and arrives byte for byte.
  **Smaller** is about 2048 pixels on the long side and leaves out the location and the camera details. It's offered
  for JPEG photos when it saves at least half and 1 MB. Screenshots and other pictures go as they are.
- **HEIC photos** of any size up to about 25 megapixels can go as JPEG, which more programs open. **JPEG** then takes the place of
  **Smaller** and covers the large photos in the same message too. Before Android 16, mirrored ones only go as they are.
- **Paste a picture** and it's uploaded, with its path typed for you. On a split screen, drag a file from another app
  onto a shell.
- **Autocorrect** can fix recently typed text on the same line. For that, Rexile keeps up to 512 UTF-16 units in memory.
  It forgets them when you send a separate terminal key, and turns suggestions off at password prompts it detects.
  **Off** asks for no suggestions, which leaves some habits to the keyboard: Gboard still turns two spaces into
  a full stop and can get paths wrong.
- **Literal** in the same setting types exactly the keys you press, one at a time, and keeps none of them. Use it if commands
  or paths change while you type. The keyboard then takes the terminal for a password that shows, so swiping, dictation,
  emoji and Chinese, Japanese or Korean may be missing. Gboard shows a row of numbers instead. The composer keeps all of these.
- **Hide Keyboard After Sending**, in **Settings > Keyboard**, makes room for the reply when you send a message or run a
  command. New lines, pastes, answers to prompts and full-screen programs such as vim leave the keyboard open.
- **Return Starts a New Line**, also in **Settings > Keyboard**, lets you write several lines to Codex, Claude Code, OpenCode
  and Pi without sending the first one. A send key joins the bar there, and sliding up on the bar's Return sends too. Use
  either to run a slash command or pick from a menu that has no numbers. Answers to numbered questions, other programs and
  hardware keyboards work as before. It relies on the agent's default key for a new line, Ctrl+J.
- **Hold to Send Ctrl+C**, in **Settings > Keyboard > Key bar**, keeps a slip of the finger from clearing a long prompt. At a
  prompt, slide up on **esc** and hold until the bubble fills, or hold a **^C** key. Let go or move away before that and
  nothing is sent. A running program or a working agent still stops at once. Where Rexile can't tell, such as inside SSH or
  tmux, it asks you to hold. Screen readers and switches have a **Send Ctrl+C** action on the same keys. Stop, Ctrl followed
  by C, and hardware keyboards work as before.
- **Hide Key Bar**, in **Settings > Keyboard > Hardware keyboard**, gives the bar's row to the terminal while a keyboard is
  connected. The keyboard button next to **Arrange panes** brings the bar back until that keyboard disconnects or folds
  away. Paste, photos, files, the composer and the palette are in the terminal's menu meanwhile. The bar always comes with
  the on-screen keyboard.

## With a screen reader

Rexile works with TalkBack. What's drawn with symbols or done with a gesture has a name or an action as well.

- **Each line of a terminal is an item.** Touch the screen to hear the line under your finger, or swipe right through the
  lines. Frames, bars and spinners are left out. The actions of a line copy it or open its link. Of TalkBack's reading
  controls, **Characters** and **Words** spell a line, and **Controls** skips the lines.
- **The terminal itself** comes before its first line. Double-tap it to open the keyboard. Its actions show earlier output a
  page at a time and copy what's on screen.
- **New output can be read out** once it pauses, if you turn on **Settings > Terminal > Read New Output**. You hear up to
  eight short lines, or how many came and the last one. Nothing is read while output keeps coming, an agent works or a
  full-screen program is open, nor is the line you type on.
- **Keys** that do something else when you slide up have that as an action, such as **Send Ctrl+C** on Escape. Double-tap
  the joystick for a row of arrow and navigation keys.
- **To go to another pane** without swiping, use the row of panes under the terminal. Double-tap and hold one for its
  options. **Arrange panes** moves and resizes them. A floating pane can only be docked there.
- **To change the text size** without pinching, use **Settings > Terminal > Font Size**.
- **To select a part of the output**, copy lines one by one or use **Select All** in the command palette. There's no other
  way yet with TalkBack on.

A password that a program doesn't show isn't read out either. TalkBack may say the keys of Android's keyboard as you touch
them, which you can change in its own settings.

## Tabs, panes and windows

Phones show one pane at a time. Swipe between them, and swipe back from the first one to leave. Tablets show the
desktop's layout.

- **Tab overview** shows the session’s tabs. Hold one to move it and drag near the edge to scroll through a long
  list. Its menu also gives you controls to move or close it.
- **Arrange panes** maps the tab. Select a pane to move, resize, float or zoom it. Use the controls on the map
  when a divider is hard to reach.
- **New Window** in the command palette and **Move tab to new window** in the tab menu open another Android window.
  Android decides whether it goes side by side. Closing one leaves the shells running.

## Files

**Browse files** in the terminal's menu searches a directory, shows hidden entries, copies or inserts a path, starts a tab
in a folder, and saves a file or a folder archive to Downloads.

Tap **Select** to collect paths in different folders. **Review** lets you remove individual items. **Insert**
adds the quoted paths in selection order, ready for you to check before running the command. **Copy for shell**
puts the same text on the clipboard. Use the arrow by the folder name to go up or back to your previous search.

On Rex 1.1.0-preview.4 you can also open a browser or a viewer in a split. **Block shortcuts** has the controls that the
view offers.

## Alerts

Rexile tells you when a program needs you, fails or finishes, unless you're looking at that pane. A tap opens it. Alerts
from one host share a group, with those that wait for you at the top.

With the list of sessions in front of you, an agent that finishes or fails doesn't pop up, because the list shows it. Its
alert still waits in the shade.

**Answer from the alert.** When a program reports a question and shows a numbered menu, Rexile can offer the
choices as buttons. Authentication prompts and questions inferred from the screen require opening the terminal.

- The phone has to be unlocked. Android asks for that first.
- Rexile reads the terminal again before it sends anything. If the question changed or was answered elsewhere, nothing is
  sent and the alert says so. The same goes for a host that's out of reach.
- Buttons shorten long answers. "Yes, always" and "Yes, this session" allow more than this once, and the alert then has
  the full wording.
- You can only approve what the alert shows in full. For a longer command it has "No" and "Open".

**Reply to an agent.** When an agent such as Claude Code or Codex finishes, the alert has its last reply and a **Reply**
button if the program reported completion. Your message goes out only if the agent still waits at its prompt.
If delivery is uncertain, check the terminal before you send the message again.

An alert goes away once you look at the pane or the program moves on. Subagents don't send any.

To get alerts when Rexile isn't open:

1. Allow notifications in Android.
2. In **Settings > Notifications**, turn on **Activity Notifications**, the kinds you want, and **Keep Connected**.
3. Use the test alert there to see how it looks.

**Keep Connected** is off by default. Without it, Rexile disconnects 20 seconds after you leave.

<details>
<summary>What happens in the background</summary>

- Terminal output and previews pause as soon as Rexile goes off screen. Programs keep running on the server.
- If you return within about a minute, Rexile usually downloads only what's missing. After that, or if a lot was printed,
  it loads a fresh snapshot.
- With Keep Connected on, the control connection still receives agent events. Android requires an ongoing notification for
  this. It says which agents work and which need you, and you can hide it in the same settings. When an agent reports how
  far it is, it shows that too, and Android 16 can put it in the status bar.
- If you answer an alert after Android ended the app, Rexile connects for that answer. With Keep Connected on, it stays
  connected again.
- While the phone sleeps, Rexile checks the connection about every 15 minutes. Without a network, it waits for one.
- After reconnecting, it checks the latest state of the agents it knows. It can miss a state that came and went while
  offline.
- Alerts depend on the network and on Android keeping the service alive. Some manufacturers stop background apps early.

</details>

## Connections

| Way in | Good for |
| --- | --- |
| Tailscale app for Android | Reuse the phone’s active VPN and existing tailnet identity. Leave **Use Built-in Tailscale** off. |
| Built-in Tailscale | Connect only Rexile as a separate device, leaving Android’s VPN slot free. Supports a custom control server. |
| SSH | Servers you already reach by SSH. Supports jump hosts, SOCKS5 and HTTP proxies, imported keys, a P-256 or P-384 key in Android Keystore, and servers that ask for a code or send a link to approve the login. |
| HTTPS or HTTP | A local network, a VPN you already use or a reverse proxy. |

To switch routes, open **Settings > Tailscale**. Turn **Use Built-in Tailscale** off to use the Android
app’s VPN, or turn it on and sign in to use Rexile’s own node. Reconnect the host in Diagnostics.
The same [pairing code, tailnet URL or SSH login](getting-started.md#with-tailscale) works with either
route if the corresponding device has access.

A host can have several addresses, tried in order. Settings suggests hosts that a connected server knows and this phone
doesn't.

After a drop, streams go on where they stopped or reload from the server's snapshot. Rexile notices a change of network at
once and a silent connection within half a minute. It keeps trying a server that's out of reach, further and further
apart. What you type during an outage of a few seconds is sent once the connection is back.

The terminal's menu lists the ports that its programs have open, and opens one on the phone through a forward.

## Themes and looks

<img src="images/themes.webp" width="260" alt="The Themes page, with Catppuccin Mocha selected">

In **Settings > Themes**, search by name or sort by contrast. You can also import Ghostty and iTerm themes.

| Goal | Gesture |
| --- | --- |
| Apply a theme to its light or dark mode | Tap it in Settings, or select it in the palette and press Enter. The palette closes. |
| Preview without changing colors | Hold a theme in Settings or choose **Compare themes** from its menu. |
| Compare several options | Pin one reference and select other themes alongside it. |
| Undo a single color change | Restore that color in the theme editor. |

Applying a theme turns off **Match Rex on Your Computer**.

With **Match Rex on Your Computer** on, Rexile takes the theme of Rex on your computer each time it connects or comes back
to the front, light or dark mode included.

- It reads the colors of a terminal that the computer shows, so Rex has to have one open there.
- A theme from the collection gets its name back. Any other becomes a custom theme named after the computer.
- The theme for the other mode arrives once the computer switches to it.
- With several hosts, the first in the list where a computer has a terminal decides.

You can also import fonts, pick one of nine cursor trails, add home screen shortcuts and change the app's icon.

## Key bindings, the palette and remote control

The palette starts with a pending request if available, suggested tabs, shortcuts for the current pane
and up to three recent actions. **Type to search the full list.** The best match appears first.

### Search filters

Start in **All** with an empty search field. Tap a filter or type its prefix.

| Prefix | Filter | Try it |
| --- | --- | --- |
| `@` | Tabs | Find a project by folder or program name. |
| `>` | Actions | Search for **Next Waiting Agent**. |
| `/` | Files | From a shell, type a slash to browse its working directory or paste an absolute path. |
| `#` | Themes | Search for `Catppuccin` and select a theme to apply it. |
| `:` | Settings | Search for `terminal font size` to reveal the control. |

The palette keeps your query when you change filters. The **Files** filter has its own field so a command search
never becomes a remote path. In Settings, the search field stays visible above the scrolling results.
Wide windows show the categories alongside the selected page.

### Hardware keyboard

| Keys | Result |
| --- | --- |
| ↑ / ↓ | Move between rows. Press Enter immediately to open the selected result. |
| ← / → | Move between items in a selected row. |
| Tab / Shift+Tab | Step through individual results in either direction. |
| Ctrl+Tab | Switch filters. |
| Backspace in an empty filter | Return to **All**. |

### Bindings and remote control

Rexile's actions have the names that Rex uses, so `rex.bind` in the server's `init.lua` works here too: sequences such as
`ctrl+b>c`, key modes and Lua functions, on hardware keyboards and on the screen's. Your `rex.action`s are in the command
palette, and `rex.ui` prompts open on the phone.

With **Remote Control** on, your computer can drive the app:

```sh
rex -C PHONE actions                                               # every action, with its arguments
rex -C PHONE do client.setting.terminal.cursor.shader value=comet  # change a setting
```

`PHONE` is the phone's label or client ID. Remote Control is off by default.
