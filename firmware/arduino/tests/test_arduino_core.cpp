#include "../kribot_arduino/protocol_core.h"
#include <assert.h>
#include <stdio.h>
#include <string>
#include <vector>

using namespace kribot_arduino;

class MockSerialOut : public ISerialOut {
public:
    std::vector<std::string> lines;
    void writeLine(const char* line) override {
        lines.emplace_back(line);
    }
    void clear() { lines.clear(); }
    bool contains(const std::string& s) const {
        for (const auto& l : lines) {
            if (l == s) return true;
        }
        return false;
    }
};

static void sendCmd(ArduinoProtocolCore& core, const char* s, uint32_t now_ms, const SensorReading& sens) {
    for (const char* p = s; *p != '\0'; ++p) {
        core.feedByte(*p, now_ms, sens);
    }
}

int main() {
    MockSerialOut out;
    ArduinoProtocolCore core(out, 1000);
    SensorReading safeSensors = {85, false, true, 1000};

    // Boot state must be DISARMED and COAST_STOP
    assert(core.state() == FirmwareState::DISARMED);
    assert(core.actuatorOutput().wheels == WheelPattern::COAST_STOP);
    assert(core.actuatorOutput().servo_deg == 90);

    // PING does NOT arm by itself
    sendCmd(core, "PING\r\n", 1010, safeSensors);
    assert(out.contains("PONG"));
    assert(!core.isArmed());
    out.clear();

    // Movement rejected while disarmed
    sendCmd(core, "FORWARD,200\n", 1020, safeSensors);
    assert(out.contains("REJECTED,FORWARD,DISARMED"));
    out.clear();

    // Overlong line rejected and recovers on newline
    std::string tooLong(70, 'A');
    tooLong += "\n";
    sendCmd(core, tooLong.c_str(), 1030, safeSensors);
    assert(out.contains("ERROR,LINE_TOO_LONG"));
    out.clear();

    // Bad duration and unknown action rejected
    sendCmd(core, "ARM\n", 1040, safeSensors);
    assert(out.contains("ARMED"));
    out.clear();
    sendCmd(core, "FORWARD,900\n", 1050, safeSensors);
    assert(out.contains("REJECTED,FORWARD,BAD_DURATION"));
    sendCmd(core, "FLY,200\n", 1055, safeSensors);
    assert(out.contains("REJECTED,FLY,UNKNOWN_ACTION"));
    out.clear();

    // Fragmented command + busy rejection + STOP while busy
    sendCmd(core, "FORW", 1060, safeSensors);
    sendCmd(core, "ARD,300\n", 1070, safeSensors);
    assert(out.contains("ACK,FORWARD"));
    assert(core.state() == FirmwareState::RUNNING);
    assert(core.actuatorOutput().wheels == WheelPattern::FORWARD);
    out.clear();

    sendCmd(core, "NOD,500\n", 1100, safeSensors);
    assert(out.contains("REJECTED,NOD,BUSY"));
    out.clear();

    sendCmd(core, "STOP,0\n", 1120, safeSensors);
    assert(out.contains("ACK,STOP"));
    assert(core.actuatorOutput().wheels == WheelPattern::COAST_STOP);
    assert(core.state() == FirmwareState::IDLE);
    out.clear();

    // Obstacle mid-action interrupts & latches FAULT
    safeSensors.updated_ms = 1200;
    sendCmd(core, "FORWARD,400\n", 1200, safeSensors);
    assert(out.contains("ACK,FORWARD"));
    out.clear();
    SensorReading obstacle = {15, false, true, 1250};
    core.tick(1260, obstacle);
    assert(out.contains("INTERRUPTED,FORWARD,OBSTACLE"));
    assert(core.state() == FirmwareState::FAULT);
    assert(core.actuatorOutput().wheels == WheelPattern::COAST_STOP);
    out.clear();

    // Rearm after safe sensors return & check completion DONE
    safeSensors.updated_ms = 1400;
    sendCmd(core, "ARM\n", 1400, safeSensors);
    assert(out.contains("ARMED"));
    out.clear();
    sendCmd(core, "NOD,300\n", 1410, safeSensors);
    assert(out.contains("ACK,NOD"));
    out.clear();
    safeSensors.updated_ms = 1750;
    core.tick(1750, safeSensors);
    assert(out.contains("DONE,NOD,TIME_ELAPSED"));
    out.clear();

    // Link watchdog expiry latches FAULT
    core.tick(2500, safeSensors);
    assert(core.state() == FirmwareState::FAULT);
    assert(out.contains("ERROR,WATCHDOG_TIMEOUT"));

    printf("ALL ARDUINO PROTOCOL CORE TESTS PASSED\n");
    return 0;
}
