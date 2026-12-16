#ifndef KRIBOT_ARDUINO_PROTOCOL_CORE_H
#define KRIBOT_ARDUINO_PROTOCOL_CORE_H

#include <stdint.h>
#include <stddef.h>

namespace kribot_arduino {

static const size_t MAX_LINE_BYTES = 64;
static const int OBSTACLE_THRESHOLD_CM = 20;
static const uint32_t SENSOR_FRESHNESS_MS = 150;
static const uint32_t LINK_WATCHDOG_MS = 600;
static const uint32_t MOTOR_DEADTIME_MS = 50;

enum class FirmwareState : uint8_t {
    DISARMED = 0,
    IDLE,
    RUNNING,
    FAULT
};

enum class ActionType : uint8_t {
    NONE = 0,
    STOP,
    FORWARD,
    BACKWARD,
    TURN_LEFT,
    TURN_RIGHT,
    WIGGLE,
    SHAKE,
    DANCE,
    NOD,
    LOOK_UP,
    LOOK_DOWN,
    RESET_HEAD
};

enum class WheelPattern : uint8_t {
    COAST_STOP = 0,
    FORWARD,
    BACKWARD,
    LEFT_TURN,
    RIGHT_TURN
};

struct SensorReading {
    int distance_cm;
    bool cliff_detected;
    bool valid;
    uint32_t updated_ms;
};

struct ActuatorOutput {
    WheelPattern wheels;
    int servo_deg;
    bool servo_hold;
};

struct ActionSpec {
    const char* name;
    ActionType type;
    uint32_t min_ms;
    uint32_t max_ms;
    bool real_enabled;
    bool uses_wheels;
    bool uses_servo;
};

class ISerialOut {
public:
    virtual ~ISerialOut() {}
    virtual void writeLine(const char* line) = 0;
};

class ArduinoProtocolCore {
public:
    explicit ArduinoProtocolCore(ISerialOut& out, uint32_t now_ms = 0);

    void feedByte(char c, uint32_t now_ms, const SensorReading& sensors);
    void tick(uint32_t now_ms, const SensorReading& sensors);

    FirmwareState state() const { return state_; }
    ActionType activeAction() const { return active_action_; }
    const ActuatorOutput& actuatorOutput() const { return output_; }
    bool isArmed() const { return state_ == FirmwareState::IDLE || state_ == FirmwareState::RUNNING; }

    void setActionEnabled(ActionType action, bool enabled);
    bool isActionEnabled(ActionType action) const;

    static const char* actionName(ActionType type);
    static const ActionSpec* findActionSpec(const char* name);

private:
    ISerialOut& out_;
    FirmwareState state_;
    ActionType active_action_;
    uint32_t action_start_ms_;
    uint32_t action_duration_ms_;
    uint32_t last_link_ms_;

    WheelPattern desired_wheels_;
    WheelPattern current_wheels_;
    uint32_t deadtime_until_ms_;
    ActuatorOutput output_;

    char line_buf_[MAX_LINE_BYTES];
    size_t line_len_;
    bool overflow_discard_;

    bool enabled_overrides_[13];

    void handleLine(const char* line, uint32_t now_ms, const SensorReading& sensors);
    void handleStopCommand(uint32_t now_ms);
    void handleActionCommand(const char* name, uint32_t duration_ms, uint32_t now_ms, const SensorReading& sensors);
    bool checkSafetyForAction(ActionType action, uint32_t now_ms, const SensorReading& sensors, const char** out_reason) const;
    void applyWheelPattern(WheelPattern desired, uint32_t now_ms);
    void updateActionMotion(uint32_t elapsed_ms, uint32_t now_ms);
    void stopWheelsImmediate();
    void enterFault(const char* reason, bool emit_interrupted);
    void emitReply2(const char* prefix, const char* mid);
    void emitReply3(const char* prefix, const char* mid, const char* tail);
    void emitSensors(const SensorReading& sensors);

    static bool parseStrictUint32(const char* s, uint32_t* out);
};

} // namespace kribot_arduino

#endif
