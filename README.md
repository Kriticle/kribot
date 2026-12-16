# Kribot — Autonomous Companion Robot (MVP + Firmware + Protocol)

A small autonomous non-speaking physical companion robot that understands human speech, remembers interactions, develops a consistent simulated personality, and expresses itself through animated `320×240` eyes, synthesized electronic sounds, and bounded physical movements. **It never speaks words.**

> **Default safety posture:** The Android app starts in **Mock Mode (disarmed)** by default, requires explicit arming for any simulated or physical movement, and never flashes firmware or energizes actuators automatically.

---

## 1. Architecture & Repository Layout

```
Human speech / typed text / local events
                   |
       ANDROID PHONE (Brain + Audio + UI)
       - Perception, Room memory, personality, quota tracking
       - LocalBehaviorEngine (STOP, routines, familiar reactions, idle)
       - GroqBehaviorPlanner (openai/gpt-oss-20b, strict JSON schema) + FakeBehaviorPlanner
       - AudioTrack 24 kHz mono PCM electronic sound synthesis
                   | BLE GATT (newline-delimited JSON, <=4096 B, urgent STOP char)
                   v
       ESP32 WROOM-32 (Hardware Coordinator)
       - Revalidates plans, runs nonblocking step scheduler
       - Drives 320x240 ILI9341 eye display
       - Coordinates phone sound readiness (STEP_PREPARE / STEP_READY)
                   | UART 115200 8N1 (ACTION,DURATION_MS)
                   v
       ARDUINO UNO-COMPATIBLE (Physical Execution)
       - Predefined deterministic movement functions
       - Ultrasonic + downward IR cliff checks + 600 ms link watchdog
       - ACK / DONE / INTERRUPTED feedback
```

| Path | Purpose |
|---|---|
| `protocol/` | Single versioned source of truth (`capabilities.v1.json`, JSON schemas, `protocol.md`, test fixtures) |
| `android/` | Kotlin + Jetpack Compose Android app (`minSdk 24`, `compileSdk 35`, `targetSdk 35`), Room DB, `MockRobotTransport`, `BleRobotTransport`, `GroqBehaviorPlanner` |
| `firmware/arduino/` | Uno-compatible sketch (`kribot_arduino.ino`), deterministic `protocol_core.{h,cpp}`, pin config, `platformio.ini`, and host C++ tests |
| `firmware/esp32/` | ESP32 BLE + TFT + UART coordinator (`kribot_esp32.ino`), `scheduler_core.{h,cpp}`, `platformio.ini`, and host C++ tests |
| `tools/` | `serial_harness.py` (dry-run by default) and `test_serial_harness.py` |

---

## 2. Environment, SDK & Pinned Dependencies

### Detected Host Environment
- **OS:** macOS (Apple Silicon)
- **Android SDK:** `$HOME/Library/Android/sdk` (`platforms/android-35`, `build-tools/34.0.0`, `36.0.0`, `36.1.0`, `platform-tools/adb`)
- **JDK used for Gradle:** Temurin 17 (`/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home`)
- **Connected Android phone at build time:** None attached via `adb devices -l`, so `minSdk = 24` (Android 7.0+) was chosen to support old Android phones cleanly.

Before installing on your phone, check its Android version and API level via USB debugging:

```bash
$HOME/Library/Android/sdk/platform-tools/adb devices -l
$HOME/Library/Android/sdk/platform-tools/adb shell getprop ro.build.version.release
$HOME/Library/Android/sdk/platform-tools/adb shell getprop ro.build.version.sdk
```

*(If your phone is Android 6.0 / API 23 or older, lower `minSdk` only after verifying Compose/OkHttp compatibility.)*

### Pinned Android Toolchain & Libraries (`android/build.gradle.kts`, `android/app/build.gradle.kts`)
- Gradle Wrapper: `8.9`
- Android Gradle Plugin: `8.7.3`
- Kotlin / Compose Compiler / Serialization: `2.0.21`
- KSP: `2.0.21-1.0.27`
- `androidx.core:core-ktx:1.13.1`
- `androidx.activity:activity-compose:1.9.2`
- `androidx.lifecycle:lifecycle-runtime-ktx:2.8.7`, `lifecycle-runtime-compose:2.8.7`, `lifecycle-viewmodel-compose:2.8.7`
- `androidx.compose.ui:ui:1.7.2`, `androidx.compose.material3:material3:1.3.0`, `androidx.compose.foundation:foundation:1.7.2`
- `androidx.room:room-runtime:2.6.1`, `room-ktx:2.6.1`, `room-compiler:2.6.1`
- `com.squareup.okhttp3:okhttp:4.12.0`
- `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1`, `kotlinx-coroutines-android:1.10.1`
- `org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3`
- Test: `junit:junit:4.13.2`, `kotlinx-coroutines-test:1.10.1`, `com.squareup.okhttp3:mockwebserver:4.12.0`

---

## 3. Build, Test & Install Instructions

### Android App & Unit/Integration Tests
```bash
cd android
export JAVA_HOME="/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home"

# Run all JVM unit & integration tests
./gradlew testDebugUnitTest

# Build debug APK (android/app/build/outputs/apk/debug/app-debug.apk)
./gradlew assembleDebug
```

### Install & Launch on Connected Android Phone
1. Enable **Developer Options** and **USB Debugging** on the Android phone and connect via USB.
2. Verify device authorization:
   ```bash
   $HOME/Library/Android/sdk/platform-tools/adb devices -l
   ```
3. Install and start the app:
   ```bash
   $HOME/Library/Android/sdk/platform-tools/adb install -r android/app/build/outputs/apk/debug/app-debug.apk
   $HOME/Library/Android/sdk/platform-tools/adb shell am start -n com.kribot.companion/.MainActivity
   ```

### Firmware Host C++ Tests
*(Verified with `clang++`; Arduino IDE / PlatformIO can flash `kribot_arduino.ino` and `kribot_esp32.ino` when boards arrive.)*
```bash
clang++ -std=c++11 -Wall -Wextra -Werror \
  firmware/arduino/kribot_arduino/protocol_core.cpp \
  firmware/arduino/tests/test_arduino_core.cpp -o /tmp/test_arduino_core && /tmp/test_arduino_core

clang++ -std=c++11 -Wall -Wextra -Werror \
  firmware/esp32/kribot_esp32/scheduler_core.cpp \
  firmware/esp32/tests/test_esp32_core.cpp -o /tmp/test_esp32_core && /tmp/test_esp32_core
```

### Python Serial Bench Harness
```bash
python3 -m unittest discover -s tools -p "test_*.py" -v
python3 tools/serial_harness.py            # Safe dry-run (default)
python3 tools/serial_harness.py --mock-sim # Simulated Arduino loopback
```

---

## 4. Groq API Setup & Quota Defaults

- Model: `openai/gpt-oss-20b` via HTTPS `POST https://api.groq.com/openai/v1/chat/completions` with `response_format.type = "json_schema"` (`strict = true`).
- In the app's **Settings & Log** tab:
  1. Paste your Groq API key (`gsk_...`) and tap **Save Key** (encrypted with AES-256-GCM in `AndroidKeyStore`; never logged or included in prompts).
  2. Tap **Test Conn** to verify connectivity.
  3. Toggle **Use Live Groq API** (and **Consent to send transcripts to Groq** if enabling opt-in autonomous check-ins).
- Without a key (or offline), `FakeBehaviorPlanner` runs locally so all dashboard features remain usable.
- Conservative local quota defaults: **6 requests/min** and **80 requests/day**, reserving **15/day** and **2/min** for direct user requests, plus >=60 s cooldown on opt-in autonomous consults.

---

## 5. No-Hardware Demo Script (Android Phone Only)

1. Launch **Kribot Companion**. Verify top bar shows `MOCK • CONNECTED • DISARMED` and the `320×240` black eye viewport blinks gently.
2. Tap **ARM** in the top safety bar (status turns green `ARMED`).
3. Tap **Demo: Cat** (or type `act like a cat` and tap **Send**):
   - Observe the validated behavior plan JSON (`NOD` + `WIGGLE` + `STOP`), curious/happy eyes, and synthesized `QUESTION_CHIRP` + `PURR` sounds via `AudioTrack`.
4. Type `fetch water` and tap **Send**:
   - Observe stationary `CONFUSED` / `SAD` eyes and `REFUSAL_CHIRP` — no invented capability.
5. Tap **Teach** (or send `when I say potato, dance`):
   - Open the **Memory** tab → inspect the pending routine candidate → tap **Approve**.
   - Type `Potato!` and tap **Send** → local `LocalBehaviorEngine` matches the approved exact trigger without calling any LLM and executes the routine.
6. Open the **Hardware** tab, drag the **Ultrasonic Distance** slider below `20 cm` (e.g., `12 cm`), then tap `FORWARD (Sim)` in **Controls** (or trigger an obstacle mid-step):
   - Observe immediate `OBSTACLE` abort, `SURPRISED` eyes, `FAULT_LATCHED` state, and refusal to re-arm until distance returns above `20 cm`.
7. Tap the persistent red **STOP** button at any time to verify immediate audio cancellation, plan abort, and disarming.

---

## 6. Hardware Verification & Pre-Energize Checklist (For M5–M6)

Do **not** energize motors or flash hardware automatically until these gates are manually verified:

- [ ] **Android phone OS/API check:** Confirm connected phone's `ro.build.version.sdk >= 24`, BLE support, and battery/discharge behavior on the power bank.
- [ ] **Electrical & power budget:** Identify exact Roboinco/RoboIndia motor shield V1.0 driver IC, enable pins, truth table, motor nominal/stall current, servo peak current, and two-port USB-A power bank simultaneous 5 V output rating. Do not power motors through Arduino's USB polyfuse or solderless breadboard.
- [ ] **Power bank disconnect check:** Verify the power bank's button actually cuts output (software `STOP` is not a physical power disconnect).
- [ ] **UART level shifting:** Verify crossed RX/TX (`ESP32 GPIO16/17` ↔ `Arduino D0/D1`) via a bidirectional push-pull `3.3 V / 5 V` level shifter with common ground; disconnect ESP32 UART when uploading sketches over Uno USB.
- [ ] **Bench tests (wheels raised):** Verify `PING/PONG`, motor direction polarity, `50 ms` reversal dead-time, servo safe limits (`80°–100°`, neutral `90°`), downward IR cliff polarity (`D10`), and HC-SR04 timeout/stopping latency (`<= 20 cm` threshold).
- [ ] **Gated actions:** `BACKWARD`, `TURN_LEFT`, `TURN_RIGHT`, `WIGGLE`, `SHAKE`, and `DANCE` remain disabled in `realDefault()` until rear/turning safety is validated.

---

## 7. Known Limitations & Verification Status

See `protocol/protocol.md` for full wire specs and error codes.

### Verified in This Environment (Executed & Passing)
- **Android Debug APK (`./gradlew assembleDebug`):** `BUILD SUCCESSFUL`, produced `android/app/build/outputs/apk/debug/app-debug.apk` (10 MB).
- **Android JVM Unit & Integration Tests (`./gradlew testDebugUnitTest`):** **26 / 26 tests passed** (0 failures, 0 skipped) across 9 suites:
  - `ProtocolRegistryConsistencyTest` (1)
  - `PlanValidatorTest` (4)
  - `TriggerAndPersonalityTest` (4)
  - `QuotaTrackerTest` (2)
  - `SoundSynthesizerTest` (1)
  - `BleFrameCodecTest` (2)
  - `GroqBehaviorPlannerTest` with `MockWebServer` (3)
  - `MockRobotTransportTest` with deterministic virtual scheduler (5)
  - `RobotControllerIntegrationTest` end-to-end demo, STOP/429, and live Groq key activation flows (4)
- **Android Emulator (`Medium_Phone_API_36.1`, `emulator-5554`):** Verified clean launch (`0` `AndroidRuntime:E` errors), `320×240` animated eye preview, `ARM`/`STOP`, `Demo: Cat`, `Teach` (`"potato"`) + Memory approval + local routine replay (`DANCE` / `EXCITED`), and `< 20 cm` simulated obstacle fault (`FAULT_LATCHED` + `SURPRISED` eyes + disabled movement controls).
- **Real Arduino Uno AVR Build (`arduino-cli compile --fqbn arduino:avr:uno`):** Compiled `firmware/arduino/kribot_arduino/kribot_arduino.ino` cleanly (`9338 bytes` / 28% of 32,256 B flash; `907 bytes` / 44% of 2,048 B SRAM).
- **Coupled ESP32 ↔ Arduino HIL Simulator (`tools/hardware_sim.cpp`):** Compiled with `clang++ -std=c++11 -Wall -Wextra -Werror` and passed all 7 scenarios against a 1 ms 2D robot physics/sensor plant (chunked BLE handshake, multi-step `NOD` + `FORWARD` + `RESET_HEAD` motion, dynamic obstacle detection in `25 ms` with fault latch, cliff detection, urgent BLE `STOP`, audio/ACK timeouts, and phone heartbeat loss).
  ```bash
  clang++ -std=c++11 -Wall -Wextra -Werror \
    firmware/arduino/kribot_arduino/protocol_core.cpp \
    firmware/esp32/kribot_esp32/scheduler_core.cpp \
    tools/hardware_sim.cpp -o /tmp/hardware_sim && /tmp/hardware_sim
  ```
- **Standalone C++ Core Tests:** `test_arduino_core.cpp` and `test_esp32_core.cpp` both passed with `-Wall -Wextra -Werror`.
- **Python Serial Bench Harness (`python3 -m unittest discover -s tools -p "test_*.py" -v`):** 3 / 3 tests passed (`OK`), plus `serial_harness.py` dry-run and `--mock-sim` verified.

### Not Yet Executed (Requires Physical Hardware / Live Services)
- **Physical Android phone run:** Speaker `AudioTrack` output, physical microphone `SpeechRecognizer`, real BLE GATT scanning, and your phone's battery/discharge behavior still need verification on the physical phone.
- **Live Groq API check:** `GroqBehaviorPlanner` was verified against `MockWebServer` rather than a live Groq account key.
- **ESP32 toolchain compile & physical hardware integration (M5–M6):** `esp32` Arduino board core / `Adafruit_ILI9341` were not installed locally; flashing `.ino` sketches, ILI9341 SPI rendering, physical BLE ↔ UART stop latency, and raised-wheel / floor tests remain until hardware arrives.
- **Vision (M7) & Wake-Word:** `VisionSource` is currently a disabled stub (`DisabledVisionSource`) ready for CameraX + ML Kit integration; speech input uses `SpeechRecognizer` push-to-listen (continuous wake-word is not enabled).
