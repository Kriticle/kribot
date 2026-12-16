#!/usr/bin/env python3
"""
Bench-test serial harness for the Kribot Arduino UART protocol (115200 8N1).

Safety default:
- Runs in DRY-RUN mode by default (prints frames without opening serial ports).
- `--mock-sim` exercises the protocol against an in-process simulated Arduino.
- `--live --port <device>` transmits over a real USB serial port (requires pyserial
  and raised-wheel / no-load bench setup).
"""

from __future__ import annotations

import argparse
import sys
import time
from typing import List, Tuple

MAX_UART_LINE_BYTES = 64

ALLOWED_ACTIONS = {
    "STOP": (0, 3000),
    "FORWARD": (100, 500),
    "BACKWARD": (100, 500),
    "TURN_LEFT": (100, 500),
    "TURN_RIGHT": (100, 500),
    "WIGGLE": (200, 2000),
    "SHAKE": (200, 2000),
    "DANCE": (200, 3000),
    "NOD": (200, 3000),
    "LOOK_UP": (100, 3000),
    "LOOK_DOWN": (100, 3000),
    "RESET_HEAD": (100, 1000),
}

CONTROL_COMMANDS = {"PING", "ARM", "DISARM", "SENSORS"}


def format_uart_command(command: str) -> bytes:
    """Validate and encode a single UART ASCII line terminated by LF."""
    clean = command.strip().replace("\r", "").replace("\n", "")
    if not clean:
        raise ValueError("Empty command")

    if clean not in CONTROL_COMMANDS:
        parts = clean.split(",")
        if len(parts) != 2:
            raise ValueError(f"Movement command must have exact 2 fields ACTION,DURATION_MS: {clean!r}")
        action, dur_str = parts
        if action not in ALLOWED_ACTIONS:
            raise ValueError(f"Unknown action {action!r}")
        if not dur_str.isdigit():
            raise ValueError(f"Duration must be non-negative integer: {dur_str!r}")
        dur = int(dur_str)
        min_ms, max_ms = ALLOWED_ACTIONS[action]
        if dur < min_ms or dur > max_ms:
            raise ValueError(f"Duration {dur}ms out of bounds [{min_ms}, {max_ms}] for {action}")

    encoded = (clean + "\n").encode("ascii")
    if len(encoded) > MAX_UART_LINE_BYTES:
        raise ValueError(f"Command exceeds {MAX_UART_LINE_BYTES} bytes")
    return encoded


class SimulatedArduinoEndpoint:
    """Lightweight Python simulator of Arduino Uno firmware replies for harness tests."""

    def __init__(self) -> None:
        self.armed = False
        self.distance_cm = 85
        self.cliff = False
        self.sensor_valid = True

    def send_and_receive(self, line_bytes: bytes) -> List[str]:
        line = line_bytes.decode("ascii").strip()
        if line == "PING":
            return ["PONG"]
        if line == "SENSORS":
            dist = self.distance_cm if self.sensor_valid else -1
            return [f"SENSORS,{dist},{int(self.cliff)},{int(self.sensor_valid)}"]
        if line == "ARM":
            if not self.sensor_valid or self.cliff or self.distance_cm <= 20:
                return ["REJECTED,ARM,OBSTACLE"]
            self.armed = True
            return ["ARMED"]
        if line == "DISARM":
            self.armed = False
            return ["DISARMED"]
        action, dur_str = line.split(",")
        dur = int(dur_str)
        if action == "STOP" and dur == 0:
            return ["ACK,STOP"]
        if not self.armed and action != "STOP":
            return [f"REJECTED,{action},DISARMED"]
        return [f"ACK,{action}", f"DONE,{action},TIME_ELAPSED"]


DEFAULT_BENCH_SEQUENCE = [
    "PING",
    "SENSORS",
    "ARM",
    "NOD,600",
    "STOP,0",
    "DISARM",
]


def run_session(
    commands: List[str],
    mode: str,
    port: str | None = None,
    baud: int = 115200,
) -> List[Tuple[str, List[str]]]:
    transcript: List[Tuple[str, List[str]]] = []

    if mode == "dry-run":
        for cmd in commands:
            encoded = format_uart_command(cmd)
            transcript.append((encoded.decode("ascii").strip(), ["[DRY-RUN] not transmitted"]))
        return transcript

    if mode == "mock-sim":
        sim = SimulatedArduinoEndpoint()
        for cmd in commands:
            encoded = format_uart_command(cmd)
            replies = sim.send_and_receive(encoded)
            transcript.append((encoded.decode("ascii").strip(), replies))
        return transcript

    if mode == "live":
        if not port:
            raise ValueError("--port is required when --live is set")
        try:
            import serial  # type: ignore
        except ImportError as exc:
            raise RuntimeError("pyserial is required for --live mode (pip install pyserial)") from exc

        with serial.Serial(port, baudrate=baud, timeout=1.0) as ser:
            time.sleep(2.0)  # Arduino Uno resets on DTR serial open
            for cmd in commands:
                encoded = format_uart_command(cmd)
                ser.write(encoded)
                ser.flush()
                reply = ser.readline().decode("ascii", errors="replace").strip()
                replies = [reply] if reply else ["<timeout>"]
                transcript.append((encoded.decode("ascii").strip(), replies))
        return transcript

    raise ValueError(f"Unsupported mode: {mode}")


def main(argv: List[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Kribot Arduino UART serial bench-test harness (dry-run default)")
    parser.add_argument("--live", action="store_true", help="Actually open serial port and transmit (requires --port)")
    parser.add_argument("--mock-sim", action="store_true", help="Run against in-process simulated Arduino")
    parser.add_argument("--port", help="Serial device path (e.g. /dev/cu.usbmodem1101)")
    parser.add_argument("--baud", type=int, default=115200)
    parser.add_argument("--cmd", action="append", help="Command to send (repeatable); defaults to safe bench sequence")
    args = parser.parse_args(argv)

    if args.live and args.mock_sim:
        print("Choose either --live or --mock-sim, not both.", file=sys.stderr)
        return 2

    mode = "live" if args.live else ("mock-sim" if args.mock_sim else "dry-run")
    commands = args.cmd if args.cmd else list(DEFAULT_BENCH_SEQUENCE)

    try:
        transcript = run_session(commands, mode=mode, port=args.port, baud=args.baud)
    except Exception as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 1

    print(f"Mode: {mode}")
    for sent, replies in transcript:
        print(f"  TX -> {sent}")
        for r in replies:
            print(f"  RX <- {r}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
