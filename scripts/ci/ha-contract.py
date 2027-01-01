#!/usr/bin/env python3
"""Replays the Home Assistant examples from HomeAssistant.md against the running app.

Run by scripts/ci/smoke-test.sh, which sets CODE (the access code), API_TOKEN (an API token
made for the run; examples with an Authorization header send it as a bearer token), BASE (for example
http://127.0.0.1:9091) and PKG (the app's package name). The REST commands are parsed out of
the documentation, rendered with the same placeholders Home Assistant would fill in, and sent
to the device, so a change to the docs or to the server that breaks the documented requests
fails CI. A request is accepted when the server understood it: the examples that target apps
which are not installed on the emulator get 404, not 400 or 405. Standard library only. Prints
PASS/FAIL/WARN lines; exits 1 if any check failed.
"""
import http.client
import json
import os
import re
import sys
from pathlib import Path
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[2]
CODE = os.environ["CODE"]
API_TOKEN = os.environ.get("API_TOKEN", "")
BASE = urlsplit(os.environ.get("BASE", "http://127.0.0.1:9091"))
PKG = os.environ.get("PKG", "com.tpn.displaylauncher")

failures = 0


def ok(label):
    print(f"PASS  ha-contract: {label}")


def bad(label):
    global failures
    failures += 1
    print(f"FAIL  ha-contract: {label}")


def check(label, condition, detail=""):
    if condition:
        ok(label)
    else:
        bad(f"{label} {detail}".strip())


def has_success_field(text):
    try:
        return "success" in json.loads(text)
    except ValueError:
        return False


def parse_body(body):
    def one(pattern):
        match = re.search(pattern, body, re.M)
        return match.group(1) if match else None

    command = {
        "url": one(r'^\s+url:\s*"([^"]+)"'),
        "method": one(r"^\s+method:\s*(\w+)"),
        "content_type": one(r'^\s+content_type:\s*"([^"]+)"'),
        "header": one(r"^\s+(X-Access-Code|Authorization):\s*!secret"),
        "payload": None,
    }
    lines = body.split("\n")
    for index, line in enumerate(lines):
        match = re.match(r"^    payload:\s*(.*)$", line)
        if not match:
            continue
        rest = match.group(1).strip()
        if len(rest) >= 2 and rest.startswith("'") and rest.endswith("'"):
            command["payload"] = rest[1:-1]
        elif rest.startswith(">"):
            chunk = []
            for following in lines[index + 1:]:
                if following.strip() and len(following) - len(following.lstrip()) <= 4:
                    break
                chunk.append(following.strip())
            command["payload"] = " ".join(part for part in chunk if part)
        break
    return command


def parse_commands(block):
    start = block.find("rest_command:")
    if start < 0:
        return {}
    parts = re.split(r"^  (display_launcher_\w+):[ \t]*$", block[start:], flags=re.M)
    commands = {}
    for name, body in zip(parts[1::2], parts[2::2]):
        kept = []
        for line in body.split("\n"):
            if line and not line[0].isspace():
                break
            kept.append(line)
        commands[name] = parse_body("\n".join(kept))
    return commands


def render(template, values):
    def substitute(match):
        name, default = match.group(1), match.group(2)
        if name in values:
            return str(values[name])
        if default is not None:
            return default
        raise KeyError(name)

    pattern = r"\{\{\s*(\w+)(?:\s*\|\s*default\('([^']*)'\))?\s*\}\}"
    return re.sub(pattern, substitute, template)


def request(method, path, body=None, headers=None):
    connection = http.client.HTTPConnection(BASE.hostname, BASE.port, timeout=20)
    try:
        data = body.encode() if body is not None else None
        connection.request(method, path, body=data, headers=headers or {})
        response = connection.getresponse()
        text = response.read().decode("utf-8", "replace")
        return response.status, {k.lower(): v for k, v in response.getheaders()}, text
    except OSError as error:
        return 0, {}, str(error)
    finally:
        connection.close()


home_assistant = (ROOT / "HomeAssistant.md").read_text(encoding="utf-8")
api_doc = (ROOT / "API.md").read_text(encoding="utf-8")
blocks = re.findall(r"```yaml\n(.*?)```", home_assistant, re.S)

main_block = next((b for b in blocks if "display_launcher_launch_app:" in b
                   and "display_launcher_uninstall_app:" in b), None)
package_block = next((b for b in blocks if "Display Launcher Home Assistant Package" in b), None)
commands = parse_commands(main_block) if main_block else {}

EXPECTED = {
    "display_launcher_launch_app",
    "display_launcher_launch_intent",
    "display_launcher_uninstall_app",
}
check("HomeAssistant.md defines the three REST commands", EXPECTED <= set(commands),
      f"(found {sorted(commands)})")
if not EXPECTED <= set(commands):
    sys.exit(1)

DEVICE_IP = BASE.hostname
VALUES = {"device_ip": DEVICE_IP}

for name in sorted(EXPECTED):
    command = commands[name]
    complete = all(command[key] for key in ("url", "method", "content_type", "header", "payload"))
    check(f"{name} has url, method, content type, access code header and payload", complete,
          f"({command})")
    if not complete:
        sys.exit(1)
    path = urlsplit(render(command["url"], VALUES)).path
    check(f"{name} targets port 9091", ":9091/" in command["url"])
    check(f"{name} uses a documented endpoint", f"### {command['method']} {path}" in api_doc,
          f"(API.md has no '### {command['method']} {path}')")

if package_block:
    package_commands = parse_commands(package_block)
    for name, command in package_commands.items():
        check(f"package example {name} matches the main example", command == commands.get(name))

defined = set(commands)
for document, text in (("HomeAssistant.md", home_assistant), ("API.md", api_doc)):
    missing = sorted(set(re.findall(r"rest_command\.([A-Za-z0-9_]+)", text)) - defined)
    if not missing:
        ok(f"{document} only refers to defined REST commands")
    else:
        bad(f"{document} refers to undefined REST commands: {', '.join(missing)}")


def replay(label, name, extra_values, expected_status=200, expected_text=None):
    """Sends the documented request. expected_status may be one status or a tuple of them."""
    allowed = expected_status if isinstance(expected_status, tuple) else (expected_status,)
    command = commands[name]
    values = dict(VALUES, **extra_values)
    try:
        payload = render(command["payload"], values)
        body = json.loads(payload)
    except (KeyError, ValueError) as error:
        bad(f"{label}: payload does not render to JSON ({error!r})")
        return None
    url = urlsplit(render(command["url"], values))
    if command["header"] == "Authorization":
        if not API_TOKEN:
            bad(f"{label}: the example uses an API token but API_TOKEN is not set")
            return None
        credential = "Bearer " + API_TOKEN
    elif command["header"] == "X-Access-Code":
        credential = CODE
    else:
        bad(f"{label}: the example sends no Authorization or X-Access-Code header")
        return None
    headers = {"Content-Type": command["content_type"], command["header"]: credential}
    status, _, text = request(command["method"], url.path, payload, headers)
    good = status in allowed
    if good and status in (200, 404):
        good = has_success_field(text)
    if good and expected_text:
        good = expected_text in text.lower()
    check(f"{label} (HTTP {status})", good, f"(expected HTTP {' or '.join(str(s) for s in allowed)})")
    return body


replay("launch_app example", "display_launcher_launch_app", {"package_name": PKG})

body = replay("launch_intent with only a package (defaults)", "display_launcher_launch_intent",
              {"package_name": PKG})
check("launch_intent defaults to the MAIN action with empty data and extras",
      body == {"packageName": PKG, "action": "android.intent.action.MAIN", "data": "",
               "extra_string": ""}, f"(rendered {body})")

# The apps in the next two examples are not installed on the emulator, so the server answers 404.
# What matters is that the request was understood: 400, 401, 403 and 405 still fail the check.
body = replay("launch_intent YouTube VIEW example", "display_launcher_launch_intent",
              {"package_name": "com.google.android.youtube",
               "action": "android.intent.action.VIEW", "data": "vnd.youtube://dQw4w9WgXcQ"},
              expected_status=(200, 404))
check("YouTube example sends the video URI",
      bool(body) and body.get("data") == "vnd.youtube://dQw4w9WgXcQ", f"(rendered {body})")

body = replay("launch_intent camera extra example", "display_launcher_launch_intent",
              {"package_name": "com.tpn.streamviewer", "action": "android.intent.action.MAIN",
               "data": "", "extra_string": "camera_name:FRONTDOOR"},
              expected_status=(200, 404))
check("camera example sends extra_string",
      bool(body) and body.get("extra_string") == "camera_name:FRONTDOOR", f"(rendered {body})")

replay("uninstall is refused while Remote install is off", "display_launcher_uninstall_app",
       {"package_name": "com.example.app"}, expected_status=403, expected_text="turned off")

API_EXAMPLES = [
    '{"packageName":"com.tpn.streamviewer","action":"android.intent.action.MAIN","data":"","extra_string":"camera_name:FRONTDOOR"}',
    '{"packageName":"com.tpn.streamviewer","action":"android.intent.action.MAIN","data":"","extra_camera_name":"FRONTDOOR"}',
    '{"packageName":"com.tpn.streamviewer","action":"android.intent.action.MAIN","extra_string":"camera_name:FRONT,protocol:mse,timeout:30"}',
]
for example in API_EXAMPLES:
    short = example[example.index('"action"') + 10:][:60]
    check(f"API.md still contains the example body ...{short}", example in api_doc)
    status, _, text = request("POST", "/api/launch-intent", example,
                              {"Content-Type": "application/json", "X-Access-Code": CODE})
    valid = status in (200, 404) and has_success_field(text)
    check(f"API.md launch-intent example is accepted (HTTP {status})", valid)

status, _, text = request("GET", "/api/apps", headers={"X-Access-Code": CODE, "Host": "tv.lan:9091"})
check(f"a hostname is refused with the documented message (HTTP {status})",
      status == 403 and "unrecognized host" in text.lower())

# Statuses from #32: failures are no longer 200 with success:false.
JSON_HEADERS = {"Content-Type": "application/json", "X-Access-Code": CODE}

status, _, text = request("POST", "/api/launch", '{"packageName":""}', JSON_HEADERS)
check(f"launch without a package name is a 400 (HTTP {status})", status == 400 and has_success_field(text))

status, _, text = request("POST", "/api/launch", '{"packageName":"com.example.not.installed"}', JSON_HEADERS)
check(f"launch of an app that is not installed is a 404 (HTTP {status})", status == 404 and has_success_field(text))

status, _, text = request("POST", "/api/launch-intent",
                          json.dumps({"packageName": PKG, "extra_list": [1]}), JSON_HEADERS)
check(f"launch-intent with an array extra is a 400 (HTTP {status})", status == 400 and has_success_field(text))

# This app has no activity for https links. Data with no action is a VIEW intent, so it fails with
# 404; before #32 the data was dropped and the app's main screen opened with 200.
status, _, text = request("POST", "/api/launch-intent",
                          json.dumps({"packageName": PKG, "data": "https://example.com"}), JSON_HEADERS)
check(f"launch-intent with data and no action is a VIEW, not a silent launch (HTTP {status})",
      status == 404 and has_success_field(text))

status, response_headers, _ = request("GET", "/api/launch", headers={"X-Access-Code": CODE})
check(f"GET on a POST route is a 405 with Allow: POST (HTTP {status})",
      status == 405 and response_headers.get("allow") == "POST")

sys.exit(1 if failures else 0)
