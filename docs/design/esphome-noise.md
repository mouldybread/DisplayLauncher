# ESPHome encryption (CP6)

Part of the design for #38. This note covers the Noise handshake, the encrypted frame, the key, and what a client that is not accepted is told. The messages are in `esphome-protocol.md`; the app list reconnect that uses `disconnectClients` later is in `esphome-applist.md`.

Everything below about the wire was read in the ESPHome source at the tag `2026.11.3` (`api_frame_helper_noise.cpp`, `noise/noise.h`, `noise/noise.cpp`) and in `aioesphomeapi` v46.34.0 (`_frame_helper/noise.py`), and in the ESPHome developer page "API Protocol Details".

## What is built

| Part | Where |
|---|---|
| X25519 (RFC 7748), `BigInteger` ladder | `noise/X25519.kt` |
| SHA-256, HMAC, the Noise HKDF; ChaCha20-Poly1305 with the Noise nonce | `noise/NoiseCrypto.kt` |
| The responder of `Noise_NNpsk0_25519_ChaChaPoly_SHA256`, and the two ciphers it gives | `noise/NoiseResponder.kt` |
| The key: 32 bytes as base64, never all zero | `noise/NoiseKey.kt`, `EsphomeKeyStore.kt` |
| The frames, the handshake in the server, the reject texts | `server/EsphomeTransports.kt`, `server/EsphomeServer.kt` |

X25519 is written here because the platform has it from API 33 and the minimum SDK is 29. ChaCha20-Poly1305, SHA-256 and HMAC are the platform's (`javax.crypto`; ChaCha20-Poly1305 is in Android from API 28). No dependency was added.

## The handshake

The first byte of a connection picks the protocol: `0x00` is plaintext, `0x01` is Noise. For Noise the order is the one of ESPHome's `APINoiseFrameHelper`:

1. The client sends a hello frame: `01`, a 16-bit size, and the hello (empty for `aioesphomeapi`, which sends `01 00 00`).
2. The server sends its hello: `01`, a size, then the byte `01` (the protocol), the node name and a zero byte, and the MAC address as twelve lowercase hex digits and a zero byte.
3. The client sends the handshake frame: `01`, a size, the status byte `00` and the 48-byte Noise message (its ephemeral key and the tag of an empty payload).
4. The server answers with `01`, a size, `00` and its 48-byte message. Both sides then split into two ciphers.

The Noise side is `NNpsk0`: `-> psk, e` then `<- e, ee`, with the protocol name `Noise_NNpsk0_25519_ChaChaPoly_SHA256`. The prologue is `NoiseAPIInit`, the size of the client hello in two bytes, and the client hello itself, as ESPHome builds it from what it received. The `psk` token is `MixKeyAndHash`, and the `e` token also does `MixKey` of the public key, because the pattern has a `psk`. The first cipher key is for the client's messages and the second for the server's. A message is the ChaCha20-Poly1305 of its plaintext with an empty associated data, and a nonce of four zero bytes and the counter in little endian.

An encrypted data frame is `01`, a 16-bit size, and the ciphertext of the message type (16 bits, big endian), the payload length (16 bits) and the payload, and the 16-byte tag. The size is not encrypted.

## What a client is told when it is refused

ESPHome answers a failed handshake with a reject frame: `01`, a size, the status byte `01` and a text, and then closes. The server sends the same texts. They are ESPHome's own, and `aioesphomeapi` matches the first to say "wrong key".

| Cause | Text |
|---|---|
| The first message does not authenticate (a wrong key, or a different hello) | `Handshake MAC failure` |
| Another handshake failure (a message of the wrong length, a public key of low order) | `Handshake error` |
| A plaintext client, or any first byte or frame indicator that is not `01` | `Bad indicator byte` |
| A hello or handshake frame over 128 bytes | `Bad handshake packet len` |
| An empty handshake frame | `Empty handshake message` |
| A status byte that is not `00` | `Bad handshake error byte` |

The text gives no other detail. The log says that a handshake was refused and, for a failed message, `mac_failure`, `bad_message` or `bad_key_exchange`; it never holds the key, a message or a public key.

After the handshake, a frame that does not authenticate, repeats an earlier one (the counter is the nonce), is over 16 KiB, is too short for its own length, or does not start with `01` closes the connection with no answer.

## Plaintext, other protocols and no key

Plaintext is served only when `Limits.allowPlaintext` is true, which `LauncherService` sets for a debuggable build (the runtime check decided in CP0). When there is a key source, a client that is not served because of its first byte gets the reject for a bad indicator byte and is closed: a plaintext client in a release build, and a client that starts with any other byte (an HTTP request, say), which is what an ESPHome device with a key does. A debug build with a key serves both plaintext and encrypted clients at once.

A server with no key source (the tests of CP2 to CP5) sends nothing to a client that speaks the wrong protocol and closes it, as before. A key source that gives nothing, the all-zero key or a key of the wrong size also closes the client with no answer; the log says that there is no key, or that it is not usable.

## The key

- 32 random bytes, written as standard base64 with the padding (44 characters), the text a person enters in Home Assistant. The all-zero key is never a key: ESPHome keeps it for a device that has none. `NoiseKey.decode` refuses text that is not exactly that form (spaces, line breaks, the URL-safe alphabet, missing padding, extra bits).
- `EsphomeKeyStore` makes it on first use and keeps it in the private `remote_access` preferences, which are excluded from backup. It shares one process-wide lock with the identity store (`EsphomeStoreLock`), so a read followed by a write cannot interleave. A stored value that is not a valid key is replaced when a key is asked for.
- The server asks the key source at the start of every handshake and wipes the array it was given as soon as the responder has copied it. The responder wipes its copy when the handshake is split, and also when it fails: a responder that failed cannot be used to try again.
- `regenerate()` saves the new key and returns it. The caller (CP8) then calls `EsphomeServer.disconnectClients()`, which closes every connected client, one still in its handshake included. The order matters: saving first means a client that comes back at once meets the new key.
- Nothing returns the key to a route yet. `GET /api/esphome/key` and `POST /api/esphome/regenerate-key` come in CP8.

## Decisions

- **X25519 is not constant time.** It is the Montgomery ladder on `BigInteger`. It only ever sees the ephemeral key of one handshake, which is thrown away, so a timing measurement has one key to learn from and nothing to add up over many connections. The long-term secret is the pre-shared key, which no X25519 call sees. The class says it must not be used for a key that is kept. A constant-time version is a follow-up if it is ever needed.
- **A low-order public key is refused.** If the shared secret of the exchange is all zeros, the handshake fails with `Handshake error`. Tests have a correctly authenticated first message that carries the public key zero and the public key one.
- **The hello limit is 128 bytes**, ESPHome's `MAX_HANDSHAKE_SIZE`, for both the hello and the handshake frame. The limit for an encrypted frame we read is 16 KiB, ours: every message a client sends is small. What we send can be up to 65,515 bytes of payload, which the 16-bit size allows; the app list is cut at 30,000 bytes long before that.
- **The ESPHome name check is in the hello.** The server hello carries the name and MAC address, so a client that expects another device (`expected_name`, `expected_mac`) stops before it sends a handshake. The MAC address text is the one in the mDNS record that CP7 will send.
- **Two implementations were compared.** The branch had an earlier CP6 attempt when this one was pushed (see PR #45). Its terminal failed state, its separate failure reasons, the reject for every unknown first byte and several tests were taken over; the rest of this implementation was kept.

## Tests

- `X25519Test`: the vectors of RFC 7748 sections 5.2 and 6.1, the iterated vector (one round and a thousand), points of low order, the top bit of the point.
- `NoiseCryptoTest`: SHA-256, HMAC, HKDF with two and three outputs, the AEAD with the Noise nonce, tampering of the message, key, counter and associated data.
- `NoiseResponderTest`, `NoiseInitiatorTest`: the handshake and the transport ciphers against bytes made by an independent implementation of the same text in Python (`cryptography` and `hashlib`), with fixed keys, for an empty and a non-empty hello; a wrong key, a wrong hello, a change of any byte, a wrong length, the low-order keys zero and one, a handshake that failed and cannot go on, the order of the calls, replay.
- `NoiseKeyTest`, `EsphomeKeyStoreTest`: the key text, the all-zero key, replacing an invalid stored value, one lock.
- `NoiseFramesTest`: the frames, the server hello, the sizes, a stream that gives one byte at a time, and the encrypted transport apart from any socket (limits, changed, repeated, short and inconsistent messages, bytes after the payload).
- `EsphomeNoiseServerTest`: over loopback sockets, with a test-only initiator. Every entity, the service, a select command and a state push over the encrypted connection; the reconnect request when the app list changes; a wrong key; a plaintext client in release and in debug; a changed, repeated, oversized, short and inconsistent frame; a handshake timeout; `disconnectClients`; a key that was replaced.
- `EsphomeNoiseWireTest`: the bytes on the wire for each refusal, written out by hand and compared exactly: the server hello, every reject text, any other first byte, no key source, an unusable key, a handshake that arrives one byte at a time, and no key in the log in any form.
- `EsphomeInteropTest` and `esphome_client.py`: the real `aioesphomeapi` client connects with the key and does everything above, follows an app list change, and then must report a wrong key as `InvalidEncryptionKeyAPIError`. A second test connects in plaintext to a release configuration and must be refused. The number of interop tests is still 2.

## Not verified

- The unit tests, the socket tests and the lint pass in CI. The interop job has not been seen to pass yet.
- That ESPHome and `aioesphomeapi` agree with this handshake. The unit tests compare this code with a second reading of the Noise text (the same author wrote both), so only the interop test shows it. If it fails, the first things to look at are the prologue, the order of the `MixKey` calls for the `e` token, and which cipher is which direction.
- That `ChaCha20-Poly1305` is available from the platform under the names tried (`ChaCha20-Poly1305` first, then `ChaCha20/Poly1305/NoPadding`) on Android. It runs on the JVM in the unit tests and on Android only in the emulator job of the final PR.
- That `aioesphomeapi` reports the reject text `Handshake MAC failure` as `InvalidEncryptionKeyAPIError` when the connection is made with `connect()`; the script looks for that class name in the error and in its causes.
- How Home Assistant shows a wrong key and what the user sees when the key is regenerated is checked by hand in CP9.
