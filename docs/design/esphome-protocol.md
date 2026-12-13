# ESPHome protocol: base messages (CP1)

Part of the design for #38. Read from `esphome/components/api/api.proto` at the 2026.11.3 tag on 13 December 2026. The tag has no `HelloResponse.keepalive_interval`, so this server does not send one.

## Framing (plaintext)

`0x00`, varint payload size (the type is not part of it), varint message type, payload. A frame is at most 64 KiB here; that limit is ours, not ESPHome's. The size is checked from the header before the payload is read. The encrypted frame (indicator `0x01`) is CP6.

## Base messages

| Id | Message | Direction | Fields |
|---|---|---|---|
| 1 | HelloRequest | client to server | 1 `client_info` string (our limit 1024 bytes); 2 `api_version_major`; 3 `api_version_minor`; 4 `outgoing_connection_target` bool (read and ignored) |
| 2 | HelloResponse | server to client | 1 `api_version_major` (1); 2 `api_version_minor` (19); 3 `server_info` string, at most 32; 4 `name` string, at most 31 |
| 5 | DisconnectRequest | both | 1 `reason` (0 unspecified, 1 provisioning closed) |
| 6 | DisconnectResponse | both | none |
| 7 | PingRequest | both | none |
| 8 | PingResponse | both | none |
| 9 | DeviceInfoRequest | client to server | none |
| 10 | DeviceInfoResponse | server to client | fields sent: 2 `name` (31); 3 `mac_address` (17, `AA:BB:CC:DD:EE:FF`); 4 `esphome_version` (32); 5 `compilation_time` (25); 6 `model` (127); 12 `manufacturer` (20); 13 `friendly_name` (120); 19 `api_encryption_supported` |
| 11 | ListEntitiesRequest | client to server | none |
| 19 | ListEntitiesDoneResponse | server to client | none |
| 20 | SubscribeStatesRequest | client to server | none |
| 149 | DeviceCapabilitiesRequest | client to server | none |
| 150 | DeviceCapabilitiesResponse | server to client | every field is optional; none is sent |

Ids 3 and 4 (password login) are reserved and never decoded.

## Codec rules

- A zero number, a false flag and an empty string are not written (proto3). A `fixed32` is always written.
- Every string and byte field has a limit in bytes. A value over its limit is refused when written (`IllegalArgumentException`) and when read (`ProtocolException`).
- Text must be valid UTF-8.
- Unknown fields are skipped. Groups, a number over ten bytes, a 32-bit number that does not fit, a field cut short, field number 0 and a known field with the wrong wire type are refused.
- A message id the server does not know is read and ignored (`UnknownMessage`).

## Not in CP1

- Entity, state, command and service messages. The issue lists them under CP1, but their field numbers are read at the tag in CP3 and CP4, where they are used.
- Anything with the network: the server starts in CP2.

## Not verified

- The code is adapted from the protocol package of android-stream-viewer (same owner), which has run in CI and on a real Home Assistant. The two changes are the package name and the removal of the keepalive field. It has not been built here.
