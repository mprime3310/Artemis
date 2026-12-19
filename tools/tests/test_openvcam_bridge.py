import re
import selectors
import shutil
import socket
import struct
import subprocess
import sys
import unittest
from pathlib import Path

from openvcam_bridge import AccessUnits

ROOT = Path(__file__).resolve().parents[1]


def read_exact(client, count):
    data = bytearray()
    while len(data) < count:
        chunk = client.recv(count - len(data))
        if not chunk:
            raise EOFError("bridge closed mid-packet")
        data.extend(chunk)
    return bytes(data)


def nal_types(unit):
    return [match[0] & 31 for match in re.findall(rb"\x00\x00(?:\x00)?\x01(.)", unit, re.S)]


class OpenVCamBridgeTest(unittest.TestCase):
    def test_splitter_preserves_mixed_start_codes_across_single_byte_reads(self):
        first = b"\x00\x00\x00\x01\x09\xf0\x00\x00\x01\x67\xaa\x00\x00\x01\x68\xbb"
        second = b"\x00\x00\x01\x09\xf0\x00\x00\x01\x41\xcc"
        splitter = AccessUnits()
        units = []
        for byte in first + second:
            units.extend(splitter.feed(bytes([byte])))
        units.append(splitter.finish())
        self.assertEqual(units, [first, second])

    @unittest.skipUnless(shutil.which("ffmpeg"), "requires ffmpeg with libx264")
    def test_loopback_synthetic_stream_and_reconnect(self):
        with subprocess.Popen(
            [sys.executable, str(ROOT / "openvcam_bridge.py"), "--test-pattern", "--no-adb", "--port", "0"],
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
        ) as bridge:
            try:
                with selectors.DefaultSelector() as selector:
                    selector.register(bridge.stdout, selectors.EVENT_READ)
                    self.assertTrue(selector.select(5), "bridge did not report readiness")
                    ready = bridge.stdout.readline()
                match = re.fullmatch(r"Listening on 127\.0\.0\.1:(\d+)\n", ready)
                self.assertIsNotNone(match, ready)
                address = ("127.0.0.1", int(match[1]))
                for frame_count in (26, 1):
                    with socket.create_connection(address, timeout=5) as client:
                        self.assertEqual(struct.unpack("!4sIII", read_exact(client, 16)),
                                         (b"OVC1", 640, 360, 24))
                        for index in range(frame_count):
                            size, = struct.unpack("!I", read_exact(client, 4))
                            self.assertTrue(0 < size <= 8 * 1024 * 1024, size)
                            types = nal_types(read_exact(client, size))
                            self.assertEqual(types[0], 9)
                            self.assertEqual(types.count(9), 1)
                            if index in (0, 24):
                                self.assertLess(types.index(7), types.index(8))
                                self.assertLess(types.index(8), types.index(5))
                            else:
                                self.assertIn(1, types)
            finally:
                bridge.terminate()
                try:
                    _, stderr = bridge.communicate(timeout=9)
                except subprocess.TimeoutExpired:
                    bridge.kill()
                    bridge.communicate()
                    raise
            self.assertEqual(bridge.returncode, 0, stderr)


if __name__ == "__main__":
    unittest.main()
