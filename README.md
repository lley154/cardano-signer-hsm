# Cardano Signer — Software HSM Architecture

## Problem

The agent container has a large attack surface (Python, Ollama, Telegram, web tools). Storing a Cardano signing key as plaintext in a Docker volume means that a prompt-injection or RCE exploit could exfiltrate the key and drain the wallet.

## Solution

A "software HSM" architecture that isolates key material from the agent:

```
┌──────────────┐    USB/ADB     ┌───────────────────┐
│  Android App │───────────────▶│  Host Machine     │
│  (seed store)│  one-shot GET  │  provision_key.py │
└──────────────┘                └────────┬──────────┘
                                         │ POST /provision
                                         ▼
                          ┌──────────────────────────┐
                          │  cardano-signer (Rust)   │
                          │  - keys in memory only   │
                          │  - rate-limited signing  │
                          │  - FROM scratch image    │
                          │  port 8932               │
                          └──────────┬───────────────┘
                                     │ POST /sign
                                     │ GET  /address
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
- The phone's seed server is **one-shot** — it delivers the seed once, then zeroizes and shuts down.
- The signer container is built `FROM scratch` (no shell, no tools, no filesystem) to minimize attack surface.
- The agent container communicates with the signer over an internal Docker network. The signer port is never exposed to the host.

## Components

### 1. Cardano Signer (`cardano-signer/`)

A Rust binary (axum + tokio) that holds the derived Ed25519 key in memory and exposes an HTTP API.

**Docker image:** Multi-stage build — `rust:1.82-alpine` builder, `scratch` runtime. The final image contains only the static binary.

**Environment variables:**

| Variable | Default | Description |
|---|---|---|
| `MAX_TX_PER_HOUR` | 10 | Rate limit on signing requests |
| `MAX_LOVELACE_PER_TX` | 50,000,000 | Per-transaction value cap (50 ADA) |

**API (port 8932):**

| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/health` | `{"provisioned": bool, "uptime_seconds": u64}` |
| `POST` | `/provision` | Receive mnemonic + passphrase, derive key, return address |
| `GET` | `/address` | Return the provisioned wallet address |
| `POST` | `/sign` | Sign a transaction body (CBOR hex), return signed CBOR hex |

**`POST /provision` request body:**
```json
{
  "mnemonic": "abandon abandon ... art",
  "passphrase": "optional-25th-word",
  "network": "preprod"
}
```
- `network` accepts `"preprod"` or `"mainnet"` (default: `"preprod"`)
- Returns `409 Conflict` if already provisioned
- Returns `400 Bad Request` if the mnemonic is invalid
- Mnemonic and passphrase are zeroized immediately after key derivation

**`POST /sign` request body:**
```json
{"tx_body_cbor": "84a400..."}
```
- Returns `429 Too Many Requests` if rate limit exceeded
- Returns `503 Service Unavailable` if not provisioned

**Security features:**
- All sensitive memory (`ExtendedKey`, mnemonic, passphrase) uses the `zeroize` crate
- `ProvisionedKey` implements `Drop` with zeroization
- The key never leaves the `RwLock` — callers use `with_key()` which passes a reference inside the lock
- Rate limiting via a sliding-window counter

### 2. Android Seed Carrier (`android/cardano-seed-carrier/`)

An Android app (Kotlin) that stores the BIP39 mnemonic in Android Keystore with biometric protection. When provisioning is needed, it starts a one-shot HTTP server.

**Seed server (NanoHTTPD, port 8730 on localhost):**

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/seed` | `Bearer <token>` | Return `{"mnemonic": "...", "passphrase": "..."}` |

**Behaviour:**
- Binds to `127.0.0.1` only (not reachable remotely — requires ADB port forward)
- Generates a 256-bit cryptographically random bearer token (Base64 URL-safe, 43 chars)
- Token comparison uses `MessageDigest.isEqual()` (constant-time)
- **One-shot:** returns the seed exactly once, then zeroizes and shuts down
- **Timeout:** auto-shuts down after 5 minutes if no valid request received
- Returns `401 Unauthorized` for invalid tokens
- Returns `410 Gone` if the seed was already delivered

**Transfer flow:**
1. User authenticates with biometrics on the phone
2. User enters passphrase (25th word)
3. App starts seed server, displays bearer token
4. Host runs `provision_key.py`, enters the token
5. Seed delivered, server shuts down immediately

### 3. Docker Compose

The signer runs as a service on the internal Compose network. The agent connects via the Docker service name:

```yaml
services:
  cardano-signer:
    build: ./cardano-signer
    environment:
      MAX_TX_PER_HOUR: 10
      MAX_LOVELACE_PER_TX: 2000000
    restart: unless-stopped

  local-ai-agent:
    environment:
      CARDANO_SIGNER_URL: http://cardano-signer:8932
    depends_on:
      - cardano-signer
```

The signer port is **not** published to the host — it is only reachable from the agent container and from the host via `docker inspect` (used by the provisioning script).

## Setup

### Prerequisites

- Docker and Docker Compose
- ADB (Android Debug Bridge) installed on the host
- Android phone with the Cardano Seed Carrier app installed
- USB cable connecting the phone to the host
- USB debugging enabled on the phone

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
   CONTAINER_ID=$(docker compose -p docker-compose ps -q cardano-signer)
   IP=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$CONTAINER_ID")
   curl "http://${IP}:8932/health"
   # {"provisioned":false,"uptime_seconds":5}
   ```

## Provisioning

### Step-by-step

1. Connect the phone via USB and ensure ADB can see it:
   ```bash
   adb devices
   ```

2. Open the Cardano Seed Carrier app on the phone. Authenticate with biometrics, enter your passphrase. The app will display a bearer token and start the seed server.

3. Run the provisioning script:
   ```bash
   # Preprod (default)
   python scripts/provision_key.py

   # Devnet (uses testnet address derivation, same as preprod)
   python scripts/provision_key.py --network devnet

   # Mainnet
   python scripts/provision_key.py --network mainnet
   ```

4. When prompted, enter the bearer token shown on the phone.

5. The script will:
   - Set up ADB port forwarding (`localhost:8730` to the phone)
   - Fetch the mnemonic from the phone (one-shot, phone server shuts down after)
   - Resolve the signer container's IP via `docker inspect`
   - POST the seed to the signer's `/provision` endpoint
   - Verify `/health` shows `provisioned: true` and `/address` matches
   - Zeroize the mnemonic in the script's memory
   - Remove the ADB port forward

### Network mapping

The signer only distinguishes between testnet and mainnet address derivation. Both `devnet` and `preprod` produce testnet addresses:

| `--network` flag | Signer receives | Address prefix |
|---|---|---|
| `devnet` | `preprod` | `addr_test1...` |
| `preprod` | `preprod` | `addr_test1...` |
| `mainnet` | `mainnet` | `addr1...` |

The distinction matters for the agent: `devnet` tells it to communicate with a local cardano-node devnet rather than the public preprod network.

### Manual override

If the signer is not running via Docker Compose (e.g. during development), you can point directly at it:
```bash
python scripts/provision_key.py --signer-url http://localhost:8932
```

## Deprovisioning

To wipe the keys from the signer (e.g. when done for the day, or before re-provisioning with a different wallet):

```bash
./scripts/deprovision.sh
```

This restarts the signer container. Since keys are held in memory only, they are destroyed on process exit. The script waits for the signer to come back up and confirms it reports `provisioned: false`.

To re-provision after deprovisioning, run `provision_key.py` again.

## Threat Model

| Threat | Mitigation |
|---|---|
| Agent container compromised (prompt injection, RCE) | Agent never has the private key. Can only call `/sign` and is rate-limited. |
| Signer container compromised | `FROM scratch` image has no shell, no tools, no filesystem. Attack surface is the Rust binary only. |
| Network sniffing between containers | Key material only transits during provisioning (phone → host → signer). After that, only transaction bodies and signatures cross the network. |
| Stolen phone | Mnemonic is encrypted in Android Keystore with biometric gate. Seed server requires bearer token and is one-shot. |
| Host machine compromised | Mnemonic transits host memory briefly during provisioning. Best-effort zeroization. The phone's one-shot delivery and 5-minute timeout limit the exposure window. |
| Runaway agent spending | Rate limit (default 10 tx/hour) and value cap (default 2 ADA in Docker Compose) enforced by the signer regardless of what the agent requests. |

## File Reference

| Path | Description |
|---|---|
| `cardano-signer/src/main.rs` | Signer entry point, env var parsing |
| `cardano-signer/src/lib.rs` | Router definition |
| `cardano-signer/src/handlers.rs` | HTTP endpoint handlers |
| `cardano-signer/src/state.rs` | Thread-safe key storage with zeroize |
| `cardano-signer/src/policy.rs` | Rate limiting and value cap enforcement |
| `cardano-signer/src/derivation.rs` | BIP39/CIP-1852 key derivation |
| `cardano-signer/src/signer.rs` | Ed25519 transaction signing |
| `cardano-signer/Dockerfile` | Multi-stage scratch build |
| `android/cardano-seed-carrier/` | Android seed carrier app |
| `scripts/provision_key.py` | Host provisioning script |
| `scripts/deprovision.sh` | Host deprovisioning script |
| `docker-compose.yml` | Container orchestration |
