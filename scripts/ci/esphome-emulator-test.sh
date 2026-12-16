#!/usr/bin/env bash
# ESPHome end-to-end test on the emulator (CP9 of #38), run by the "smoke" job in
# .github/workflows/pr.yml after smoke-test.sh and overlay-test.sh, so only on pull requests into
# master and on pushes to master. See docs/design/esphome-ui.md and docs/design/esphome-cp9-checklist.md.
#
# It is the first run of the app's X25519 and ChaCha20-Poly1305 code on Android. Everything goes
# through `adb forward`, so requests arrive from loopback. The access code is read from the app's
# private preferences with `run-as` (a debug build), the way smoke-test.sh does it. In order, it:
#   1. checks the ESPHome status route while the feature is off (the default);
#   2. turns the feature on through POST /api/esphome/settings and waits for running;
#   3. reads the Noise key from GET /api/esphome/key;
#   4. runs scripts/ci/esphome_device_check.py with the real aioesphomeapi client, and while it
#      holds its connection open, reads the connected client count from the status route and the
#      service call from the device log;
#   5. regenerates the key: the old key must be refused and the new one accepted;
#   6. turns the feature off.
#
# The key is never printed and never written to $OUT, which is uploaded as an artifact: answers that
# hold it go to a temporary directory that is removed at the end. The pinned client version comes
# from AIOESPHOMEAPI_VERSION, set once at the top of pr.yml. smoke-test.sh ends by locking out
# 127.0.0.1 for 60 seconds, so a request answered with 429 is retried.

set -u

# A debug build is installed as com.tpn.displaylauncher.debug (see app/build.gradle.kts).
PKG=com.tpn.displaylauncher.debug
BASE=http://127.0.0.1:9091
PORT=6053
OUT=${SMOKE_OUT:-smoke-artifacts}
PIN=${AIOESPHOMEAPI_VERSION:-}
STATUS=000
failures=0
CLIENT_PID=
TMP=$(mktemp -d)

mkdir -p "$OUT"
: > "$OUT/esphome-results.log"

log() { printf '%s\n' "$*" | tee -a "$OUT/esphome-results.log"; }
pass() { log "PASS  $1"; }
fail() { log "FAIL  $1"; failures=$((failures + 1)); }
check() {
  local label=$1
  shift
  if "$@"; then pass "$label"; else fail "$label"; fi
}

cleanup() {
  if [ -n "$CLIENT_PID" ]; then kill "$CLIENT_PID" 2>/dev/null || true; fi
  adb logcat -d > "$OUT/esphome-logcat.txt" 2>&1 || true
  rm -rf "$TMP"
}
trap cleanup EXIT

if [ -z "$PIN" ]; then
  echo "AIOESPHOMEAPI_VERSION is not set (it is set once at the top of pr.yml)" >&2
  exit 2
fi

# api METHOD PATH [DATA]: sends the access code, sets STATUS and leaves the answer in $TMP/body.txt.
# A 429 (locked out by an earlier script) is retried for up to 130 seconds.
api() {
  local method=$1 path=$2 waited=0
  local args=(-sS -o "$TMP/body.txt" -w '%{http_code}' --max-time 20 -X "$method" -H "X-Access-Code: $CODE")
  if [ "$method" = POST ]; then args+=(-H 'Content-Type: application/json' -d "${3-}"); fi
  while :; do
    STATUS=$(curl "${args[@]}" "$BASE$path" 2>>"$OUT/esphome-curl-errors.log") || STATUS=000
    if [ "$STATUS" != 429 ] || [ "$waited" -ge 130 ]; then break; fi
    sleep 5
    waited=$((waited + 5))
  done
}

expect() {
  if [ "$STATUS" = "$2" ]; then pass "$1 (HTTP $STATUS)"; else fail "$1: expected HTTP $2, got $STATUS"; fi
}

body_is() { jq -e "$1" "$TMP/body.txt" > /dev/null; }

# wait_status JQ_EXPRESSION SECONDS: polls the status route until the expression is true.
wait_status() {
  local expression=$1 seconds=$2 i
  for i in $(seq 1 "$seconds"); do
    api GET /api/esphome/status
    if [ "$STATUS" = 200 ] && body_is "$expression"; then return 0; fi
    sleep 1
  done
  return 1
}

read_code() {
  adb shell run-as "$PKG" cat shared_prefs/remote_access.xml 2>/dev/null | tr -d '\r' \
    | sed -n 's/.*name="access_code">\([0-9]\{6\}\)<.*/\1/p' | head -n 1
}

# run_check MODE: runs the device check with the key in $KEY and puts its output in the log.
run_check() {
  ESPHOME_NOISE_KEY="$KEY" "$TMP/venv/bin/python" scripts/ci/esphome_device_check.py \
    "$PORT" "$NAME" "$REMOTE" "$PKG" "$@"
}

# ---- Setup ----------------------------------------------------------------------------------

python3 -m venv "$TMP/venv" && "$TMP/venv/bin/pip" install --quiet "aioesphomeapi==$PIN" \
  || { echo "could not install aioesphomeapi==$PIN" >&2; exit 2; }
installed=$("$TMP/venv/bin/python" -c "import importlib.metadata as m; print(m.version('aioesphomeapi'))")
if [ "$installed" != "$PIN" ]; then
  echo "aioesphomeapi is $installed, expected $PIN" >&2
  exit 2
fi
log "aioesphomeapi $installed"

adb wait-for-device
adb forward tcp:9091 tcp:9091
adb forward "tcp:$PORT" "tcp:$PORT"

CODE=
for i in $(seq 1 15); do
  CODE=$(read_code)
  [ -n "$CODE" ] && break
  sleep 2
done
if [ -z "$CODE" ]; then
  log "FAIL  could not read the access code with run-as (is this a debug build?)"
  exit 1
fi

# ---- The feature is off by default ----------------------------------------------------------

api GET /api/esphome/status
expect "status while ESPHome is off" 200
check "ESPHome is off and not running by default" body_is '.enabled == false and .running == false'
check "the status has the port and a name" body_is '.port == 6053 and (.name | type == "string" and length > 0)'
check "the status holds no key" body_is 'keys == ["clients","enabled","name","port","running"]'
NAME=$(jq -r '.name' "$TMP/body.txt")

api GET /api/settings
expect "settings" 200
REMOTE=$(jq -r '.remotePackageOps' "$TMP/body.txt")
case "$REMOTE" in true | false) ;; *) fail "remotePackageOps is '$REMOTE'"; REMOTE=false ;; esac

# ---- Turn it on, read the key ---------------------------------------------------------------

api POST /api/esphome/settings '{"enabled":"yes"}'
expect "a settings body that is not true or false is refused" 400

api POST /api/esphome/settings '{"enabled":true}'
expect "turning ESPHome on" 200
check "the answer says it is on" body_is '.success == true and .enabled == true'
if wait_status '.enabled == true and .running == true' 30; then
  pass "the ESPHome server is running"
else
  fail "the ESPHome server did not start within 30 seconds"
fi

api GET /api/esphome/key
expect "reading the key" 200
KEY=$(jq -r '.key // empty' "$TMP/body.txt")
check "the key is 44 characters of base64" test "${#KEY}" -eq 44
if [ "${#KEY}" -ne 44 ]; then
  log "cannot go on without a key"
  exit 1
fi

# ---- The real client, over the encrypted connection -----------------------------------------

run_check > "$OUT/esphome-client.log" 2>&1 &
CLIENT_PID=$!

ready=0
for i in $(seq 1 90); do
  if grep -q '^READY$' "$OUT/esphome-client.log"; then ready=1; break; fi
  kill -0 "$CLIENT_PID" 2>/dev/null || break
  sleep 1
done

if [ "$ready" -eq 1 ]; then
  pass "aioesphomeapi connected over the encrypted connection and passed every check"
  if wait_status '.clients == 1 and .running == true' 10; then
    pass "the status counts the connected client"
  else
    fail "the status did not show exactly one connected client"
  fi
  seen=0
  for i in $(seq 1 10); do
    if adb logcat -d 2>/dev/null | grep -q 'A service call was handled'; then seen=1; break; fi
    sleep 1
  done
  check "the device log shows that the service call was handled" test "$seen" -eq 1
else
  fail "the client did not get through its checks"
fi

wait "$CLIENT_PID"
client_status=$?
CLIENT_PID=
sed -e 's/^/    client: /' "$OUT/esphome-client.log" | tee -a "$OUT/esphome-results.log"
check "the client finished with exit code 0, wrong key refused" test "$client_status" -eq 0

if wait_status '.clients == 0' 15; then
  pass "the status counts no clients after the client left"
else
  fail "the status still counts a client after it left"
fi

# ---- Regenerate the key ---------------------------------------------------------------------

OLD_KEY=$KEY
api POST /api/esphome/regenerate-key ''
expect "regenerating the key" 200
NEW_KEY=$(jq -r '.key // empty' "$TMP/body.txt")
check "the answer has the number of clients that were disconnected" body_is '.success == true and (.disconnected | type == "number")'
check "the new key is 44 characters" test "${#NEW_KEY}" -eq 44
check "the new key differs from the old one" test "$NEW_KEY" != "$OLD_KEY"

KEY=$OLD_KEY
if run_check refused >> "$OUT/esphome-client.log" 2>&1; then
  pass "the replaced key is refused"
else
  fail "the replaced key was not refused"
fi
KEY=$NEW_KEY
if run_check connect >> "$OUT/esphome-client.log" 2>&1; then
  pass "the new key is accepted"
else
  fail "the new key was not accepted"
fi

# ---- Turn it off ----------------------------------------------------------------------------

api POST /api/esphome/settings '{"enabled":false}'
expect "turning ESPHome off" 200
if wait_status '.enabled == false and .running == false' 30; then
  pass "the ESPHome server stopped"
else
  fail "the ESPHome server did not stop within 30 seconds"
fi

# A connection through `adb forward` is accepted on the host even when the device port is closed, so
# this only tells open from closed by what happens next: an open server stays silent, a closed port
# is reset or ends at once. It is information, not a pass or fail.
state=$(python3 - "$PORT" <<'PY'
import socket, sys
try:
    sock = socket.create_connection(("127.0.0.1", int(sys.argv[1])), timeout=5)
    sock.settimeout(3)
    try:
        print("closed" if sock.recv(1) == b"" else "open")
    except socket.timeout:
        print("open")
    except OSError:
        print("closed")
    finally:
        sock.close()
except OSError:
    print("closed")
PY
)
log "INFO  port $PORT after turning ESPHome off: $state"

# ---- Result ---------------------------------------------------------------------------------

log ""
if [ "$failures" -ne 0 ]; then
  log "$failures ESPHome check(s) failed"
  exit 1
fi
log "All ESPHome emulator checks passed"
