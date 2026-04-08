#!/usr/bin/env python3
"""Provision the cardano-signer container with a seed from the Android app.

Workflow:
  1. ADB-forward the phone's seed server (127.0.0.1:8730) to the host
  2. Fetch the mnemonic + passphrase via the one-shot Bearer-token endpoint
  3. Resolve the signer container's IP on the Compose network
  4. POST /provision to the signer
  5. Verify via /health and /address
  6. Tear down the ADB forward
"""

from __future__ import annotations

import argparse
import ctypes
import json
import subprocess
import sys
from getpass import getpass

import httpx

PHONE_SEED_PORT = 8730
SIGNER_PORT = 8932
COMPOSE_PROJECT = "docker-compose"
SIGNER_SERVICE = "cardano-signer"

# devnet uses the same testnet address derivation as preprod — the signer
# only distinguishes "preprod" (testnet) vs "mainnet".
SIGNER_NETWORK_MAP = {
    "devnet": "preprod",
    "preprod": "preprod",
    "mainnet": "mainnet",
}


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

def _run(cmd: list[str], *, check: bool = True) -> subprocess.CompletedProcess[str]:
    return subprocess.run(cmd, capture_output=True, text=True, check=check)


def zeroize(s: str) -> None:
    """Best-effort overwrite of a Python str's internal buffer."""
    if not s:
        return
    try:
        buf = (ctypes.c_char * len(s)).from_address(id(s) + sys.getsizeof("") - 1)
        ctypes.memset(buf, 0, len(s))
    except Exception:
        pass


# ---------------------------------------------------------------------------
# ADB helpers
# ---------------------------------------------------------------------------

def adb_check_device() -> None:
    r = _run(["adb", "devices"])
    lines = [l for l in r.stdout.strip().splitlines()[1:] if l.strip()]
    if not lines:
        sys.exit("ERROR: no ADB device connected. Plug in the phone and enable USB debugging.")
    if len(lines) > 1:
        print(f"WARNING: multiple ADB devices detected — using the first one", file=sys.stderr)


def adb_forward() -> None:
    _run(["adb", "forward", f"tcp:{PHONE_SEED_PORT}", f"tcp:{PHONE_SEED_PORT}"])
    print(f"  ADB forward localhost:{PHONE_SEED_PORT} → phone:{PHONE_SEED_PORT}")


def adb_unforward() -> None:
    _run(["adb", "forward", "--remove", f"tcp:{PHONE_SEED_PORT}"], check=False)
    print("  ADB forward removed")


# ---------------------------------------------------------------------------
# Docker helpers
# ---------------------------------------------------------------------------

def signer_container_ip() -> str:
    """Resolve the signer container's IP on its Compose network."""
    # Find the container ID for the signer service
    r = _run(["docker", "compose", "-p", COMPOSE_PROJECT, "ps", "-q", SIGNER_SERVICE])
    container_id = r.stdout.strip()
    if not container_id:
        sys.exit(f"ERROR: signer container not running. Start it with: docker compose up -d {SIGNER_SERVICE}")

    # Inspect for the IP on the first network
    r = _run([
        "docker", "inspect",
        "-f", "{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}",
        container_id,
    ])
    ip = r.stdout.strip()
    if not ip:
        sys.exit("ERROR: could not determine signer container IP")
    return ip


# ---------------------------------------------------------------------------
# Core provisioning
# ---------------------------------------------------------------------------

def fetch_seed(token: str) -> tuple[str, str]:
    """GET the seed from the phone's one-shot server."""
    url = f"http://127.0.0.1:{PHONE_SEED_PORT}/seed"
    try:
        resp = httpx.get(url, headers={"Authorization": f"Bearer {token}"}, timeout=10)
    except httpx.ConnectError:
        sys.exit(
            "ERROR: cannot reach phone seed server. "
            "Make sure the app is in SERVING state and ADB forward is active."
        )
    if resp.status_code == 401:
        sys.exit("ERROR: invalid bearer token")
    if resp.status_code == 410:
        sys.exit("ERROR: seed already delivered (410 Gone). Restart the transfer on the phone.")
    resp.raise_for_status()
    data = resp.json()
    return data["mnemonic"], data["passphrase"]


def provision_signer(signer_url: str, mnemonic: str, passphrase: str, network: str) -> str:
    """POST /provision to the signer and return the derived address."""
    resp = httpx.post(
        f"{signer_url}/provision",
        json={"mnemonic": mnemonic, "passphrase": passphrase, "network": network},
        timeout=15,
    )
    if resp.status_code == 409:
        sys.exit("ERROR: signer is already provisioned. Restart the container to re-provision.")
    if resp.status_code == 400:
        sys.exit(f"ERROR: signer rejected the mnemonic — {resp.text}")
    resp.raise_for_status()
    return resp.json()["address"]


def verify_signer(signer_url: str, expected_address: str) -> None:
    """Check /health and /address to confirm provisioning."""
    health = httpx.get(f"{signer_url}/health", timeout=5).json()
    if not health.get("provisioned"):
        sys.exit("ERROR: signer reports not provisioned after /provision succeeded")

    address = httpx.get(f"{signer_url}/address", timeout=5).json()["address"]
    if address != expected_address:
        sys.exit(
            f"ERROR: address mismatch!\n"
            f"  /provision returned: {expected_address}\n"
            f"  /address returned:   {address}"
        )


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

def main() -> None:
    parser = argparse.ArgumentParser(description="Provision cardano-signer from Android seed carrier")
    parser.add_argument(
        "--network", default="preprod", choices=["devnet", "preprod", "mainnet"],
        help="Cardano network (default: preprod). devnet and preprod both derive testnet addresses.",
    )
    parser.add_argument(
        "--signer-url",
        help="Override signer URL (default: auto-detect container IP)",
    )
    args = parser.parse_args()

    mnemonic = passphrase = ""
    try:
        # 1. ADB
        print("Step 1/5: Checking ADB device…")
        adb_check_device()

        print("Step 2/5: Setting up ADB port forward…")
        adb_forward()

        # 2. Token from user (shown on phone screen)
        token = getpass("Enter the bearer token shown on the phone: ")

        # 3. Fetch seed
        print("Step 3/5: Fetching seed from phone…")
        mnemonic, passphrase = fetch_seed(token)
        word_count = len(mnemonic.split())
        print(f"  Received {word_count}-word mnemonic")

        # 4. Provision signer
        if args.signer_url:
            signer_url = args.signer_url.rstrip("/")
        else:
            ip = signer_container_ip()
            signer_url = f"http://{ip}:{SIGNER_PORT}"
        print(f"Step 4/5: Provisioning signer at {signer_url}…")

        signer_network = SIGNER_NETWORK_MAP[args.network]
        address = provision_signer(signer_url, mnemonic, passphrase, signer_network)
        print(f"  Signer provisioned — address: {address}")

        # 5. Verify
        print("Step 5/5: Verifying signer…")
        verify_signer(signer_url, address)
        print("  Health OK, address confirmed")

        print(f"\nProvisioning complete. Signer is ready on {args.network}.")

    finally:
        # Always clean up
        zeroize(mnemonic)
        zeroize(passphrase)
        adb_unforward()


if __name__ == "__main__":
    main()
