#!/usr/bin/env python3
"""Runs the real aioesphomeapi client against the ESPHome server under test (CP2 to CP6 of #38).

Usage: esphome_client.py PORT EXPECTED_NAME EXPECTED_MAC [MODE]

The Noise key comes from the environment variable ESPHOME_NOISE_KEY (the base64 text of the 32
bytes), not from the command line, so it is not in a process list.

Without a mode it connects over the encrypted connection the way Home Assistant does (with the
expected name and MAC address checked), reads the API version and the device info, lists the
entities (the Launch app select with the options Alpha and Beta, the Remote install binary sensor)
and the service launch_app, subscribes to states and reads both, sends a launch command for the
option Beta, calls the service launch_app for com.example.alpha, and calls it again with an empty
package name (which the server must refuse).

Then (CP5) it prints the line READY and waits for the server to disconnect it. The test that starts
this script reads that line and adds the app Gamma to the fake backend; the server must notice,
and ask the subscribed client to reconnect. The script then connects again, lists the entities, and
checks that the select now has the options Alpha, Beta and Gamma.

Last (CP6) it connects with a key that is wrong in one byte. The server must refuse it, and the
client must report it as a wrong key (InvalidEncryptionKeyAPIError), which is what Home Assistant
shows the user.

The test that starts this script checks that the server's fake backend recorded exactly the two
launches, Beta and then Alpha.

With the mode "plaintext-refused" the server is in the release configuration (plaintext not
allowed) and has a key. The client connects without a key. It must fail to connect, and the script
fails if it connects.

Exit code 0 means everything matched; any other result is a failure, with the reason on stderr.

The client version is pinned in .github/workflows/pr.yml and in docs/design/esphome.md. The calls
used here were read in aioesphomeapi v46.34.0 (and in Stream Viewer's script for it): APIClient(
address, port, password, client_info=..., expected_name=..., expected_mac=..., noise_psk=...),
connect(login=True), api_version, device_info(), list_entities_services(), subscribe_states(),
select_command(), execute_service(), is_connected and disconnect(). subscribe_states,
select_command and execute_service may be plain functions or coroutines in a given release, so the
result is awaited only when it can be awaited. The disconnect is detected by polling is_connected,
which does not depend on the signature of the stop callback. If a call is not as expected, this
script fails and the message says which one.
"""

import asyncio
import base64
import inspect
import os
import sys

from aioesphomeapi import APIClient

# What ESPHome 2026.11.x reports: the move to 1.20 came after the 2026.11 beta (see the design note).
EXPECTED_API_VERSION = (1, 19)
EXPECTED_ESPHOME_VERSION = "2026.11.3"
EXPECTED_MODEL = "Android app"
EXPECTED_MANUFACTURER = "Display Launcher"

EXPECTED_OPTIONS = ["Alpha", "Beta"]
EXPECTED_OPTIONS_AFTER_CHANGE = ["Alpha", "Beta", "Gamma"]
OPTION_TO_LAUNCH = "Beta"
SERVICE_NAME = "launch_app"
SERVICE_ARGUMENT = "package_name"
PACKAGE_TO_LAUNCH = "com.example.alpha"
ENTITY_CATEGORY_DIAGNOSTIC = 2
DISCONNECT_WAIT_SECONDS = 40
KEY_VARIABLE = "ESPHOME_NOISE_KEY"
WRONG_KEY_ERROR = "InvalidEncryptionKeyAPIError"

MODES = ("", "plaintext-refused")


def check(condition: bool, message: str) -> None:
    if not condition:
        raise AssertionError(message)


async def maybe_await(result) -> None:
    if inspect.isawaitable(result):
        await result


def key_from_environment() -> str:
    key = os.environ.get(KEY_VARIABLE, "")
    check(len(key) == 44, f"{KEY_VARIABLE} must hold the 44 character key")
    check(len(base64.b64decode(key, validate=True)) == 32, f"{KEY_VARIABLE} is not 32 bytes")
    return key


def wrong_key(key: str) -> str:
    raw = bytearray(base64.b64decode(key, validate=True))
    raw[0] ^= 0x01
    return base64.b64encode(bytes(raw)).decode("ascii")


def make_client(port: int, name: str, mac: str, noise_psk) -> APIClient:
    return APIClient(
        "127.0.0.1",
        port,
        None,
        client_info="esphome-interop-test",
        expected_name=name,
        expected_mac=mac.replace(":", "").lower(),
        noise_psk=noise_psk,
    )


async def connect(client: APIClient) -> None:
    # The README at v46.34.0 calls connect(login=True). A later client may drop the argument.
    if "login" in inspect.signature(client.connect).parameters:
        await client.connect(login=True)
    else:
        await client.connect()


async def expect_refused(client: APIClient, name: str) -> None:
    try:
        await connect(client)
    except Exception as error:  # noqa: BLE001 - any refusal is the expected result
        print(f"OK: {name} refused plaintext ({type(error).__name__})")
        return
    try:
        await client.disconnect()
    finally:
        raise AssertionError("the client connected, but the server should refuse plaintext")


def category_of(entity) -> int:
    category = entity.entity_category
    return int(getattr(category, "value", category))


def type_name(value) -> str:
    return str(getattr(value, "name", value))


async def check_entities_and_service(client: APIClient) -> None:
    entities, services = await client.list_entities_services()
    by_id = {entity.object_id: entity for entity in entities}
    check(
        sorted(by_id) == ["launch_app", "remote_install"],
        f"expected the entities launch_app and remote_install, got {sorted(by_id)}",
    )
    check(len(list(entities)) == 2, f"expected 2 entities, got {len(list(entities))}")

    launch = by_id["launch_app"]
    sensor = by_id["remote_install"]
    check(type(launch).__name__ == "SelectInfo", f"launch_app is a {type(launch).__name__}")
    check(type(sensor).__name__ == "BinarySensorInfo", f"remote_install is a {type(sensor).__name__}")
    check(launch.name == "Launch app", f"launch_app is named {launch.name!r}")
    check(sensor.name == "Remote install", f"remote_install is named {sensor.name!r}")
    check(list(launch.options) == EXPECTED_OPTIONS, f"options are {list(launch.options)!r}")
    check(category_of(launch) == 0, f"launch_app has category {category_of(launch)}")
    check(
        category_of(sensor) == ENTITY_CATEGORY_DIAGNOSTIC,
        f"remote_install has category {category_of(sensor)}",
    )
    check(launch.key != sensor.key, "the two entities share a key")

    services = list(services)
    check(len(services) == 1, f"expected 1 service, got {[s.name for s in services]}")
    service = services[0]
    check(service.name == SERVICE_NAME, f"the service is named {service.name!r}")
    check(
        service.key not in (launch.key, sensor.key),
        "the service shares a key with an entity",
    )
    args = list(service.args)
    check(len(args) == 1, f"expected 1 service argument, got {len(args)}")
    check(args[0].name == SERVICE_ARGUMENT, f"the argument is named {args[0].name!r}")
    check(type_name(args[0].type) == "STRING", f"the argument is a {type_name(args[0].type)}")

    states = {}
    both = asyncio.Event()

    def on_state(state) -> None:
        states[state.key] = state
        if launch.key in states and sensor.key in states:
            both.set()

    await maybe_await(client.subscribe_states(on_state))
    try:
        await asyncio.wait_for(both.wait(), timeout=10)
    except asyncio.TimeoutError:
        raise AssertionError(f"did not get both states in 10 seconds, got {sorted(states)}") from None

    select_state = states[launch.key]
    sensor_state = states[sensor.key]
    check(type(select_state).__name__ == "SelectState", f"launch_app state is a {type(select_state).__name__}")
    check(
        type(sensor_state).__name__ == "BinarySensorState",
        f"remote_install state is a {type(sensor_state).__name__}",
    )
    check(select_state.missing_state is True, "the Launch app state should be missing")
    check(sensor_state.missing_state is False, "the Remote install state should not be missing")
    check(sensor_state.state is True, "Remote install should be on")

    await maybe_await(client.select_command(launch.key, OPTION_TO_LAUNCH))
    await maybe_await(client.execute_service(service, {SERVICE_ARGUMENT: PACKAGE_TO_LAUNCH}))
    # The server must refuse this call and launch nothing; the test checks the launches afterwards.
    await maybe_await(client.execute_service(service, {SERVICE_ARGUMENT: ""}))


async def wait_for_disconnect(client: APIClient) -> None:
    """Waits for the server to end the connection, as it does when the app list changes (CP5)."""
    loop = asyncio.get_running_loop()
    deadline = loop.time() + DISCONNECT_WAIT_SECONDS
    while client.is_connected:
        if loop.time() > deadline:
            raise AssertionError(
                f"the server did not disconnect the client in {DISCONNECT_WAIT_SECONDS} seconds"
            )
        await asyncio.sleep(0.2)


async def check_new_list(port: int, name: str, mac: str, key: str) -> None:
    client = make_client(port, name, mac, key)
    await connect(client)
    try:
        entities, services = await client.list_entities_services()
        by_id = {entity.object_id: entity for entity in entities}
        check("launch_app" in by_id, f"the select is missing after the reconnect: {sorted(by_id)}")
        options = list(by_id["launch_app"].options)
        check(
            options == EXPECTED_OPTIONS_AFTER_CHANGE,
            f"options after the change are {options!r}, expected {EXPECTED_OPTIONS_AFTER_CHANGE!r}",
        )
        check(len(list(services)) == 1, f"expected 1 service after the reconnect, got {len(list(services))}")
    finally:
        await client.disconnect()


def error_names(error: BaseException) -> list:
    """The class names of an error and of what caused it, so a wrapped error is still found."""
    names = []
    seen = set()
    current = error
    while current is not None and id(current) not in seen:
        seen.add(id(current))
        names.append(type(current).__name__)
        current = current.__cause__ or current.__context__
    return names


async def check_wrong_key(port: int, name: str, mac: str, key: str) -> None:
    client = make_client(port, name, mac, wrong_key(key))
    try:
        await connect(client)
    except Exception as error:  # noqa: BLE001 - the class is checked below
        check(
            WRONG_KEY_ERROR in error_names(error),
            f"a wrong key gave {error_names(error)}, expected {WRONG_KEY_ERROR}",
        )
        print(f"OK: a wrong key was reported as {WRONG_KEY_ERROR}")
        return
    try:
        await client.disconnect()
    finally:
        raise AssertionError("the client connected with a wrong key")


async def run(port: int, name: str, mac: str, mode: str) -> None:
    if mode == "plaintext-refused":
        await expect_refused(make_client(port, name, mac, None), name)
        return

    key = key_from_environment()
    client = make_client(port, name, mac, key)
    await connect(client)
    try:
        check(client.is_connected, "the client is not connected after connect()")

        version = client.api_version
        check(version is not None, "the client has no API version")
        check(
            (version.major, version.minor) == EXPECTED_API_VERSION,
            f"API version is {version.major}.{version.minor}, expected {EXPECTED_API_VERSION}",
        )

        info = await client.device_info()
        check(info.name == name, f"device name is {info.name!r}, expected {name!r}")
        check(info.mac_address == mac, f"MAC address is {info.mac_address!r}, expected {mac!r}")
        check(
            info.esphome_version == EXPECTED_ESPHOME_VERSION,
            f"esphome_version is {info.esphome_version!r}",
        )
        check(info.model == EXPECTED_MODEL, f"model is {info.model!r}")
        check(info.manufacturer == EXPECTED_MANUFACTURER, f"manufacturer is {info.manufacturer!r}")

        await check_entities_and_service(client)

        # The test adds the app Gamma when it reads this line; the server then ends our connection.
        print("READY", flush=True)
        await wait_for_disconnect(client)
    finally:
        await client.disconnect()

    await check_new_list(port, name, mac, key)
    await check_wrong_key(port, name, mac, key)
    print(
        f"OK: {name} {mac} API {version.major}.{version.minor}, encrypted, 2 entities, 1 service, "
        "2 launches sent, reconnected after the app list changed, a wrong key refused"
    )


def main() -> int:
    mode = sys.argv[4] if len(sys.argv) > 4 else ""
    if len(sys.argv) not in (4, 5) or mode not in MODES:
        print(__doc__, file=sys.stderr)
        return 2
    try:
        asyncio.run(run(int(sys.argv[1]), sys.argv[2], sys.argv[3], mode))
    except Exception as error:  # noqa: BLE001 - any failure must fail the check
        print(f"FAILED: {type(error).__name__}: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
