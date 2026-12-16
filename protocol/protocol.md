# Companion Robot Protocol v1

This directory is the canonical versioned source of truth for the Companion Robot's capability registry, behavior plan JSON schema, BLE GATT envelopes, and ESP32–Arduino UART wire protocol.

## 1. BLE GATT Profile (Phone <-> ESP32)

- **Role:** ESP32 is BLE GATT Peripheral; Android phone is BLE GATT Central.
- **Service UUID:** `7a6b0001-4c9a-4f3b-9e12-6d8c5a1b0001`
- **RX Characteristic (Write With Response):** `7a6b0002-4c9a-4f3b-9e12-6d8c5a1b0001`
  - Carries UTF-8 newline-delimited JSON messages (`\n`-terminated), chunked to the negotiated ATT payload (`MTU - 3`, minimum fallback 20 bytes).
- **TX Characteristic (Notify):** `7a6b0003-4c9a-4f3b-9e12-6d8c5a1b0001` (CCCD `00002902-0000-1000-8000-00805f9b34fb`)
  - Carries UTF-8 newline-delimited JSON notifications from ESP32 to Android.
- **Urgent Stop Characteristic (Write / Write Without Response):** `7a6b0004-4c9a-4f3b-9e12-6d8c5a1b0001`
  - Dedicated emergency-stop path bypassing the normal serialized RX queue. Writing `STOP\n` or `{"v":1,"type":"STOP","session":"...","reason":"USER_STOP"}\n` immediately aborts any queued/active plan, stops audio notification, and commands Arduino `STOP,0` + `DISARM`.

### Framing Rules
- Maximum complete message size: **4096 bytes** (including trailing `\n`).
- Reassemble fragments until `\n` (accept `\r\n` when normalizing); never assume 1 GATT packet == 1 JSON frame.
- Incomplete frame timeout: **2000 ms** -> discard buffer and emit `ERROR` with `FRAME_TIMEOUT`.
- Buffer overflow (> 4096 bytes) -> discard buffer and emit `ERROR` with `FRAME_TOO_LARGE`.
- Disconnect -> reset reassembler, discard active plan, disarm actuators.

### Session & Plan Guarantees
- One outstanding behavior plan at a time.
- Unique `id` per plan within a `session`; duplicates rejected with `DUPLICATE_PLAN`.
- Monotonic `index` starting at `0` for `STEP_PREPARE`, `STEP_READY`, `STEP_STARTED`, `STEP_DONE`.
- Stale or unknown `session` rejected with `UNKNOWN_SESSION`.
- Default state on boot, BLE reconnect, or fault is **DISARMED** (`ARM` required explicitly; never auto-arm or auto-resume).
- Heartbeat interval: **200 ms** (sent by Android independently of LLM latency).

## 2. UART Wire Protocol (ESP32 <-> Arduino)

- **Link:** `115200 baud, 8N1`, plain ASCII lines ending in `\n` (accept `\r\n`).
- **Max line length:** `64` bytes (including terminator). Overlong lines emit `ERROR,LINE_TOO_LONG` and discard until newline.
- **One movement command in flight.** No raw motor PWM, pin numbers, servo degrees, or LLM JSON on UART.

### ESP32 -> Arduino
- `PING` -> `PONG`
- `ARM` -> `ARMED` (only if local safety checks pass) or `REJECTED,ARM,<REASON>`
- `DISARM` -> `DISARMED`
- `SENSORS` -> `SENSORS,<distance_cm>,<cliff_0_or_1>,<valid_0_or_1>` (`distance_cm = -1` when invalid)
- `STOP,0` -> `ACK,STOP` (always accepted immediately even when busy or disarmed)
- `<ACTION>,<DURATION_MS>` -> `ACK,<ACTION>` or `REJECTED,<ACTION>,<REASON>`

### Arduino -> ESP32 Asynchronous Completion / Faults
- `READY` (on boot)
- `DONE,<ACTION>,TIME_ELAPSED` (wheels stopped before emitting `DONE`)
- `INTERRUPTED,<ACTION>,<REASON>` (fault occurred during active step; Arduino stops wheels and latches `DISARMED`/`FAULT`)
- `ERROR,<REASON>`

## 3. Timing & Safety Budgets

- **Audio `STEP_READY` wait (ESP32):** `500 ms` -> abort with `AUDIO_READY_TIMEOUT`
- **Arduino `ACK` timeout (ESP32):** `250 ms` -> abort with `ACK_TIMEOUT`
- **Arduino `DONE` grace timeout (ESP32):** `step.duration_ms + 300 ms` -> abort with `DONE_TIMEOUT`
- **Ultrasonic sample cadence (Arduino):** `60 ms`, freshness limit `150 ms`
- **Obstacle threshold (forward wheel motion):** `<= 20 cm`
- **Link watchdog timeout (Arduino):** `600 ms` (heartbeat alone never arms)
- **Motor direction reversal dead-time (Arduino):** `50 ms` neutral stop between opposing directions

## 4. Canonical Error Codes

`MALFORMED_JSON`, `FRAME_TOO_LARGE`, `FRAME_TIMEOUT`, `UNKNOWN_SESSION`, `DUPLICATE_PLAN`, `PLAN_REJECTED`, `BUSY`, `DISARMED`, `OBSTACLE`, `CLIFF`, `SENSOR_STALE`, `SENSOR_INVALID`, `ACK_TIMEOUT`, `DONE_TIMEOUT`, `AUDIO_READY_TIMEOUT`, `UART_LINK_LOST`, `BLE_DISCONNECTED`, `WATCHDOG_TIMEOUT`, `USER_STOP`.
