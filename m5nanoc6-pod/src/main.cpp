#include <Arduino.h>
#include <Adafruit_NeoPixel.h>
#include <NimBLEDevice.h>

// M5Stack NanoC6 hardware pins
static constexpr int RGB_POWER_PIN = 19;
static constexpr int RGB_DATA_PIN = 20;
static constexpr int BUTTON_PIN = 9;
static constexpr int BLUE_LED_PIN = 7;

// Standard Running Speed and Cadence (RSC) service for COROS watch
static constexpr uint16_t RSC_SERVICE_UUID = 0x1814;
static constexpr uint16_t RSC_MEASUREMENT_UUID = 0x2A53;
static constexpr uint16_t RSC_FEATURE_UUID = 0x2A54;
static constexpr uint16_t SENSOR_LOCATION_UUID = 0x2A5D;

// TreadPod custom control service for Android app
static const char* CTRL_SERVICE_UUID = "4faf0001-1fb5-459e-8fcc-c5c9c331914b";
static const char* CTRL_SPEED_UUID   = "4faf0002-1fb5-459e-8fcc-c5c9c331914b";
static const char* CTRL_STATUS_UUID  = "4faf0003-1fb5-459e-8fcc-c5c9c331914b";

static Adafruit_NeoPixel pixels(1, RGB_DATA_PIN, NEO_GRB + NEO_KHZ800);

static NimBLEServer* pServer = nullptr;
static NimBLECharacteristic* pRscMeas = nullptr;
static NimBLECharacteristic* pCtrlSpeed = nullptr;
static NimBLECharacteristic* pCtrlStatus = nullptr;

static constexpr uint16_t NO_CONN_HANDLE = 0xFFFF;
static constexpr uint32_t BUTTON_DEBOUNCE_MS = 80;
static constexpr uint32_t BUTTON_LONG_PRESS_MS = 2000;
static constexpr uint32_t LED_UPDATE_INTERVAL_MS = 150;
static constexpr uint32_t RSC_NOTIFY_INTERVAL_MS = 1000;

static portMUX_TYPE stateMux = portMUX_INITIALIZER_UNLOCKED;

// Shared state protected by stateMux (written from NimBLE host task and loop())
static uint16_t targetSpeedCentiKph = 0;
static bool rscSubscribed = false;
static bool ctrlSubscribed = false;
static uint16_t rscConnHandle = NO_CONN_HANDLE;
static uint16_t ctrlConnHandle = NO_CONN_HANDLE;
static bool statusDirty = false;
static bool pendingSpeedLog = false;
static bool pendingRscLog = false;

static double totalDistanceMeters = 0.0;
static uint32_t lastTickMs = 0;
static uint32_t lastLedUpdateMs = 0;

// Debounced button tracking (loop() only)
static bool lastRawButtonState = HIGH;
static bool stableButtonState = HIGH;
static uint32_t lastButtonChangeMs = 0;
static uint32_t buttonPressedAtMs = 0;
static bool longPressHandled = false;

static void updateStatusCharacteristic(uint16_t speedCentiKph, bool rscSub, bool ctrlSub) {
    if (!pCtrlStatus) return;
    uint8_t status[3] = {
        static_cast<uint8_t>(rscSub ? 1 : 0),
        static_cast<uint8_t>(speedCentiKph & 0xFF),
        static_cast<uint8_t>((speedCentiKph >> 8) & 0xFF)
    };
    pCtrlStatus->setValue(status, sizeof(status));
    if (ctrlSub) {
        pCtrlStatus->notify();
    }
}

class ServerCallbacks : public NimBLEServerCallbacks {
    void onConnect(NimBLEServer* server, NimBLEConnInfo& connInfo) override {
        if (server->getConnectedCount() < 3) {
            NimBLEDevice::startAdvertising();
        }
    }

    void onDisconnect(NimBLEServer* server, NimBLEConnInfo& connInfo, int reason) override {
        uint16_t handle = connInfo.getConnHandle();
        uint8_t remaining = server->getConnectedCount();
        portENTER_CRITICAL(&stateMux);
        if (handle == rscConnHandle || remaining == 0) {
            if (rscSubscribed) {
                rscSubscribed = false;
                pendingRscLog = true;
            }
            rscConnHandle = NO_CONN_HANDLE;
            statusDirty = true;
        }
        if (handle == ctrlConnHandle || remaining == 0) {
            ctrlSubscribed = false;
            ctrlConnHandle = NO_CONN_HANDLE;
            statusDirty = true;
        }
        portEXIT_CRITICAL(&stateMux);
        NimBLEDevice::startAdvertising();
    }
};

class RscCallbacks : public NimBLECharacteristicCallbacks {
    void onSubscribe(NimBLECharacteristic* characteristic, NimBLEConnInfo& connInfo, uint16_t subValue) override {
        uint16_t handle = connInfo.getConnHandle();
        bool enabled = (subValue != 0);
        portENTER_CRITICAL(&stateMux);
        if (enabled) {
            rscConnHandle = handle;
            rscSubscribed = true;
        } else if (handle == rscConnHandle) {
            rscConnHandle = NO_CONN_HANDLE;
            rscSubscribed = false;
        }
        pendingRscLog = true;
        statusDirty = true;
        portEXIT_CRITICAL(&stateMux);
    }
};

class SpeedControlCallbacks : public NimBLECharacteristicCallbacks {
    void onWrite(NimBLECharacteristic* characteristic, NimBLEConnInfo& connInfo) override {
        NimBLEAttValue val = characteristic->getValue();
        if (val.size() >= 2) {
            uint16_t centiKph = static_cast<uint8_t>(val[0]) | (static_cast<uint16_t>(static_cast<uint8_t>(val[1])) << 8);
            if (centiKph > 4000) centiKph = 4000;  // clamp at 40.00 km/h
            portENTER_CRITICAL(&stateMux);
            targetSpeedCentiKph = centiKph;
            pendingSpeedLog = true;
            statusDirty = true;
            portEXIT_CRITICAL(&stateMux);
        }
    }
};

class StatusCallbacks : public NimBLECharacteristicCallbacks {
    void onSubscribe(NimBLECharacteristic* characteristic, NimBLEConnInfo& connInfo, uint16_t subValue) override {
        uint16_t handle = connInfo.getConnHandle();
        bool enabled = (subValue != 0);
        portENTER_CRITICAL(&stateMux);
        if (enabled) {
            ctrlConnHandle = handle;
            ctrlSubscribed = true;
        } else if (handle == ctrlConnHandle) {
            ctrlConnHandle = NO_CONN_HANDLE;
            ctrlSubscribed = false;
        }
        statusDirty = true;
        portEXIT_CRITICAL(&stateMux);
    }
};

static void updateLed(uint32_t nowMs, uint16_t speedCentiKph, bool rscSub, int connCount) {
    if (speedCentiKph > 0 && rscSub) {
        // Pulsing green when actively sending speed to watch
        uint8_t pulse = (nowMs / 500) % 2 == 0 ? 45 : 12;
        pixels.setPixelColor(0, pixels.Color(0, pulse, 0));
        digitalWrite(BLUE_LED_PIN, HIGH);
    } else if (rscSub) {
        // Solid green: watch subscribed, speed 0
        pixels.setPixelColor(0, pixels.Color(0, 28, 0));
        digitalWrite(BLUE_LED_PIN, HIGH);
    } else if (connCount > 0) {
        // Cyan: phone connected, waiting for watch
        pixels.setPixelColor(0, pixels.Color(0, 20, 30));
        digitalWrite(BLUE_LED_PIN, LOW);
    } else {
        // Dim blue: advertising, waiting for connections
        pixels.setPixelColor(0, pixels.Color(0, 0, 24));
        digitalWrite(BLUE_LED_PIN, LOW);
    }
    pixels.show();
}

static void sendRscNotification(double dtSeconds, uint16_t speedCentiKph, bool rscSub) {
    double speedMps = static_cast<double>(speedCentiKph) / 360.0;  // (centiKph / 100) / 3.6
    totalDistanceMeters += speedMps * dtSeconds;

    uint16_t speedField = static_cast<uint16_t>(lround(speedMps * 256.0));
    uint32_t distDecimeters = static_cast<uint32_t>(totalDistanceMeters * 10.0);

    // Flags: 0x02 = Total Distance Present
    uint8_t packet[8] = {
        0x02,
        static_cast<uint8_t>(speedField & 0xFF),
        static_cast<uint8_t>((speedField >> 8) & 0xFF),
        0x00,  // cadence: unknown (watch estimates or ignores)
        static_cast<uint8_t>(distDecimeters & 0xFF),
        static_cast<uint8_t>((distDecimeters >> 8) & 0xFF),
        static_cast<uint8_t>((distDecimeters >> 16) & 0xFF),
        static_cast<uint8_t>((distDecimeters >> 24) & 0xFF)
    };

    pRscMeas->setValue(packet, sizeof(packet));
    if (rscSub) {
        pRscMeas->notify();
    }
}

void setup() {
    Serial.begin(115200);

    pinMode(RGB_POWER_PIN, OUTPUT);
    digitalWrite(RGB_POWER_PIN, HIGH);
    pinMode(BUTTON_PIN, INPUT_PULLUP);
    pinMode(BLUE_LED_PIN, OUTPUT);
    digitalWrite(BLUE_LED_PIN, LOW);

    pixels.begin();
    pixels.setBrightness(40);
    pixels.setPixelColor(0, pixels.Color(0, 0, 24));
    pixels.show();

    NimBLEDevice::init("TreadPod M5");
    NimBLEDevice::setSecurityAuth(false, false, false);  // unbonded for COROS compatibility
    NimBLEDevice::setPower(ESP_PWR_LVL_P9);

    pServer = NimBLEDevice::createServer();
    pServer->setCallbacks(new ServerCallbacks());

    // 1. Standard RSC service (0x1814) for COROS watch
    NimBLEService* pRscService = pServer->createService(NimBLEUUID(RSC_SERVICE_UUID));
    pRscMeas = pRscService->createCharacteristic(
        NimBLEUUID(RSC_MEASUREMENT_UUID),
        NIMBLE_PROPERTY::NOTIFY
    );
    pRscMeas->setCallbacks(new RscCallbacks());

    NimBLECharacteristic* pRscFeature = pRscService->createCharacteristic(
        NimBLEUUID(RSC_FEATURE_UUID),
        NIMBLE_PROPERTY::READ
    );
    uint8_t rscFeatureVal[2] = {0x02, 0x00};  // Total Distance Supported
    pRscFeature->setValue(rscFeatureVal, sizeof(rscFeatureVal));

    NimBLECharacteristic* pSensorLoc = pRscService->createCharacteristic(
        NimBLEUUID(SENSOR_LOCATION_UUID),
        NIMBLE_PROPERTY::READ
    );
    uint8_t sensorLocVal[1] = {0x02};  // In Shoe
    pSensorLoc->setValue(sensorLocVal, sizeof(sensorLocVal));
    pRscService->start();

    // 2. Custom TreadPod Control service for Android app
    NimBLEService* pCtrlService = pServer->createService(CTRL_SERVICE_UUID);
    pCtrlSpeed = pCtrlService->createCharacteristic(
        CTRL_SPEED_UUID,
        NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR
    );
    uint8_t initSpeed[2] = {0x00, 0x00};
    pCtrlSpeed->setValue(initSpeed, sizeof(initSpeed));
    pCtrlSpeed->setCallbacks(new SpeedControlCallbacks());

    pCtrlStatus = pCtrlService->createCharacteristic(
        CTRL_STATUS_UUID,
        NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY
    );
    pCtrlStatus->setCallbacks(new StatusCallbacks());
    updateStatusCharacteristic(0, false, false);
    pCtrlService->start();

    NimBLEAdvertising* pAdvertising = NimBLEDevice::getAdvertising();
    pAdvertising->addServiceUUID(NimBLEUUID(RSC_SERVICE_UUID));
    pAdvertising->addServiceUUID(NimBLEUUID(CTRL_SERVICE_UUID));
    pAdvertising->enableScanResponse(true);
    pAdvertising->start();

    lastTickMs = millis();
    lastLedUpdateMs = lastTickMs;
    Serial.println("TreadPod M5 advertising started.");
}

void loop() {
    uint32_t now = millis();

    // Debounced button: short press resets speed to 0; long press (2s) also resets distance
    bool rawBtn = digitalRead(BUTTON_PIN);
    if (rawBtn != lastRawButtonState) {
        lastRawButtonState = rawBtn;
        lastButtonChangeMs = now;
    }
    if ((now - lastButtonChangeMs) >= BUTTON_DEBOUNCE_MS && rawBtn != stableButtonState) {
        stableButtonState = rawBtn;
        if (stableButtonState == LOW) {
            buttonPressedAtMs = now;
            longPressHandled = false;
            portENTER_CRITICAL(&stateMux);
            targetSpeedCentiKph = 0;
            statusDirty = true;
            portEXIT_CRITICAL(&stateMux);
            Serial.println("Button pressed: speed reset to 0");
        }
    }
    if (stableButtonState == LOW && !longPressHandled && (now - buttonPressedAtMs) >= BUTTON_LONG_PRESS_MS) {
        longPressHandled = true;
        totalDistanceMeters = 0.0;
        Serial.println("Button long press: distance reset to 0");
        pixels.setPixelColor(0, pixels.Color(40, 40, 40));
        pixels.show();
        lastLedUpdateMs = now;
    }

    uint16_t speedSnapshot;
    bool rscSubSnapshot;
    bool ctrlSubSnapshot;
    bool flushStatus;
    bool logSpeed;
    bool logRsc;

    portENTER_CRITICAL(&stateMux);
    speedSnapshot = targetSpeedCentiKph;
    rscSubSnapshot = rscSubscribed;
    ctrlSubSnapshot = ctrlSubscribed;
    flushStatus = statusDirty;
    statusDirty = false;
    logSpeed = pendingSpeedLog;
    pendingSpeedLog = false;
    logRsc = pendingRscLog;
    pendingRscLog = false;
    portEXIT_CRITICAL(&stateMux);

    if (logRsc) {
        Serial.printf("RSC subscribed: %s\n", rscSubSnapshot ? "yes" : "no");
    }
    if (logSpeed) {
        Serial.printf("Target speed: %.2f km/h\n", speedSnapshot / 100.0);
    }
    if (flushStatus) {
        updateStatusCharacteristic(speedSnapshot, rscSubSnapshot, ctrlSubSnapshot);
    }

    if (now - lastTickMs >= RSC_NOTIFY_INTERVAL_MS) {
        double dt = static_cast<double>(now - lastTickMs) / 1000.0;
        lastTickMs = now;
        sendRscNotification(dt, speedSnapshot, rscSubSnapshot);
    }

    if (now - lastLedUpdateMs >= LED_UPDATE_INTERVAL_MS) {
        lastLedUpdateMs = now;
        int connCount = pServer ? pServer->getConnectedCount() : 0;
        updateLed(now, speedSnapshot, rscSubSnapshot, connCount);
    }

    delay(20);
}
