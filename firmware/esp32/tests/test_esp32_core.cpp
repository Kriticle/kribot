#include "../kribot_esp32/scheduler_core.h"
#include <assert.h>
#include <stdio.h>
#include <string>
#include <vector>

using namespace kribot_esp32;

class MockEsp32Bridge : public IEsp32Bridge {
public:
    std::vector<std::string> bleLines;
    std::vector<std::string> uartLines;
    std::string lastExpr;

    void sendBleJsonLine(const char* json_line) override { bleLines.emplace_back(json_line); }
    void sendUartLine(const char* line) override { uartLines.emplace_back(line); }
    void setDisplayExpression(const char* expression) override { lastExpr = expression; }

    void clear() {
        bleLines.clear();
        uartLines.clear();
    }
    bool hasBleContaining(const std::string& sub) const {
        for (const auto& s : bleLines) {
            if (s.find(sub) != std::string::npos) return true;
        }
        return false;
    }
    bool hasUart(const std::string& exact) const {
        for (const auto& s : uartLines) {
            if (s == exact) return true;
        }
        return false;
    }
};

static void feedBle(Esp32SchedulerCore& sched, const std::string& msg, uint32_t now_ms, size_t chunk_sz = 19) {
    for (size_t off = 0; off < msg.size(); off += chunk_sz) {
        size_t len = (off + chunk_sz <= msg.size()) ? chunk_sz : (msg.size() - off);
        sched.feedBleBytes(reinterpret_cast<const uint8_t*>(msg.data() + off), len, now_ms);
    }
}

static void feedUart(Esp32SchedulerCore& sched, const std::string& msg, uint32_t now_ms) {
    for (char c : msg) sched.feedUartByte(c, now_ms);
}

int main() {
    MockEsp32Bridge bridge;
    Esp32SchedulerCore sched(bridge, 1000);

    sched.onBleConnected(1000);
    assert(sched.state() == SchedulerState::DISARMED);

    // Fragmented HELLO -> CAPABILITIES
    feedBle(sched, "{\"v\":1,\"type\":\"HELLO\",\"session\":\"s1\"}\n", 1010);
    assert(bridge.hasBleContaining("\"type\":\"CAPABILITIES\""));
    bridge.clear();

    // ARM -> Arduino ARMED
    feedBle(sched, "{\"v\":1,\"type\":\"ARM\",\"session\":\"s1\"}\n", 1020);
    assert(bridge.hasUart("ARM"));
    feedUart(sched, "ARMED\n", 1030);
    assert(sched.isArmed());
    assert(sched.state() == SchedulerState::IDLE);
    bridge.clear();

    // Submit PLAN -> STEP_PREPARE -> STEP_READY -> UART NOD,500 -> ACK -> STEP_STARTED -> DONE -> PLAN_DONE
    std::string plan = "{\"v\":1,\"type\":\"PLAN\",\"session\":\"s1\",\"id\":\"p1\",\"steps\":[{\"action\":\"NOD\",\"expression\":\"CURIOUS\",\"sound\":\"QUESTION_CHIRP\",\"duration_ms\":500}]}\n";
    feedBle(sched, plan, 1040, 17);
    assert(bridge.hasBleContaining("\"type\":\"PLAN_ACCEPTED\""));
    assert(bridge.hasBleContaining("\"type\":\"STEP_PREPARE\""));
    assert(sched.state() == SchedulerState::PREPARING_STEP);
    bridge.clear();

    feedBle(sched, "{\"v\":1,\"type\":\"STEP_READY\",\"session\":\"s1\",\"id\":\"p1\",\"index\":0}\n", 1060);
    assert(bridge.hasUart("NOD,500"));
    assert(sched.state() == SchedulerState::WAIT_ARDUINO_ACK);

    feedUart(sched, "ACK,NOD\n", 1070);
    assert(bridge.hasBleContaining("\"type\":\"STEP_STARTED\""));
    assert(bridge.lastExpr == "CURIOUS");
    assert(sched.state() == SchedulerState::RUNNING_STEP);

    feedUart(sched, "DONE,NOD,TIME_ELAPSED\n", 1570);
    assert(bridge.hasBleContaining("\"type\":\"STEP_DONE\""));
    sched.tick(1575);
    assert(bridge.hasBleContaining("\"type\":\"PLAN_DONE\""));
    assert(sched.state() == SchedulerState::IDLE);
    bridge.clear();

    // Duplicate plan id rejected
    feedBle(sched, plan, 1600);
    assert(bridge.hasBleContaining("DUPLICATE_PLAN"));
    bridge.clear();

    // Urgent stop preempts running step and disarms
    std::string plan2 = "{\"v\":1,\"type\":\"PLAN\",\"session\":\"s1\",\"id\":\"p2\",\"steps\":[{\"action\":\"FORWARD\",\"expression\":\"EXCITED\",\"sound\":\"HAPPY_CHIRP\",\"duration_ms\":400}]}\n";
    feedBle(sched, plan2, 1610);
    feedBle(sched, "{\"v\":1,\"type\":\"STEP_READY\",\"session\":\"s1\",\"id\":\"p2\",\"index\":0}\n", 1620);
    feedUart(sched, "ACK,FORWARD\n", 1630);
    bridge.clear();

    sched.onBleUrgentStop(1650);
    assert(bridge.hasUart("STOP,0"));
    assert(bridge.hasUart("DISARM"));
    assert(bridge.hasBleContaining("USER_STOP"));
    assert(!sched.isArmed());

    // Phone heartbeat loss trips FAULT and issues STOP/DISARM
    sched.tick(2600);
    assert(sched.state() == SchedulerState::FAULT);

    printf("ALL ESP32 SCHEDULER CORE TESTS PASSED\n");
    return 0;
}
