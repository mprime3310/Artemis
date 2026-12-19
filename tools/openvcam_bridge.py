#!/usr/bin/env python3
"""Publish OpenVCam H.264 access units over a loopback-only TCP listener."""

import argparse
import contextlib
import re
import selectors
import shlex
import os
import signal
import socket
import struct
import subprocess
import sys
import time

HOST = "127.0.0.1"
ANDROID_ENDPOINT = "localabstract:openvcam_usb"
WIDTH, HEIGHT, FPS = 640, 360, 24
HEADER = struct.pack("!4sIII", b"OVC1", WIDTH, HEIGHT, FPS)
MAX_AU = 1024 * 1024
IO_TIMEOUT = 5
ADB_TIMEOUT = 8
# AUD has nal_ref_idc=0 and nal_unit_type=9. Accept both start-code lengths.
AUD = re.compile(rb"\x00\x00(?:\x00)?\x01(?=\x09)")


class AccessUnits:
    """Split an Annex B stream on AUDs without removing any NAL units."""

    def __init__(self):
        self.buffer = bytearray()
        self.cursor = 0
        self.started = False

    def feed(self, chunk):
        self.buffer.extend(chunk)
        start = 0
        for match in AUD.finditer(self.buffer, self.cursor):
            boundary = match.start()
            if self.started:
                yield self._unit(start, boundary)
                start = boundary
            else:
                if any(self.buffer[:boundary]):
                    raise ValueError("encoder output did not start with an AUD")
                self.started = True
            self.cursor = match.end() + 1  # Skip the recognized NAL header too.
        self.cursor = max(self.cursor, len(self.buffer) - 4) - start
        del self.buffer[:start]
        if len(self.buffer) > MAX_AU:
            raise ValueError("encoder output exceeded the access-unit limit")

    def _unit(self, start, end):
        if not 0 < end - start <= MAX_AU:
            raise ValueError("invalid access-unit length")
        return bytes(self.buffer[start:end])

    def finish(self):
        if self.started:
            return self._unit(0, len(self.buffer))
        if self.buffer:
            raise ValueError("encoder output contained no AUD")
        return None


def ffmpeg_command(source):
    return ["ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", *source,
            "-an", "-vf", f"scale={WIDTH}:{HEIGHT}:force_original_aspect_ratio=decrease:force_divisible_by=2,pad={WIDTH}:{HEIGHT}:(ow-iw)/2:(oh-ih)/2,fps={FPS}", "-pix_fmt", "yuv420p",
            "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency",
            "-g", str(FPS), "-x264-params", "aud=1:repeat-headers=1:scenecut=0",
            "-flush_packets", "1", "-f", "h264", "pipe:1"]


def stream(client, source, stopping):
    client.settimeout(IO_TIMEOUT)
    client.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    with subprocess.Popen(ffmpeg_command(source), stdin=subprocess.DEVNULL,
                          stdout=subprocess.PIPE, bufsize=0) as encoder:
        try:
            client.sendall(HEADER)
            splitter = AccessUnits()
            with selectors.DefaultSelector() as selector:
                selector.register(encoder.stdout, selectors.EVENT_READ)
                deadline = time.monotonic() + IO_TIMEOUT
                while not stopping():
                    remaining = deadline - time.monotonic()
                    if remaining <= 0:
                        raise TimeoutError("ffmpeg produced no complete access unit")
                    if not selector.select(min(remaining, 0.25)):
                        continue
                    chunk = encoder.stdout.read(65536)
                    if not chunk:
                        code = encoder.wait(timeout=IO_TIMEOUT)
                        if code:
                            raise RuntimeError(f"ffmpeg exited with status {code}")
                        final = splitter.finish()
                        if final is not None and not stopping():
                            send_unit(client, final)
                        return
                    for unit in splitter.feed(chunk):
                        if stopping():
                            return
                        send_unit(client, unit)
                        deadline = time.monotonic() + IO_TIMEOUT
        finally:
            if encoder.poll() is None:
                encoder.terminate()
                try:
                    encoder.wait(timeout=2)
                except subprocess.TimeoutExpired:
                    encoder.kill()
                    encoder.wait()


def send_unit(client, unit):
    client.sendall(struct.pack("!I", len(unit)) + unit)


def adb(*args):
    return subprocess.run(["adb", *args], check=True, capture_output=True, text=True,
                          timeout=ADB_TIMEOUT).stdout


def reverse_targets(serial, endpoint):
    return [fields[2] for line in adb("-s", serial, "reverse", "--list").splitlines()
            if len(fields := line.split()) == 3 and fields[1] == endpoint]


@contextlib.contextmanager
def adb_reverse(port, enabled):
    if not enabled:
        yield
        return
    serial = adb("get-serialno").strip()
    if not serial or serial == "unknown":
        raise RuntimeError("no ADB device selected; set ANDROID_SERIAL or use --no-adb")
    endpoint = ANDROID_ENDPOINT
    target = f"tcp:{port}"
    if reverse_targets(serial, endpoint):
        raise RuntimeError(f"ADB reverse {endpoint} already exists; use --no-adb to reuse it")
    try:
        adb("-s", serial, "reverse", "--no-rebind", endpoint, target)
    except subprocess.TimeoutExpired:
        print(f"ADB reverse setup timed out; check whether {endpoint} was created on {serial}",
              file=sys.stderr)
        raise
    try:
        yield
    finally:
        try:
            if reverse_targets(serial, endpoint) == [target]:
                adb("-s", serial, "reverse", "--remove", endpoint)
        except (OSError, subprocess.SubprocessError) as exc:
            print(f"Could not clean up ADB reverse {endpoint} on {serial}: {command_error(exc)}",
                  file=sys.stderr)


def command_error(exc):
    return (getattr(exc, "stderr", None) or "").strip() or str(exc)


def main():
    parser = argparse.ArgumentParser(
        description="Send 640x360 @ 24 fps H.264 from a PC video source to OpenVCam. "
                    "The listener binds only to 127.0.0.1; the Android client connects through ADB to "
                    "the local openvcam_usb socket.",
        epilog="Example without a phone: python3 openvcam_bridge.py --test-pattern --no-adb. "
               "Requires ffmpeg with libx264. Stop with Ctrl+C.")
    parser.add_argument("--port", type=int, default=27183,
                        help="TCP port (default: %(default)s; 0 selects a free port with --no-adb)")
    sources = parser.add_mutually_exclusive_group()
    sources.add_argument("--test-pattern", action="store_true", help="use a synthetic FFmpeg test pattern")
    sources.add_argument("--device", default="/dev/video20", help="Linux V4L2 capture device")
    sources.add_argument("--x11", action="store_true", help="capture X11 (not native Wayland windows)")
    sources.add_argument("--ffmpeg-input", help="quoted FFmpeg input args; not evaluated by a shell")
    parser.add_argument("--size", help="capture size, e.g. 1280x720 (X11 default: whole display)")
    parser.add_argument("--input-fps", type=int, default=30, help="capture FPS")
    parser.add_argument("--input-format", help="optional V4L2 format, e.g. yuv420p")
    parser.add_argument("--display", help="X11 source, e.g. :0.0+100,100; defaults to DISPLAY")
    parser.add_argument("--no-adb", action="store_true",
                        help="do not invoke ADB; use a local client or an existing reverse mapping")
    args = parser.parse_args()
    if not 0 <= args.port <= 65535 or (args.port == 0 and not args.no_adb):
        parser.error("--port must be 1–65535 (or 0 with --no-adb)")

    if args.test_pattern:
        source = ["-re", "-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=30"]
    elif args.ffmpeg_input is not None:
        try:
            source = shlex.split(args.ffmpeg_input)
        except ValueError as exc:
            parser.error(str(exc))
        if "-i" not in source:
            parser.error("--ffmpeg-input requires -i")
    elif args.x11:
        display = args.display or os.environ.get("DISPLAY")
        if not display:
            parser.error("X11 requires DISPLAY or --display")
        source = ["-f", "x11grab", "-framerate", str(args.input_fps)]
        if args.size:
            source += ["-video_size", args.size]
        source += ["-i", display]
    else:
        source = ["-f", "v4l2", "-framerate", str(args.input_fps)]
        if args.size:
            source += ["-video_size", args.size]
        if args.input_format:
            source += ["-input_format", args.input_format]
        source += ["-i", args.device]

    stopped = False

    def stop(_signum, _frame):
        nonlocal stopped
        stopped = True

    signal.signal(signal.SIGINT, stop)
    signal.signal(signal.SIGTERM, stop)
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
            listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            listener.bind((HOST, args.port))
            listener.listen(1)
            listener.settimeout(0.25)
            port = listener.getsockname()[1]
            with adb_reverse(port, not args.no_adb):
                print(f"Listening on {HOST}:{port}", flush=True)
                while not stopped:
                    try:
                        client, _ = listener.accept()
                    except socket.timeout:
                        continue
                    with client:
                        try:
                            stream(client, source, lambda: stopped)
                        except (BrokenPipeError, ConnectionResetError):
                            pass  # Wait for the next client with a fresh encoder.
                        except (OSError, RuntimeError, ValueError, subprocess.SubprocessError) as exc:
                            print(f"Stream ended: {command_error(exc)}", file=sys.stderr)
    except (OSError, RuntimeError, subprocess.SubprocessError) as exc:
        print(command_error(exc), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
