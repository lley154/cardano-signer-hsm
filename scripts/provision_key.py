#!/usr/bin/env python3
"""Provision the cardano-signer container with a seed from the Android app.

Workflow:
  1. Drive the Android Open Accessory (AOA) handshake over USB to wake the
     phone's seed-vault app, then read the mnemonic + passphrase over
     the bulk endpoint.
  2. POST /provision to the signer over its host-mounted unix socket.
  3. Verify via /health and /address.

No USB debugging / Developer Options required on the phone — the seed
transfer rides on standard USB Open Accessory just like Android Auto.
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
# Phone-side checklist + keypress sync
# ---------------------------------------------------------------------------

PHONE_CHECKLIST = """\
  Now on your phone:
    1. Tap Allow on "Use Cardano Seed Vault with this USB accessory?"
       (do NOT check "Use by default")
    2. Tap "Authenticate & Transfer"
    3. Approve the biometric prompt
    4. Enter your passphrase (or leave empty) and tap Continue
    5. Wait for "Transferring seed…" to appear

  Then return here and press ENTER to fetch the seed."""


def wait_for_user_keypress() -> None:
    """Block until the user presses ENTER, with friendly handling of EOF / ^C.

    The keypress is the synchronization point that lets us collapse the USB-idle
    window between AOA handshake and the first bulk write — by the time the
    user presses ENTER, the phone has already opened the bulk pipe and is
    actively draining, so the host write completes in microseconds instead of
    sitting on a long blocked URB that a flaky cable can drop.
    """
    try:
        input()
    except EOFError:
        # stdin is closed (piped, redirected, etc.). Treat as "go ahead".
        pass
    except KeyboardInterrupt:
        sys.exit("\nAborted by user before fetching the seed.")


def _check_autosuspend(session: "AoaSession") -> None:
    """Warn if Linux USB autosuspend is enabled for this device.

    "auto" means the kernel can park the bulk pipe in low-power mode and
    cause bulk transfers to time out even though the device is still visible
    to lsusb. "on" means autosuspend is disabled (the udev rule in
    scripts/99-cardano-seed-vault.rules sets this for AOA devices).

    Silent on the happy path; only prints when something looks off.
    """
    sysfs = session.device_sysfs_path()
    if sysfs is None:
        return
    try:
        with open(f"{sysfs}/power/control", "r", encoding="ascii") as fh:
            state = fh.read().strip()
    except OSError:
        return
    if state != "on":
        print(
            f"  WARNING: {sysfs}/power/control is '{state}', not 'on'. The "
            f"bulk transfer may\n"
            f"    time out under USB autosuspend. Reinstall the udev rule:\n"
            f"      sudo cp scripts/99-cardano-seed-vault.rules /etc/udev/rules.d/\n"
            f"      sudo udevadm control --reload-rules && sudo udevadm trigger"
        )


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
        default=os.environ.get("SIGNER_SOCKET", DEFAULT_SIGNER_SOCKET),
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
    try:
        # 1. AOA — wake the phone, fetch seed
        print("Step 1/3: Connecting to phone over USB Open Accessory…")
        try:
            with AoaSession(device_serial=args.device_serial) as session:
                # __enter__ has done ONLY the AOA handshake — the host
                # holds no USB resources right now. We sit on a keypress
                # prompt while the user works through the on-phone flow.
                # No claimed interface = no idle device = Linux USB
                # autosuspend has nothing to suspend.
                print("  Handshake complete — phone is in accessory mode.")
                print(PHONE_CHECKLIST)
                wait_for_user_keypress()

                # Now claim the interface fresh and immediately do the
                # bulk transfers. The window between claim and write is
                # microseconds, so the kernel never autosuspends.
                print("  Fetching seed…")
                try:
                    session.open_endpoints()
                    _check_autosuspend(session)
                    response = session.request_seed()
                except (AoaError, usb.core.USBError) as e:
                    print()
                    print(
                        f"ERROR: USB transfer failed — {e}\n"
                        f"\n"
                        f"  USB descriptor dump:"
                    )
                    for line in session.all_endpoints_dump().splitlines():
                        print(f"    {line}")
                    sys.exit(
                        f"\n  Troubleshooting:\n"
                        f"    - If [Errno 110] (timed out): try a different "
                        f"known-good USB-C cable\n"
                        f"      plugged directly into the laptop (not "
                        f"through a hub).\n"
                        f"    - Check the kernel log for USB errors:\n"
                        f"        sudo dmesg -t | grep -iE 'usb|xhci' | tail -30\n"
                        f"    - For phone-side visibility, enable USB "
                        f"debugging temporarily and run\n"
                        f"      `adb logcat -s SeedVault` in another terminal "
                        f"alongside this script.\n"
                        f"      The script tolerates adbd holding interface 1."
                    )
                mnemonic = response["mnemonic"]
                passphrase = response.get("passphrase", "")
                word_count = len(mnemonic.split())
                print(f"  Received {word_count}-word mnemonic")
        except AoaError as e:
            sys.exit(f"ERROR: USB transfer failed — {e}")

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
        if client is not None:
            client.close()


if __name__ == "__main__":
    main()
