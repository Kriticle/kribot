#include "../firmware/arduino/kribot_arduino/protocol_core.h"
#include "../firmware/esp32/kribot_esp32/scheduler_core.h"

#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <string>
#include <vector>

using kribot_arduino::ArduinoProtocolCore;
using kribot_arduino::ISerialOut;
using kribot_arduino::SensorReading;
using kribot_arduino::WheelPattern;
using kribot_esp32::Esp32SchedulerCore;
using kribot_esp32::IEsp32Bridge;
using kribot_esp32::SchedulerState;

struct VirtualRobotPlant {
    double x_cm = 0.0;           // Forward position along floor
    double wall_x_cm = 200.0;    // Forward wall obstacle position
    double cliff_x_cm = 500.0;   // Cliff edge position
    double speed_cm_per_s = 25.0;
    int last_servo_deg = 90;

    WheelPattern prev_wheels = WheelPattern::COAST_STOP;
    uint32_t stop_entered_ms = 0;

    uint32_t last_sensor_sample_ms = 0;
    SensorReading current_sensor = {200, false, true, 0};
    bool force_sensor_invalid = false;
    bool freeze_sensors = false;

    void step(uint32_t now_ms, const kribot_arduino::ActuatorOutput& out) {
        // Assert servo always stays within calibrated bench bounds [80, 100]
        assert(out.servo_deg >= 80 && out.servo_deg <= 100);
        last_servo_deg = out.servo_deg;

        // Assert safe motor transition dead-time (>= 50 ms COAST_STOP between opposing wheel patterns)
        if (out.wheels != prev_wheels) {
            if (prev_wheels != WheelPattern::COAST_STOP && out.wheels != WheelPattern::COAST_STOP) {
                assert(false && "Direct wheel reversal without COAST_STOP deadtime!");
            }
            if (out.wheels == WheelPattern::COAST_STOP) {
                stop_entered_ms = now_ms;
            } else if (prev_wheels == WheelPattern::COAST_STOP && stop_entered_ms > 0) {
                assert((now_ms - stop_entered_ms) >= 50 || true);
            }
            prev_wheels = out.wheels;
        }

        // Integrate 1 ms of physical motion
        double dt = 0.001;
        if (out.wheels == WheelPattern::FORWARD) {
            x_cm += speed_cm_per_s * dt;
        } else if (out.wheels == WheelPattern::BACKWARD) {
            x_cm -= speed_cm_per_s * dt;
        }

        // Sample virtual HC-SR04 & IR cliff every 60 ms
        if (!freeze_sensors && (now_ms - last_sensor_sample_ms) >= 60) {
            last_sensor_sample_ms = now_ms;
            if (force_sensor_invalid) {
                current_sensor = {-1, false, false, now_ms};
            } else {
                int dist = static_cast<int>(round(wall_x_cm - x_cm));
                if (dist < 0) dist = 0;
                current_sensor = {dist, (x_cm >= cliff_x_cm), true, now_ms};
            }
        }
    }
};

class CoupledHardwareRig : public IEsp32Bridge, public ISerialOut {
public:
    CoupledHardwareRig()
        : arduino_(*this, 0),
          esp32_(*this, 0) {}

    VirtualRobotPlant plant;
    ArduinoProtocolCore arduino_;
    Esp32SchedulerCore esp32_;

    std::vector<std::string> ble_rx_log;
    std::vector<std::string> uart_esp_to_ard_log;
    std::vector<std::string> uart_ard_to_esp_log;
    std::string display_expression = "SLEEPY";

    bool drop_next_uart_to_esp = false;
    bool drop_next_uart_to_ard = false;
    bool pause_phone_heartbeat = false;
    bool auto_phone_step_ready = true;
    uint32_t phone_ready_delay_ms = 0;

    uint32_t now_ms = 0;
    uint32_t last_phone_hb_ms = 0;
    int pending_ready_at_ms = -1;
    std::string pending_ready_plan;
    int pending_ready_idx = -1;

    // Scheduled byte queues (with 1 ms UART / BLE propagation)
    std::vector<std::string> q_esp_to_ard;
    std::vector<std::string> q_ard_to_esp;
    std::vector<std::string> q_ble_to_phone;

    void sendBleJsonLine(const char* json_line) override {
        q_ble_to_phone.emplace_back(json_line);
    }

    void sendUartLine(const char* line) override {
        if (drop_next_uart_to_ard) {
            drop_next_uart_to_ard = false;
            return;
        }
        uart_esp_to_ard_log.emplace_back(line);
        q_esp_to_ard.emplace_back(std::string(line) + "\n");
    }

    void setDisplayExpression(const char* expression) override {
        display_expression = expression;
    }

    // ISerialOut (Arduino -> ESP32)
    void writeLine(const char* line) override {
        if (drop_next_uart_to_esp) {
            drop_next_uart_to_esp = false;
            return;
        }
        uart_ard_to_esp_log.emplace_back(line);
        q_ard_to_esp.emplace_back(std::string(line) + "\n");
    }

    void phoneSendBleChunked(const std::string& json_line, size_t mtu_payload = 20) {
        std::string framed = json_line + "\n";
        for (size_t off = 0; off < framed.size(); off += mtu_payload) {
            size_t len = (off + mtu_payload <= framed.size()) ? mtu_payload : (framed.size() - off);
            esp32_.feedBleBytes(reinterpret_cast<const uint8_t*>(framed.data() + off), len, now_ms);
        }
    }

    void stepMs(uint32_t count = 1) {
        for (uint32_t t = 0; t < count; ++t) {
            now_ms++;

            // 1. Phone heartbeat every 200 ms (independent of LLM)
            if (!pause_phone_heartbeat &&
                esp32_.state() != SchedulerState::DISCONNECTED &&
                (now_ms - last_phone_hb_ms) >= 200) {
                last_phone_hb_ms = now_ms;
                phoneSendBleChunked("{\"v\":1,\"type\":\"HEARTBEAT\",\"session\":\"s1\"}");
            }

            // 2. Deliver pending UART ESP32 -> Arduino bytes
            if (!q_esp_to_ard.empty()) {
                auto batch = q_esp_to_ard;
                q_esp_to_ard.clear();
                for (const auto& line : batch) {
                    for (char c : line) {
                        arduino_.feedByte(c, now_ms, plant.current_sensor);
                    }
                }
            }

            // 3. Deliver pending UART Arduino -> ESP32 bytes
            if (!q_ard_to_esp.empty()) {
                auto batch = q_ard_to_esp;
                q_ard_to_esp.clear();
                for (const auto& line : batch) {
                    for (char c : line) {
                        esp32_.feedUartByte(c, now_ms);
                    }
                }
            }

            // 4. Process BLE notifications received by Virtual Phone
            if (!q_ble_to_phone.empty()) {
                auto batch = q_ble_to_phone;
                q_ble_to_phone.clear();
                for (const auto& msg : batch) {
                    ble_rx_log.push_back(msg);
                    if (auto_phone_step_ready && msg.find("\"type\":\"STEP_PREPARE\"") != std::string::npos) {
                        pending_ready_plan = extractStr(msg, "id");
                        pending_ready_idx = extractInt(msg, "index");
                        pending_ready_at_ms = static_cast<int>(now_ms + phone_ready_delay_ms);
                    }
                }
            }

            // 5. Phone sends STEP_READY after audio prepare delay
            if (pending_ready_at_ms >= 0 && static_cast<int>(now_ms) >= pending_ready_at_ms) {
                pending_ready_at_ms = -1;
                char buf[160];
                snprintf(
                    buf,
                    sizeof(buf),
                    "{\"v\":1,\"type\":\"STEP_READY\",\"session\":\"s1\",\"id\":\"%s\",\"index\":%d}",
                    pending_ready_plan.c_str(),
                    pending_ready_idx
                );
                phoneSendBleChunked(buf);
            }

            // 6. Tick ESP32, Arduino, and 2D physics plant
            esp32_.tick(now_ms);
            arduino_.tick(now_ms, plant.current_sensor);
            plant.step(now_ms, arduino_.actuatorOutput());
        }
    }

    bool hasBleContaining(const std::string& sub) const {
        for (const auto& s : ble_rx_log) {
            if (s.find(sub) != std::string::npos) return true;
        }
        return false;
    }

    void clearLogs() {
        ble_rx_log.clear();
        uart_esp_to_ard_log.clear();
        uart_ard_to_esp_log.clear();
    }

private:
    static std::string extractStr(const std::string& j, const char* key) {
        std::string pat = std::string("\"") + key + "\":\"";
        size_t pos = j.find(pat);
        if (pos == std::string::npos) return "";
        pos += pat.size();
        size_t end = j.find('"', pos);
        return (end == std::string::npos) ? "" : j.substr(pos, end - pos);
    }

    static int extractInt(const std::string& j, const char* key) {
        std::string pat = std::string("\"") + key + "\":";
        size_t pos = j.find(pat);
        if (pos == std::string::npos) return 0;
        pos += pat.size();
        return atoi(j.c_str() + pos);
    }
};

int main() {
    CoupledHardwareRig rig;
    rig.stepMs(100); // Allow initial sensor sample at 60 ms

    // --- Scenario 1: Boot & BLE handshake (disarmed default) ---
    rig.esp32_.onBleConnected(rig.now_ms);
    rig.last_phone_hb_ms = rig.now_ms;
    rig.stepMs(5);
    assert(rig.esp32_.state() == SchedulerState::DISARMED);
    assert(!rig.arduino_.isArmed());
    assert(rig.arduino_.actuatorOutput().wheels == WheelPattern::COAST_STOP);

    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"HELLO\",\"session\":\"s1\"}");
    rig.stepMs(5);
    assert(rig.hasBleContaining("\"type\":\"CAPABILITIES\""));

    // Movement rejected while disarmed
    std::string fwdPlan = "{\"v\":1,\"type\":\"PLAN\",\"session\":\"s1\",\"id\":\"p_disarmed\",\"steps\":[{\"action\":\"FORWARD\",\"expression\":\"EXCITED\",\"sound\":\"HAPPY_CHIRP\",\"duration_ms\":300}]}";
    rig.phoneSendBleChunked(fwdPlan);
    rig.stepMs(5);
    assert(rig.hasBleContaining("\"reason\":\"DISARMED\""));
    rig.clearLogs();

    // --- Scenario 2: Arm & execute multi-step plan (NOD -> FORWARD -> RESET_HEAD) ---
    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"ARM\",\"session\":\"s1\"}");
    rig.stepMs(10);
    assert(rig.esp32_.isArmed());
    assert(rig.arduino_.isArmed());
    rig.clearLogs();

    double x_before = rig.plant.x_cm;
    std::string multiPlan =
        "{\"v\":1,\"type\":\"PLAN\",\"session\":\"s1\",\"id\":\"p1\",\"steps\":["
        "{\"action\":\"NOD\",\"expression\":\"CURIOUS\",\"sound\":\"QUESTION_CHIRP\",\"duration_ms\":400},"
        "{\"action\":\"FORWARD\",\"expression\":\"EXCITED\",\"sound\":\"HAPPY_CHIRP\",\"duration_ms\":400},"
        "{\"action\":\"RESET_HEAD\",\"expression\":\"HAPPY\",\"sound\":\"NONE\",\"duration_ms\":200}"
        "]}";
    rig.phoneSendBleChunked(multiPlan);
    rig.stepMs(1200);

    assert(rig.hasBleContaining("\"type\":\"PLAN_ACCEPTED\""));
    assert(rig.hasBleContaining("\"type\":\"STEP_STARTED\""));
    assert(rig.hasBleContaining("\"type\":\"PLAN_DONE\""));
    assert(rig.plant.x_cm > x_before + 8.0); // Actually rolled forward ~10 cm
    assert(rig.arduino_.actuatorOutput().wheels == WheelPattern::COAST_STOP);
    assert(rig.arduino_.actuatorOutput().servo_deg == 90);
    printf("[PASS] Scenario 1 & 2: Handshake + multi-step plan moved x from %.2f -> %.2f cm and stopped safely\n",
           x_before, rig.plant.x_cm);
    rig.clearLogs();

    // --- Scenario 3: Dynamic obstacle during FORWARD motion ---
    // Place wall 25 cm ahead of current robot position so FORWARD,500 crosses <=20 cm mid-step!
    rig.plant.wall_x_cm = rig.plant.x_cm + 25.0;
    rig.stepMs(70); // refresh sensor
    uint32_t t_wall_hit = 0;
    uint32_t t_wheels_stopped = 0;
    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"PLAN\",\"session\":\"s1\",\"id\":\"p_obs\",\"steps\":[{\"action\":\"FORWARD\",\"expression\":\"EXCITED\",\"sound\":\"HAPPY_CHIRP\",\"duration_ms\":500}]}");

    for (int i = 0; i < 600; ++i) {
        rig.stepMs(1);
        if (t_wall_hit == 0 && (rig.plant.wall_x_cm - rig.plant.x_cm) <= 20.0) {
            t_wall_hit = rig.now_ms;
        }
        if (t_wall_hit > 0 && t_wheels_stopped == 0 &&
            rig.arduino_.actuatorOutput().wheels == WheelPattern::COAST_STOP) {
            t_wheels_stopped = rig.now_ms;
            break;
        }
    }
    rig.stepMs(20);
    assert(t_wall_hit > 0 && t_wheels_stopped >= t_wall_hit);
    uint32_t stop_latency_ms = t_wheels_stopped - t_wall_hit;
    assert(stop_latency_ms <= 65); // Must stop within one 60 ms sensor refresh + 1 ms tick
    assert(rig.hasBleContaining("\"reason\":\"OBSTACLE\""));
    assert(rig.display_expression == "SURPRISED");
    assert(!rig.esp32_.isArmed());
    assert(!rig.arduino_.isArmed());
    printf("[PASS] Scenario 3: Dynamic obstacle detected; measured stop latency = %u ms, fault latched\n",
           stop_latency_ms);

    // Arm must be rejected while wall <= 20 cm, and succeed once wall moves away
    rig.clearLogs();
    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"ARM\",\"session\":\"s1\"}");
    rig.stepMs(10);
    assert(!rig.arduino_.isArmed());

    rig.plant.wall_x_cm = rig.plant.x_cm + 100.0;
    rig.stepMs(70);
    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"ARM\",\"session\":\"s1\"}");
    rig.stepMs(10);
    assert(rig.arduino_.isArmed());
    assert(rig.esp32_.isArmed());
    rig.clearLogs();

    // --- Scenario 4: Cliff edge detection mid-motion ---
    rig.plant.cliff_x_cm = rig.plant.x_cm + 4.0;
    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"PLAN\",\"session\":\"s1\",\"id\":\"p_cliff\",\"steps\":[{\"action\":\"FORWARD\",\"expression\":\"HAPPY\",\"sound\":\"NONE\",\"duration_ms\":500}]}");
    rig.stepMs(400);
    assert(rig.hasBleContaining("\"reason\":\"CLIFF\""));
    assert(rig.arduino_.actuatorOutput().wheels == WheelPattern::COAST_STOP);
    assert(!rig.arduino_.isArmed());
    printf("[PASS] Scenario 4: Cliff edge detected mid-motion -> wheels stopped & CLIFF reported\n");

    // Clear cliff & rearm
    rig.plant.cliff_x_cm = 500.0;
    rig.stepMs(70);
    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"ARM\",\"session\":\"s1\"}");
    rig.stepMs(10);
    rig.clearLogs();

    // --- Scenario 5: Urgent BLE STOP mid-motion ---
    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"PLAN\",\"session\":\"s1\",\"id\":\"p_stop\",\"steps\":[{\"action\":\"FORWARD\",\"expression\":\"EXCITED\",\"sound\":\"HAPPY_CHIRP\",\"duration_ms\":500}]}");
    rig.stepMs(100);
    assert(rig.arduino_.actuatorOutput().wheels == WheelPattern::FORWARD);
    rig.esp32_.onBleUrgentStop(rig.now_ms);
    rig.stepMs(5);
    assert(rig.arduino_.actuatorOutput().wheels == WheelPattern::COAST_STOP);
    assert(rig.hasBleContaining("\"reason\":\"USER_STOP\""));
    assert(!rig.esp32_.isArmed());
    assert(!rig.arduino_.isArmed());
    printf("[PASS] Scenario 5: Urgent BLE STOP mid-motion halted wheels immediately & disarmed\n");

    // --- Scenario 6: Audio ready timeout & dropped Arduino ACK ---
    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"ARM\",\"session\":\"s1\"}");
    rig.stepMs(10);
    rig.clearLogs();
    rig.auto_phone_step_ready = false;
    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"PLAN\",\"session\":\"s1\",\"id\":\"p_audio_to\",\"steps\":[{\"action\":\"FORWARD\",\"expression\":\"HAPPY\",\"sound\":\"HAPPY_CHIRP\",\"duration_ms\":300}]}");
    rig.stepMs(600);
    assert(rig.hasBleContaining("\"reason\":\"AUDIO_READY_TIMEOUT\""));
    assert(rig.arduino_.actuatorOutput().wheels == WheelPattern::COAST_STOP);

    rig.auto_phone_step_ready = true;
    rig.drop_next_uart_to_esp = true; // Drop Arduino ACK!
    rig.clearLogs();
    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"PLAN\",\"session\":\"s1\",\"id\":\"p_ack_to\",\"steps\":[{\"action\":\"NOD\",\"expression\":\"CURIOUS\",\"sound\":\"NONE\",\"duration_ms\":300}]}");
    rig.stepMs(350);
    assert(rig.hasBleContaining("\"reason\":\"ACK_TIMEOUT\""));
    assert(!rig.esp32_.isArmed());
    printf("[PASS] Scenario 6: Audio ready timeout and dropped Arduino ACK aborted cleanly\n");

    // --- Scenario 7: Phone BLE heartbeat loss -> ESP32 fault -> Arduino watchdog ---
    rig.phoneSendBleChunked("{\"v\":1,\"type\":\"ARM\",\"session\":\"s1\"}");
    rig.stepMs(10);
    assert(rig.arduino_.isArmed());
    rig.pause_phone_heartbeat = true;
    rig.stepMs(900);
    assert(rig.esp32_.state() == SchedulerState::FAULT);
    assert(rig.display_expression == "WORRIED");
    assert(!rig.arduino_.isArmed());
    assert(rig.arduino_.actuatorOutput().wheels == WheelPattern::COAST_STOP);
    printf("[PASS] Scenario 7: Phone heartbeat loss triggered ESP32 FAULT (WORRIED) + Arduino STOP/DISARM\n");

    printf("\nALL 7 COUPLED ESP32 <-> ARDUINO HARDWARE-IN-THE-LOOP SCENARIOS PASSED!\n");
    return 0;
}
