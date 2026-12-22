#!/usr/bin/env python3
"""Checks the ESPHome server of the app on a real device or emulator (CP9 of #38).

Usage: esphome_device_check.py PORT EXPECTED_NAME REMOTE_INSTALL PACKAGE [MODE]

Run by scripts/ci/esphome-emulator-test.sh, which has turned ESPHome on in the app, forwarded port
6053 with `adb forward` and read the Noise key from GET /api/esphome/key. The key comes from the
environment variable ESPHOME_NOISE_KEY, not from the command line, and is never printed.
REMOTE_INSTALL is "true" or "false": what GET /api/settings says the Remote install setting is.
PACKAGE is a package name the launch_app service is called with.

This is the first time the app's X25519 and ChaCha20-Poly1305 code runs on Android: the unit tests
and the interop job run it on the JVM. Unlike esphome_client.py it knows nothing about the app
list, because the device decides it.

MODE "full" (the default) connects the way Home Assistant does, then checks:
  - the API version, and the device info (name, a locally administered MAC address, version,
    model and manufacturer);
  - the entities: Remote install is there and has the setting's state, the Next launch intent text
    is there (a text entity with a limit of 255), and nothing else is there except the Launch app
    select (the device may have no launchable app, and then there is no select), and the service
    launch_app with one text argument;
  - the service call, which the script makes with PACKAGE;
  - then it prints the line READY, and holds the connection open for HOLD_SECONDS so that the
    caller can read the connected client count from the app. Finally it connects with a key that
    is wrong in one byte, and the client must report a wrong key (InvalidEncryptionKeyAPIError).
MODE "connect" connects with the key, reads the device info and disconnects.
MODE "refused" connects with the key and expects it to be refused as a wrong key. It is for the
key that was replaced.

Exit code 0 means everything matched; any other result is a failure, with the reason on stderr.
"""

import asyncio
import re
import sys

from aioesphomeapi import APIClient

from esphome_client import (
    EXPECTED_API_VERSION,
    EXPECTED_ESPHOME_VERSION,
    EXPECTED_MANUFACTURER,
    EXPECTED_MODEL,
    SERVICE_ARGUMENT,
    SERVICE_NAME,
    WRONG_KEY_ERROR,
    check,
    connect,
    error_names,
    key_from_environment,
    maybe_await,
    type_name,
    wrong_key,
)

HOLD_SECONDS = 20
MODES = ("full", "connect", "refused")
MAC_PATTERN = re.compile(r"^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")
ALLOWED_ENTITIES = {"launch_app", "remote_install", "next_intent"}
NEXT_INTENT_MAX_LENGTH = 255


def make_client(port: int, name: str, noise_psk: str) -> APIClient:
    return APIClient(
        "127.0.0.1",
        port,
        None,
        client_info="esphome-emulator-test",
        expected_name=name,
        noise_psk=noise_psk,
    )


async def expect_wrong_key(port: int, name: str, key: str, what: str) -> None:
    client = make_client(port, name, key)
    try:
        await connect(client)
    except Exception as error:  # noqa: BLE001 - the class is checked below
        check(
            WRONG_KEY_ERROR in error_names(error),
            f"{what} gave {error_names(error)}, expected {WRONG_KEY_ERROR}",
        )
        print(f"OK: {what} was reported as {WRONG_KEY_ERROR}")
        return
    try:
        await client.disconnect()
    finally:
        raise AssertionError(f"the client connected with {what}")


async def check_device(client: APIClient, name: str) -> None:
    check(client.is_connected, "the client is not connected after connect()")
    version = client.api_version
    check(version is not None, "the client has no API version")
    check(
        (version.major, version.minor) == EXPECTED_API_VERSION,
        f"API version is {version.major}.{version.minor}, expected {EXPECTED_API_VERSION}",
    )
    info = await client.device_info()
    check(info.name == name, f"device name is {info.name!r}, expected {name!r}")
    mac = info.mac_address or ""
    check(MAC_PATTERN.match(mac) is not None, "the MAC address is not six hex pairs")
    # Bit 1 set and bit 0 clear in the first byte: locally administered, unicast.
    check(int(mac.split(":")[0], 16) & 0x03 == 0x02, "the MAC address is not locally administered")
    check(
        info.esphome_version == EXPECTED_ESPHOME_VERSION,
        f"esphome_version is {info.esphome_version!r}",
    )
    check(info.model == EXPECTED_MODEL, f"model is {info.model!r}")
    check(info.manufacturer == EXPECTED_MANUFACTURER, f"manufacturer is {info.manufacturer!r}")


async def check_entities(client: APIClient, remote_install: bool, package: str) -> None:
    entities, services = await client.list_entities_services()
    by_id = {entity.object_id: entity for entity in entities}
    check("remote_install" in by_id, f"remote_install is missing, got {sorted(by_id)}")
    check(
        set(by_id) <= ALLOWED_ENTITIES,
        f"unexpected entities: {sorted(set(by_id) - ALLOWED_ENTITIES)}",
    )
    sensor = by_id["remote_install"]
    check(type(sensor).__name__ == "BinarySensorInfo", f"remote_install is a {type(sensor).__name__}")
    if "launch_app" in by_id:
        check(type(by_id["launch_app"]).__name__ == "SelectInfo", "launch_app is not a select")
        check(len(list(by_id["launch_app"].options)) > 0, "the Launch app select has no options")

    # The text entity of the next launch intent. Its limit is read back from the list message, which
    # checks the field numbers of the text list message against what the real client reads.
    check("next_intent" in by_id, f"next_intent is missing, got {sorted(by_id)}")
    text = by_id["next_intent"]
    check(type(text).__name__ == "TextInfo", f"next_intent is a {type(text).__name__}")
    check(
        text.max_length == NEXT_INTENT_MAX_LENGTH,
        f"the Next launch intent text allows {text.max_length} characters, expected {NEXT_INTENT_MAX_LENGTH}",
    )

    services = list(services)
    check(
        [service.name for service in services] == [SERVICE_NAME],
        f"expected the one service {SERVICE_NAME}, got {[service.name for service in services]}",
    )
    service = services[0]
    args = list(service.args)
    check(len(args) == 1 and args[0].name == SERVICE_ARGUMENT, "the service argument is not package_name")
    check(type_name(args[0].type) == "STRING", f"the argument is a {type_name(args[0].type)}")

    seen = asyncio.Event()
    states = {}

    def on_state(state) -> None:
        states[state.key] = state
        if sensor.key in states:
            seen.set()

    await maybe_await(client.subscribe_states(on_state))
    try:
        await asyncio.wait_for(seen.wait(), timeout=15)
    except asyncio.TimeoutError:
        raise AssertionError("did not get the Remote install state in 15 seconds") from None
    state = states[sensor.key]
    check(type(state).__name__ == "BinarySensorState", f"the state is a {type(state).__name__}")
    check(state.missing_state is False, "the Remote install state is missing")
    check(state.state is remote_install, f"Remote install is {state.state}, expected {remote_install}")

    await maybe_await(client.execute_service(service, {SERVICE_ARGUMENT: package}))


async def run(port: int, name: str, remote_install: bool, package: str, mode: str) -> None:
    key = key_from_environment()
    if mode == "refused":
        await expect_wrong_key(port, name, key, "the replaced key")
        return

    client = make_client(port, name, key)
    await connect(client)
    try:
        await check_device(client, name)
        if mode == "connect":
            print(f"OK: {name} accepted the new key")
            return
        await check_entities(client, remote_install, package)
        print("READY", flush=True)
        await asyncio.sleep(HOLD_SECONDS)
        check(client.is_connected, "the server closed the connection while it was held open")
    finally:
        await client.disconnect()

    await expect_wrong_key(port, name, wrong_key(key), "a key that is wrong in one byte")
    print(f"OK: {name} API {EXPECTED_API_VERSION[0]}.{EXPECTED_API_VERSION[1]}, encrypted, entities and service checked")


def main() -> int:
    args = sys.argv[1:]
    if len(args) not in (4, 5) or (len(args) == 5 and args[4] not in MODES) or args[2] not in ("true", "false"):
        print(__doc__, file=sys.stderr)
        return 2
    mode = args[4] if len(args) == 5 else "full"
    try:
        asyncio.run(run(int(args[0]), args[1], args[2] == "true", args[3], mode))
    except Exception as error:  # noqa: BLE001 - any failure must fail the check
        print(f"FAILED: {type(error).__name__}: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
