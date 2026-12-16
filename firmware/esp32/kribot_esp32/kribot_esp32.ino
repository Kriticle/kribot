#include <Arduino.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include <Adafruit_GFX.h>
#include <Adafruit_ILI9341.h>
#include <SPI.h>

#include "pin_config.h"
#include "ble_uuids.h"
#include "scheduler_core.h"

using namespace kribot_esp32;

static Adafruit_ILI9341 tft(ESP32_TFT_CS_PIN, ESP32_TFT_DC_PIN, ESP32_TFT_RST_PIN);
static BLECharacteristic* g_txChar = nullptr;
static bool g_bleConnected = false;
static String g_lastExpr = "";

static void drawEyes(const char* expr) {
    if (g_lastExpr == expr) return;
    g_lastExpr = expr;

    // Differential clear/redraw on black 320x240 canvas (no prose text)
    tft.fillRect(40, 40, 240, 160, ILI9341_BLACK);
    uint16_t color = ILI9341_CYAN;
    int leftH = 80;
    int rightH = 80;
    if (strcmp(expr, "SLEEPY") == 0) {
        leftH = 18;
        rightH = 18;
    } else if (strcmp(expr, "CURIOUS") == 0) {
        leftH = 88;
        rightH = 62;
    } else if (strcmp(expr, "SURPRISED") == 0) {
        leftH = 98;
        rightH = 98;
    }
    tft.fillRoundRect(66, 120 - leftH / 2, 70, leftH, 18, color);
    tft.fillRoundRect(184, 120 - rightH / 2, 70, rightH, 18, color);
}

class Esp32HardwareBridge : public IEsp32Bridge {
public:
    void sendBleJsonLine(const char* json_line) override {
        if (!g_bleConnected || g_txChar == nullptr) return;
        String payload = String(json_line) + "\n";
        const size_t total = payload.length();
        const size_t maxChunk = 20; // Safe ATT payload even on 23-byte MTU fallback
        for (size_t offset = 0; offset < total; offset += maxChunk) {
            size_t len = (offset + maxChunk <= total) ? maxChunk : (total - offset);
            g_txChar->setValue(
                reinterpret_cast<uint8_t*>(const_cast<char*>(payload.c_str() + offset)),
                len
            );
            g_txChar->notify();
            if (offset + len < total) {
                delay(5);
            }
        }
    }

    void sendUartLine(const char* line) override {
        Serial2.println(line);
    }

    void setDisplayExpression(const char* expression) override {
        drawEyes(expression);
    }
};

static Esp32HardwareBridge g_bridge;
static Esp32SchedulerCore g_scheduler(g_bridge, 0);

class ServerCallbacks : public BLEServerCallbacks {
    void onConnect(BLEServer* /*pServer*/) override {
        g_bleConnected = true;
        g_scheduler.onBleConnected(millis());
    }
    void onDisconnect(BLEServer* pServer) override {
        g_bleConnected = false;
        g_scheduler.onBleDisconnected(millis());
        pServer->startAdvertising();
    }
};

class RxCallbacks : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* pCharacteristic) override {
        String val = pCharacteristic->getValue();
        if (val.length() > 0) {
            g_scheduler.feedBleBytes(reinterpret_cast<const uint8_t*>(val.c_str()), val.length(), millis());
        }
    }
};

class UrgentStopCallbacks : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* /*pCharacteristic*/) override {
        g_scheduler.onBleUrgentStop(millis());
    }
};

void setup() {
    Serial.begin(115200);
    Serial2.begin(ESP32_UART2_BAUD, SERIAL_8N1, ESP32_UART2_RX_PIN, ESP32_UART2_TX_PIN);

    SPI.begin(ESP32_TFT_SCK_PIN, ESP32_TFT_MISO_PIN, ESP32_TFT_MOSI_PIN, ESP32_TFT_CS_PIN);
    tft.begin();
    tft.setRotation(1); // 320x240 landscape
    tft.fillScreen(ILI9341_BLACK);
    drawEyes("SLEEPY");

    BLEDevice::init("Kribot-ESP32");
    BLEDevice::setMTU(185);
    BLEServer* server = BLEDevice::createServer();
    server->setCallbacks(new ServerCallbacks());
    BLEService* service = server->createService(KRIBOT_BLE_SERVICE_UUID);

    BLECharacteristic* rxChar = service->createCharacteristic(
        KRIBOT_BLE_RX_UUID,
        BLECharacteristic::PROPERTY_WRITE
    );
    rxChar->setCallbacks(new RxCallbacks());

    g_txChar = service->createCharacteristic(
        KRIBOT_BLE_TX_UUID,
        BLECharacteristic::PROPERTY_NOTIFY
    );
    g_txChar->addDescriptor(new BLE2902());

    BLECharacteristic* stopChar = service->createCharacteristic(
        KRIBOT_BLE_URGENT_STOP_UUID,
        BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR
    );
    stopChar->setCallbacks(new UrgentStopCallbacks());

    service->start();
    BLEAdvertising* advertising = BLEDevice::getAdvertising();
    advertising->addServiceUUID(KRIBOT_BLE_SERVICE_UUID);
    advertising->start();
}

void loop() {
    while (Serial2.available() > 0) {
        char c = static_cast<char>(Serial2.read());
        g_scheduler.feedUartByte(c, millis());
    }
    g_scheduler.tick(millis());
}
