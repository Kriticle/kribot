#include "protocol_core.h"
#include <stdio.h>
#include <string.h>

namespace kribot_arduino {

static const ActionSpec kSpecs[] = {
    {"STOP",       ActionType::STOP,       0,   3000, true,  false, false},
    {"FORWARD",    ActionType::FORWARD,    100, 500,  true,  true,  false},
    {"BACKWARD",   ActionType::BACKWARD,   100, 500,  false, true,  false},
    {"TURN_LEFT",  ActionType::TURN_LEFT,  100, 500,  false, true,  false},
    {"TURN_RIGHT", ActionType::TURN_RIGHT, 100, 500,  false, true,  false},
    {"WIGGLE",     ActionType::WIGGLE,     200, 2000, false, true,  false},
    {"SHAKE",      ActionType::SHAKE,      200, 2000, false, true,  false},
    {"DANCE",      ActionType::DANCE,      200, 3000, false, true,  false},
    {"NOD",        ActionType::NOD,        200, 3000, true,  false, true},
    {"LOOK_UP",    ActionType::LOOK_UP,    100, 3000, true,  false, true},
    {"LOOK_DOWN",  ActionType::LOOK_DOWN,  100, 3000, true,  false, true},
    {"RESET_HEAD", ActionType::RESET_HEAD, 100, 1000, true,  false, true}
};

ArduinoProtocolCore::ArduinoProtocolCore(ISerialOut& out, uint32_t now_ms)
    : out_(out),
      state_(FirmwareState::DISARMED),
      active_action_(ActionType::NONE),
      action_start_ms_(0),
      action_duration_ms_(0),
      last_link_ms_(now_ms),
      desired_wheels_(WheelPattern::COAST_STOP),
      current_wheels_(WheelPattern::COAST_STOP),
      deadtime_until_ms_(0),
      line_len_(0),
      overflow_discard_(false) {
    output_.wheels = WheelPattern::COAST_STOP;
    output_.servo_deg = 90;
    output_.servo_hold = true;
    for (size_t i = 0; i < sizeof(enabled_overrides_) / sizeof(enabled_overrides_[0]); ++i) {
        enabled_overrides_[i] = false;
    }
    for (size_t i = 0; i < sizeof(kSpecs) / sizeof(kSpecs[0]); ++i) {
        enabled_overrides_[static_cast<size_t>(kSpecs[i].type)] = kSpecs[i].real_enabled;
    }
}

void ArduinoProtocolCore::setActionEnabled(ActionType action, bool enabled) {
    size_t idx = static_cast<size_t>(action);
    if (idx < sizeof(enabled_overrides_) / sizeof(enabled_overrides_[0])) {
        enabled_overrides_[idx] = enabled;
    }
}

bool ArduinoProtocolCore::isActionEnabled(ActionType action) const {
    size_t idx = static_cast<size_t>(action);
    if (idx < sizeof(enabled_overrides_) / sizeof(enabled_overrides_[0])) {
        return enabled_overrides_[idx];
    }
    return false;
}

const char* ArduinoProtocolCore::actionName(ActionType type) {
    for (size_t i = 0; i < sizeof(kSpecs) / sizeof(kSpecs[0]); ++i) {
        if (kSpecs[i].type == type) return kSpecs[i].name;
    }
    return "NONE";
}

const ActionSpec* ArduinoProtocolCore::findActionSpec(const char* name) {
    for (size_t i = 0; i < sizeof(kSpecs) / sizeof(kSpecs[0]); ++i) {
        if (strcmp(kSpecs[i].name, name) == 0) return &kSpecs[i];
    }
    return nullptr;
}

void ArduinoProtocolCore::feedByte(char c, uint32_t now_ms, const SensorReading& sensors) {
    if (c == '\r') {
        return;
    }
    if (c == '\n') {
        if (overflow_discard_) {
            overflow_discard_ = false;
            line_len_ = 0;
            out_.writeLine("ERROR,LINE_TOO_LONG");
            return;
        }
        if (line_len_ > 0) {
            line_buf_[line_len_] = '\0';
            handleLine(line_buf_, now_ms, sensors);
            line_len_ = 0;
        }
        return;
    }
    if (overflow_discard_) {
        return;
    }
    if (line_len_ + 1 >= MAX_LINE_BYTES) {
        overflow_discard_ = true;
        line_len_ = 0;
        return;
    }
    line_buf_[line_len_++] = c;
}

void ArduinoProtocolCore::tick(uint32_t now_ms, const SensorReading& sensors) {
    // Link watchdog checks when armed or running (heartbeat alone never arms)
    if (state_ == FirmwareState::IDLE || state_ == FirmwareState::RUNNING) {
        if ((now_ms - last_link_ms_) > LINK_WATCHDOG_MS) {
            enterFault("WATCHDOG_TIMEOUT", state_ == FirmwareState::RUNNING);
            return;
        }
    }

    if (state_ != FirmwareState::RUNNING) {
        stopWheelsImmediate();
        return;
    }

    const char* fault_reason = nullptr;
    if (!checkSafetyForAction(active_action_, now_ms, sensors, &fault_reason)) {
        enterFault(fault_reason, true);
        return;
    }

    uint32_t elapsed = now_ms - action_start_ms_;
    if (elapsed >= action_duration_ms_) {
        ActionType finished = active_action_;
        stopWheelsImmediate();
        active_action_ = ActionType::NONE;
        state_ = FirmwareState::IDLE;
        emitReply3("DONE", actionName(finished), "TIME_ELAPSED");
        return;
    }

    updateActionMotion(elapsed, now_ms);
}

void ArduinoProtocolCore::handleLine(const char* line, uint32_t now_ms, const SensorReading& sensors) {
    if (strcmp(line, "PING") == 0) {
        last_link_ms_ = now_ms;
        out_.writeLine("PONG");
        return;
    }
    if (strcmp(line, "DISARM") == 0) {
        last_link_ms_ = now_ms;
        stopWheelsImmediate();
        active_action_ = ActionType::NONE;
        state_ = FirmwareState::DISARMED;
        out_.writeLine("DISARMED");
        return;
    }
    if (strcmp(line, "SENSORS") == 0) {
        last_link_ms_ = now_ms;
        emitSensors(sensors);
        return;
    }
    if (strcmp(line, "ARM") == 0) {
        last_link_ms_ = now_ms;
        const char* reason = nullptr;
        if (!checkSafetyForAction(ActionType::FORWARD, now_ms, sensors, &reason)) {
            emitReply3("REJECTED", "ARM", reason);
            return;
        }
        stopWheelsImmediate();
        active_action_ = ActionType::NONE;
        state_ = FirmwareState::IDLE;
        out_.writeLine("ARMED");
        return;
    }

    // Must be ACTION,DURATION_MS (exact two fields)
    const char* comma = strchr(line, ',');
    if (comma == nullptr || strchr(comma + 1, ',') != nullptr) {
        out_.writeLine("ERROR,MALFORMED_CMD");
        return;
    }

    size_t name_len = static_cast<size_t>(comma - line);
    if (name_len == 0 || name_len >= 24) {
        out_.writeLine("ERROR,MALFORMED_CMD");
        return;
    }
    char action_name[24];
    memcpy(action_name, line, name_len);
    action_name[name_len] = '\0';

    uint32_t duration_ms = 0;
    if (!parseStrictUint32(comma + 1, &duration_ms)) {
        emitReply3("REJECTED", action_name, "BAD_DURATION");
        return;
    }

    if (strcmp(action_name, "STOP") == 0 && duration_ms == 0) {
        last_link_ms_ = now_ms;
        handleStopCommand(now_ms);
        return;
    }

    handleActionCommand(action_name, duration_ms, now_ms, sensors);
}

void ArduinoProtocolCore::handleStopCommand(uint32_t /*now_ms*/) {
    // STOP,0 is always recognized even when busy or disarmed
    stopWheelsImmediate();
    active_action_ = ActionType::NONE;
    if (state_ == FirmwareState::RUNNING) {
        state_ = FirmwareState::IDLE;
    }
    out_.writeLine("ACK,STOP");
}

void ArduinoProtocolCore::handleActionCommand(
    const char* name,
    uint32_t duration_ms,
    uint32_t now_ms,
    const SensorReading& sensors
) {
    last_link_ms_ = now_ms;
    const ActionSpec* spec = findActionSpec(name);
    if (spec == nullptr) {
        emitReply3("REJECTED", name, "UNKNOWN_ACTION");
        return;
    }
    if (!isActionEnabled(spec->type)) {
        emitReply3("REJECTED", spec->name, "ACTION_DISABLED");
        return;
    }
    if (duration_ms < spec->min_ms || duration_ms > spec->max_ms) {
        emitReply3("REJECTED", spec->name, "BAD_DURATION");
        return;
    }
    if (state_ == FirmwareState::RUNNING) {
        emitReply3("REJECTED", spec->name, "BUSY");
        return;
    }
    if (spec->type != ActionType::STOP && !isArmed()) {
        emitReply3("REJECTED", spec->name, "DISARMED");
        return;
    }

    const char* safety_reason = nullptr;
    if (!checkSafetyForAction(spec->type, now_ms, sensors, &safety_reason)) {
        emitReply3("REJECTED", spec->name, safety_reason);
        return;
    }

    active_action_ = spec->type;
    action_start_ms_ = now_ms;
    action_duration_ms_ = duration_ms;
    if (spec->type != ActionType::STOP) {
        state_ = FirmwareState::RUNNING;
    } else if (state_ == FirmwareState::RUNNING) {
        state_ = FirmwareState::IDLE;
    }
    emitReply2("ACK", spec->name);

    if (spec->type == ActionType::STOP && duration_ms == 0) {
        stopWheelsImmediate();
        active_action_ = ActionType::NONE;
    } else if (spec->type == ActionType::STOP) {
        // Stationary hold: keep state RUNNING if armed or emit immediate completion when disarmed?
        // Spec: hold stationary for step duration when armed; if disarmed keep DISARMED.
        if (state_ == FirmwareState::IDLE) {
            state_ = FirmwareState::RUNNING;
        }
    }
    updateActionMotion(0, now_ms);
}

bool ArduinoProtocolCore::checkSafetyForAction(
    ActionType action,
    uint32_t now_ms,
    const SensorReading& sensors,
    const char** out_reason
) const {
    const ActionSpec* spec = findActionSpec(actionName(action));
    if (spec == nullptr || !spec->uses_wheels) {
        return true;
    }
    if (!sensors.valid || sensors.distance_cm < 0) {
        *out_reason = "SENSOR_INVALID";
        return false;
    }
    if ((now_ms - sensors.updated_ms) > SENSOR_FRESHNESS_MS) {
        *out_reason = "SENSOR_STALE";
        return false;
    }
    if (sensors.cliff_detected) {
        *out_reason = "CLIFF";
        return false;
    }
    if (sensors.distance_cm <= OBSTACLE_THRESHOLD_CM) {
        *out_reason = "OBSTACLE";
        return false;
    }
    return true;
}

void ArduinoProtocolCore::applyWheelPattern(WheelPattern desired, uint32_t now_ms) {
    if (desired == current_wheels_) {
        output_.wheels = current_wheels_;
        return;
    }
    if (desired == WheelPattern::COAST_STOP) {
        stopWheelsImmediate();
        return;
    }
    // Enforce dead-time stop before reversing or switching wheel direction
    if (current_wheels_ != WheelPattern::COAST_STOP) {
        current_wheels_ = WheelPattern::COAST_STOP;
        desired_wheels_ = desired;
        deadtime_until_ms_ = now_ms + MOTOR_DEADTIME_MS;
        output_.wheels = WheelPattern::COAST_STOP;
        return;
    }
    if (now_ms < deadtime_until_ms_) {
        output_.wheels = WheelPattern::COAST_STOP;
        return;
    }
    current_wheels_ = desired;
    desired_wheels_ = desired;
    output_.wheels = desired;
}

void ArduinoProtocolCore::updateActionMotion(uint32_t elapsed_ms, uint32_t now_ms) {
    switch (active_action_) {
        case ActionType::NONE:
        case ActionType::STOP:
            stopWheelsImmediate();
            break;
        case ActionType::FORWARD:
            applyWheelPattern(WheelPattern::FORWARD, now_ms);
            break;
        case ActionType::BACKWARD:
            applyWheelPattern(WheelPattern::BACKWARD, now_ms);
            break;
        case ActionType::TURN_LEFT:
            applyWheelPattern(WheelPattern::LEFT_TURN, now_ms);
            break;
        case ActionType::TURN_RIGHT:
            applyWheelPattern(WheelPattern::RIGHT_TURN, now_ms);
            break;
        case ActionType::WIGGLE:
        case ActionType::SHAKE: {
            uint32_t phase = (elapsed_ms / 220) % 4;
            WheelPattern pat = (phase == 0) ? WheelPattern::LEFT_TURN
                             : (phase == 2) ? WheelPattern::RIGHT_TURN
                                            : WheelPattern::COAST_STOP;
            applyWheelPattern(pat, now_ms);
            break;
        }
        case ActionType::DANCE: {
            uint32_t phase = (elapsed_ms / 300) % 4;
            WheelPattern pat = (phase == 0) ? WheelPattern::LEFT_TURN
                             : (phase == 2) ? WheelPattern::RIGHT_TURN
                                            : WheelPattern::COAST_STOP;
            applyWheelPattern(pat, now_ms);
            output_.servo_deg = (phase % 2 == 0) ? 84 : 96;
            break;
        }
        case ActionType::NOD:
            stopWheelsImmediate();
            output_.servo_deg = ((elapsed_ms / 250) % 2 == 0) ? 84 : 96;
            break;
        case ActionType::LOOK_UP:
            stopWheelsImmediate();
            output_.servo_deg = 82;
            break;
        case ActionType::LOOK_DOWN:
            stopWheelsImmediate();
            output_.servo_deg = 98;
            break;
        case ActionType::RESET_HEAD:
            stopWheelsImmediate();
            output_.servo_deg = 90;
            break;
    }
    if (output_.servo_deg < 80) output_.servo_deg = 80;
    if (output_.servo_deg > 100) output_.servo_deg = 100;
}

void ArduinoProtocolCore::stopWheelsImmediate() {
    desired_wheels_ = WheelPattern::COAST_STOP;
    current_wheels_ = WheelPattern::COAST_STOP;
    output_.wheels = WheelPattern::COAST_STOP;
}

void ArduinoProtocolCore::enterFault(const char* reason, bool emit_interrupted) {
    ActionType interrupted = active_action_;
    stopWheelsImmediate();
    active_action_ = ActionType::NONE;
    state_ = FirmwareState::FAULT;
    if (emit_interrupted && interrupted != ActionType::NONE) {
        emitReply3("INTERRUPTED", actionName(interrupted), reason);
    } else {
        emitReply2("ERROR", reason);
    }
}

void ArduinoProtocolCore::emitReply2(const char* prefix, const char* mid) {
    char buf[MAX_LINE_BYTES];
    snprintf(buf, sizeof(buf), "%s,%s", prefix, mid);
    out_.writeLine(buf);
}

void ArduinoProtocolCore::emitReply3(const char* prefix, const char* mid, const char* tail) {
    char buf[MAX_LINE_BYTES];
    snprintf(buf, sizeof(buf), "%s,%s,%s", prefix, mid, tail);
    out_.writeLine(buf);
}

void ArduinoProtocolCore::emitSensors(const SensorReading& sensors) {
    char buf[MAX_LINE_BYTES];
    int dist = sensors.valid ? sensors.distance_cm : -1;
    snprintf(
        buf,
        sizeof(buf),
        "SENSORS,%d,%d,%d",
        dist,
        sensors.cliff_detected ? 1 : 0,
        sensors.valid ? 1 : 0
    );
    out_.writeLine(buf);
}

bool ArduinoProtocolCore::parseStrictUint32(const char* s, uint32_t* out) {
    if (s == nullptr || *s == '\0') return false;
    uint32_t val = 0;
    for (const char* p = s; *p != '\0'; ++p) {
        if (*p < '0' || *p > '9') return false;
        uint32_t digit = static_cast<uint32_t>(*p - '0');
        if (val > (0xFFFFFFFFu - digit) / 10u) return false;
        val = val * 10u + digit;
    }
    *out = val;
    return true;
}

} // namespace kribot_arduino
