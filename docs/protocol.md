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
- The snapshot decoder reads ahead, so take the bytes past `SOURCE_OFFSET` and feed them to the terminal.
- Rex's APC messages can be split across WebSocket messages. Hold back any tail that could start one.
- `client.key` with `key` set to `unidentified` types `text` of any length, in order with other keys.
  `com.superlogical.terminal.write` doesn't keep that order.
