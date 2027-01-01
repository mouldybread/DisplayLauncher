#!/usr/bin/env bash
# Smoke test for the access control from #3, run against the debug APK on an Android TV
# emulator by the "smoke" job in .github/workflows/pr.yml. See
# docs/design/release-and-smoke-tests.md for the request matrix and its limits.
#
# Requests reach the app through `adb forward`, so they arrive from loopback and carry
# `Host: 127.0.0.1:9091`. The access code is read from the app's private preferences with
# `run-as`, which works because this is a debug build. The code is never printed.
#
# scripts/ci/ha-contract.py replays the Home Assistant examples from HomeAssistant.md.
#
# Order matters: the API token is made before the Home Assistant contract, which uses it, and
# the lockout checks run last because they lock 127.0.0.1 for 60 seconds, and
# the global limit (20 wrong codes in 10 minutes) must stay out of reach (this script sends 5).

set -u

# A debug build is installed as com.tpn.displaylauncher.debug, but its classes keep the namespace
# com.tpn.displaylauncher, so an activity is started with its full class name.
PKG=com.tpn.displaylauncher.debug
MAIN=com.tpn.displaylauncher.MainActivity
BASE=http://127.0.0.1:9091
OUT=${SMOKE_OUT:-smoke-artifacts}
APK=${APK:-app/build/outputs/apk/debug/app-debug.apk}
STATUS=000
failures=0

mkdir -p "$OUT"
: > "$OUT/results.log"

log() { printf '%s\n' "$*" | tee -a "$OUT/results.log"; }
pass() { log "PASS  $1"; }
fail() { log "FAIL  $1"; failures=$((failures + 1)); }

collect() {
  adb logcat -d > "$OUT/logcat.txt" 2>&1 || true
  adb exec-out screencap -p > "$OUT/screen.png" 2>/dev/null || true
}
trap collect EXIT

# http METHOD PATH [curl args...]: sets STATUS, and leaves the body and headers in $OUT.
http() {
  local method=$1 path=$2
  shift 2
  STATUS=$(curl -sS -o "$OUT/body.txt" -D "$OUT/headers.txt" -w '%{http_code}' --max-time 15 \
    -X "$method" "$@" "$BASE$path" 2>>"$OUT/curl-errors.log") || STATUS=000
}

# expect LABEL EXPECTED_STATUS
expect() {
  if [ "$STATUS" = "$2" ]; then pass "$1 (HTTP $STATUS)"; else fail "$1: expected HTTP $2, got $STATUS"; fi
}

# check LABEL COMMAND...: passes when the command succeeds.
check() {
  local label=$1
  shift
  if "$@"; then pass "$label"; else fail "$label"; fi
}

read_code() {
  adb shell run-as "$PKG" cat shared_prefs/remote_access.xml 2>/dev/null | tr -d '\r' \
    | sed -n 's/.*name="access_code">\([0-9]\{6\}\)<.*/\1/p' | head -n 1
}

# ---- Setup ----------------------------------------------------------------------------------

if [ ! -f "$APK" ]; then
  echo "APK not found: $APK" >&2
  exit 2
fi

adb wait-for-device
adb install -r -g "$APK" || { echo "APK install failed" >&2; exit 2; }
adb shell am start -W -n "$PKG/$MAIN" > "$OUT/am-start.txt" 2>&1 || true
adb forward tcp:9091 tcp:9091

up=0
for i in $(seq 1 45); do
  if [ "$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$BASE/api/health" 2>/dev/null)" = "200" ]; then
    up=1
    break
  fi
  if [ $((i % 5)) -eq 0 ]; then
    adb shell am start -n "$PKG/$MAIN" > /dev/null 2>&1 || true
  fi
  sleep 4
done
if [ "$up" -ne 1 ]; then
  log "FAIL  server did not answer /api/health within 180 s"
  exit 1
fi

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

WRONG=000000
[ "$CODE" = "$WRONG" ] && WRONG=000001

# ---- Public route ---------------------------------------------------------------------------

http GET /api/health
expect "health is public" 200

# ---- Home Assistant path: X-Access-Code header ----------------------------------------------

http GET /api/apps
expect "apps without a code is refused" 401

http GET /api/apps -H "X-Access-Code: $CODE"
expect "apps with the code (Home Assistant path)" 200
check "apps returns a JSON array" jq -e 'type == "array"' "$OUT/body.txt" > /dev/null

http POST /api/launch -H "X-Access-Code: $CODE" -H 'Content-Type: application/json' \
  -d "{\"packageName\":\"$PKG\"}"
expect "launch with the code (documented request shape)" 200
check "launch response has a success field" jq -e 'has("success")' "$OUT/body.txt" > /dev/null

# Background launch check (docs/design/background-launch.md). Home sends the launcher to the
# background (TV Settings would not: it is a side panel and the launcher stays visible). The debug
# build is not the default home app, and Display over other apps is denied in case install -g
# granted it, so from API 29 a launch is reported as probably blocked. API 28 has no limit.
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW deny > /dev/null 2>&1 || true
adb shell input keyevent KEYCODE_HOME
sleep 3
http POST /api/launch -H "X-Access-Code: $CODE" -H 'Content-Type: application/json' \
  -d "{\"packageName\":\"$PKG\"}"
if [ "$API" -ge 29 ]; then
  expect "launch from the background is reported as probably blocked (API $API)" 409
  check "blocked launch says probably_blocked" jq -e '.status == "probably_blocked"' "$OUT/body.txt" > /dev/null
else
  expect "launch from the background works on API $API" 200
fi
adb shell am start -W -n "$PKG/$MAIN" > /dev/null 2>&1 || true

http GET /api/settings -H "X-Access-Code: $CODE"
expect "settings with the code" 200
check "remote install/uninstall is off by default" jq -e '.remotePackageOps == false' "$OUT/body.txt" > /dev/null

# ---- App icons ------------------------------------------------------------------------------

http GET "/api/icon?package=$PKG"
expect "icon without a code is refused" 401

http GET "/api/icon?package=$PKG" -H "X-Access-Code: $CODE"
expect "icon of this app" 200
check "icon is a PNG image" grep -qi '^content-type: image/png' "$OUT/headers.txt"
check "icon may be cached by the browser" grep -qi '^cache-control: private, max-age=600' "$OUT/headers.txt"
check "icon body starts with the PNG signature" test "$(head -c 4 "$OUT/body.txt" | tail -c 3)" = "PNG"

http GET "/api/icon?package=com.example.not.installed" -H "X-Access-Code: $CODE"
expect "icon of an app that is not installed" 404

http GET "/api/icon?package=bad%20name" -H "X-Access-Code: $CODE"
expect "icon with an invalid package name" 400

http GET "/api/icon" -H "X-Access-Code: $CODE"
expect "icon without the package parameter" 400

# ---- Browser path: login and session cookie -------------------------------------------------

http POST /api/login -H 'Content-Type: application/json' -d "{\"code\":\"$CODE\"}"
expect "login with the code" 200
TOKEN=$(sed -n 's/^[Ss]et-[Cc]ookie: dl_session=\([^;]*\).*/\1/p' "$OUT/headers.txt" | tr -d '\r' | head -n 1)
check "login sets dl_session" test -n "$TOKEN"
check "cookie is HttpOnly" grep -qi '^set-cookie: dl_session=.*; HttpOnly' "$OUT/headers.txt"
check "cookie is SameSite=Strict" grep -qi '^set-cookie: dl_session=.*; SameSite=Strict' "$OUT/headers.txt"

http GET /api/apps -H "Cookie: dl_session=$TOKEN"
expect "apps with the session cookie only" 200

http POST /api/logout -H "Cookie: dl_session=$TOKEN"
expect "logout" 200
http GET /api/apps -H "Cookie: dl_session=$TOKEN"
expect "apps with the revoked cookie" 401

# ---- Request guard --------------------------------------------------------------------------

http GET /api/apps -H 'X-Forwarded-For: 10.9.8.7'
expect "X-Forwarded-For does not grant access" 401

http POST /api/launch -H "X-Access-Code: $CODE" -H 'Content-Type: application/json' \
  -H 'Origin: http://evil.example' -d "{\"packageName\":\"$PKG\"}"
expect "foreign Origin is refused" 403

http GET /api/apps -H "X-Access-Code: $CODE" -H 'Host: evil.example:9091'
expect "unknown Host is refused" 403

http PUT /api/launch -H "X-Access-Code: $CODE"
expect "PUT is refused" 405

BIG=$(python3 - <<'PY'
import socket
request = (
    b"POST /api/launch HTTP/1.1\r\n"
    b"Host: 127.0.0.1:9091\r\n"
    b"Content-Type: application/json\r\n"
    b"Content-Length: 20000\r\n"
    b"Connection: close\r\n\r\n"
)
sock = socket.create_connection(("127.0.0.1", 9091), timeout=10)
sock.sendall(request)
data = b""
try:
    while True:
        chunk = sock.recv(4096)
        if not chunk:
            break
        data += chunk
except socket.timeout:
    pass
print(data.split(b"\r\n", 1)[0].decode("latin-1"))
PY
)
case "$BIG" in
  *" 413 "*) pass "declared body over 16 KiB is refused before it is read ($BIG)" ;;
  *) fail "declared body over 16 KiB: expected 413, got '$BIG'" ;;
esac

# ---- Package operations stay off by default -------------------------------------------------

http POST /api/launch-intent -H "X-Access-Code: $CODE" -H 'Content-Type: application/json' \
  -d '{"packageName":"com.android.settings","action":"android.intent.action.DELETE","data":"package:com.example.app"}'
expect "launch-intent refuses an uninstall intent" 403

http POST /api/uninstall -H "X-Access-Code: $CODE" -H 'Content-Type: application/json' \
  -d '{"packageName":"com.example.app"}'
expect "uninstall is refused while remote install is off" 403

printf 'not an apk' > "$OUT/not-an-apk.bin"
http POST /api/upload-apk -H "X-Access-Code: $CODE" -F "file=@$OUT/not-an-apk.bin"
expect "upload is refused while remote install is off" 403
rm -f "$OUT/not-an-apk.bin"

# ---- API token ------------------------------------------------------------------------------

FAKE_TOKEN=$(printf 'f%.0s' $(seq 1 64))
http GET /api/token -H "X-Access-Code: $CODE"
expect "token status" 200
check "no API token on a fresh install" jq -e '.exists == false' "$OUT/body.txt" > /dev/null
http GET /api/apps -H "Authorization: Bearer $FAKE_TOKEN"
expect "a bearer token before one exists" 401
http POST /api/token/regenerate -H "X-Access-Code: $CODE"
expect "make an API token" 200
API_TOKEN=$(jq -r '.token // empty' "$OUT/body.txt")
check "the API token is 64 hex characters" grep -Eq '^[0-9a-f]{64}$' <<< "$API_TOKEN"
http GET /api/apps -H "Authorization: Bearer $API_TOKEN"
expect "the API token alone" 200
http GET /api/token -H "Authorization: Bearer $API_TOKEN"
check "the token status never returns the token" test "$(cat "$OUT/body.txt")" = '{"exists":true}'
http GET /api/apps -H "Authorization: Bearer $FAKE_TOKEN" -H "X-Access-Code: $CODE"
expect "a wrong token does not fall back to the right code" 401
check "the raw API token is not stored" bash -c "! adb shell run-as '$PKG' cat shared_prefs/remote_access.xml | grep -qF '$API_TOKEN'"
check "the API token is not in logcat" bash -c "! adb logcat -d | grep -qF '$API_TOKEN'"

# ---- Home Assistant contract (documented examples, replayed) --------------------------------

CODE="$CODE" API_TOKEN="$API_TOKEN" BASE="$BASE" PKG="$PKG" python3 scripts/ci/ha-contract.py 2>&1 | tee -a "$OUT/results.log"
if [ "${PIPESTATUS[0]}" -ne 0 ]; then
  failures=$((failures + 1))
  log "FAIL  Home Assistant contract check (see the ha-contract lines above)"
fi

# ---- Lockout (last: it locks 127.0.0.1 for 60 s) --------------------------------------------

for i in 1 2 3 4 5; do
  http GET /api/apps -H "X-Access-Code: $WRONG"
  expect "wrong code attempt $i" 401
done
http GET /api/apps -H "X-Access-Code: $CODE"
expect "right code while locked out" 429
check "lockout response has Retry-After" grep -qi '^retry-after: [0-9]\+' "$OUT/headers.txt"
http GET /api/apps -H "Authorization: Bearer $API_TOKEN"
expect "the API token still works while the address is locked out" 200
http POST /api/token/revoke -H "Authorization: Bearer $API_TOKEN"
expect "remove the API token" 200
http GET /api/apps -H "Authorization: Bearer $API_TOKEN"
expect "a removed API token" 401

# ---- Result ---------------------------------------------------------------------------------

log ""
if [ "$failures" -ne 0 ]; then
  log "$failures check(s) failed"
  exit 1
fi
log "All smoke checks passed"
