#!/usr/bin/env python3
"""One-shot provisioning wrapper.

Sequence:
  1. GET /health and assert the signer is up but NOT yet provisioned.
  2. Run provision_key.py (reads the seed from the phone over USB, then
     POSTs /provision to the signer).
  3. GET /health again and assert the signer is now provisioned.

Prerequisites: the phone must already be in AOA accessory mode before this
container starts. Run scripts/aoa_handshake.py on the host first. The
container sees the phone's device node via the /dev/bus/usb volume mount.
"""

from __future__ import annotations

import json
import os
import subprocess
import sys

import httpx

SOCKET = os.environ.get("CARDANO_SIGNER_SOCKET", "/run/signer/signer.socket")


def health_check(label: str, *, expect_provisioned: bool) -> None:
    print(f"==> Health check ({label})", flush=True)
    if not os.path.exists(SOCKET):
        sys.exit(
            f"  FAILED: signer socket not found at {SOCKET}. Is the "
            f"cardano-signer service running and sharing the volume?"
        )
    try:
        transport = httpx.HTTPTransport(uds=SOCKET)
        with httpx.Client(transport=transport, base_url="http://signer", timeout=5) as client:
            resp = client.get("/health")
            resp.raise_for_status()
            data = resp.json()
    except Exception as e:
        sys.exit(f"  FAILED: could not reach signer at {SOCKET} — {e}")

    print(f"  /health -> {json.dumps(data)}", flush=True)

    actual = bool(data.get("provisioned"))
    if actual != expect_provisioned:
        sys.exit(
            f"  FAILED: expected provisioned={expect_provisioned}, "
            f"got provisioned={actual}"
        )


def main() -> None:
    health_check("before provisioning", expect_provisioned=False)

    print("", flush=True)
    print("==> Running provision_key.py", flush=True)
    rc = subprocess.call(
        [sys.executable, "/app/provision_key.py", *sys.argv[1:]],
    )
    if rc != 0:
        sys.exit(f"==> provision_key.py exited with status {rc}")

    print("", flush=True)
    health_check("after provisioning", expect_provisioned=True)
    print("==> Provisioning verified successfully.", flush=True)


if __name__ == "__main__":
    main()
