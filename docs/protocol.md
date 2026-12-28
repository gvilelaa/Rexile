# Protocol notes

Every Rex server documents its API at `/llms.txt` and `/api/help`. Read those first. These notes cover what Rexile
relies on that they leave out, found by testing against a Rex 1.0.1 server (API revision 31). They may change.

## `rex.data.bytes.v1`

Uploads, downloads and tunnels use it. The handshake is the same as a terminal stream's: HELLO with a ticket, then
WELCOME. After that:

- Each binary message is raw bytes, in both directions.
- An empty binary message ends the sender's input. The other direction stays open.
- The server closes with status 1000 once everything is in place. Any other status means the transfer failed.

For `upload_begin` in the terminal, the client sends the file's bytes and then an empty message. For `download_begin`,
it sends an empty message at once and reads until the close.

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
- A RESUME works while the old connection still looks open to the server, and replaces it. A HELLO doesn't: it's refused
  with reason `0x02` until the server notices that the old one is gone, which can take minutes. So after a silent drop,
  resume first.
- The socket can be opened before there's a ticket, as long as the HELLO follows within 5 seconds.
- The snapshot decoder reads ahead, so take the bytes past `SOURCE_OFFSET` and feed them to the terminal.
- Rex's APC messages can be split across WebSocket messages. Hold back any tail that could start one.
- `client.key` with `key` set to `unidentified` types `text` of any length, in order with other keys.
  `com.superlogical.terminal.write` doesn't keep that order.

## Themes

- A server doesn't know a client's theme, only the colors that `set_theme` gave each terminal. A terminal wears those of
  its owner.
- A new terminal stream has a `resize` message in the snapshot, with the terminal's `owner`, and then a `theme` message.
  It lists only what differs from the built-in colors, and a terminal with none has no such message.
- The name of the theme isn't sent, nor are the selection's colors or the cursor's text color.

## Connecting in few trips

- `session.bootstrap` returns the layout of every session in `attach_session_ids`, and with `data_tickets` a ticket for
  each of their terminals. One trip replaces four.
- `client.set_label` with the label that the client has already does nothing and answers with `{}`, which makes it the
  cheapest way to see whether the server is there.
- There's no way to leave out a kind of block event. An agent that animates its title sends about one a second.
  `rex.on` has no effect in `client.set_script`.
- `format` returns the whole history, and fails when it's over 1 MiB. With `max_bytes` it returns an `id` and the
  `total`, and `blob_read` can then read only the end.

## Status and progress

- `progress_report` (OSC 9;4) arrives as an event of its own. The server doesn't turn it into a program status, and there's
  no method to read it later, so it's lost if it changed while the client was away.
- `server.version` names the version `rex_version`.

## Prompts

A prompt belongs to the connection that it arrived on. When that drops, the server stops counting on this client, and an
answer over the next connection fails with `not_found`. Close the prompt as soon as the connection goes.

## Images

The stream carries Kitty graphics as the program sent them, and the snapshot carries the images that are on screen. Sizes
are in the cells of the client that owns the block, so scale them by `cell_width_px` and `cell_height_px` from the latest
`resize` message to this screen's own cells.
