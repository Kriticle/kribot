#include "scheduler_core.h"
#include <ctype.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

namespace kribot_esp32 {

Esp32SchedulerCore::Esp32SchedulerCore(IEsp32Bridge& bridge, uint32_t now_ms)
    : bridge_(bridge),
      state_(SchedulerState::DISCONNECTED),
      armed_(false),
      step_count_(0),
      current_step_index_(0),
      state_entered_ms_(now_ms),
      last_phone_hb_ms_(now_ms),
      last_arduino_ping_ms_(now_ms),
      ble_len_(0),
      ble_frame_start_ms_(0),
      ble_overflow_(false),
      uart_len_(0) {
    session_id_[0] = '\0';
    active_plan_id_[0] = '\0';
    last_completed_plan_id_[0] = '\0';
    bridge_.setDisplayExpression("SLEEPY");
}

void Esp32SchedulerCore::onBleConnected(uint32_t now_ms) {
    resetSessionData();
    state_ = SchedulerState::DISARMED;
    armed_ = false;
    state_entered_ms_ = now_ms;
    last_phone_hb_ms_ = now_ms;
    last_arduino_ping_ms_ = now_ms;
    bridge_.sendUartLine("DISARM");
    bridge_.setDisplayExpression("NEUTRAL");
}

void Esp32SchedulerCore::onBleDisconnected(uint32_t now_ms) {
    if (active_plan_id_[0] != '\0') {
        bridge_.sendUartLine("STOP,0");
    }
    bridge_.sendUartLine("DISARM");
    resetSessionData();
    state_ = SchedulerState::DISCONNECTED;
    armed_ = false;
    state_entered_ms_ = now_ms;
    bridge_.setDisplayExpression("SLEEPY");
}

void Esp32SchedulerCore::onBleUrgentStop(uint32_t now_ms) {
    bridge_.sendUartLine("STOP,0");
    bridge_.sendUartLine("DISARM");
    if (active_plan_id_[0] != '\0') {
        abortActivePlan("USER_STOP", false, now_ms);
    }
    armed_ = false;
    if (state_ != SchedulerState::DISCONNECTED) {
        state_ = SchedulerState::DISARMED;
    }
    bridge_.setDisplayExpression("NEUTRAL");
}

void Esp32SchedulerCore::feedBleBytes(const uint8_t* data, size_t len, uint32_t now_ms) {
    if (ble_len_ > 0 && (now_ms - ble_frame_start_ms_) > FRAME_TIMEOUT_MS) {
        ble_len_ = 0;
        ble_overflow_ = false;
        emitBleError("FRAME_TIMEOUT", "Incomplete BLE frame timed out");
    }

    for (size_t i = 0; i < len; ++i) {
        char c = static_cast<char>(data[i]);
        if (c == '\r') continue;
        if (c == '\n') {
            if (ble_overflow_) {
                ble_overflow_ = false;
                ble_len_ = 0;
                emitBleError("FRAME_TOO_LARGE", "BLE message exceeded 4096 bytes");
                continue;
            }
            if (ble_len_ > 0) {
                ble_buf_[ble_len_] = '\0';
                handleBleJson(ble_buf_, now_ms);
                ble_len_ = 0;
            }
            continue;
        }
        if (ble_overflow_) continue;
        if (ble_len_ == 0) {
            ble_frame_start_ms_ = now_ms;
        }
        if (ble_len_ + 1 >= MAX_BLE_MESSAGE_BYTES) {
            ble_overflow_ = true;
            ble_len_ = 0;
            continue;
        }
        ble_buf_[ble_len_++] = c;
    }
}

void Esp32SchedulerCore::feedUartByte(char c, uint32_t now_ms) {
    if (c == '\r') return;
    if (c == '\n') {
        if (uart_len_ > 0) {
            uart_buf_[uart_len_] = '\0';
            handleUartLine(uart_buf_, now_ms);
            uart_len_ = 0;
        }
        return;
    }
    if (uart_len_ + 1 < MAX_UART_LINE_BYTES) {
        uart_buf_[uart_len_++] = c;
    }
}

void Esp32SchedulerCore::tick(uint32_t now_ms) {
    if (ble_len_ > 0 && (now_ms - ble_frame_start_ms_) > FRAME_TIMEOUT_MS) {
        ble_len_ = 0;
        emitBleError("FRAME_TIMEOUT", "Incomplete BLE frame timed out");
    }

    if (state_ == SchedulerState::DISCONNECTED) {
        return;
    }

    // Phone heartbeat supervision: if phone vanishes, stop forwarding Arduino PING & issue STOP
    if ((now_ms - last_phone_hb_ms_) > PHONE_HEARTBEAT_TIMEOUT_MS) {
        bridge_.sendUartLine("STOP,0");
        bridge_.sendUartLine("DISARM");
        if (active_plan_id_[0] != '\0') {
            abortActivePlan("BLE_DISCONNECTED", true, now_ms);
        }
        armed_ = false;
        state_ = SchedulerState::FAULT;
        bridge_.setDisplayExpression("WORRIED");
        return;
    }

    if ((now_ms - last_arduino_ping_ms_) >= ARDUINO_PING_INTERVAL_MS) {
        last_arduino_ping_ms_ = now_ms;
        bridge_.sendUartLine("PING");
    }

    switch (state_) {
        case SchedulerState::PREPARING_STEP:
            if ((now_ms - state_entered_ms_) > STEP_READY_TIMEOUT_MS) {
                abortActivePlan("AUDIO_READY_TIMEOUT", false, now_ms);
            }
            break;

        case SchedulerState::WAIT_ARDUINO_ACK:
            if ((now_ms - state_entered_ms_) > ARDUINO_ACK_TIMEOUT_MS) {
                bridge_.sendUartLine("STOP,0");
                abortActivePlan("ACK_TIMEOUT", true, now_ms);
            }
            break;

        case SchedulerState::RUNNING_STEP: {
            uint32_t dur = steps_[current_step_index_].duration_ms;
            if ((now_ms - state_entered_ms_) > (dur + ARDUINO_DONE_GRACE_MS)) {
                bridge_.sendUartLine("STOP,0");
                abortActivePlan("DONE_TIMEOUT", true, now_ms);
            }
            break;
        }

        case SchedulerState::STEP_COMPLETE:
            current_step_index_++;
            if (current_step_index_ < step_count_) {
                startStepPrepare(now_ms);
            } else {
                char msg[192];
                snprintf(msg, sizeof(msg), "{\"v\":1,\"type\":\"PLAN_DONE\",\"session\":\"%s\",\"id\":\"%s\"}", session_id_, active_plan_id_);
                bridge_.sendBleJsonLine(msg);
                snprintf(last_completed_plan_id_, sizeof(last_completed_plan_id_), "%s", active_plan_id_);
                active_plan_id_[0] = '\0';
                step_count_ = 0;
                current_step_index_ = 0;
                state_ = armed_ ? SchedulerState::IDLE : SchedulerState::DISARMED;
            }
            break;

        default:
            break;
    }
}

void Esp32SchedulerCore::handleBleJson(const char* json, uint32_t now_ms) {
    int version = 0;
    char msg_type[32] = {0};
    char msg_session[64] = {0};

    if (!extractJsonInt(json, "v", &version) || version != 1 ||
        !extractJsonString(json, "type", msg_type, sizeof(msg_type)) ||
        !extractJsonString(json, "session", msg_session, sizeof(msg_session))) {
        emitBleError("MALFORMED_JSON", "Missing required envelope fields");
        return;
    }

    last_phone_hb_ms_ = now_ms;

    if (strcmp(msg_type, "HELLO") == 0) {
        snprintf(session_id_, sizeof(session_id_), "%s", msg_session);
        emitCapabilities();
        return;
    }

    if (session_id_[0] == '\0' || strcmp(msg_session, session_id_) != 0) {
        emitBleError("UNKNOWN_SESSION", "Unknown or stale session");
        return;
    }

    if (strcmp(msg_type, "HEARTBEAT") == 0) {
        return;
    }
    if (strcmp(msg_type, "STOP") == 0) {
        onBleUrgentStop(now_ms);
        return;
    }
    if (strcmp(msg_type, "ARM") == 0) {
        bridge_.sendUartLine("ARM");
        return;
    }
    if (strcmp(msg_type, "DISARM") == 0) {
        onBleUrgentStop(now_ms);
        return;
    }
    if (strcmp(msg_type, "STEP_READY") == 0) {
        char id[64] = {0};
        int idx = -1;
        if (state_ == SchedulerState::PREPARING_STEP &&
            extractJsonString(json, "id", id, sizeof(id)) &&
            strcmp(id, active_plan_id_) == 0 &&
            extractJsonInt(json, "index", &idx) &&
            idx == static_cast<int>(current_step_index_)) {
            char uart_cmd[48];
            snprintf(
                uart_cmd,
                sizeof(uart_cmd),
                "%s,%u",
                steps_[current_step_index_].action,
                static_cast<unsigned>(steps_[current_step_index_].duration_ms)
            );
            state_ = SchedulerState::WAIT_ARDUINO_ACK;
            state_entered_ms_ = now_ms;
            bridge_.sendUartLine(uart_cmd);
        }
        return;
    }
    if (strcmp(msg_type, "PLAN") == 0) {
        char plan_id[64] = {0};
        if (!extractJsonString(json, "id", plan_id, sizeof(plan_id))) {
            emitBleError("PLAN_REJECTED", "Missing plan id");
            return;
        }
        if (active_plan_id_[0] != '\0') {
            char msg[192];
            snprintf(msg, sizeof(msg), "{\"v\":1,\"type\":\"PLAN_ABORTED\",\"session\":\"%s\",\"id\":\"%s\",\"reason\":\"BUSY\"}", session_id_, plan_id);
            bridge_.sendBleJsonLine(msg);
            return;
        }
        if (strcmp(plan_id, last_completed_plan_id_) == 0) {
            char msg[192];
            snprintf(msg, sizeof(msg), "{\"v\":1,\"type\":\"PLAN_ABORTED\",\"session\":\"%s\",\"id\":\"%s\",\"reason\":\"DUPLICATE_PLAN\"}", session_id_, plan_id);
            bridge_.sendBleJsonLine(msg);
            return;
        }
        ScheduledStep parsed[MAX_PLAN_STEPS];
        size_t parsed_count = 0;
        if (!parseStepsArray(json, parsed, &parsed_count) || parsed_count == 0) {
            char msg[192];
            snprintf(msg, sizeof(msg), "{\"v\":1,\"type\":\"PLAN_ABORTED\",\"session\":\"%s\",\"id\":\"%s\",\"reason\":\"PLAN_REJECTED\"}", session_id_, plan_id);
            bridge_.sendBleJsonLine(msg);
            return;
        }

        bool needs_actuator = false;
        uint32_t total_ms = 0;
        for (size_t i = 0; i < parsed_count; ++i) {
            if (!isActionAllowedDefault(parsed[i].action) || !isExpressionValid(parsed[i].expression)) {
                char msg[192];
                snprintf(msg, sizeof(msg), "{\"v\":1,\"type\":\"PLAN_ABORTED\",\"session\":\"%s\",\"id\":\"%s\",\"reason\":\"PLAN_REJECTED\"}", session_id_, plan_id);
                bridge_.sendBleJsonLine(msg);
                return;
            }
            if (strcmp(parsed[i].action, "STOP") != 0) needs_actuator = true;
            total_ms += parsed[i].duration_ms;
        }
        if (total_ms > MAX_AGGREGATE_DURATION_MS) {
            char msg[192];
            snprintf(msg, sizeof(msg), "{\"v\":1,\"type\":\"PLAN_ABORTED\",\"session\":\"%s\",\"id\":\"%s\",\"reason\":\"PLAN_REJECTED\"}", session_id_, plan_id);
            bridge_.sendBleJsonLine(msg);
            return;
        }
        if (needs_actuator && !armed_) {
            char msg[192];
            snprintf(msg, sizeof(msg), "{\"v\":1,\"type\":\"PLAN_ABORTED\",\"session\":\"%s\",\"id\":\"%s\",\"reason\":\"DISARMED\"}", session_id_, plan_id);
            bridge_.sendBleJsonLine(msg);
            return;
        }

        snprintf(active_plan_id_, sizeof(active_plan_id_), "%s", plan_id);
        step_count_ = parsed_count;
        current_step_index_ = 0;
        for (size_t i = 0; i < parsed_count; ++i) {
            steps_[i] = parsed[i];
        }

        char acc[192];
        snprintf(acc, sizeof(acc), "{\"v\":1,\"type\":\"PLAN_ACCEPTED\",\"session\":\"%s\",\"id\":\"%s\"}", session_id_, active_plan_id_);
        bridge_.sendBleJsonLine(acc);
        startStepPrepare(now_ms);
        return;
    }

    emitBleError("MALFORMED_JSON", "Unsupported envelope type");
}

void Esp32SchedulerCore::handleUartLine(const char* line, uint32_t now_ms) {
    if (strcmp(line, "PONG") == 0 || strcmp(line, "READY") == 0) {
        return;
    }
    if (strcmp(line, "ARMED") == 0) {
        armed_ = true;
        if (state_ == SchedulerState::DISARMED || state_ == SchedulerState::FAULT) {
            state_ = SchedulerState::IDLE;
        }
        char msg[160];
        snprintf(msg, sizeof(msg), "{\"v\":1,\"type\":\"ARM\",\"session\":\"%s\",\"armed\":true}", session_id_);
        bridge_.sendBleJsonLine(msg);
        return;
    }
    if (strcmp(line, "DISARMED") == 0) {
        armed_ = false;
        if (state_ == SchedulerState::IDLE) {
            state_ = SchedulerState::DISARMED;
        }
        char msg[160];
        snprintf(msg, sizeof(msg), "{\"v\":1,\"type\":\"DISARM\",\"session\":\"%s\",\"armed\":false}", session_id_);
        bridge_.sendBleJsonLine(msg);
        return;
    }
    if (strncmp(line, "ACK,", 4) == 0) {
        const char* act = line + 4;
        if (state_ == SchedulerState::WAIT_ARDUINO_ACK &&
            strcmp(act, steps_[current_step_index_].action) == 0) {
            state_ = SchedulerState::RUNNING_STEP;
            state_entered_ms_ = now_ms;
            bridge_.setDisplayExpression(steps_[current_step_index_].expression);
            char msg[192];
            snprintf(
                msg,
                sizeof(msg),
                "{\"v\":1,\"type\":\"STEP_STARTED\",\"session\":\"%s\",\"id\":\"%s\",\"index\":%u}",
                session_id_,
                active_plan_id_,
                static_cast<unsigned>(current_step_index_)
            );
            bridge_.sendBleJsonLine(msg);
        }
        return;
    }
    if (strncmp(line, "DONE,", 5) == 0) {
        if (state_ == SchedulerState::RUNNING_STEP) {
            char msg[192];
            snprintf(
                msg,
                sizeof(msg),
                "{\"v\":1,\"type\":\"STEP_DONE\",\"session\":\"%s\",\"id\":\"%s\",\"index\":%u}",
                session_id_,
                active_plan_id_,
                static_cast<unsigned>(current_step_index_)
            );
            bridge_.sendBleJsonLine(msg);
            state_ = SchedulerState::STEP_COMPLETE;
            state_entered_ms_ = now_ms;
        }
        return;
    }
    if (strncmp(line, "INTERRUPTED,", 12) == 0 || strncmp(line, "REJECTED,", 9) == 0 || strncmp(line, "ERROR,", 6) == 0) {
        const char* last_comma = strrchr(line, ',');
        const char* reason = (last_comma != nullptr) ? (last_comma + 1) : "UART_ERROR";
        if (active_plan_id_[0] != '\0') {
            abortActivePlan(reason, true, now_ms);
        } else {
            emitBleError(reason, line);
        }
        return;
    }
}

void Esp32SchedulerCore::startStepPrepare(uint32_t now_ms) {
    state_ = SchedulerState::PREPARING_STEP;
    state_entered_ms_ = now_ms;
    char msg[256];
    snprintf(
        msg,
        sizeof(msg),
        "{\"v\":1,\"type\":\"STEP_PREPARE\",\"session\":\"%s\",\"id\":\"%s\",\"index\":%u,\"sound\":\"%s\",\"duration_ms\":%u}",
        session_id_,
        active_plan_id_,
        static_cast<unsigned>(current_step_index_),
        steps_[current_step_index_].sound,
        static_cast<unsigned>(steps_[current_step_index_].duration_ms)
    );
    bridge_.sendBleJsonLine(msg);
}

void Esp32SchedulerCore::abortActivePlan(const char* reason, bool latch_fault, uint32_t now_ms) {
    if (active_plan_id_[0] == '\0') return;
    char msg[224];
    snprintf(
        msg,
        sizeof(msg),
        "{\"v\":1,\"type\":\"PLAN_ABORTED\",\"session\":\"%s\",\"id\":\"%s\",\"reason\":\"%s\"}",
        session_id_,
        active_plan_id_,
        reason
    );
    bridge_.sendBleJsonLine(msg);
    snprintf(last_completed_plan_id_, sizeof(last_completed_plan_id_), "%s", active_plan_id_);
    active_plan_id_[0] = '\0';
    step_count_ = 0;
    current_step_index_ = 0;
    state_entered_ms_ = now_ms;
    if (latch_fault) {
        armed_ = false;
        state_ = SchedulerState::FAULT;
        bridge_.setDisplayExpression("SURPRISED");
    } else {
        state_ = armed_ ? SchedulerState::IDLE : SchedulerState::DISARMED;
    }
}

void Esp32SchedulerCore::emitBleError(const char* code, const char* reason) {
    char msg[256];
    snprintf(
        msg,
        sizeof(msg),
        "{\"v\":1,\"type\":\"ERROR\",\"session\":\"%s\",\"code\":\"%s\",\"reason\":\"%s\"}",
        session_id_[0] ? session_id_ : "none",
        code,
        reason
    );
    bridge_.sendBleJsonLine(msg);
}

void Esp32SchedulerCore::emitCapabilities() {
    char msg[320];
    snprintf(
        msg,
        sizeof(msg),
        "{\"v\":1,\"type\":\"CAPABILITIES\",\"session\":\"%s\",\"firmware_version\":\"1.0.0\",\"enabled_actions\":[\"STOP\",\"FORWARD\",\"NOD\",\"LOOK_UP\",\"LOOK_DOWN\",\"RESET_HEAD\"]}",
        session_id_
    );
    bridge_.sendBleJsonLine(msg);
}

void Esp32SchedulerCore::resetSessionData() {
    session_id_[0] = '\0';
    active_plan_id_[0] = '\0';
    last_completed_plan_id_[0] = '\0';
    step_count_ = 0;
    current_step_index_ = 0;
    ble_len_ = 0;
    ble_overflow_ = false;
    uart_len_ = 0;
}

bool Esp32SchedulerCore::extractJsonString(const char* json, const char* key, char* out, size_t out_cap) {
    char pattern[48];
    snprintf(pattern, sizeof(pattern), "\"%s\"", key);
    const char* pos = strstr(json, pattern);
    if (!pos) return false;
    pos += strlen(pattern);
    while (*pos && (isspace(static_cast<unsigned char>(*pos)) || *pos == ':')) pos++;
    if (*pos != '"') return false;
    pos++;
    size_t i = 0;
    while (*pos && *pos != '"' && i + 1 < out_cap) {
        out[i++] = *pos++;
    }
    if (*pos != '"') return false;
    out[i] = '\0';
    return i > 0;
}

bool Esp32SchedulerCore::extractJsonInt(const char* json, const char* key, int* out) {
    char pattern[48];
    snprintf(pattern, sizeof(pattern), "\"%s\"", key);
    const char* pos = strstr(json, pattern);
    if (!pos) return false;
    pos += strlen(pattern);
    while (*pos && (isspace(static_cast<unsigned char>(*pos)) || *pos == ':')) pos++;
    if (!isdigit(static_cast<unsigned char>(*pos)) && *pos != '-') return false;
    char* end = nullptr;
    long val = strtol(pos, &end, 10);
    if (end == pos) return false;
    *out = static_cast<int>(val);
    return true;
}

bool Esp32SchedulerCore::parseStepsArray(const char* json, ScheduledStep* out_steps, size_t* out_count) {
    const char* arr = strstr(json, "\"steps\"");
    if (!arr) return false;
    arr = strchr(arr, '[');
    if (!arr) return false;
    const char* cur = arr + 1;
    size_t count = 0;
    while (*cur && *cur != ']') {
        const char* obj_start = strchr(cur, '{');
        if (!obj_start) break;
        const char* obj_end = strchr(obj_start, '}');
        if (!obj_end) return false;
        if (count >= MAX_PLAN_STEPS) return false;

        char obj_buf[256];
        size_t len = static_cast<size_t>(obj_end - obj_start + 1);
        if (len >= sizeof(obj_buf)) return false;
        memcpy(obj_buf, obj_start, len);
        obj_buf[len] = '\0';

        int dur = -1;
        ScheduledStep step;
        memset(&step, 0, sizeof(step));
        if (!extractJsonString(obj_buf, "action", step.action, sizeof(step.action)) ||
            !extractJsonString(obj_buf, "expression", step.expression, sizeof(step.expression)) ||
            !extractJsonString(obj_buf, "sound", step.sound, sizeof(step.sound)) ||
            !extractJsonInt(obj_buf, "duration_ms", &dur) ||
            dur < 0 || static_cast<uint32_t>(dur) > MAX_STEP_DURATION_MS) {
            return false;
        }
        step.duration_ms = static_cast<uint32_t>(dur);
        out_steps[count++] = step;
        cur = obj_end + 1;
    }
    *out_count = count;
    return count > 0;
}

bool Esp32SchedulerCore::isActionAllowedDefault(const char* action) {
    static const char* kAllowed[] = {
        "STOP", "FORWARD", "NOD", "LOOK_UP", "LOOK_DOWN", "RESET_HEAD"
    };
    for (size_t i = 0; i < sizeof(kAllowed) / sizeof(kAllowed[0]); ++i) {
        if (strcmp(action, kAllowed[i]) == 0) return true;
    }
    return false;
}

bool Esp32SchedulerCore::isExpressionValid(const char* expr) {
    static const char* kExprs[] = {
        "NEUTRAL", "HAPPY", "EXCITED", "CURIOUS", "SAD", "ANGRY",
        "CONFUSED", "SLEEPY", "SURPRISED", "WORRIED", "LISTENING", "THINKING"
    };
    for (size_t i = 0; i < sizeof(kExprs) / sizeof(kExprs[0]); ++i) {
        if (strcmp(expr, kExprs[i]) == 0) return true;
    }
    return false;
}

} // namespace kribot_esp32
