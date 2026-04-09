# Cardano Signer — Software HSM Architecture

## Problem

AI agent containers have a large attack surface (Python, Ollama, Telegram, web tools). Storing a Cardano signing key as plaintext in a Docker volume means that a prompt-injection or RCE exploit could exfiltrate the key and drain the wallet.

## Solution

A "software HSM" architecture that isolates key material from the agent:

```
┌──────────────┐  USB Open      ┌───────────────────┐
│  Android App │  Accessory     │  Host Machine     │
│  (seed store)├───────────────▶│  provision_key.py │
└──────────────┘  bulk pipe     └────────┬──────────┘
                                         │ unix socket
                                         │ /run/signer/signer.socket
                                         ▼
                          ┌──────────────────────────┐
                          │  cardano-signer (Rust)   │
                          │  - keys in memory only   │
                          │  - rate-limited signing  │
                          │  - value cap enforced    │
                          │  - recipient allowlist   │
                          │  - FROM scratch image    │
                          │  unix socket only        │
                          └──────────┬───────────────┘
                                     │ unix socket
                                     ▲
                          ┌──────────┴────────────────┐
                          │  local-ai-agent (Python)  │
                          │  - never sees private key │
                          │  - calls signer API only  │
                          └───────────────────────────┘
```

**Key principles:**

- The private key **never** touches disk. It is derived in memory from the mnemonic and held only in the signer process.
- The mnemonic lives on the phone, encrypted in Android Keystore with biometric protection.
- The phone delivers the seed over **USB Open Accessory** (the same protocol Android Auto uses). No Developer Options or USB debugging needed; the OS shows an app-scoped consent dialog before the connection is opened.
- The seed delivery is **one-shot** — the app sends the mnemonic once, zeroizes the in-memory copy, and closes the bulk endpoints.
- The signer container is built `FROM scratch` (no shell, no tools, no filesystem) to minimize attack surface.
- The signer **does not listen on TCP**. All API calls (provision, address, sign) go through a Unix domain socket bind-mounted from the host. Filesystem permissions on the socket gate access — there is no port to misconfigure.
- Every signing request must pass two policy checks: the configured **lovelace cap** (sum of value sent to non-self addresses), and a **recipient allowlist** populated at provision time.

## Components

### 1. Cardano Signer (`cardano-signer/`)

A Rust binary (axum + tokio) that holds the derived Ed25519 key in memory and exposes an HTTP API over a Unix domain socket.

**Docker image:** Multi-stage build — `rust:1.82-alpine` builder (pinned by digest in the Dockerfile so a future tag re-tag can't silently swap the toolchain), `scratch` runtime. The final image is ~1 MB and contains only the static binary.

**Environment variables:**

| Variable | Default | Description |
|---|---|---|
| `MAX_TX_PER_HOUR` | 10 | Rate limit on signing requests |
| `MAX_LOVELACE_PER_TX` | 50,000,000 | Per-transaction value cap (50 ADA) — enforced as the sum of outputs sent to non-self addresses. Change outputs to the wallet's own address do not count. |
| `SIGNER_SOCKET_PATH` | `/run/signer/signer.socket` | Path inside the container where the unix socket is created |

**API (Unix socket — no TCP):**

The signer responds to standard HTTP requests over a Unix domain socket. From the host, the simplest way to call it is:

```bash
curl --unix-socket ./run/signer.socket http://signer/health
```

| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/health` | `{"provisioned": bool, "uptime_seconds": u64}` |
| `POST` | `/provision` | Receive mnemonic + passphrase + optional allowlist, derive key, return address |
| `GET` | `/address` | Return the provisioned wallet address |
| `POST` | `/sign` | Sign a transaction body (CBOR hex), enforcing the recipient allowlist + value cap |

**`POST /provision` request body:**
```json
{
  "mnemonic": "abandon abandon ... art",
  "passphrase": "optional-25th-word",
  "network": "preprod",
  "additional_recipients": [
    "addr_test1qq...",
    "addr_test1xy..."
  ]
}
```
- `network` accepts `"preprod"` or `"mainnet"` (default: `"preprod"`).
- `additional_recipients` is optional; the wallet's own derived address is **always** allowlisted, so this list only needs to enumerate other addresses you want to send funds to (e.g. an exchange deposit address, a hot wallet, a friend).
- Each address in `additional_recipients` is decoded and its bech32 HRP is checked against the network — a mainnet address sneaking into a `preprod` provision is rejected with `400 Bad Request`.
- Returns `409 Conflict` if already provisioned.
- Returns `400 Bad Request` if the mnemonic or any allowlisted address is invalid.
- Mnemonic and passphrase are zeroized immediately after key derivation (best-effort).

**`POST /provision` response:**
```json
{
  "status": "provisioned",
  "address": "addr_test1vqqt0pru382hy9vjlsxv3ye02z50sfvt8xunscg5pgden7cetfzyu",
  "allowed_recipients": [
    "addr_test1vqqt0pru382hy9vjlsxv3ye02z50sfvt8xunscg5pgden7cetfzyu",
    "addr_test1qq..."
  ]
}
```

**`POST /sign` request body:**
```json
{"tx_body_cbor": "84a400..."}
```
- Returns `200 OK` with the signed CBOR if every output address is in the allowlist and the lovelace going to non-self addresses is within the configured cap.
- Returns `403 Forbidden` if the transaction violates the allowlist or the value cap.
- Returns `429 Too Many Requests` if the per-hour rate limit is exceeded.
- Returns `503 Service Unavailable` if not provisioned.

**Security features:**
- All sensitive memory (`ExtendedKey`, mnemonic, passphrase) uses the `zeroize` crate.
- `ProvisionedKey` implements `Drop` with zeroization (key bytes, address strings, allowlist bytes).
- The key never leaves the `RwLock` — callers use `with_key()` which passes a reference inside the lock.
- Rate limiting via a sliding-window counter.
- **Lovelace cap enforcement**: every `/sign` call parses the tx body, sums lovelace going to non-self addresses, and rejects requests above `MAX_LOVELACE_PER_TX`. Native tokens are ignored — the cap is denominated in ADA only.
- **Recipient allowlist**: every output address must match either the wallet's own derived address (change) or one of the addresses provisioned via `additional_recipients`. Both legacy and Babbage output formats are supported.
- **No TCP listener**: the signer only accepts requests over its Unix socket. There is no port to expose, scan, or misconfigure.

### 2. Android Seed Vault (`android/cardano-seed-vault/`)

An Android app (Kotlin) that stores the BIP39 mnemonic in Android Keystore with biometric protection. When provisioning is needed, the app exposes its bulk USB endpoints to the host via the **Android Open Accessory (AOA)** protocol — the same mechanism Android Auto uses to talk to a head unit. No Developer Options, no USB debugging.

**Minimum Android version:** API 28 (Android 9). The floor is set by `KeyGenParameterSpec.Builder.setIsStrongBoxBacked(true)`, used by the Keystore wrapping key.

**No INTERNET permission.** The app does not request `android.permission.INTERNET` — there is no network code path. The seed leaves the phone over USB; nothing else.

**Keystore key generation** (`KeystoreManager.kt`): the AES-256-GCM key that wraps the mnemonic is generated with `setIsStrongBoxBacked(true)` first. On devices with a dedicated secure element (Pixel Titan M, Samsung StrongBox, etc.) the key lives entirely inside that element and never visits main RAM. On devices without a secure element, the manager catches `StrongBoxUnavailableException` and falls back to a regular hardware-backed (TEE) key — still hardware-isolated, just not on a dedicated chip.

**Accessory server** (`crypto/accessory/AccessoryServer.kt`): when a USB host triggers AOA mode and matches the manufacturer/model/version strings declared in `res/xml/accessory_filter.xml`, Android shows a system consent dialog *"Use Cardano Seed Vault with this USB accessory?"* — and only after the user taps **Allow** is the bulk file descriptor handed to our app. The server then:

- Reads length-prefixed UTF-8 JSON frames from the bulk IN endpoint.
- Replies to a `hello` frame with `{"type":"ack"}`.
- Replies to a `get_seed` frame with `{"type":"seed","mnemonic":"...","passphrase":"..."}` exactly **once** per accessory session — replays return `{"type":"error","code":"already_served"}`.
- Zeroizes the in-memory mnemonic CharArray and closes the file descriptor as soon as the seed is delivered (or on any I/O error).

**Wire protocol** (over the bulk pipe):

```
┌────────┬────────┬────────┬────────┬─────────────────────┐
│ length (4 bytes, big-endian, unsigned, max 65536)       │
├────────┴────────┴────────┴────────┼─────────────────────┤
│                                   │ UTF-8 JSON body     │
└───────────────────────────────────┴─────────────────────┘
```

| Type (host → phone) | Body |
|---|---|
| `hello` | `{"type":"hello","client":"provision_key.py","version":"1.0"}` |
| `get_seed` | `{"type":"get_seed"}` |

| Type (phone → host) | Body |
|---|---|
| `ack` | `{"type":"ack"}` |
| `seed` | `{"type":"seed","mnemonic":"...","passphrase":"..."}` |
| `error` | `{"type":"error","code":"already_served|bad_request","message":"..."}` |

**No bearer token.** The combination of (a) the system AOA consent dialog, which is app-scoped (only the app whose `accessory_filter.xml` matches gets the connection), and (b) the existing biometric prompt that gates the Keystore key, replaces what a bearer token previously defended against. The user must tap Allow on the system dialog AND tap biometric — two independent gates.

**App-wide screen protection:** `MainActivity` sets `FLAG_SECURE` on the activity window in `onCreate`, so **every** screen in the app — including the mnemonic display, mnemonic confirmation, passphrase entry, and the "waiting for USB" instruction screen — is protected from screenshots, screen recorders, and accessibility-style screen-reader apps.

**Transfer flow:**
1. The user plugs the unlocked phone into the host with a USB cable.
2. The user (on the host) runs `python scripts/provision_key.py`. The script drives the AOA handshake, immediately drops its USB device handle (no claimed interface, nothing for Linux USB autosuspend to park), prints a numbered phone-side checklist, and then **blocks on a keypress prompt** while the user works through the on-phone flow.
3. Android shows *"Use Cardano Seed Vault with this USB accessory?"* — the user taps **Allow** (and is reminded *not* to check "Use by default").
4. The app launches and auto-navigates from Home directly to the Transfer screen. (If the user happens to be mid-setup — generating or confirming a fresh mnemonic — the auto-nav is suppressed so it doesn't clobber that flow.)
5. The user taps **Authenticate & Transfer**, approves the biometric prompt, types the passphrase (or leaves it empty), and taps **Continue**. The Transfer screen shows "Transferring seed…" — the app has now opened the bulk file descriptor and is draining the pipe.
6. The user returns to the host and **presses ENTER**. The host now (and only now) re-finds the device, claims interface 0, opens the bulk endpoints, fires the hello frame against the already-draining pipe, reads the seed, and the in-memory mnemonic on the phone is zeroized. The window between claim and write is microseconds, which is why USB autosuspend never gets a chance to break things.
7. The host script forwards the seed to the signer over its unix socket.

The combination of (a) the keypress sync and (b) the deferred `claim_interface()` is what makes the transfer reliable on flaky cables and on hosts with USB autosuspend enabled. The USB-idle window between AOA handshake and the first bulk transfer collapses from tens of seconds (with a held but idle interface — which Linux will autosuspend) to microseconds (no held interface at all during the wait, then a tight claim → write → read burst once the user is ready).

### 3. Docker Compose

The shipped `docker-compose.yml` defines just the signer; it creates its Unix socket inside a bind-mounted directory so the host (and any other service that mounts the same directory) can reach it:

```yaml
services:
  cardano-signer:
    build: ./cardano-signer
    environment:
      MAX_TX_PER_HOUR: 10
      MAX_LOVELACE_PER_TX: 2000000
      SIGNER_SOCKET_PATH: /run/signer/signer.socket
    volumes:
      - ./run:/run/signer
    restart: unless-stopped
```

A consuming service (e.g. an AI agent container) integrates by mounting the same `./run` directory read-only and dialling the socket inside it:

```yaml
  local-ai-agent:
    environment:
      SIGNER_SOCKET: /run/signer/signer.socket
    volumes:
      - ./run:/run/signer:ro
    depends_on:
      - cardano-signer
```

The signer **does not publish any ports**. Access is granted by mounting the same `./run` directory and dialling the Unix socket file inside it. From the host you can `curl --unix-socket ./run/signer.socket ...`; from a consumer container you call `httpx.HTTPTransport(uds="/run/signer/signer.socket")` (or the equivalent in any other language).

## Setup

### Prerequisites

- Docker and Docker Compose
- Python 3.10+ on the host (for the provisioning script)
- `libusb-1.0` on the host (used by `pyusb`):
  - **Debian/Ubuntu:** `sudo apt install libusb-1.0-0`
  - **Fedora/RHEL:** `sudo dnf install libusbx`
  - **macOS:** `brew install libusb`
  - **Windows:** install via [Zadig](https://zadig.akeo.ie/) (one-time WinUSB driver setup — pick the Android device from the dropdown, choose "WinUSB", click Replace Driver). Note that this replaces the Android-mode driver for that phone, so you cannot also use it for MTP/PTP file transfer with that PC until you reinstall the original driver.
- Python dependencies: `pip install -r scripts/requirements.txt` (httpx + pyusb).
- **Linux only:** the udev rule at `scripts/99-cardano-seed-vault.rules` so non-root users can talk to the phone:
  ```bash
  sudo cp scripts/99-cardano-seed-vault.rules /etc/udev/rules.d/
  sudo udevadm control --reload-rules
  sudo udevadm trigger
  sudo usermod -aG plugdev $USER  # log out and back in for this to take effect
  ```
- An Android phone (API 28+, Android 9 or newer) with the Cardano Seed Vault app installed.
- A USB cable connecting the phone to the host.
- **USB debugging must be DISABLED at runtime.** The seed transfer uses USB Open Accessory, not ADB. With USB debugging on, the phone composes a multi-function gadget (`f_accessory + f_adb`) and the host-side `adbd` daemon contends with the AOA bulk pipe for USB controller bandwidth — bulk transfers from `provision_key.py` then fail with `[Errno 110] Operation timed out`. USB debugging is only needed once, to install the APK via `./gradlew :app:installDebug`. Turn it off afterwards in Settings → System → Developer options. The provisioning script will detect the ADB interface and refuse to continue with a clear error if you forget.

### Initial Setup

1. **Build and start the containers:**
   ```bash
   # Preprod (default)
   docker compose up -d

   # Mainnet
   CARDANO_NETWORK=mainnet docker compose up -d
   ```

2. **Verify the signer is running but unprovisioned:**
   ```bash
   curl --unix-socket ./run/signer.socket http://signer/health
   # {"provisioned":false,"uptime_seconds":5}
   ```

   The bind-mounted `./run/signer.socket` should be present and chmod 0666 (the signer chmods it after binding). If you see "No such file" the signer hasn't started yet — check `docker compose logs cardano-signer`.

## Provisioning

### Step-by-step

1. Plug your phone into the host with a USB cable, then unlock the phone (the screen must be on for AOA mode to negotiate).

2. Run the provisioning script on the host:
   ```bash
   # Preprod (default), no extra allowlisted recipients
   python scripts/provision_key.py

   # Devnet (uses testnet address derivation, same as preprod)
   python scripts/provision_key.py --network devnet

   # Mainnet
   python scripts/provision_key.py --network mainnet

   # With one or more additional allowlisted recipient addresses
   python scripts/provision_key.py \
       --additional-recipient addr_test1qq... \
       --additional-recipient addr_test1xy...
   ```

   The script does the AOA handshake, prints a numbered phone-side checklist, and then **blocks on a keypress prompt**. There is no USB I/O during the wait — the script is just sitting on `input()`. Take as long as you need on the phone; the host will not time out.

3. The script flips the phone into USB Open Accessory mode. Android pops up a system dialog: *"Use Cardano Seed Vault with this USB accessory?"* — tap **Allow**.

   > **Important:** do NOT check "Use by default for this USB accessory". You want this prompt to appear every time, so a future malicious cable cannot reuse your last decision.

4. The Cardano Seed Vault app launches and auto-navigates from Home directly to the Transfer screen — no manual tap on "Transfer" is needed. (If you happen to be mid-setup with a fresh mnemonic, the auto-nav is suppressed so it doesn't interrupt you. Finish setup, then open Transfer manually.)

5. Tap **Authenticate & Transfer** on the Transfer screen, approve the biometric prompt, then enter your passphrase (or leave it empty if you didn't set one) and tap **Continue**. The Transfer screen will show "Transferring seed…" — the app has now opened the bulk endpoint and is waiting for the host to write its hello frame.

6. **Return to the host terminal and press ENTER.** The script immediately fires the bulk write against the already-draining pipe, reads the seed in a single frame, and the phone's in-memory copy is zeroized. The Transfer screen shows "Seed delivered successfully".

7. The script then:
   - Dials the signer's unix socket (`./run/signer.socket` by default)
   - POSTs the seed + the allowlist to the signer's `/provision` endpoint
   - Verifies `/health` shows `provisioned: true` and `/address` matches
   - Prints the full list of allowlisted recipient addresses
   - Zeroizes the mnemonic in the script's memory (best-effort)

> **Why a keypress, and why no held interface during the wait?** The script uses a *two-phase* AOA session. Phase 1 (`__enter__`) drives the AOA control transfers so the phone re-enumerates with the accessory PID and the system consent dialog appears, then immediately drops the host-side device handle — **no `claim_interface`**. Phase 2 (`open_endpoints()`) runs *after* you press ENTER: it re-finds the device, claims interface 0, and opens the bulk endpoints. The script then writes the hello frame milliseconds later. This sidesteps Linux USB autosuspend, which would otherwise park an idle claimed interface in low-power mode during the 30+ s human-driven flow and cause the first bulk write to fail with `Operation timed out` even though the device is still visible to `lsusb`.

If the cable genuinely drops between the handshake and your keypress, the script's `open_endpoints()` will fail to re-find the device with a clear error ("Phone is no longer in accessory mode") and you can simply rerun.

If you have **more than one** AOA-capable Android phone connected at once, the script refuses to guess and exits. Pass `--device-serial <USB_SERIAL>` to choose explicitly.

### Network mapping

The signer only distinguishes between testnet and mainnet address derivation. Both `devnet` and `preprod` produce testnet addresses:

| `--network` flag | Signer receives | Address prefix |
|---|---|---|
| `devnet` | `preprod` | `addr_test1...` |
| `preprod` | `preprod` | `addr_test1...` |
| `mainnet` | `mainnet` | `addr1...` |

The distinction matters for the agent: `devnet` tells it to communicate with a local cardano-node devnet rather than the public preprod network.

### Manual override

If the signer's socket is at a different path (e.g. during development), use `--signer-socket`:
```bash
python scripts/provision_key.py --signer-socket /tmp/signer.socket
```

The same can be done via the `SIGNER_SOCKET` environment variable.

## Deprovisioning

To wipe the keys from the signer (e.g. when done for the day, or before re-provisioning with a different wallet):

```bash
./scripts/deprovision.sh
```

This restarts the signer container. Since keys are held in memory only, they are destroyed on process exit. The script waits for the signer to recreate its unix socket and confirms it reports `provisioned: false` via `curl --unix-socket`.

To re-provision after deprovisioning, run `provision_key.py` again.

## Threat Model

| Threat | Mitigation |
|---|---|
| Agent container compromised (prompt injection, RCE) | Agent never has the private key. Can only call `/sign` and is rate-limited. Even unbounded `/sign` access can only move funds within the value cap and only to addresses listed in the provisioned allowlist. |
| Signer container compromised | `FROM scratch` image has no shell, no tools, no filesystem. Attack surface is the Rust binary only. |
| Network sniffing between containers | Signer does not listen on TCP at all. All API traffic flows through a Unix domain socket bind-mounted from the host. After provisioning, only transaction bodies and signatures cross the socket. |
| Anonymous network access to signer | Signer no longer listens on TCP. Access requires write permission on the host-mounted Unix socket file. |
| Stolen phone | Mnemonic is encrypted in Android Keystore with a biometric-bound key. The wrapping key prefers a StrongBox-backed Keystore key (dedicated secure element), falling back to TEE on devices without StrongBox. App-wide `FLAG_SECURE` blocks screenshots and screen recorders on every screen. Even after physical access, the seed cannot be extracted without (a) a successful biometric authentication and (b) tapping Allow on the system AOA consent dialog. |
| Malicious USB host trying to siphon the seed | AOA system consent dialog is app-scoped — it only routes the connection to apps whose `accessory_filter.xml` matches the host's advertised manufacturer/model/version strings. The user must explicitly tap Allow, and the biometric prompt is a second independent gate before any bytes leave the phone. |
| Wrong / malicious USB device picks up the seed (e.g. multiple phones plugged in) | `provision_key.py` refuses to run if more than one AOA-capable Android device is visible. The user must pass `--device-serial <SERIAL>` to choose explicitly. |
| Compromised builder image swaps in a backdoored Rust toolchain | The signer's Dockerfile pins `rust:1.82-alpine` by sha256 digest in addition to the tag. A future tag re-tag of `rust:1.82-alpine` cannot change the bytes that build our binary; updating the digest is an explicit, reviewable change. |
| App makes a surprise network call | The Android app does **not** request `android.permission.INTERNET`. There is no network code path. `network_security_config.xml` is configured to block all cleartext as a belt-and-braces. |
| Host machine compromised | Mnemonic transits host memory briefly during provisioning. Best-effort zeroization in `provision_key.py`. The phone's one-shot-per-session delivery (the `served` flag in `AccessoryServer`) limits exposure: a replay returns `already_served` and the bulk endpoints close as soon as the seed frame is written. |
| Runaway agent spending | Two independent caps both enforced by the signer regardless of what the agent requests: a per-hour rate limit (default 10 tx/hour) and a per-transaction lovelace cap (default 2 ADA in Docker Compose) on funds going to non-self addresses. |
| Agent draining funds to attacker-controlled address | Recipient allowlist enforced server-side. Every output address is matched against the wallet's own address (always allowed) plus the addresses provisioned via `additional_recipients`. Outputs to anything else are rejected with 403 before signing. |

## File Reference

| Path | Description |
|---|---|
| `cardano-signer/src/main.rs` | Signer entry point, env var parsing, Unix socket setup |
| `cardano-signer/src/lib.rs` | Router definition |
| `cardano-signer/src/handlers.rs` | HTTP endpoint handlers, allowlist + cap enforcement |
| `cardano-signer/src/state.rs` | Thread-safe key storage with zeroize, allowlist storage |
| `cardano-signer/src/policy.rs` | Rate limiting and value cap configuration |
| `cardano-signer/src/derivation.rs` | BIP39/CIP-1852 key derivation, bech32 address decode |
| `cardano-signer/src/signer.rs` | Ed25519 transaction signing, output extraction + validation |
| `cardano-signer/Dockerfile` | Multi-stage scratch build (digest-pinned builder) |
| `android/.../crypto/accessory/AccessoryServer.kt` | Phone-side AOA bulk endpoint loop |
| `android/.../crypto/accessory/Framing.kt` | Length-prefixed JSON framing helpers |
| `android/.../crypto/accessory/AccessoryEvents.kt` | Activity↔ViewModel bridge for USB intents |
| `android/.../res/xml/accessory_filter.xml` | USB accessory match rules (manufacturer/model/version) |
| `scripts/aoa_client.py` | Host-side AOA handshake + framing helper |
| `scripts/provision_key.py` | Host provisioning script (AOA transport) |
| `scripts/deprovision.sh` | Host deprovisioning script |
| `scripts/requirements.txt` | Python deps (httpx, pyusb) |
| `scripts/99-cardano-seed-vault.rules` | Linux udev rule (USB access without sudo) |
| `docker-compose.yml` | Container orchestration with socket bind mount |
