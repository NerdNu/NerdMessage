#!/usr/bin/env bash
# Exercise the plugin against disposable loopback-only Redis servers.
set -euo pipefail
umask 077
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
tmp="$(mktemp -d)"
pids=()
cleanup() {
    local pid
    for pid in "${pids[@]}"; do
        kill "$pid" 2>/dev/null || true
        wait "$pid" 2>/dev/null || true
    done
    rm -rf "$tmp"
}
trap cleanup EXIT
cd "$tmp"
export NERDMESSAGE_TEST_DIRECTORY="$PWD"
export NERDMESSAGE_TEST_PORT=$((20000 + RANDOM))

openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=NerdMessage-test \
    -addext basicConstraints=critical,CA:TRUE -keyout ca.key -out ca.pem
openssl req -new -newkey rsa:2048 -nodes -subj /CN=localhost -keyout server.key -out server.csr
printf 'subjectAltName=DNS:localhost\nextendedKeyUsage=serverAuth\n' > extensions
openssl x509 -req -days 1 -in server.csr -CA ca.pem -CAkey ca.key -CAcreateserial \
    -extfile extensions -out server.pem

cat > anonymous.conf <<EOF
port $NERDMESSAGE_TEST_PORT
user default on nopass -@all +ping +client
EOF
cat > authenticated.conf <<EOF
port $((NERDMESSAGE_TEST_PORT + 1))
tls-port $((NERDMESSAGE_TEST_PORT + 2))
tls-cert-file server.pem
tls-key-file server.key
tls-ca-cert-file ca.pem
tls-auth-clients no
user default on >legacy-password -@all +ping +client
user mail on >named-password -@all +ping +client +publish +psubscribe +punsubscribe &nerdmessage.*
EOF

for server in anonymous authenticated; do
    : > "$server.log"
    redis-server "$server.conf" --bind 127.0.0.1 --save '' --appendonly no > "$server.log" 2>&1 &
    pid=$!
    pids+=("$pid")
    for ((i=0; i<100; i++)); do
        if grep -q 'Ready to accept connections' "$server.log" || ! kill -0 "$pid" 2>/dev/null; then
            break
        fi
        sleep 0.05
    done
    if ! grep -q 'Ready to accept connections' "$server.log"; then
        cat "$server.log" >&2
        exit 1
    fi
done

cd "$root"
mvn test
