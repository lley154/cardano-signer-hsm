# Cardano Signer — Software HSM Architecture

## Problem

AI agent containers have a large attack surface (Python, Ollama, Telegram, web tools). Storing a Cardano signing key as plaintext in a Docker volume means that a prompt-injection or RCE exploit could exfiltrate the key and drain the wallet.

## Solution

A "software HSM" architecture that isolates key material from the agent:

```
┌──────────────┐                ┌───────────────────┐
│ Android App  │    USB MTB     │  Host Machine     │
│ (seed vault) ├───────────────▶│  aoa_handshake.py │  ← step 1: AOA handshake
└──────────────┘   bulk pipe    └───────────────────┘
       │                                │
       │                                │ phone is switched to
       │                                │ accessory mode
       │                                ▼
       │      USB Accessory     ┌───────────────────┐
       └───────────────────────▶│  provisioner      │  ← step 2: seed transfer
              bulk pipe         │  (Docker)         │
                                └────────┬──────────┘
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

The signer responds to standard HTTP requests over a Unix domain socket. From a sibling container that mounts the same `cardano-signer-ipc` volume:

```bash
curl --unix-socket /run/signer/signer.socket http://signer/health
```

(For host-side access during development, add a bind mount on the signer service as shown in §3 and use `./run/signer.socket`.)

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
2. The user runs `python scripts/aoa_handshake.py` **on the host**. The script drives the AOA handshake, confirms the phone switched to accessory mode, releases the USB handle, and prints a numbered phone-side checklist.
3. Android shows *"Use Cardano Seed Vault with this USB accessory?"* — the user taps **Allow** (and is reminded *not* to check "Use by default").
4. The app launches and auto-navigates from Home directly to the Transfer screen. (If the user happens to be mid-setup — generating or confirming a fresh mnemonic — the auto-nav is suppressed so it doesn't clobber that flow.)
5. The user taps **Authenticate & Transfer**, approves the biometric prompt, types the passphrase (or leaves it empty), and taps **Continue**. The Transfer screen shows "Transferring seed…" — the app has now opened the bulk file descriptor and is draining the pipe.
6. The user launches the provisioner container: `docker compose --profile provision run --rm provisioner`. The container finds the phone already in accessory mode (via the `/dev/bus/usb` volume mount), claims interface 0, opens the bulk endpoints, fires the hello frame against the already-draining pipe, reads the seed, and forwards it to the signer over its unix socket. The in-memory mnemonic on the phone is zeroized as soon as the seed frame is delivered.

**Why the handshake runs on the host, not in Docker:** The AOA handshake causes the phone to re-enumerate with a new USB device address. Docker bind-mounts `/dev/bus/usb` as a frozen snapshot at container-start time — new device nodes the kernel creates after the mount never appear inside the container. By running the handshake on the host first, the phone is already in its final accessory state when the container starts, and the device node is present in the snapshot.

### 3. Docker Compose

The shipped `docker-compose.yml` defines two services: the always-on `cardano-signer` and an on-demand `provisioner` (described in §4 below). They share a named volume so the provisioner — and any other consuming container — can reach the signer's Unix socket without a host-side bind mount:

```yaml
services:
  cardano-signer:
    build: ./cardano-signer
    environment:
      MAX_TX_PER_HOUR: 10
      MAX_LOVELACE_PER_TX: 2000000
      SIGNER_SOCKET_PATH: /run/signer/signer.socket
    volumes:
      - cardano-signer-ipc:/run/signer
    restart: unless-stopped

  provisioner:
    build:
      context: .
      dockerfile: provisioner/Dockerfile
    profiles: ["provision"]        # opt-in: not started by `docker compose up`
    depends_on: [cardano-signer]
    environment:
      SIGNER_SOCKET: /run/signer/signer.socket
    volumes:
      - cardano-signer-ipc:/run/signer
      - /dev/bus/usb:/dev/bus/usb  # USB pass-through for bulk transfer
    privileged: true               # required for USB device cgroup access

volumes:
  cardano-signer-ipc:
```

A consuming service (e.g. an AI agent container) integrates by mounting the same `cardano-signer-ipc` named volume read-only and dialling the socket inside it:

```yaml
  local-ai-agent:
    environment:
      SIGNER_SOCKET: /run/signer/signer.socket
    volumes:
      - cardano-signer-ipc:/run/signer:ro
    depends_on:
      - cardano-signer
```

The signer **does not publish any ports**. Access is granted by mounting the same `cardano-signer-ipc` volume and dialling the Unix socket file inside it. From a consumer container you call `httpx.HTTPTransport(uds="/run/signer/signer.socket")` (or the equivalent in any other language).

For host-side access during development (e.g. to `curl` the socket directly from your laptop), add a bind mount on the signer service in a `docker-compose.override.yml`:

```yaml
services:
  cardano-signer:
    volumes:
      - ./run:/run/signer
```

then `curl --unix-socket ./run/signer.socket http://signer/health`.

### 4. Provisioning Container (`provisioner/`)

A minimal one-shot Python container (~140 MB) that reads the seed from the phone over USB and posts it to the signer. The phone must already be in AOA accessory mode — run `scripts/aoa_handshake.py` on the host first (see [Provisioning](#provisioning)). The container mounts the same `cardano-signer-ipc` volume as the signer, opens the already-established bulk pipe, and prints a `/health` snapshot before *and* after the transfer so the run can be verified from `docker compose run` output alone. Then it terminates.

**What it bundles:**
- `python:3.12-slim` (Debian) + `libusb-1.0-0`
- `httpx` + `pyusb`
- `scripts/aoa_client.py`, `scripts/provision_key.py`, and a small `provision_entrypoint.py` wrapper

**Why Debian slim and not Alpine:** `pyusb` locates libusb via `ctypes.util.find_library("usb-1.0")`. On glibc Linux this consults the `ldconfig` cache and works out of the box; on musl Alpine there is no `ldconfig`, so `find_library` returns `None` even when `libusb-1.0.so.0` is present in `/usr/lib`, and pyusb gives up with `NoBackendError: No backend available`. The Alpine workarounds (symlink the unversioned SONAME, install `libusb-dev`, monkey-patch `find_library` via `sitecustomize.py`) are all fragile next to the ~65 MB image-size win, so the image stays on Debian slim where `pyusb` works without hacks.

**Wrapper sequence** (`provisioner/provision_entrypoint.py`):
1. `GET /health` over the Unix socket — refuses to continue if the signer reports `provisioned: true` (won't accidentally try to re-provision a live signer).
2. `exec provision_key.py [args...]` — finds the phone already in accessory mode, opens the bulk pipe, reads the seed, and provisions the signer.
3. `GET /health` again — fails the run with non-zero exit if `provisioned` did not flip to `true`.

The pre/post check makes it impossible for a successful-looking run to leave the signer un-provisioned: any mismatch is caught and surfaced as a non-zero container exit.

**Why `privileged: true`:** the container needs to open USB device nodes (`/dev/bus/usb/...`) for bulk transfers. A narrower alternative is `device_cgroup_rules: ['c 189:* rwm']` which allows only USB major 189.

**Why the AOA handshake runs on the host, not in Docker:** Docker bind-mounts `/dev/bus/usb` as a frozen snapshot at container-start time. When the AOA handshake causes the phone to re-enumerate with a new device address, the new device node never appears inside the container. Running the handshake on the host before the container starts ensures the phone's accessory-mode device node is captured in the snapshot.

Usage is described in [Provisioning](#provisioning) below.

## Setup

### Prerequisites

**Always required:**
- Docker and Docker Compose (with profile support — Compose v2 or newer).
- An Android phone (API 28+, Android 9 or newer) with the Cardano Seed Vault app installed.
- A USB cable connecting the phone to the host.
- **Linux only:** the udev rule at `scripts/99-cardano-seed-vault.rules`. Even when provisioning happens through the privileged container, the rule is still needed to disable Linux USB autosuspend (`power/control=on`) — autosuspend is a host-kernel concern the container can't influence, and without it bulk transfers fail with `[Errno 110]` after the kernel parks an idle accessory device.
  ```bash
  sudo cp scripts/99-cardano-seed-vault.rules /etc/udev/rules.d/
  sudo udevadm control --reload-rules
  sudo udevadm trigger
  ```
- **USB debugging must be DISABLED at runtime.** The seed transfer uses USB Open Accessory, not ADB. With USB debugging on, the phone composes a multi-function gadget (`f_accessory + f_adb`) and the host-side `adbd` daemon contends with the AOA bulk pipe for USB controller bandwidth — bulk transfers then fail with `[Errno 110] Operation timed out`. USB debugging is only needed once, to install the APK via `./gradlew :app:installDebug`. Turn it off afterwards in Settings → System → Developer options.

**Required for the AOA handshake** (runs on the host, not in Docker):
- Python 3.10+ on the host.
- `pyusb` (`pip install pyusb`).
- `libusb-1.0` on the host (used by `pyusb`):
  - **Debian/Ubuntu:** `sudo apt install libusb-1.0-0`
  - **Fedora/RHEL:** `sudo dnf install libusbx`
  - **macOS:** `brew install libusb`
  - **Windows:** install via [Zadig](https://zadig.akeo.ie/) (one-time WinUSB driver setup — pick the Android device from the dropdown, choose "WinUSB", click Replace Driver). Note that this replaces the Android-mode driver for that phone, so you cannot also use it for MTP/PTP file transfer with that PC until you reinstall the original driver.
- **Linux only:** add `$USER` to `plugdev` so the udev rule's `GROUP="plugdev"` lets the host script open the device without `sudo`:
  ```bash
  sudo usermod -aG plugdev $USER  # log out and back in for this to take effect
  ```

### Initial Setup

1. **Build and start the containers:**
   ```bash
   # Preprod (default)
   docker compose up -d

   # Mainnet
   CARDANO_NETWORK=mainnet docker compose up -d
   ```

2. **Verify the signer is running:**
   ```bash
   docker compose ps cardano-signer
   ```

   The signer creates its Unix socket at `/run/signer/signer.socket` inside the container, on the `cardano-signer-ipc` named volume — there is **no host-visible socket** in the default setup. The provisioner container in the next section does its own `/health` check before doing anything, so a separate verification pass isn't needed.

   The signer's image is `FROM scratch` and has no shell, so `docker compose exec cardano-signer sh` won't work — there is nothing to exec into. If the signer crash-loops, inspect with `docker compose logs cardano-signer`. For host-visible socket access during development, add a bind mount as described in §3 above.

## Provisioning

Provisioning is a two-step process: a host-side AOA handshake followed by a container-side seed transfer.

### Step 1: AOA handshake on the host

Run the handshake script on the **host** (not in Docker). This switches the phone from MTP to AOA accessory mode and guides you through the on-phone consent flow:

```bash
python3 scripts/aoa_handshake.py
```

The script prints a numbered checklist. On your phone:
1. Tap **Allow** on "Use Cardano Seed Vault with this USB accessory?" (do NOT check "Use by default")
2. Tap **Authenticate & Transfer**
3. Approve the biometric prompt
4. Enter your passphrase (or leave empty) and tap **Continue**
5. Wait for "Transferring seed…" to appear

> **Requires:** Python 3.10+ and `pyusb` on the host (`pip install pyusb`). See [Prerequisites](#prerequisites).

### Step 2: Seed transfer via the provisioner container

Once the phone shows "Transferring seed…", launch the provisioner container:

```bash
# Preprod (default), no extra allowlisted recipients
docker compose --profile provision run --rm provisioner

# Devnet (uses testnet address derivation, same as preprod)
docker compose --profile provision run --rm provisioner --network devnet

# Mainnet
docker compose --profile provision run --rm provisioner --network mainnet

# With one or more additional allowlisted recipient addresses
docker compose --profile provision run --rm provisioner \
    --additional-recipient addr_test1qq... \
    --additional-recipient addr_test1xy...

# Show the underlying provision_key.py options
docker compose --profile provision run --rm provisioner --help
```

`--rm` removes the container instance once it exits. Anything after the service name is forwarded to `provision_key.py`. The container has `depends_on: cardano-signer`, so the signer service is started automatically if it isn't already running.

A successful run looks like:

```
==> Health check (before provisioning)
  /health -> {"provisioned": false, "uptime_seconds": 3}

==> Running provision_key.py
Step 1/3: Fetching seed from phone over USB…
  Bulk pipe open — transferring seed…
  Received 24-word mnemonic
Step 2/3: Provisioning signer at unix:/run/signer/signer.socket…
  Signer provisioned — address: addr_test1...
Step 3/3: Verifying signer…
  Health OK, address confirmed

==> Health check (after provisioning)
  /health -> {"provisioned": true, "uptime_seconds": 12}
==> Provisioning verified successfully.
```

The container exits immediately after the post-check so no orphaned state lingers. If anything goes wrong, the wrapper prints a `FAILED:` line and exits with status 1.

> **Linux: keep the udev rule installed.** The rule's `power/control=on` setting disables Linux USB autosuspend — a host-kernel concern the container can't influence. Without it, the kernel parks idle accessory devices in low-power mode and the bulk transfer fails with `[Errno 110]`.

### Directly from the host (development)

For development against a host-visible socket, you can run `provision_key.py` directly on the host instead of in the container. This requires the host-side prerequisites listed in [Setup → Prerequisites](#prerequisites) and an extra bind mount on the signer service so the host can see `./run/signer.socket`.

1. Run the AOA handshake and complete the on-phone flow (same as step 1 above):
   ```bash
   python3 scripts/aoa_handshake.py
   ```

2. Run the provisioning script directly on the host (instead of the container):
   ```bash
   python scripts/provision_key.py --signer-socket ./run/signer.socket
   ```

   The script finds the phone already in accessory mode, opens the bulk pipe, reads the seed, and provisions the signer over the host-visible unix socket.

If you have **more than one** AOA-capable Android phone connected at once, both scripts refuse to guess and exit. Pass `--device-serial <USB_SERIAL>` to choose explicitly.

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

> **Note:** the script's verification step expects a host-visible socket at `./run/signer.socket`. With the default named-volume setup there is no such file — the actual deprovisioning (the container restart) still happens, but the verification loop will time out. To restore host visibility, add the bind mount described in §3 via `docker-compose.override.yml`. Alternatively, re-run `docker compose --profile provision run --rm provisioner` afterwards: its pre-check will print the signer's `/health` and assert `provisioned: false` before doing anything else.

To re-provision after deprovisioning, run the provisioner container again (or `provision_key.py` directly if you're on the host-script path).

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
| `scripts/aoa_client.py` | AOA handshake + framing library (shared by host and container) |
| `scripts/aoa_handshake.py` | Host-side script: switch phone to AOA accessory mode |
| `scripts/provision_key.py` | Container-side script: bulk transfer + signer provisioning |
| `scripts/deprovision.sh` | Host deprovisioning script |
| `scripts/requirements.txt` | Python deps for the host script (httpx, pyusb) |
| `scripts/99-cardano-seed-vault.rules` | Linux udev rule (USB access without sudo + autosuspend off) |
| `provisioner/Dockerfile` | Minimal Debian slim Python image bundling the provisioning flow |
| `provisioner/provision_entrypoint.py` | One-shot wrapper: pre-health check → `provision_key.py` → post-health check |
| `docker-compose.yml` | Container orchestration: signer service + on-demand provisioner profile |
