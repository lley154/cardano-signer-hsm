"""Unit tests for AoaSession.request_seed and the host keypress sync helper.

These tests don't talk to USB hardware. They construct an AoaSession manually,
inject FakeEndpoint shims for the bulk pipes, and exercise the call sequence
that provision_key.py drives in production.

Run from the repo root:
    python -m pytest scripts/test_aoa_session.py
"""

from __future__ import annotations

import io
import os
import struct
import sys

import pytest

# Make `aoa_client` and `provision_key` importable when run from the repo root.
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from aoa_client import (  # noqa: E402
    AoaError,
    AoaSession,
    WRITE_TIMEOUT_MS,
    write_frame,
)
from provision_key import wait_for_user_keypress  # noqa: E402


# ---------------------------------------------------------------------------
# Fake endpoints
# ---------------------------------------------------------------------------

class RecordingEndpoint:
    """Pretends to be a pyusb Endpoint and records the timeout of every call.

    `write_timeouts` and `read_timeouts` are appended to once per call so the
    test can assert on the timeout of a *specific* transfer (e.g. the first
    write vs. the second).
    """

    def __init__(self, data: bytes = b"") -> None:
        self.buffer = bytearray(data)
        self.position = 0
        self.write_timeouts: list[int] = []
        self.read_timeouts: list[int] = []

    def write(self, data: bytes, timeout: int = 0) -> int:
        self.write_timeouts.append(timeout)
        self.buffer.extend(data)
        return len(data)

    def read(self, length: int, timeout: int = 0) -> bytearray:
        self.read_timeouts.append(timeout)
        if self.position >= len(self.buffer):
            raise AoaError("simulated EOF")
        end = min(self.position + length, len(self.buffer))
        chunk = self.buffer[self.position:end]
        self.position = end
        return chunk


def _open_session_with_fakes(
    ep_in_data: bytes = b"",
) -> tuple[AoaSession, RecordingEndpoint, RecordingEndpoint]:
    """Build an AoaSession that bypasses USB discovery / claim_interface.

    The real __enter__ would do the AOA handshake on a physical device. For
    tests we sidestep it and inject our recording endpoints directly.
    """
    session = AoaSession()
    ep_in = RecordingEndpoint(ep_in_data)
    ep_out = RecordingEndpoint()
    session._ep_in = ep_in  # type: ignore[assignment]
    session._ep_out = ep_out  # type: ignore[assignment]
    return session, ep_in, ep_out


def _framed(body: bytes) -> bytes:
    return struct.pack(">I", len(body)) + body


# ---------------------------------------------------------------------------
# write_frame timeout parameter
# ---------------------------------------------------------------------------

def test_write_frame_default_timeout_is_short():
    ep = RecordingEndpoint()
    write_frame(ep, b'{"type":"hello"}')
    assert ep.write_timeouts == [WRITE_TIMEOUT_MS]


def test_write_frame_honors_explicit_timeout():
    ep = RecordingEndpoint()
    write_frame(ep, b'{"type":"hello"}', timeout_ms=99_999)
    assert ep.write_timeouts == [99_999]


# ---------------------------------------------------------------------------
# request_seed: both writes use the steady-state timeout because the user
# has already worked through the on-phone flow before pressing ENTER on the
# host, so the bulk pipe is already being drained when we write.
# ---------------------------------------------------------------------------

def test_request_seed_writes_use_default_timeout():
    """Both hello and get_seed writes must use WRITE_TIMEOUT_MS — the host
    no longer needs a long timeout because the keypress sync ensures the
    phone is already draining the pipe by the time request_seed is called.
    """
    ack_and_seed = (
        _framed(b'{"type":"ack"}')
        + _framed(b'{"type":"seed","mnemonic":"abandon abandon art"}')
    )
    session, ep_in, ep_out = _open_session_with_fakes(ep_in_data=ack_and_seed)

    session.request_seed()

    # Two writes — hello, then get_seed — both at the steady-state timeout.
    assert ep_out.write_timeouts == [WRITE_TIMEOUT_MS, WRITE_TIMEOUT_MS]
    # Two frames read (ack + seed), each as 4-byte header + body — that's
    # four read() calls total.
    assert len(ep_in.read_timeouts) == 4


def test_request_seed_returns_parsed_seed_dict():
    ack_and_seed = (
        _framed(b'{"type":"ack"}')
        + _framed(b'{"type":"seed","mnemonic":"abandon art","passphrase":"pp"}')
    )
    session, _ep_in, _ep_out = _open_session_with_fakes(ep_in_data=ack_and_seed)

    response = session.request_seed()

    assert response["mnemonic"] == "abandon art"
    assert response["passphrase"] == "pp"


def test_request_seed_propagates_aoa_error_on_write_failure():
    """If the bulk write raises (cable glitched between handshake and now),
    the error must propagate up so provision_key can render its 'try a
    different cable' message instead of a stack trace."""

    class ExplodingEndpoint(RecordingEndpoint):
        def write(self, data: bytes, timeout: int = 0) -> int:  # noqa: ARG002
            raise AoaError("simulated bulk write timeout")

    session = AoaSession()
    session._ep_in = RecordingEndpoint()  # type: ignore[assignment]
    session._ep_out = ExplodingEndpoint()  # type: ignore[assignment]

    with pytest.raises(AoaError, match="simulated bulk write timeout"):
        session.request_seed()


def test_request_seed_rejects_non_ack_response():
    """If the phone returns something other than ack to hello, raise."""
    bad = _framed(b'{"type":"nope"}')
    session, _ep_in, _ep_out = _open_session_with_fakes(ep_in_data=bad)
    with pytest.raises(AoaError, match="phone rejected hello"):
        session.request_seed()


def test_request_seed_propagates_phone_error_response():
    """A `type:error` frame from the phone must be raised as AoaError."""
    bad = (
        _framed(b'{"type":"ack"}')
        + _framed(b'{"type":"error","code":"locked","message":"vault locked"}')
    )
    session, _ep_in, _ep_out = _open_session_with_fakes(ep_in_data=bad)
    with pytest.raises(AoaError, match="locked"):
        session.request_seed()


def test_request_seed_raises_when_session_not_open():
    """request_seed must refuse to run if the session never opened the pipes."""
    session = AoaSession()
    # _ep_in / _ep_out are still None — __enter__ was not called.
    with pytest.raises(AoaError, match="not open"):
        session.request_seed()


# ---------------------------------------------------------------------------
# Two-phase session contract: __enter__ must NOT claim endpoints; the
# claim is deferred to open_endpoints() so Linux USB autosuspend has no
# idle interface to suspend during the long human-driven wait.
# ---------------------------------------------------------------------------

def test_session_enter_does_not_set_endpoints():
    """A fresh session that hasn't called open_endpoints() yet must have
    no claimed endpoints. The bulk pipe is not engaged until after the
    user has worked through the on-phone flow and pressed ENTER."""
    session = AoaSession()
    # Simulate __enter__ having run successfully: handshake done but
    # endpoints not yet claimed.
    session._handshake_done = True  # type: ignore[attr-defined]
    assert session._ep_in is None  # type: ignore[attr-defined]
    assert session._ep_out is None  # type: ignore[attr-defined]


def test_request_seed_after_handshake_only_still_raises():
    """If the caller forgets to call open_endpoints() and goes straight
    from __enter__ to request_seed, we must raise — not silently hang
    on a None endpoint."""
    session = AoaSession()
    session._handshake_done = True  # type: ignore[attr-defined]
    # _ep_in / _ep_out remain None.
    with pytest.raises(AoaError, match="not open"):
        session.request_seed()


def test_open_endpoints_before_handshake_raises():
    """Calling open_endpoints() on a session whose __enter__ never ran
    is a programming error and must raise immediately, not attempt USB
    discovery on a phantom device."""
    session = AoaSession()
    # _handshake_done is still False.
    with pytest.raises(AoaError, match="handshake"):
        session.open_endpoints()


def test_open_endpoints_idempotent_when_already_opened():
    """Calling open_endpoints() twice in a row must be a no-op the second
    time, not re-discover and re-claim. Otherwise a retry path could
    drop and reclaim mid-transfer."""
    session = AoaSession()
    session._handshake_done = True  # type: ignore[attr-defined]
    sentinel_ep_in = RecordingEndpoint()
    sentinel_ep_out = RecordingEndpoint()
    sentinel_dev = object()
    session._dev = sentinel_dev  # type: ignore[assignment]
    session._ep_in = sentinel_ep_in  # type: ignore[assignment]
    session._ep_out = sentinel_ep_out  # type: ignore[assignment]

    session.open_endpoints()  # second call: should short-circuit

    # Endpoints unchanged — no rediscovery happened.
    assert session._dev is sentinel_dev  # type: ignore[attr-defined]
    assert session._ep_in is sentinel_ep_in  # type: ignore[attr-defined]
    assert session._ep_out is sentinel_ep_out  # type: ignore[attr-defined]


# ---------------------------------------------------------------------------
# wait_for_user_keypress
# ---------------------------------------------------------------------------

def test_wait_for_user_keypress_returns_on_enter(monkeypatch):
    """A blank line on stdin (the user pressed ENTER) must return cleanly."""
    monkeypatch.setattr("sys.stdin", io.StringIO("\n"))
    # Should return without raising.
    wait_for_user_keypress()


def test_wait_for_user_keypress_handles_eof(monkeypatch):
    """Closed stdin (piped, redirected) is treated as 'go ahead' so the
    script doesn't crash when run non-interactively."""
    monkeypatch.setattr("sys.stdin", io.StringIO(""))  # immediate EOF
    wait_for_user_keypress()


def test_wait_for_user_keypress_handles_keyboard_interrupt(monkeypatch):
    """Ctrl+C at the prompt must exit cleanly with a friendly message,
    not propagate a raw KeyboardInterrupt traceback."""

    class InterruptingStdin:
        def readline(self):  # noqa: D401
            raise KeyboardInterrupt()

    monkeypatch.setattr("sys.stdin", InterruptingStdin())

    with pytest.raises(SystemExit) as exc_info:
        wait_for_user_keypress()
    assert "Aborted" in str(exc_info.value)


if __name__ == "__main__":
    sys.exit(pytest.main([__file__, "-v"]))
