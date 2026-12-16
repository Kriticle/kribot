#ifndef KRIBOT_ARDUINO_PIN_CONFIG_H
#define KRIBOT_ARDUINO_PIN_CONFIG_H

// Provisional Arduino Uno-compatible pin profile (verify before energizing!)
// Motor pins are logic inputs to a verified motor driver, NEVER direct motor power.
#define PIN_MOTOR_LEFT_A   2
#define PIN_MOTOR_LEFT_B   3
#define PIN_MOTOR_RIGHT_A  4
#define PIN_MOTOR_RIGHT_B  5

#define PIN_SERVO_HEAD     7

#define PIN_US_ECHO        8
#define PIN_US_TRIG        9

// Downward IR obstacle sensor used as cliff detector (verify polarity before arming!)
#define PIN_IR_CLIFF       10
#define CLIFF_ACTIVE_LEVEL 1

// Servo bench limits (neutral 90 deg, candidate safe range 80..100 deg)
#define SERVO_NEUTRAL_DEG  90
#define SERVO_MIN_DEG      80
#define SERVO_MAX_DEG      100
#define SERVO_UP_DEG       82
#define SERVO_DOWN_DEG     98

// Safety timing & distance thresholds
#define UART_BAUD_RATE           115200
#define CFG_OBSTACLE_THRESHOLD_CM 20
#define CFG_SENSOR_REFRESH_MS     60
#define CFG_SENSOR_FRESHNESS_MS   150
#define CFG_LINK_WATCHDOG_MS      600
#define CFG_MOTOR_DEADTIME_MS     50

#endif
