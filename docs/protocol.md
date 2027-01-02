# Protocol notes

Start with `/llms.txt` and `/api/help` on the target server. These notes describe behavior observed
with Rex 1.0.1 (API 31) and 1.1.0-preview.4 (API 69). Check the negotiated revision in
**Settings > Developer > Diagnostics** and compare it with the [compatibility matrix](compatibility.md).

[File transfers](#rexdatabytesv1) · [Tunnels](#tunnels) · [Terminal streams](#terminal-streams) ·
[Focus](#focus) · [Agent status](#status-and-progress) · [Prompts](#prompts)

## Negotiation and blocks

- Advertise `api_revision` 69 on the control connection. Read the revision in the reply on every connection.
  Rex 1.0.1 answers with 31. An absent revision takes the conservative path.
- For undo, send `undoable` on revisions below 33, then `undoable_for_secs` with the value 60 from 33 on.
  Keep the undo stack local to the window that closed the panes.
- In a session view, `ui` containing `terminal` means that a block provides a terminal interface, including
  resize and size calls under its own creator namespace. If the field is absent, fall back to the terminal
  creator. Use `availability` to explain why a block can't take calls. Refresh the view after availability changes.
- In the preview, create a browser with `session.new_split`, flavor `com.superlogical.fs.browser` and the folder
  in `options.working_dir`. For a file use `session.open_items` with `with` set to `com.superlogical.viewer.file`,
  the opener block and an idempotency key. A block on another machine can resolve the same path differently.
  Check the block's `host_id` before offering these commands.
- Ask the active browser or viewer for `shortcuts` when the user opens that palette. A disabled action may
  become available after a file loads. Pass only recognized methods and arguments to the original block.
- Revision 69 supports `com.superlogical.terminal.input`. A paste followed by a key part for Enter writes the
  whole message in order. On older servers send the paste event, then give the program time to handle it
  before sending the key.

## `rex.data.bytes.v1`

Uploads, downloads and tunnels use it. The handshake is the same as a terminal stream's: HELLO with a ticket, then
WELCOME. After that:

- Each binary message is raw bytes, in both directions.
- An empty binary message ends the sender's input. The other direction stays open.
- The server closes with status 1000 once everything is in place. Any other status means the transfer failed.

Keep the empty message when splitting a large message into chunks. On a forwarded socket it calls
`shutdownOutput()` on just that side. Keep the client's input open for its reply.

For `upload_begin` in the terminal, the client sends the file's bytes and then an empty message. For `download_begin`,
it sends an empty message at once and reads until the close. Small downloads can already have closed by the time
the empty message is queued. Check the final status and the byte count where a size was given. Delete the
partial local file on failure or cancellation.

For a directory, create a detached `com.superlogical.fs.fs` block in the session. Send one absolute path
and `recursive` to its `download_begin`. Wildcards have meaning to the server, so disable archive download
for paths containing them. Require a single root and a clean stream close. The advertised size counts file
contents only, so allow archive headers and padding and check the tar trailer. Close the detached block after
the transfer, including on cancellation. The phone shares or saves the archive without extracting entries.

## Tunnels

`com.superlogical.tunnel.dial` is a block that connects to one host and port. For each connection:

1. Create the block once with `session.new_block` and options `{"host": "127.0.0.1", "port": 3000}`.
2. Claim it with `session.own_block`. Only the owner may open streams.
3. Call `data.connect` with `data_ref_id` set to `conn:<uuid>`, a new UUID each time, and
   `subprotocol` set to `rex.data.bytes.v1`.
4. Open the data connection and exchange bytes.

## Terminal streams

- A drop while output is flowing often makes the server refuse the RESUME with reason `0x03`, because it doesn't resend
  bytes that were in flight. Get a new ticket and start over. The new snapshot has everything.
- The server also accepts a RESUME before the snapshot's screen has arrived, if nothing was in flight. The WELCOME
  doesn't tell how much output is still to come, and with an idle program nothing follows it.
- A RESUME works while the old connection still looks open to the server, and replaces it. A HELLO doesn't: it's refused
  with reason `0x02` until the server notices that the old one is gone, which can take minutes. So after a silent drop,
  resume first.
- Don't ping a data connection. The pong waits behind everything the server has already written, 300 to 400 KiB on a
  slow link, and Rex 1.0.1 drops the connection when it can't write one within 5 seconds. At 10 KiB/s, pings every
  30 seconds kept a history of 650 KiB from ever arriving. Listen for the server's own pings instead, which come
  every 120 seconds. While a stream is idle, an unsolicited pong every 30 seconds keeps the route open and gets no answer.
- The socket can be opened before there's a ticket, as long as the HELLO follows within 5 seconds.
- The snapshot decoder reads ahead, so take the bytes past `SOURCE_OFFSET` and feed them to the terminal.
- Rex's APC messages can be split across WebSocket messages. Hold back any tail that could start one.
  If a control record with this stream's nonce remains unterminated beyond 1 MiB, fail the decoder and
  request a fresh snapshot. This guard does not limit ordinary text or Kitty graphics.
- Advance the resume offset only by the bytes handed to the decoder. A failed snapshot wakes the producer
  and starts over with a new ticket. Never resume that broken decoder.
- The server retains [about 64 MiB](https://www.superlogical.com/rex/docs/automate/shell-scripting) of terminal pages for each
  terminal, which is some 96,000 lines at 80 columns. As a snapshot that's 7.4 MiB of ASCII, or up to about 30 MiB with
  four-byte characters or a new color in every cell. Images have a limit of their own. Rex 1.0.1 keeps the newest
  128 MiB of pixels and sends them uncompressed, so only images take a snapshot past 100 MiB.
- An image that a program hasn't finished sending comes before READY with all its bytes, so the first screen waits for it.
- `client.key` with `key` set to `unidentified` types `text` of any length, in order with other keys.
  `com.superlogical.terminal.write` doesn't keep that order.

## Themes

- A server doesn't know a client's theme, only the colors that `set_theme` gave each terminal. A terminal wears those of
  its owner.
- A new terminal stream has a `resize` message in the snapshot, with the terminal's `owner`, and then a `theme` message.
  It lists only what differs from the built-in colors, and a terminal with none has no such message. Both come after
  the whole history, so reading them costs as much as opening the terminal. All terminals of an owner have the same colors,
  so read the smallest: `format` as `vt` with `max_bytes` 1 answers with the `total` in about 100 bytes.
- `format` with `extra_palette` starts with all 256 colors of the palette, some 8 KB, but never has the background, the
  foreground or the cursor. Solarized and others share a palette between light and dark, so it can't tell those apart.
- The name of the theme isn't sent, nor are the selection's colors or the cursor's text color.

## Connection setup and round trips

- `session.bootstrap` returns the layout of every session in `attach_session_ids`, and with `data_tickets` a ticket for
  each of their terminals. One trip replaces four. The server skips unknown session IDs. On a cold
  restore include the saved session once, retain only the matching ticket, and still wait for a mounted
  terminal to open a data connection. A stale ID falls back to the current layout and normal ticket request.
- `client.set_label` with the label that the client has already does nothing and answers with `{}`, which makes it the
  cheapest way to see whether the server is there.
- Control and data can fail independently. Recent data can extend a control request's deadline by at most
  one additional response window. Unsolicited events can still arrive while requests from the phone
  go missing. An earlier reply buys more time, but only the reply to the latest request clears the wait.
  While foregrounded, check after 20 seconds of quiet or 60 seconds without control traffic even if
  terminals are busy. Use four minutes in the background while awake.
- Changes to one layout during a pending `session.view` need one follow-up read. Apply the latest revision
  and request metadata only for new or missing panes. Reconnect still refreshes the host.
- There's no way to leave out a kind of block event. An agent that animates its title sends about one a second.
  Each is 385 bytes, because Rex 1.0.1 doesn't compress a message that small, and at most ten a second arrive.
  `rex.on` has no effect in `client.set_script`.
- `format` returns the whole history, and fails when it's over 1 MiB. With `max_bytes` it returns an `id` and the
  `total`, and `blob_read` can then read only the end.
- `format` as text leaves out empty rows at the bottom. As `vt` it has all of them, and `extra_cursor` ends it with
  the cursor's position. Together they tell one screen from another with the same words. Checked on revision 31 only.

## Focus

Checked with two clients on Rex 1.0.1 (API 31).

- The focus belongs to the session, not to a client. `session.view` has it as `active_window_id` and each window’s
  `focused_block_id`. A window keeps its own while another one is active.
- Every move raises the revision and sends `session_view_changed`, after `active_window_changed` if the window changed.
  Focusing the block that has it already does nothing. Neither do `focus` events sent to a block.
- Nothing says who moved it. The client that did gets the same events as the others. When the focused pane closes, the
  focus moves too, and only the missing pane tells that apart.
- Nothing says which session a client is showing. `session_ids` in `client.list` has all that it attached to, and
  claiming blocks that a client owns already sends no event.

## Status and progress

| Signal | How the client uses it |
| --- | --- |
| Root program status | Drives notifications. A reported question still requires a fresh check before answering. |
| Child program status | Highlights a pane in the session list. |
| Terminal text or title | Suggests activity and directs the user to the terminal for review. |
| Progress event | Updates the progress bar. A pause can trigger a prompt check. |

- [OSC 7501](https://www.superlogical.com/rex/docs/build/program-status) is the primary source for every program.
  Read `program_status` on connection and keep its records up to date with changes and removals. A child record's ID
  may be in the event envelope. Resolve it before applying any root-only handling. The root speaks for notifications.
  Helpers can still make a pane stand out in the session list when they need attention.
- With Rex 1.0.1 and a local model fixture, Codex 0.180.0 reported working, approval, interruption (idle), done
  and error. Its approvals show the environment, reason and command. The reason can itself end in a question mark.
  Its errors can have no message, so read the last failure line for the notification. Pi 1.12.0 reported working,
  done and error. Only extract its unmarked reply after a completion and above an empty editor.
- OpenCode 2.3.0 returned from working to idle after a reply, an interruption and a failure. On that specific
  transition, check the latest turn footer once. A completed reply or an error can be displayed separately from
  the idle record. Leave interrupted and ambiguous turns idle.
- For a recognized foreground agent with no records, look for a current menu, interrupt controls, a turn footer
  or a status mark in the title. Gemini CLI [documents its title marks](https://github.com/google-gemini/gemini-cli/blob/main/schemas/settings.schema.json).
  Reuse the last drawn screen after output settles. Skip scrollback, hidden input and incomplete frames. Off screen,
  a foreground connection can inspect a newly discovered agent. A title transition, the end of progress or a desktop
  notification can trigger another bounded read. Revision 69 can limit `format` to the active screen. Older servers
  may include history, so only examine the tail. No timer polls inactive panes.
- These observations are display hints. They never create server records or enable answers from notifications or
  the session list. In the terminal, both the current frame and a fresh server read must agree on the question,
  options and shortcuts before showing or sending a detected answer. Reconnecting cancels a pending answer.
  A program that sends no events can change unnoticed off screen. Custom themes, key bindings,
  translations, clipped output and new layouts can hide recognizable cues.
- `progress_report` (OSC 9;4) arrives as an event of its own. The server doesn't turn it into a program status, and there's
  no method to read it later, so it's lost if it changed while the client was away. A paused progress bar can trigger
  one check for a prompt in a recognized agent. Pause alone is insufficient to report a question. The server sends no
  removal when a program dies, and `process_changed` can come about 100 ms after the first report of a new program. Keep
  a report while programs start, and drop it once a process from the previous `ancestors` is back in front.
- `server.version` names the version `rex_version`.

## Prompts

A prompt belongs to the connection that it arrived on. When that drops, the server stops counting on this client, and an
answer over the next connection fails with `not_found`. Close the prompt as soon as the connection goes.

## Images

The stream carries Kitty graphics as the program sent them, and the snapshot carries the images of the screen and its
history. Sizes are in the cells of the client that owns the block, so scale them by `cell_width_px` and `cell_height_px`
from the latest `resize` message to this screen's own cells.
