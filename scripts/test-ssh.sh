#!/usr/bin/env bash
# Runs a throwaway sshd on loopback, with its own keys, for SshTest. It prints the instrumentation arguments.
# Usage: test-ssh.sh REX_SOCKET [PORT]
# The next port is a second server that knows another key. It stops answering whoever offers any other one, so a login
# that shows it the key of the first server never gets in.
set -euo pipefail
socket="$1"
port="${2:-2299}"
dir="$(mktemp -d)"
trap 'rm -rf "$dir"' EXIT
chmod 700 "$dir"
ssh-keygen -q -t ed25519 -N '' -f "$dir/host"
ssh-keygen -q -t ed25519 -N '' -f "$dir/user"
ssh-keygen -q -t ed25519 -N throwaway -f "$dir/other"
cp "$dir/user.pub" "$dir/authorized"
cp "$dir/other.pub" "$dir/authorized-other"
# A login with something to say, whose rex names the given socket and never your own server. Only these programs are on
# its PATH, and its user id leads to no other server either.
mkdir "$dir/bin" "$dir/run"
for tool in sh cat dirname grep head ln mv rm sleep; do ln -s "$(command -v "$tool")" "$dir/bin/$tool"; done
cat > "$dir/bin/id" <<'EOF'
#!/bin/sh
if [ "$1" = -u ]; then echo 4294967; else echo tester; fi
EOF
# What this rex does is up to the file "mode", which a test writes over SSH. Each start leaves a line in "starts", and
# so does a server that rex would have started by itself.
cat > "$dir/bin/rex" <<EOF
#!/bin/sh
mode=running; [ -f "\$HOME/mode" ] && mode=\$(cat "\$HOME/mode")
own="\$HOME/run/server.sock"
case "\$*" in
  "--autostart=false whoami") ;;
  "server start") echo start >> "\$HOME/starts" ;;
  *) echo "by itself: \$*" >> "\$HOME/starts" ;;
esac
case "\$mode \$*" in
  running*) echo "endpoint: unix://$socket"; exit ;;
  denied*) echo "Error: connecting to Rex server unix://\$own: connecting to API control: dial unix \$own: connect: permission denied" >&2; exit 4 ;;
  *whoami)
    if [ -S "\$own" ]; then echo "endpoint: unix://\$own"; exit; fi
    echo "Error: no Rex server is running at \$own, and autostart is disabled" >&2; exit 4 ;;
esac
up() { ln -sf "$socket" "\$own"; }
case "\$mode" in
  stopped) up ;;
  slow) sleep 4; up ;;
  late) (sleep 4; up) > /dev/null 2>&1 & ;;
  drop)
    # Ends this login, whose sshd is a few processes up, while the server is still on its way.
    (sleep 4; up) > /dev/null 2>&1 &
    pid=\$\$
    while [ "\$pid" -gt 1 ] && ! grep -q "^Name:.*sshd" "/proc/\$pid/status"; do
      while read -r name value; do if [ "\$name" = PPid: ]; then pid=\$value; break; fi; done < "/proc/\$pid/status"
    done
    if [ "\$pid" -gt 1 ]; then kill "\$pid"; fi ;;
  silent) ;;
  broken) echo "Error: starting Rex server: the disk is full" >&2; exit 1 ;;
esac
EOF
cat > "$dir/.profile" <<EOF
echo "Welcome to the test server"
echo "Updates are waiting" >&2
PATH="$dir/bin"
EOF
cat > "$dir/login" <<EOF
#!/bin/sh
HOME="$dir" exec sh -c "\$SSH_ORIGINAL_COMMAND"
EOF
chmod +x "$dir/bin/rex" "$dir/bin/id" "$dir/login"
cat > "$dir/config" <<EOF
ListenAddress 127.0.0.1
Port $port
Port $((port + 1))
HostKey $dir/host
AuthorizedKeysFile $dir/authorized
PidFile $dir/pid
StrictModes no
UsePAM no
PasswordAuthentication no
KbdInteractiveAuthentication no
AllowStreamLocalForwarding yes
ForceCommand $dir/login
Match LocalPort $((port + 1))
  AuthorizedKeysFile $dir/authorized-other
  AuthorizedKeysCommand $(command -v sleep) 60
  AuthorizedKeysCommandUser $(id -un)
EOF
# Rexile looks for rex in these places too, so without its own a test could reach yours.
fake=(-e sshFake "$dir")
for rex in /opt/homebrew/bin/rex /usr/local/bin/rex; do if [[ -e $rex ]]; then fake=(); fi; done
echo "-e sshAddress ssh://$(id -un)@10.0.2.2:$port$socket -e sshAuthorized $dir/authorized -e sshKey $(base64 -w0 "$dir/user")" \
  "-e sshOtherAddress ssh://$(id -un)@10.0.2.2:$((port + 1))$socket -e sshOtherKey $(base64 -w0 "$dir/other") -e sshOtherPassphrase throwaway ${fake[*]}"
"$(command -v sshd || echo /usr/sbin/sshd)" -D -e -f "$dir/config"
