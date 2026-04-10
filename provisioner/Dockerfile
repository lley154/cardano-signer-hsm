# Minimal one-shot provisioning container.
#
# Expects the phone to already be in AOA accessory mode — run
# scripts/aoa_handshake.py on the host first. The container finds the
# phone via the /dev/bus/usb volume mount, reads the seed over the bulk
# pipe, and POSTs /provision to the signer over its host-shared unix
# socket. Wraps the whole flow in a /health check before and after so the
# container's logs alone are enough to confirm provisioning succeeded.
#
# Build context is the repo root so we can COPY both scripts/ and
# provisioner/ without duplicating files.
#
# Why python:3.12-slim (Debian) and not python:3.12-alpine: pyusb's
# backend loader calls `ctypes.util.find_library("usb-1.0")` to locate
# libusb. On glibc Linux that consults the ldconfig cache and works out
# of the box. On musl Alpine there is no ldconfig cache, so find_library
# returns None even when libusb-1.0.so.0 is sitting right there in
# /usr/lib — pyusb then gives up with `NoBackendError: No backend
# available`. The Alpine workarounds (symlink the unversioned SONAME,
# install libusb-dev, monkey-patch find_library via sitecustomize.py)
# are all fragile next to the ~65 MB image-size win, so this image
# stays on Debian slim where pyusb works without hacks.
FROM python:3.12-slim

# libusb-1.0 is loaded by pyusb at runtime via ctypes. The slim image
# does not include it; install just the runtime shared library, not the
# dev headers. --no-install-recommends keeps the layer tight.
RUN apt-get update \
    && apt-get install -y --no-install-recommends libusb-1.0-0 \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

RUN pip install --no-cache-dir 'httpx>=0.27' 'pyusb>=1.2.1'

COPY scripts/aoa_client.py scripts/provision_key.py /app/
COPY provisioner/provision_entrypoint.py /app/

ENTRYPOINT ["python", "/app/provision_entrypoint.py"]
