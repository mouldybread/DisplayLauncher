#!/usr/bin/env bash
# Overlay smoke test (#22): opens the settings overlay on the Android TV emulator with D-pad
# key events and checks what is on screen. Run by the "smoke" job in .github/workflows/pr.yml
# after scripts/ci/smoke-test.sh, which has already installed and started the debug APK.
#
# The overlay is Compose UI. Its text is read with `uiautomator dump`. The highlighted button
# is drawn as a border and is not in the accessibility tree, so the checks look at what the
# keys do (labels that change), not at the highlight.
#
# Screenshots go to the smoke test artifacts. They show the access code of a throwaway
# emulator.

set -u

# A debug build is installed as com.tpn.displaylauncher.debug, but its classes keep the namespace
# com.tpn.displaylauncher, so an activity is started with its full class name.
PKG=com.tpn.displaylauncher.debug
MAIN=com.tpn.displaylauncher.MainActivity
OUT=${SMOKE_OUT:-smoke-artifacts}/overlay
UI="$OUT/ui.xml"
failures=0
disabled_pkg=""
removed_pkg=""

mkdir -p "$OUT"
: > "$OUT/results.log"

log() { printf '%s\n' "$*" | tee -a "$OUT/results.log"; }
pass() { log "PASS  $1"; }
fail() { log "FAIL  $1"; failures=$((failures + 1)); }

# Puts back the app that the list-refresh checks disabled or removed, whatever happens.
restore() {
  if [ -n "$disabled_pkg" ]; then
    adb shell pm enable "$disabled_pkg" > /dev/null 2>&1 || true
    disabled_pkg=""
  fi
  if [ -n "$removed_pkg" ]; then
    adb shell cmd package install-existing "$removed_pkg" > /dev/null 2>&1 || true
    removed_pkg=""
  fi
}
trap restore EXIT

shot() { adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null || true; }

key() {
  adb shell input keyevent "$@"
  sleep 1
}

# dump_ui: leaves the current screen as XML in $UI. It retries, because uiautomator can fail
# while the screen is changing.
dump_ui() {
  local i
  for i in 1 2 3; do
    rm -f "$UI"
    adb shell uiautomator dump /sdcard/overlay-ui.xml > /dev/null 2>&1
    adb exec-out cat /sdcard/overlay-ui.xml > "$UI" 2>/dev/null
    if grep -q '<hierarchy' "$UI" 2>/dev/null; then
      return 0
    fi
    sleep 2
  done
  return 1
}

# shows TEXT: true when the screen has a node with exactly this text.
shows() { grep -Eq "(text|content-desc)=\"$1\"" "$UI" 2>/dev/null; }
shows_title() { grep -Eq '(text|content-desc)="[^"]*Display Launcher"' "$UI" 2>/dev/null; }

# expect_shows LABEL TEXT
expect_shows() {
  if shows "$2"; then pass "$1"; else fail "$1: '$2' is not on screen"; fi
}

# expect_listed LABEL PACKAGE: the package is in the overlay's list.
expect_listed() {
  if dump_ui; then
    expect_shows "$1" "$2"
  else
    fail "$1: could not read the screen"
  fi
}

# expect_unlisted LABEL PACKAGE: the package is not in the overlay's list.
expect_unlisted() {
  if ! dump_ui; then
    fail "$1: could not read the screen"
  elif shows "$2"; then
    fail "$1: '$2' is still listed"
  else
    pass "$1"
  fi
}

# expect_hidden LABEL: the overlay title must be gone, and the screen must have been readable.
expect_hidden() {
  if ! dump_ui; then
    fail "$1: could not read the screen"
  elif shows_title; then
    fail "$1: the overlay is still on screen"
  else
    pass "$1"
  fi
}

# open_overlay: three D-pad down presses within a second of each other, up to three tries.
# Sets $opened to 1 when the overlay title is on screen, and $attempt to the try that worked.
open_overlay() {
  opened=0
  for attempt in 1 2 3; do
    adb shell input keyevent KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN
    sleep 2
    if dump_ui && shows_title; then
      opened=1
      # Presses from a slow attempt can land after the overlay opened and move the selection
      # into the app list. Up from the list ends on the first button, Set Default.
      adb shell input keyevent $(printf 'KEYCODE_DPAD_UP %.0s' $(seq 1 20))
      sleep 1
      return 0
    fi
    log "overlay not open after attempt $attempt"
  done
  return 1
}

# ---- Setup ----------------------------------------------------------------------------------

adb wait-for-device
adb shell am start -n "$PKG/$MAIN" > /dev/null 2>&1 || true
sleep 3

expect_hidden "overlay is hidden at first"

# ---- Open: three D-pad down presses within a second of each other ---------------------------

open_overlay
shot overlay-open

if [ "$opened" -ne 1 ]; then
  fail "three D-pad down presses open the overlay"
  log "$failures overlay check(s) failed"
  exit 1
fi
pass "three D-pad down presses open the overlay (attempt $attempt)"

# ---- What the overlay shows -----------------------------------------------------------------

if grep -Eq '(text|content-desc)="Access code: [0-9]{3} [0-9]{3}"' "$UI"; then
  pass "access code is shown in the form 123 456"
else
  fail "access code is not shown in the form 123 456"
fi

for label in "Set Default" "Android Settings" "New code" "Web server: On" "Remote install: Off" "Hide UI"; do
  expect_shows "button '$label' is shown" "$label"
done

# ---- The app list follows package changes while the overlay is open (#31) -------------------
# One app that is listed on screen is disabled and enabled (PACKAGE_CHANGED broadcasts), then
# uninstalled for the user and installed again from the system image (PACKAGE_REMOVED and
# PACKAGE_ADDED, the broadcasts of a real uninstall and install). The overlay stays open.
# Apps lower on the screen are tried first: the list keeps its scroll position, so an app that
# comes back above the top row would be listed but off screen.

target=""
candidates=$(grep -oE 'text="[a-z][a-z0-9_]*(\.[a-z0-9_]+)+"' "$UI" | sed -e 's/^text="//' -e 's/"$//' \
  | grep -v -E "^${PKG//./\\.}\$|launcher|systemui|settings|setup|inputmethod|keyboard" | tac | head -n 5)
for candidate in $candidates; do
  out=$(adb shell pm disable-user --user 0 "$candidate" 2>&1)
  if printf '%s' "$out" | grep -qi 'disabled'; then
    target="$candidate"
    disabled_pkg="$candidate"
    break
  fi
done

if [ -z "$target" ]; then
  fail "list refresh: no app on the screen could be disabled for the check"
else
  sleep 3
  expect_unlisted "a disabled app is removed from the open overlay" "$target"
  shot list-app-disabled

  adb shell pm enable "$target" > /dev/null 2>&1 || true
  disabled_pkg=""
  sleep 3
  expect_listed "an enabled app is added back to the open overlay" "$target"

  out=$(adb shell pm uninstall --user 0 "$target" 2>&1)
  if printf '%s' "$out" | grep -qi 'success'; then
    removed_pkg="$target"
    sleep 3
    expect_unlisted "an uninstalled app is removed from the open overlay" "$target"
    shot list-app-uninstalled

    adb shell cmd package install-existing "$target" > /dev/null 2>&1 || true
    removed_pkg=""
    sleep 3
    expect_listed "an installed app is added to the open overlay" "$target"
    shot list-app-installed
  else
    fail "list refresh: could not uninstall '$target' for the user: $out"
  fi
fi

# ---- D-pad: New code needs a second press, and moving away cancels it -----------------------

key KEYCODE_DPAD_RIGHT
key KEYCODE_DPAD_RIGHT
key KEYCODE_DPAD_CENTER
if dump_ui; then
  expect_shows "New code asks for a second press" "Press again: new code"
else
  fail "New code asks for a second press: could not read the screen"
fi
shot new-code-confirm

key KEYCODE_DPAD_LEFT
if dump_ui; then
  expect_shows "moving left cancels the confirmation" "New code"
else
  fail "moving left cancels the confirmation: could not read the screen"
fi

# ---- Back closes the overlay ----------------------------------------------------------------

key KEYCODE_BACK
expect_hidden "Back closes the overlay"
shot overlay-closed

# ---- Center on an app launches it and hides the overlay (#30) -------------------------------
# Down moves from the buttons to the first app in the list, and center launches it. If the
# launch worked the overlay is gone. If it did not, the overlay stays open and this fails.

adb shell am start -n "$PKG/$MAIN" > /dev/null 2>&1 || true
sleep 3
if open_overlay; then
  key KEYCODE_DPAD_DOWN
  shot app-selected
  key KEYCODE_DPAD_CENTER
  sleep 2
  expect_hidden "center on an app launches it and hides the overlay"
  shot app-launched
else
  fail "center on an app launches it: the overlay did not open"
fi

adb shell rm -f /sdcard/overlay-ui.xml > /dev/null 2>&1 || true

# ---- Result ---------------------------------------------------------------------------------

log ""
if [ "$failures" -ne 0 ]; then
  log "$failures overlay check(s) failed"
  exit 1
fi
log "All overlay checks passed"
