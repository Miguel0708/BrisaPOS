#!/bin/bash
# Ejecuta el comando indicado con WsgiDAV en 127.0.0.1 y una CA de prueba efímera.
set -eu
umask 077
base="$(cd "$(dirname "$0")" && pwd)"
if [ ! -d "$base/lib/wsgidav" ]; then
    python3 -m pip install --target "$base/lib" --no-cache-dir --disable-pip-version-check 'WsgiDAV==4.3.3'
fi
export BRISA_DAV_TEST="$(mktemp -d "$base/session.XXXXXX")"
generate_tls() (
    cd "$BRISA_DAV_TEST"
    openssl rand -hex 20 >password
    openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=Test-CA -keyout ca.key -out ca.pem 2>/dev/null
    openssl req -newkey rsa:2048 -nodes -subj /CN=127.0.0.1 -keyout tls.key -out tls.csr 2>/dev/null
    printf '%s\n' 'subjectAltName=IP:127.0.0.1' 'extendedKeyUsage=serverAuth' 'basicConstraints=CA:FALSE' >server.ext
    openssl x509 -req -in tls.csr -CA ca.pem -CAkey ca.key -CAcreateserial -out tls.pem -days 1 -extfile server.ext
)
generate_tls
PYTHONPATH="$base/lib" python3 "$base/serve.py" "$BRISA_DAV_TEST" &
pid=$!
finish_server() {
    kill "$pid" 2>/dev/null || :
    wait "$pid" 2>/dev/null || :
    python3 -c 'import shutil,sys; shutil.rmtree(sys.argv[1])' "$BRISA_DAV_TEST"
}
trap finish_server EXIT
for attempt in {1..100}; do
    [ ! -s "$BRISA_DAV_TEST/port" ] || break
    sleep 0.1
done
test -s "$BRISA_DAV_TEST/port"
"$@"
