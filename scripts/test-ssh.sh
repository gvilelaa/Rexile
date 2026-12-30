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
# A login with something to say, whose rex names the given socket and never your own server.
mkdir "$dir/bin"
cat > "$dir/bin/rex" <<EOF
#!/bin/sh
echo "endpoint: unix://$socket"
EOF
cat > "$dir/.profile" <<EOF
echo "Welcome to the test server"
echo "Updates are waiting" >&2
PATH="$dir/bin:/usr/bin:/bin"
EOF
cat > "$dir/login" <<EOF
#!/bin/sh
HOME="$dir" exec sh -c "\$SSH_ORIGINAL_COMMAND"
EOF
chmod +x "$dir/bin/rex" "$dir/login"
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
echo "-e sshAddress ssh://$(id -un)@10.0.2.2:$port$socket -e sshAuthorized $dir/authorized -e sshKey $(base64 -w0 "$dir/user")" \
  "-e sshOtherAddress ssh://$(id -un)@10.0.2.2:$((port + 1))$socket -e sshOtherKey $(base64 -w0 "$dir/other") -e sshOtherPassphrase throwaway"
"$(command -v sshd || echo /usr/sbin/sshd)" -D -e -f "$dir/config"
