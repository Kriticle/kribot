#ifndef KRIBOT_ESP32_SCHEDULER_CORE_H
#define KRIBOT_ESP32_SCHEDULER_CORE_H

#include <stdint.h>
#include <stddef.h>

namespace kribot_esp32 {

static const size_t MAX_BLE_MESSAGE_BYTES = 4096;
static const size_t MAX_UART_LINE_BYTES = 64;
static const size_t MAX_PLAN_STEPS = 6;
static const uint32_t MAX_STEP_DURATION_MS = 3000;
static const uint32_t MAX_AGGREGATE_DURATION_MS = 8000;

static const uint32_t FRAME_TIMEOUT_MS = 2000;
static const uint32_t STEP_READY_TIMEOUT_MS = 500;
static const uint32_t ARDUINO_ACK_TIMEOUT_MS = 250;
static const uint32_t ARDUINO_DONE_GRACE_MS = 300;
static const uint32_t PHONE_HEARTBEAT_TIMEOUT_MS = 700;
static const uint32_t ARDUINO_PING_INTERVAL_MS = 200;

enum class SchedulerState : uint8_t {
    DISCONNECTED = 0,
    DISARMED,
    IDLE,
    PREPARING_STEP,
    WAIT_ARDUINO_ACK,
    RUNNING_STEP,
    STEP_COMPLETE,
    FAULT
};

struct ScheduledStep {
    char action[20];
    char expression[20];
    char sound[24];
    uint32_t duration_ms;
};

class IEsp32Bridge {
public:
    virtual ~IEsp32Bridge() {}
    virtual void sendBleJsonLine(const char* json_line) = 0;
    virtual void sendUartLine(const char* line) = 0;
    virtual void setDisplayExpression(const char* expression) = 0;
};

class Esp32SchedulerCore {
public:
    explicit Esp32SchedulerCore(IEsp32Bridge& bridge, uint32_t now_ms = 0);

    void onBleConnected(uint32_t now_ms);
    void onBleDisconnected(uint32_t now_ms);
    void onBleUrgentStop(uint32_t now_ms);

    void feedBleBytes(const uint8_t* data, size_t len, uint32_t now_ms);
    void feedUartByte(char c, uint32_t now_ms);
    void tick(uint32_t now_ms);

    SchedulerState state() const { return state_; }
    bool isArmed() const { return armed_; }
    const char* currentSession() const { return session_id_; }
    const char* currentPlanId() const { return active_plan_id_; }

private:
    IEsp32Bridge& bridge_;
    SchedulerState state_;
    bool armed_;
    char session_id_[64];
    char active_plan_id_[64];
    char last_completed_plan_id_[64];

    ScheduledStep steps_[MAX_PLAN_STEPS];
    size_t step_count_;
    size_t current_step_index_;

    uint32_t state_entered_ms_;
    uint32_t last_phone_hb_ms_;
    uint32_t last_arduino_ping_ms_;

    char ble_buf_[MAX_BLE_MESSAGE_BYTES];
    size_t ble_len_;
    uint32_t ble_frame_start_ms_;
    bool ble_overflow_;

    char uart_buf_[MAX_UART_LINE_BYTES];
    size_t uart_len_;

    void handleBleJson(const char* json, uint32_t now_ms);
    void handleUartLine(const char* line, uint32_t now_ms);
    void startStepPrepare(uint32_t now_ms);
    void abortActivePlan(const char* reason, bool latch_fault, uint32_t now_ms);
    void emitBleError(const char* code, const char* reason);
    void emitCapabilities();
    void resetSessionData();

    static bool extractJsonString(const char* json, const char* key, char* out, size_t out_cap);
    static bool extractJsonInt(const char* json, const char* key, int* out);
    static bool parseStepsArray(const char* json, ScheduledStep* out_steps, size_t* out_count);
    static bool isActionAllowedDefault(const char* action);
    static bool isExpressionValid(const char* expr);
};

} // namespace kribot_esp32

#endif
