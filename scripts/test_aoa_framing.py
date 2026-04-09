"""Unit tests for the framing helpers in scripts/aoa_client.py.

Run from the repo root:
    python -m pytest scripts/test_aoa_framing.py
or
    python scripts/test_aoa_framing.py

These tests use a tiny FakeEndpoint shim instead of real USB hardware so they
can run anywhere.
"""

from __future__ import annotations

import os
import struct
import sys

import pytest

# Make `aoa_client` importable when run from the repo root.
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from aoa_client import (  # noqa: E402
    AoaError,
    MAX_FRAME_BYTES,
    read_frame,
    write_frame,
)


class FakeEndpoint:
    """Pretends to be a pyusb Endpoint backed by a bytearray."""

    def __init__(self, data: bytes = b"") -> None:
        self.buffer = bytearray(data)
        self.position = 0

    def write(self, data: bytes, timeout: int = 0) -> int:
        # Mirrors usb.core.Endpoint.write semantics.
        self.buffer.extend(data)
        return len(data)

    def read(self, length: int, timeout: int = 0) -> bytearray:
        if self.position >= len(self.buffer):
            raise AoaError("simulated EOF")
        end = min(self.position + length, len(self.buffer))
        chunk = self.buffer[self.position:end]
        self.position = end
        return chunk


class DripEndpoint(FakeEndpoint):
    """Returns one byte per .read() call to force the readExactly loop."""

    def read(self, length: int, timeout: int = 0) -> bytearray:
        if self.position >= len(self.buffer):
            raise AoaError("simulated EOF")
        chunk = self.buffer[self.position:self.position + 1]
        self.position += 1
        return chunk


# ---------------------------------------------------------------------------
# write_frame
# ---------------------------------------------------------------------------

def test_write_frame_prepends_length():
    ep = FakeEndpoint()
    write_frame(ep, b'{"type":"hello"}')
    assert ep.buffer == struct.pack(">I", 16) + b'{"type":"hello"}'


def test_write_frame_empty_body():
    ep = FakeEndpoint()
    write_frame(ep, b"")
    assert ep.buffer == struct.pack(">I", 0)


def test_write_frame_rejects_oversize():
    ep = FakeEndpoint()
    too_big = b"a" * (MAX_FRAME_BYTES + 1)
    with pytest.raises(AoaError):
        write_frame(ep, too_big)


# ---------------------------------------------------------------------------
# read_frame
# ---------------------------------------------------------------------------

def test_read_frame_round_trips_after_write():
    ep = FakeEndpoint()
    payload = b'{"type":"seed","mnemonic":"abandon abandon art"}'
    write_frame(ep, payload)
    # Reset position so read_frame sees the just-written bytes.
    ep.position = 0
    assert read_frame(ep) == payload


def test_read_frame_empty_body():
    ep = FakeEndpoint(struct.pack(">I", 0))
    assert read_frame(ep) == b""


def test_read_frame_rejects_oversize_header():
    huge = struct.pack(">I", MAX_FRAME_BYTES + 1)
    ep = FakeEndpoint(huge)
    with pytest.raises(AoaError):
        read_frame(ep)


def test_read_frame_handles_dripped_input():
    """A peer that returns one byte at a time should still parse correctly."""
    payload = b'{"type":"get_seed"}'
    raw = struct.pack(">I", len(payload)) + payload
    ep = DripEndpoint(raw)
    assert read_frame(ep) == payload


def test_read_frame_raises_on_eof_mid_header():
    ep = FakeEndpoint(b"\x00\x00")  # only 2 of 4 length bytes
    with pytest.raises(AoaError):
        read_frame(ep)


def test_read_frame_raises_on_eof_mid_body():
    payload = b'{"type":"hello"}'
    raw = struct.pack(">I", len(payload)) + payload[:5]  # truncated body
    ep = FakeEndpoint(raw)
    with pytest.raises(AoaError):
        read_frame(ep)


def test_read_frame_max_size_exact():
    """A frame at exactly MAX_FRAME_BYTES is allowed."""
    body = b"x" * MAX_FRAME_BYTES
    raw = struct.pack(">I", MAX_FRAME_BYTES) + body
    ep = FakeEndpoint(raw)
    assert read_frame(ep) == body


if __name__ == "__main__":
    sys.exit(pytest.main([__file__, "-v"]))
