#include <Arduino.h>
#include <Servo.h>
#include "pin_config.h"
#include "protocol_core.h"

using namespace kribot_arduino;

class HardwareSerialOut : public ISerialOut {
public:
    void writeLine(const char* line) override {
        Serial.println(line);
    }
};

static HardwareSerialOut g_serialOut;
static ArduinoProtocolCore g_core(g_serialOut, 0);
static Servo g_headServo;
static SensorReading g_sensors = {-1, false, false, 0};
static uint32_t g_lastSensorMs = 0;
static int g_lastServoDeg = SERVO_NEUTRAL_DEG;

static void writeSafeMotorsBoot() {
    pinMode(PIN_MOTOR_LEFT_A, OUTPUT);
    pinMode(PIN_MOTOR_LEFT_B, OUTPUT);
    pinMode(PIN_MOTOR_RIGHT_A, OUTPUT);
    pinMode(PIN_MOTOR_RIGHT_B, OUTPUT);
    digitalWrite(PIN_MOTOR_LEFT_A, LOW);
    digitalWrite(PIN_MOTOR_LEFT_B, LOW);
    digitalWrite(PIN_MOTOR_RIGHT_A, LOW);
    digitalWrite(PIN_MOTOR_RIGHT_B, LOW);
}

static void applyActuators(const ActuatorOutput& out) {
    switch (out.wheels) {
        case WheelPattern::COAST_STOP:
            digitalWrite(PIN_MOTOR_LEFT_A, LOW);
            digitalWrite(PIN_MOTOR_LEFT_B, LOW);
            digitalWrite(PIN_MOTOR_RIGHT_A, LOW);
            digitalWrite(PIN_MOTOR_RIGHT_B, LOW);
            break;
        case WheelPattern::FORWARD:
            digitalWrite(PIN_MOTOR_LEFT_A, HIGH);
            digitalWrite(PIN_MOTOR_LEFT_B, LOW);
            digitalWrite(PIN_MOTOR_RIGHT_A, HIGH);
            digitalWrite(PIN_MOTOR_RIGHT_B, LOW);
            break;
        case WheelPattern::BACKWARD:
            digitalWrite(PIN_MOTOR_LEFT_A, LOW);
            digitalWrite(PIN_MOTOR_LEFT_B, HIGH);
            digitalWrite(PIN_MOTOR_RIGHT_A, LOW);
            digitalWrite(PIN_MOTOR_RIGHT_B, HIGH);
            break;
        case WheelPattern::LEFT_TURN:
            digitalWrite(PIN_MOTOR_LEFT_A, LOW);
            digitalWrite(PIN_MOTOR_LEFT_B, HIGH);
            digitalWrite(PIN_MOTOR_RIGHT_A, HIGH);
            digitalWrite(PIN_MOTOR_RIGHT_B, LOW);
            break;
        case WheelPattern::RIGHT_TURN:
            digitalWrite(PIN_MOTOR_LEFT_A, HIGH);
            digitalWrite(PIN_MOTOR_LEFT_B, LOW);
            digitalWrite(PIN_MOTOR_RIGHT_A, LOW);
            digitalWrite(PIN_MOTOR_RIGHT_B, HIGH);
            break;
    }

    int clampedDeg = out.servo_deg;
    if (clampedDeg < SERVO_MIN_DEG) clampedDeg = SERVO_MIN_DEG;
    if (clampedDeg > SERVO_MAX_DEG) clampedDeg = SERVO_MAX_DEG;
    if (clampedDeg != g_lastServoDeg) {
        g_headServo.write(clampedDeg);
        g_lastServoDeg = clampedDeg;
    }
}

static void sampleSensorsBounded(uint32_t now_ms) {
    if ((now_ms - g_lastSensorMs) < CFG_SENSOR_REFRESH_MS) {
        return;
    }
    g_lastSensorMs = now_ms;

    digitalWrite(PIN_US_TRIG, LOW);
    delayMicroseconds(2);
    digitalWrite(PIN_US_TRIG, HIGH);
    delayMicroseconds(10);
    digitalWrite(PIN_US_TRIG, LOW);

    // Bounded 6000 us (~100 cm max range) so emergency stop latency stays tight
    unsigned long echo_us = pulseIn(PIN_US_ECHO, HIGH, 6000UL);
    bool valid = (echo_us > 0);
    int dist_cm = valid ? static_cast<int>(echo_us / 58UL) : -1;
    bool cliff = (digitalRead(PIN_IR_CLIFF) == CLIFF_ACTIVE_LEVEL);

    g_sensors.distance_cm = dist_cm;
    g_sensors.cliff_detected = cliff;
    g_sensors.valid = valid;
    g_sensors.updated_ms = now_ms;
}

void setup() {
    // Boot with safe motor outputs before anything else
    writeSafeMotorsBoot();

    pinMode(PIN_US_TRIG, OUTPUT);
    digitalWrite(PIN_US_TRIG, LOW);
    pinMode(PIN_US_ECHO, INPUT);
    pinMode(PIN_IR_CLIFF, INPUT);

    g_headServo.attach(PIN_SERVO_HEAD);
    g_headServo.write(SERVO_NEUTRAL_DEG);

    Serial.begin(UART_BAUD_RATE);
    Serial.println("READY");
}

void loop() {
    uint32_t now_ms = millis();
    sampleSensorsBounded(now_ms);

    int budget = 32;
    while (Serial.available() > 0 && budget-- > 0) {
        char c = static_cast<char>(Serial.read());
        g_core.feedByte(c, millis(), g_sensors);
    }

    g_core.tick(millis(), g_sensors);
    applyActuators(g_core.actuatorOutput());
}
