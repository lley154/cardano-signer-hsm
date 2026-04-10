#!/usr/bin/env python3
"""Drive the AOA handshake on the host, then hand off to the container.

This script runs OUTSIDE Docker on the bare host, where USB hot-plug
detection works reliably. It switches the phone from MTP to AOA accessory
mode, guides the user through the on-phone consent flow, and then tells
them to launch the provisioner container — which will find the phone
already in the correct mode with a stable device node.

Why not do this inside Docker?  Docker bind-mounts /dev/bus/usb as a
frozen snapshot at container-start time. When the AOA handshake causes
the phone to re-enumerate (new device address), the new device node never
appears inside the container. Running the handshake on the host avoids
this entirely.
"""

from __future__ import annotations

import argparse
import sys

from aoa_client import (
    AoaError,
    _is_in_accessory_mode,
    find_android_device,
    negotiate_accessory,
    wait_for_accessory_mode,
)

import usb.util


PHONE_CHECKLIST = """\
  Now on your phone:
    1. Tap Allow on "Use Cardano Seed Vault with this USB accessory?"
       (do NOT check "Use by default")
    2. Tap "Authenticate & Transfer"
    3. Approve the biometric prompt
    4. Enter your passphrase (or leave empty) and tap Continue
    5. Wait for "Transferring seed..." to appear"""


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Switch the phone to AOA accessory mode (run on host, not in Docker)",
    )
    parser.add_argument(
        "--device-serial",
        default=None,
        metavar="SERIAL",
        help="USB serial of the Android device (only needed with multiple phones)",
    )
    args = parser.parse_args()

    try:
        print("Step 1/2: Finding Android device over USB…")
        dev = find_android_device(args.device_serial)

        if _is_in_accessory_mode(dev):
            print("  Phone is already in accessory mode — skipping handshake.")
        else:
            print("  Sending AOA handshake…")
            negotiate_accessory(dev)
            dev = wait_for_accessory_mode()
            print("  Phone switched to accessory mode.")

        # Release the device handle so the container can claim it.
        usb.util.dispose_resources(dev)

        print()
        print("Step 2/2: Complete the on-phone flow:")
        print(PHONE_CHECKLIST)
        print()
        print("  Then start the provisioner container:")
        print()
        print("    docker compose --profile provision run --rm provisioner")
        print()

    except AoaError as e:
        sys.exit(f"ERROR: {e}")


if __name__ == "__main__":
    main()
