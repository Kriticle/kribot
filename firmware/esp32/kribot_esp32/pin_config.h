#ifndef KRIBOT_ESP32_PIN_CONFIG_H
#define KRIBOT_ESP32_PIN_CONFIG_H

// Suggested ESP32 WROOM-32 DevKit V1 starting pin profile (verify module pinout before energizing!)
// UART0 remains reserved for USB programming and debug logging.
#define ESP32_UART2_RX_PIN    16
#define ESP32_UART2_TX_PIN    17
#define ESP32_UART2_BAUD      115200

// 2.8-inch ILI9341 SPI TFT (320x240 logical resolution)
#define ESP32_TFT_SCK_PIN     18
#define ESP32_TFT_MOSI_PIN    23
#define ESP32_TFT_MISO_PIN    19
#define ESP32_TFT_CS_PIN      27
#define ESP32_TFT_DC_PIN      26
#define ESP32_TFT_RST_PIN     25

#define TFT_WIDTH             320
#define TFT_HEIGHT            240

#endif
