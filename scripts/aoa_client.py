"""Android Open Accessory (AOA) client for the Cardano Seed Vault app.

Implements the small subset of AOA v1 we need to drive the seed transfer:

  1. Find an Android phone over USB (any device that responds to GET_PROTOCOL).
  2. Send the manufacturer / model / version strings via SET_STRING.
  3. Send START — phone re-enumerates with vendor 0x18D1 + accessory PID.
  4. Find the bulk IN/OUT endpoints on the new device.
  5. Read/write 4-byte-length-prefixed UTF-8 JSON frames over the bulk pipe.

The phone-side counterpart lives in
`android/cardano-seed-vault/app/src/main/java/com/seedvault/crypto/accessory/`.

References:
- https://source.android.com/docs/core/interaction/accessories/aoa
- https://developer.android.com/develop/connectivity/usb/accessory
"""

from __future__ import annotations

import json
import struct
import time
from typing import Optional

import usb.core
import usb.util

# AOA Google vendor ID and the two product IDs assigned to "device is in
# accessory mode". 0x2D00 = bare accessory, 0x2D01 = accessory + ADB.
ACCESSORY_VID = 0x18D1
ACCESSORY_PIDS = (0x2D00, 0x2D01)

# AOA control-transfer request codes (vendor-specific, host→device)
GET_PROTOCOL = 51
SET_STRING = 52
START = 53

# AOA SET_STRING indices
STRING_MANUFACTURER = 0
STRING_MODEL = 1
STRING_DESCRIPTION = 2
STRING_VERSION = 3
STRING_URI = 4
STRING_SERIAL = 5

# These three values must match res/xml/accessory_filter.xml in the Android app.
# A mismatch and the OS won't route the connection to our app.
ACCESSORY_STRINGS: dict[int, str] = {
    STRING_MANUFACTURER: "CardanoHsm",
    STRING_MODEL: "SeedVault",
    STRING_DESCRIPTION: "Cardano Seed Vault — secure mnemonic transfer",
    STRING_VERSION: "1.0",
    STRING_URI: "https://github.com/cardano-signer-hsm",
    STRING_SERIAL: "0000",
}

# Maximum frame body we will accept on the wire. Same value as the Android side.
MAX_FRAME_BYTES = 65_536

# Bulk-transfer timeouts (milliseconds).
#
# WRITE_TIMEOUT_MS is short because bulk OUT transfers always return in
# milliseconds in normal operation: the host script blocks on a keyboard
# prompt while the user works through the on-phone flow, and only fires
# the bulk write *after* the user has confirmed the phone is ready and
# the Android side is actively draining the pipe. There is no path that
# expects the bulk write itself to wait on a human.
#
# READ_TIMEOUT_MS is generous on principle but in practice also returns
# in milliseconds, since the phone writes the seed frame as soon as it
# receives get_seed.
WRITE_TIMEOUT_MS = 5_000
READ_TIMEOUT_MS = 60_000


class AoaError(Exception):
    """Raised by aoa_client on USB / protocol failures."""


# ---------------------------------------------------------------------------
# Device discovery and AOA handshake
# ---------------------------------------------------------------------------

def _is_in_accessory_mode(dev: usb.core.Device) -> bool:
    return dev.idVendor == ACCESSORY_VID and dev.idProduct in ACCESSORY_PIDS


def find_android_device(serial: Optional[str] = None) -> usb.core.Device:
    """Find an Android phone over USB.

    Strategy:
      1. If `serial` is given, return any device whose iSerialNumber matches.
      2. If exactly one device is in accessory mode already, return it.
      3. If exactly one device responds to GET_PROTOCOL (vendor 51 control
         transfer), return it. AOA-capable devices return a 16-bit version.
      4. Otherwise raise — refusing to guess between multiple Android phones.
    """
    devices = list(usb.core.find(find_all=True))
    if not devices:
        raise AoaError(
            "No USB devices found. Plug in your phone and ensure it's "
            "powered on."
        )

    if serial is not None:
        for d in devices:
            if _safe_serial(d) == serial:
                return d
        raise AoaError(
            f"No USB device with serial '{serial}' is connected. "
            f"Visible serials: {[_safe_serial(d) for d in devices]}"
        )

    # Already in accessory mode? (e.g. a previous run left it that way.)
    accessory_mode = [d for d in devices if _is_in_accessory_mode(d)]
    if len(accessory_mode) == 1:
        return accessory_mode[0]
    if len(accessory_mode) > 1:
        raise AoaError(
            f"{len(accessory_mode)} devices already in accessory mode. "
            "Disconnect all but one, or pass --device-serial."
        )

    # Probe each device for AOA support via GET_PROTOCOL.
    aoa_capable: list[usb.core.Device] = []
    for d in devices:
        if _supports_aoa(d):
            aoa_capable.append(d)

    if not aoa_capable:
        raise AoaError(
            "No AOA-capable Android device found over USB. "
            "Make sure the phone is unlocked and not in 'charging only' mode."
        )
    if len(aoa_capable) > 1:
        serials = [_safe_serial(d) for d in aoa_capable]
        raise AoaError(
            f"{len(aoa_capable)} AOA-capable devices are connected: {serials}. "
            "Refusing to guess. Pass --device-serial <SERIAL> to choose one."
        )
    return aoa_capable[0]


def _safe_serial(dev: usb.core.Device) -> str:
    try:
        return usb.util.get_string(dev, dev.iSerialNumber) or "?"
    except Exception:
        return "?"


def _supports_aoa(dev: usb.core.Device) -> bool:
    """Return True if the device responds to AOA GET_PROTOCOL."""
    try:
        # bmRequestType: device-to-host | vendor | device = 0xC0
        result = dev.ctrl_transfer(
            bmRequestType=0xC0,
            bRequest=GET_PROTOCOL,
            wValue=0,
            wIndex=0,
            data_or_wLength=2,
            timeout=2_000,
        )
        if len(result) < 2:
            return False
        version = result[0] | (result[1] << 8)
        return version >= 1
    except Exception:
        return False


def negotiate_accessory(dev: usb.core.Device) -> int:
    """Send GET_PROTOCOL, SET_STRING ×6, and START.

    Returns the negotiated AOA protocol version. After this returns the
    phone will detach and re-enumerate as an accessory; callers must wait
    for the new device to appear (use [wait_for_accessory_mode]).
    """
    # 1. GET_PROTOCOL
    result = dev.ctrl_transfer(
        bmRequestType=0xC0,
        bRequest=GET_PROTOCOL,
        wValue=0,
        wIndex=0,
        data_or_wLength=2,
        timeout=2_000,
    )
    version = result[0] | (result[1] << 8)
    if version < 1:
        raise AoaError(f"device reported unsupported AOA version {version}")

    # 2. SET_STRING for each accessory string
    for index, value in ACCESSORY_STRINGS.items():
        body = value.encode("utf-8") + b"\x00"
        dev.ctrl_transfer(
            bmRequestType=0x40,  # host-to-device | vendor | device
            bRequest=SET_STRING,
            wValue=0,
            wIndex=index,
            data_or_wLength=body,
            timeout=2_000,
        )

    # 3. START — the phone now re-enumerates
    dev.ctrl_transfer(
        bmRequestType=0x40,
        bRequest=START,
        wValue=0,
        wIndex=0,
        data_or_wLength=b"",
        timeout=2_000,
    )

    # Release the original device handle so the kernel can renumerate it.
    usb.util.dispose_resources(dev)

    return version


def wait_for_accessory_mode(timeout_seconds: float = 30.0) -> usb.core.Device:
    """Poll until a device with the AOA accessory PID appears."""
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        for d in usb.core.find(find_all=True) or []:
            if _is_in_accessory_mode(d):
                return d
        time.sleep(0.2)
    raise AoaError(
        f"Phone did not switch to accessory mode within {timeout_seconds:.0f}s. "
        "Did you tap Allow on the prompt? Try unplugging and plugging back in."
    )


def open_accessory_endpoints(
    dev: usb.core.Device,
) -> tuple[usb.core.Endpoint, usb.core.Endpoint]:
    """Find the bulk IN and bulk OUT endpoints of the accessory interface.

    Strict about transfer type: only ENDPOINT_TYPE_BULK is accepted. If the
    device exposes additional non-bulk endpoints on the same interface
    (isochronous audio in AOA v2, or interrupt endpoints from a composite
    gadget), they are skipped — picking the wrong transfer type silently
    sends the data nowhere.
    """
    # The accessory interface is the first interface of the first config.
    cfg = dev.get_active_configuration()
    intf = cfg[(0, 0)]
    ep_in: Optional[usb.core.Endpoint] = None
    ep_out: Optional[usb.core.Endpoint] = None
    for ep in intf:
        if usb.util.endpoint_type(ep.bmAttributes) != usb.util.ENDPOINT_TYPE_BULK:
            continue
        direction = usb.util.endpoint_direction(ep.bEndpointAddress)
        if direction == usb.util.ENDPOINT_IN and ep_in is None:
            ep_in = ep
        elif direction == usb.util.ENDPOINT_OUT and ep_out is None:
            ep_out = ep
    if ep_in is None or ep_out is None:
        raise AoaError(
            "Accessory interface is missing bulk IN/OUT endpoints. "
            f"Found: {describe_all_endpoints(dev)}"
        )
    return ep_in, ep_out


def describe_all_endpoints(dev: usb.core.Device) -> str:
    """Return a human-readable dump of every interface + endpoint on the
    device's active configuration. Used in error messages and as a top-level
    diagnostic so that endpoint-discovery failures don't have to be guessed.
    """
    try:
        cfg = dev.get_active_configuration()
    except usb.core.USBError as e:
        return f"<could not read configuration: {e}>"

    type_names = {
        usb.util.ENDPOINT_TYPE_CTRL: "ctrl",
        usb.util.ENDPOINT_TYPE_ISO: "iso",
        usb.util.ENDPOINT_TYPE_BULK: "bulk",
        usb.util.ENDPOINT_TYPE_INTR: "intr",
    }

    lines: list[str] = []
    lines.append(
        f"config {cfg.bConfigurationValue} "
        f"({cfg.bNumInterfaces} interface(s))"
    )
    for intf in cfg:
        intf_label = (
            f"  iface {intf.bInterfaceNumber}.{intf.bAlternateSetting} "
            f"class=0x{intf.bInterfaceClass:02x} "
            f"subclass=0x{intf.bInterfaceSubClass:02x} "
            f"({intf.bNumEndpoints} ep)"
        )
        lines.append(intf_label)
        for ep in intf:
            direction = (
                "IN"
                if usb.util.endpoint_direction(ep.bEndpointAddress)
                == usb.util.ENDPOINT_IN
                else "OUT"
            )
            ep_type = type_names.get(
                usb.util.endpoint_type(ep.bmAttributes), "?"
            )
            lines.append(
                f"    ep 0x{ep.bEndpointAddress:02x} {direction} "
                f"{ep_type} max={ep.wMaxPacketSize}B"
            )
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# Frame I/O (mirror of Android Framing.kt)
# ---------------------------------------------------------------------------

def write_frame(
    ep_out: usb.core.Endpoint,
    body: bytes,
    timeout_ms: int = WRITE_TIMEOUT_MS,
) -> None:
    """Write a length-prefixed JSON frame to the bulk OUT endpoint.

    `timeout_ms` defaults to the short steady-state value. Callers that issue
    a write which has to block on user interaction (e.g. the very first hello
    frame, which waits for biometric + passphrase) should pass a longer value.
    """
    if len(body) > MAX_FRAME_BYTES:
        raise AoaError(f"frame body {len(body)} bytes exceeds max {MAX_FRAME_BYTES}")
    header = struct.pack(">I", len(body))
    ep_out.write(header + body, timeout=timeout_ms)


def read_frame(
    ep_in: usb.core.Endpoint,
    max_len: int = MAX_FRAME_BYTES,
    timeout_ms: int = READ_TIMEOUT_MS,
) -> bytes:
    """Read one length-prefixed JSON frame from the bulk IN endpoint."""
    header = _read_exactly(ep_in, 4, timeout_ms)
    (length,) = struct.unpack(">I", header)
    if length > max_len:
        raise AoaError(f"peer sent oversized frame: {length} bytes")
    if length == 0:
        return b""
    return _read_exactly(ep_in, length, timeout_ms)


def _read_exactly(ep_in: usb.core.Endpoint, n: int, timeout_ms: int) -> bytes:
    """Read exactly n bytes from a USB bulk endpoint."""
    buf = bytearray()
    while len(buf) < n:
        chunk = bytes(ep_in.read(n - len(buf), timeout=timeout_ms))
        if not chunk:
            raise AoaError("connection closed mid-frame")
        buf += chunk
    return bytes(buf)


# ---------------------------------------------------------------------------
# High-level session
# ---------------------------------------------------------------------------

class AoaSession:
    """Manages the AOA handshake and/or bulk pipe to the phone.

    There are two ways to create a session:

    1. **Context manager** (`with AoaSession() as s`): drives the full AOA
       handshake (GET_PROTOCOL → SET_STRING → START → wait for re-enum),
       then drops the device handle. Caller later calls [open_endpoints]
       and [request_seed]. Used by `aoa_handshake.py` on the host.

    2. **AoaSession.attach()**: skips the handshake entirely — assumes the
       phone is already in accessory mode. Caller calls [open_endpoints]
       and [request_seed] immediately. Used by the provisioner container,
       which starts after the host script has already switched the phone.

    [open_endpoints] re-discovers the device, claims interface 0, and finds
    the bulk IN/OUT endpoints. Call it just before [request_seed].
    """

    def __init__(self, device_serial: Optional[str] = None) -> None:
        self.device_serial = device_serial
        self._dev: Optional[usb.core.Device] = None
        self._ep_in: Optional[usb.core.Endpoint] = None
        self._ep_out: Optional[usb.core.Endpoint] = None
        self._handshake_done: bool = False
        # Tracks every interface number we've successfully claimed so
        # __exit__ can release them all. We claim interface 0 (the AOA
        # accessory) and defensively claim any siblings (ADB, MTP, …) to
        # prevent host-side daemons from interfering with our bulk pipe.
        self._claimed_interfaces: list[int] = []
        # The bus.address pair recorded immediately after the AOA handshake
        # re-enumerated the device. We compare this to whatever
        # find_android_device() returns in open_endpoints() to detect a
        # silent second re-enumeration (e.g. caused by the phone-side
        # openAccessory() triggering a USB reset).
        self._post_handshake_addr: Optional[tuple[int, int]] = None

    @classmethod
    def attach(cls, device_serial: Optional[str] = None) -> "AoaSession":
        """Create a session for a phone that is already in accessory mode.

        Use this instead of the context manager when the AOA handshake was
        performed out-of-band (e.g. by aoa_handshake.py on the host) and the
        phone has already re-enumerated with the accessory PID. Skips the
        handshake and goes straight to [open_endpoints] / [request_seed].

        The caller is responsible for calling close() when done.
        """
        session = cls(device_serial)
        session._handshake_done = True
        return session

    def close(self) -> None:
        """Release USB resources. Equivalent to __exit__."""
        self.__exit__()

    def __enter__(self) -> "AoaSession":
        dev = find_android_device(self.device_serial)
        if not _is_in_accessory_mode(dev):
            negotiate_accessory(dev)
            dev = wait_for_accessory_mode()
        # Snapshot the device's libusb (bus, address) pair so we can detect
        # a silent re-enumeration during the user wait. AOA mode normally
        # re-enumerates exactly once (during the handshake), but the
        # phone-side openAccessory() call can in some cases trigger a USB
        # reset that bumps the address again — without that detection
        # we'd be writing to a phantom device.
        try:
            self._post_handshake_addr = (int(dev.bus), int(dev.address))
        except Exception:
            self._post_handshake_addr = None
        # Drop the libusb handle immediately. We'll re-find the device in
        # open_endpoints() once the user has worked through the on-phone
        # flow. This is the whole point of the two-phase design — we hold
        # NO host-side USB resources during the long human-driven wait.
        usb.util.dispose_resources(dev)
        self._handshake_done = True
        return self

    def open_endpoints(self) -> None:
        """Phase 2: re-discover the device, claim interface 0, find bulk
        endpoints. Call this AFTER the user has worked through the on-phone
        flow, just before [request_seed]. Idempotent.

        Notably absent: `dev.set_configuration()`. On AOA devices, sending
        SET_CONFIGURATION is *destructive* — the phone's UDC driver tears
        down and recreates `f_accessory`'s bulk endpoints, which invalidates
        the userspace ParcelFileDescriptor that Android's `openAccessory()`
        already handed to the running I/O thread on the phone. The phone-side
        thread then sits forever on a `read()` against stale endpoints, and
        our bulk write times out with no consumer to drain it. The Linux
        kernel sets the device's default configuration on enumeration, so
        SET_CONFIGURATION isn't needed for claim_interface to work.
        """
        if not self._handshake_done:
            raise AoaError(
                "open_endpoints() called before AOA handshake completed"
            )
        if self._dev is not None:
            return  # already opened
        dev = find_android_device(self.device_serial)
        if not _is_in_accessory_mode(dev):
            raise AoaError(
                "Phone is no longer in accessory mode. Did the cable drop, "
                "or did you cancel on the phone?"
            )
        # Compare the current bus.address to the snapshot we took right
        # after the handshake. If they differ, the device re-enumerated
        # silently during the user wait — typically caused by the phone-side
        # openAccessory() triggering a USB reset, or by a flaky cable
        # causing a brief disconnect and re-attach. Log it loudly so we
        # don't silently hand back stale endpoint info.
        try:
            current_addr = (int(dev.bus), int(dev.address))
        except Exception:
            current_addr = None
        if (
            current_addr is not None
            and self._post_handshake_addr is not None
            and current_addr != self._post_handshake_addr
        ):
            print(
                f"  WARNING: USB device re-enumerated during the wait — "
                f"was bus={self._post_handshake_addr[0]} "
                f"addr={self._post_handshake_addr[1]}, "
                f"now bus={current_addr[0]} addr={current_addr[1]}.\n"
                f"    The phone-side openAccessory() FD may be stale; "
                f"the bulk transfer below may fail."
            )
        # On Linux the kernel may have grabbed interface 0; detach it so we
        # can claim it. No-op on macOS / Windows.
        try:
            if dev.is_kernel_driver_active(0):
                dev.detach_kernel_driver(0)
        except (NotImplementedError, usb.core.USBError):
            pass

        usb.util.claim_interface(dev, 0)
        self._claimed_interfaces.append(0)
        self._dev = dev
        self._ep_in, self._ep_out = open_accessory_endpoints(dev)

        # Best-effort claim of any sibling interfaces.
        #
        # When USB debugging is enabled on the phone, the gadget composes
        # f_accessory + f_adb and the device shows up as PID 0x2D01 with two
        # interfaces: interface 0 = accessory, interface 1 = ADB
        # (subclass 0x42). `adbd` on the host normally already holds
        # interface 1, so claim_interface() returns LIBUSB_ERROR_BUSY.
        #
        # That is OK and we proceed anyway: USB bulk endpoints on different
        # interfaces are scheduled independently by xhci, so adbd's traffic
        # on its own pipes does not contend with our bulk transfers on
        # interface 0. Refusing to run when adbd is present made the script
        # unusable while logcat was being captured for diagnosis, which is
        # the worst possible failure mode. We log the outcome so any later
        # bulk failure can be correlated with whether the sibling was held.
        cfg = dev.get_active_configuration()
        for intf in cfg:
            intf_num = intf.bInterfaceNumber
            if intf_num == 0:
                continue
            label = (
                "ADB" if intf.bInterfaceSubClass == 0x42
                else f"interface {intf_num}"
            )
            try:
                if dev.is_kernel_driver_active(intf_num):
                    dev.detach_kernel_driver(intf_num)
            except (NotImplementedError, usb.core.USBError):
                pass
            try:
                usb.util.claim_interface(dev, intf_num)
                self._claimed_interfaces.append(intf_num)
            except usb.core.USBError:
                # adbd or similar already holds it. Harmless — bulk endpoints
                # on different interfaces are scheduled independently by xhci.
                # Silent on the happy path; if the bulk transfer below fails,
                # the descriptor dump in provision_key.py's error handler will
                # show this interface and the user can correlate.
                pass

        # NOTE: do NOT call clear_halt() on these endpoints here.
        #
        # On a freshly-enumerated AOA device there is no halt to clear, and
        # CLEAR_FEATURE(ENDPOINT_HALT) on a non-halted bulk endpoint is not a
        # safe no-op the way it might seem: the host's libusb side resets its
        # data-toggle to DATA0 unconditionally, but the phone's `f_accessory`
        # gadget does not always reset its userspace-facing FD's stream state
        # in lock-step. The result is that the very first bulk OUT we send is
        # ACKed at the USB link layer (so the host call returns successfully)
        # but is silently discarded inside the gadget driver, and the phone's
        # `AccessoryServer` I/O thread sits forever on `input.read()`. The
        # symptom is exactly: "host write succeeds, host read on the same
        # transaction times out 60s later" — see the original investigation
        # for the trace.
        #
        # If a previous run aborted mid-transfer and left a real halt on an
        # endpoint, the right recovery is to fully re-enumerate the device
        # (unplug + replug, or have the phone's app exit the SERVING screen
        # which closes the FD and tears down `f_accessory`'s buffers), not to
        # paper over it with clear_halt() on a fresh handle.

    def endpoint_summary(self) -> str:
        """Human-readable description of the claimed bulk endpoints, for
        diagnostic logging. Safe to call only after [open_endpoints]."""
        if self._ep_in is None or self._ep_out is None:
            return "(endpoints not yet open)"
        return (
            f"IN=0x{self._ep_in.bEndpointAddress:02x} "
            f"(max {self._ep_in.wMaxPacketSize}B)  "
            f"OUT=0x{self._ep_out.bEndpointAddress:02x} "
            f"(max {self._ep_out.wMaxPacketSize}B)"
        )

    def all_endpoints_dump(self) -> str:
        """Full dump of every interface + endpoint on the device's active
        configuration. Useful when bulk transfers fail and we need to see
        whether there are extra interfaces or non-bulk endpoints in the way."""
        if self._dev is None:
            return "(device handle not open)"
        return describe_all_endpoints(self._dev)

    def probe_aoa_protocol(self) -> Optional[int]:
        """Issue an AOA GET_PROTOCOL control transfer to confirm the device
        is responsive to USB control requests at all. Returns the negotiated
        protocol version on success, or None if the probe fails (which would
        mean the device handle is dead, distinct from the bulk pipe being
        broken)."""
        if self._dev is None:
            return None
        try:
            result = self._dev.ctrl_transfer(
                bmRequestType=0xC0,
                bRequest=GET_PROTOCOL,
                wValue=0,
                wIndex=0,
                data_or_wLength=2,
                timeout=2_000,
            )
            if len(result) < 2:
                return None
            return result[0] | (result[1] << 8)
        except Exception:
            return None

    def device_sysfs_path(self) -> Optional[str]:
        """Return the /sys/bus/usb/devices/<bus>-<port> path for the claimed
        device, or None if the path cannot be derived. Used to read power
        management state for diagnostic purposes."""
        if self._dev is None:
            return None
        try:
            bus = self._dev.bus
            port_numbers = self._dev.port_numbers
            if not port_numbers:
                return None
            port_path = ".".join(str(p) for p in port_numbers)
            return f"/sys/bus/usb/devices/{bus}-{port_path}"
        except (AttributeError, NotImplementedError):
            return None

    def __exit__(self, *_: object) -> None:
        if self._dev is not None:
            # Release every interface we claimed (interface 0 + any siblings
            # like the ADB interface we claimed defensively).
            for intf_num in self._claimed_interfaces:
                try:
                    usb.util.release_interface(self._dev, intf_num)
                except Exception:
                    pass
            usb.util.dispose_resources(self._dev)
            self._dev = None
        self._claimed_interfaces.clear()
        self._ep_in = None
        self._ep_out = None
        self._handshake_done = False

    def request_seed(self) -> dict:
        """Run the hello + get_seed exchange and return the parsed seed dict.

        Caller contract: by the time this is called, the user has already
        worked through the on-phone flow (Allow → Authenticate & Transfer →
        biometric → passphrase → Continue) and the phone is sitting in the
        SERVING state with the bulk pipe drained. Both writes complete
        within milliseconds; if either times out, the cable likely glitched
        between the AOA handshake and now.
        """
        if self._ep_in is None or self._ep_out is None:
            raise AoaError("AoaSession is not open")

        # Final sanity check: log the device address right before the bulk
        # write. If this differs from the post-handshake snapshot, something
        # silently re-enumerated the device after open_endpoints() — and
        # we're about to write to a phantom.
        if self._dev is not None:
            try:
                pre_write_addr = (int(self._dev.bus), int(self._dev.address))
                if (
                    self._post_handshake_addr is not None
                    and pre_write_addr != self._post_handshake_addr
                ):
                    print(
                        f"  WARNING: device re-enumerated between "
                        f"open_endpoints() and bulk write — "
                        f"was {self._post_handshake_addr}, "
                        f"now {pre_write_addr}"
                    )
            except Exception:
                pass

        # If you need to debug a hang in this exchange, add per-step
        # `print("    → ...", flush=True)` lines around each write_frame /
        # read_frame call. They are intentionally absent in steady state
        # to keep the success path quiet, but they save hours when
        # something goes wrong on the bulk pipe.

        # Handshake frame — lets the phone log who's connecting.
        write_frame(
            self._ep_out,
            json.dumps({"type": "hello", "client": "provision_key.py", "version": "1.0"}).encode("utf-8"),
        )
        ack = json.loads(read_frame(self._ep_in))
        if ack.get("type") != "ack":
            raise AoaError(f"phone rejected hello: {ack}")

        # Real request
        write_frame(self._ep_out, json.dumps({"type": "get_seed"}).encode("utf-8"))
        resp = json.loads(read_frame(self._ep_in))
        if resp.get("type") == "error":
            raise AoaError(
                f"phone returned error: {resp.get('code')}: {resp.get('message')}"
            )
        if resp.get("type") != "seed":
            raise AoaError(f"unexpected response from phone: {resp}")
        if "mnemonic" not in resp:
            raise AoaError("seed response missing 'mnemonic' field")
        return resp
