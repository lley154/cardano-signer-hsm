#!/usr/bin/env python3
"""Provision the cardano-signer container with a seed from the Android app.

Expects the phone to already be in AOA accessory mode — run
scripts/aoa_handshake.py on the host first to drive the handshake.

Workflow:
  1. Find the phone (already in accessory mode), open the bulk pipe,
     and read the mnemonic + passphrase.
  2. POST /provision to the signer over its host-mounted unix socket.
  3. Verify via /health and /address.
"""

from __future__ import annotations

import argparse
import ctypes
import os
import sys

import httpx
import usb.core

from aoa_client import AoaError, AoaSession

DEFAULT_SIGNER_SOCKET = "./run/signer.socket"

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

def zeroize(s: str) -> None:
    """Best-effort overwrite of a Python str's internal buffer.

    This is layout-dependent (PEP 393) and only works for ASCII-only strings;
    copies from JSON parsing and pyusb's intermediate buffers remain in memory.
    Treat as defence-in-depth, not a security boundary.
    """
    if not s:
        return
    try:
        buf = (ctypes.c_char * len(s)).from_address(id(s) + sys.getsizeof("") - 1)
        ctypes.memset(buf, 0, len(s))
    except Exception:
        pass


# ---------------------------------------------------------------------------
# Signer client (Unix domain socket)
# ---------------------------------------------------------------------------

def make_signer_client(socket_path: str) -> httpx.Client:
    """Build an httpx client that dials the signer over a Unix socket.

    The base_url host is irrelevant — httpx ignores it when `uds=` is set."""
    if not os.path.exists(socket_path):
        sys.exit(
            f"ERROR: signer socket not found at {socket_path}\n"
            f"  Is the signer running? Try: docker compose up -d cardano-signer\n"
            f"  Override the path with --signer-socket /path/to/signer.socket"
        )
    transport = httpx.HTTPTransport(uds=socket_path)
    return httpx.Client(transport=transport, base_url="http://signer", timeout=15)


# ---------------------------------------------------------------------------
# Signer interactions
# ---------------------------------------------------------------------------

def provision_signer(
    client: httpx.Client,
    mnemonic: str,
    passphrase: str,
    network: str,
    additional_recipients: list[str],
) -> tuple[str, list[str]]:
    """POST /provision and return (own_address, allowed_recipients)."""
    resp = client.post(
        "/provision",
        json={
            "mnemonic": mnemonic,
            "passphrase": passphrase,
            "network": network,
            "additional_recipients": additional_recipients,
        },
    )
    if resp.status_code == 409:
        sys.exit("ERROR: signer is already provisioned. Restart the container to re-provision.")
    if resp.status_code == 400:
        sys.exit(f"ERROR: signer rejected the provision request — {resp.text}")
    resp.raise_for_status()
    data = resp.json()
    return data["address"], data.get("allowed_recipients", [])


def verify_signer(client: httpx.Client, expected_address: str) -> None:
    """Check /health and /address to confirm provisioning."""
    health = client.get("/health").json()
    if not health.get("provisioned"):
        sys.exit("ERROR: signer reports not provisioned after /provision succeeded")

    address = client.get("/address").json()["address"]
    if address != expected_address:
        sys.exit(
            f"ERROR: address mismatch!\n"
            f"  /provision returned: {expected_address}\n"
            f"  /address returned:   {address}"
        )


# ---------------------------------------------------------------------------
# Recipient validation (cheap client-side sanity check)
# ---------------------------------------------------------------------------

def looks_like_bech32_address(s: str) -> bool:
    """Cheap pre-check; the signer does the real bech32 validation."""
    return s.startswith(("addr1", "addr_test1"))


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

def main() -> None:
    parser = argparse.ArgumentParser(description="Provision cardano-signer from Android seed vault")
    parser.add_argument(
        "--network", default="preprod", choices=["devnet", "preprod", "mainnet"],
        help="Cardano network (default: preprod). devnet and preprod both derive testnet addresses.",
    )
    parser.add_argument(
        "--signer-socket",
        default=os.environ.get("CARDANO_SIGNER_SOCKET", DEFAULT_SIGNER_SOCKET),
        help=f"Path to the signer's unix socket (default: {DEFAULT_SIGNER_SOCKET}; "
             "or $SIGNER_SOCKET env var)",
    )
    parser.add_argument(
        "--additional-recipient",
        action="append",
        default=[],
        metavar="ADDR",
        help="Bech32 address allowed to receive funds (in addition to the wallet's own "
             "address, which is always allowlisted). May be passed multiple times.",
    )
    parser.add_argument(
        "--device-serial",
        default=None,
        metavar="SERIAL",
        help="USB serial of the Android device. Required only when more than one "
             "AOA-capable Android device is connected.",
    )
    args = parser.parse_args()

    # Validate extra recipient args before we even talk to the phone.
    for r in args.additional_recipient:
        if not looks_like_bech32_address(r):
            sys.exit(f"ERROR: --additional-recipient '{r}' does not look like a bech32 Cardano address")

    mnemonic = passphrase = ""
    client: httpx.Client | None = None
    session: AoaSession | None = None
    try:
        # 1. AOA — fetch seed from phone already in accessory mode
        print("Step 1/3: Fetching seed from phone over USB…")
        try:
            session = AoaSession.attach(device_serial=args.device_serial)
            session.open_endpoints()
            print("  Bulk pipe open — transferring seed…")
            response = session.request_seed()
        except (AoaError, usb.core.USBError) as e:
            dump = session.all_endpoints_dump() if session else "(no session)"
            print(
                f"\nERROR: USB transfer failed — {e}\n"
                f"\n"
                f"  USB descriptor dump:"
            )
            for line in dump.splitlines():
                print(f"    {line}")
            sys.exit(
                f"\n  Troubleshooting:\n"
                f"    - Make sure aoa_handshake.py ran on the host first.\n"
                f"    - If the phone is not in accessory mode, unplug and\n"
                f"      retry from aoa_handshake.py.\n"
                f"    - Check the kernel log for USB errors:\n"
                f"        sudo dmesg -t | grep -iE 'usb|xhci' | tail -30"
            )
        mnemonic = response["mnemonic"]
        passphrase = response.get("passphrase", "")
        word_count = len(mnemonic.split())
        print(f"  Received {word_count}-word mnemonic")

        # 2. Provision signer over the unix socket
        print(f"Step 2/3: Provisioning signer at unix:{args.signer_socket}…")
        client = make_signer_client(args.signer_socket)

        signer_network = SIGNER_NETWORK_MAP[args.network]
        address, allowed = provision_signer(
            client, mnemonic, passphrase, signer_network, args.additional_recipient,
        )
        print(f"  Signer provisioned — address: {address}")
        print(f"  Allowed recipients ({len(allowed)}):")
        for a in allowed:
            print(f"    - {a}")

        # 3. Verify
        print("Step 3/3: Verifying signer…")
        verify_signer(client, address)
        print("  Health OK, address confirmed")

        print(f"\nProvisioning complete. Signer is ready on {args.network}.")

    finally:
        # Always clean up
        zeroize(mnemonic)
        zeroize(passphrase)
        if session is not None:
            session.close()
        if client is not None:
            client.close()


if __name__ == "__main__":
    main()
