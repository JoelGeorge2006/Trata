# Trata 3-Tap LoRa Emergency Case — Complete Hardware & Wiring Plan

This document specifies the complete hardware architecture, Bill of Materials (BOM), pin-to-pin connections, power-gating (<20 µA deep sleep), and bring-up checklist matching [`firmware/lib/trata_core/src/trata_config.h`](lib/trata_core/src/trata_config.h), [`firmware/src/case/main.cpp`](src/case/main.cpp), and [`firmware/src/base/main.cpp`](src/base/main.cpp).

---

## 1. Bill of Materials (BOM)

### A. Emergency Case Node (`env:case`)
| # | Component | Model / Spec | Purpose |
|---|---|---|---|
| 1 | MCU | **38-pin `esp32dev` (ESP32-WROOM-32)** | Main controller, BLE 5.0, Edge AI DSP, Deep Sleep |
| 2 | LoRa Radio | **SX1276 / RFM95W (868 MHz, IN865)** *(or SX1278 for 433 MHz bench testing)* | 865–868 MHz IN865 SF10/SF11 TX/RX |
| 3 | Antenna | **865–868 MHz tuned whip / PCB / IPEX antenna** | Mandatory before powering radio TX |
| 4 | 3-Axis Accelerometer | **MPU6050** (GY-521 breakout, I2C `0x68`) | <10 µA cycle-mode motion wake (`INT`) + 3-tap detection |
| 5 | MEMS Microphone | **INMP441** (I2S digital mic) | 16 kHz 10-second voice capture |
| 6 | GPS Module | **NEO-6M / ATGM336H** (UART 9600 baud) | Live NMEA coordinates (`$GPGGA` / `$GPRMC`) |
| 7 | Piezo Buzzer | **5 V Active Piezo Buzzer** | Double-beep, long-beep, triple-beep cues |
| 8 | Buzzer Driver | **2N2222 / S8050 NPN** (or 2N7000 N-MOSFET) + **1 kΩ** resistor + **1N4148** diode | Safe low-side switching from `GPIO 33` |
| 9 | Peripheral Load Switch | **AO3401 P-MOSFET** (or BSS84) + **10 kΩ** pull-up | Cuts power to Mic + GPS in deep sleep (`GPIO 32`) |
| 10 | Status LEDs | **Yellow, Green, Red 3 mm LEDs** + **3× 220 Ω–330 Ω** resistors | Visual status (`GPIO 25, 26, 27`) |
| 11 | Battery & Monitor | **3.7 V LiPo (500–1000 mAh)** + **TP4056** + **3.3 V LDO (MCP1700 / HT7333)** + **2× 100 kΩ** resistors | Low-quiescent (<4 µA) 3.3 V rail + 1:1 divider on `GPIO 36` |
| 12 | Optional I2C Sensors | **0.96" SSD1306 OLED (`0x3C`)**, **BMP280 (`0x76`)** | Optional display & baro floor estimation |

### B. Gateway / Base Node (`env:base`)
| # | Component | Model / Spec | Purpose |
|---|---|---|---|
| 1 | MCU | **38-pin `esp32dev` (ESP32-WROOM-32)** | USB-Serial bridge (`115200 8N1`) & ACK controller |
| 2 | LoRa Radio | **SX1276 / RFM95W (868 MHz, IN865)** | Multi-channel IN865 scanner & ACK TX |
| 3 | Antenna | **865–868 MHz tuned antenna** | Mandatory before powering radio TX |
| 4 | Host | **Laptop / Raspberry Pi** running `gateway/trata_gateway.py` | Decodes `<=85`-byte packets into English alerts |

---

## 2. System Block Diagram

```mermaid
flowchart LR
    BATT["3.7V LiPo + 3.3V Low-Iq LDO"] --> ESP["ESP32-WROOM-32 (esp32dev)"]
    BATT -->|"100k / 100k Divider"| ADC["GPIO 36 (Battery ADC)"]
    BATT -->|"5V / VIN"| BUZ["5V Piezo Buzzer"]

    ESP -->|"VSPI (18,19,23,5) + RST 14 + DIO0 4"| LORA["SX1276 / LoRa-02 (865-868 MHz)"]
    ESP -->|"I2C (SDA 21, SCL 22)"| MPU["MPU6050 (0x68)"]
    MPU -->|"INT (RTC_GPIO5 Wake)"| INT["GPIO 35"]

    ESP -->|"GPIO 32 Load Switch"| SW["Switched 3.3V Rail"]
    SW --> MIC["INMP441 I2S Mic (SCK 16, WS 17, SD 34)"]
    SW --> GPS["GPS Module (RX2 13, TX2 15)"]

    ESP -->|"GPIO 33 -> 1k -> NPN"| BUZ
    ESP -->|"GPIO 25 / 26 / 27"| LEDS["Yellow / Green / Red LEDs"]
```

---

## 3. Case Node (`env:case`) Pin-by-Pin Connections

### 3.1 LoRa Transceiver (VSPI)
| LoRa Pin | `esp32dev` Pin | `trata_config.h` | Notes |
|---|---|---|---|
| `VCC` | `3V3` | — | **3.3 V ONLY** (never 5 V); add 10 µF decoupling cap |
| `GND` | `GND` | — | Common ground |
| `SCK` | `GPIO 18` | `kPinLoraSck = 18` | VSPI Clock |
| `MISO` | `GPIO 19` | `kPinLoraMiso = 19` | VSPI MISO |
| `MOSI` | `GPIO 23` | `kPinLoraMosi = 23` | VSPI MOSI |
| `NSS` (`CS`) | `GPIO 5` | `kPinLoraNss = 5` | VSPI Chip Select |
| `RST` | `GPIO 14` | `kPinLoraRst = 14` | Active-LOW Reset |
| `DIO0` | `GPIO 4` | `kPinLoraDio0 = 4` | TX/RX Done Interrupt (`RISING`) |

### 3.2 `MPU6050` 3-Axis Accelerometer (Always-On Ultra-Low-Power Wake)
| `MPU6050` Pin | `esp32dev` Pin | `trata_config.h` | Notes |
|---|---|---|---|
| `VCC` | `3V3` | — | Always-on 3.3 V (~10 µA in 20 Hz Cycle Mode) |
| `GND` | `GND` | — | Common ground |
| `SDA` | `GPIO 21` | `kPinI2cSda = 21` | Shared I2C (`0x68`) |
| `SCL` | `GPIO 22` | `kPinI2cScl = 22` | Shared I2C |
| `AD0` | `GND` | `kI2cAddrMpu6050 = 0x68` | Sets I2C address `0x68` |
| `INT` | `GPIO 35` | `kPinImuInt = 35` | `RTC_GPIO5` (`ext0` active-HIGH wake from deep sleep) |

> **Note:** `GPIO 35` is input-only with no internal pull-down. The MPU6050 `INT` pin is push-pull active-HIGH (`INT_PIN_CFG = 0x20`).

### 3.3 Switched Peripheral Power Rail (`GPIO 32`)
To achieve **<20 µA deep sleep**, the `INMP441` microphone and `GPS` module must be completely powered off during sleep:
- Connect `GPIO 32` (`kPinPeriphPwr = 32`) to a high-side load switch (e.g., **AO3401 P-MOSFET** driven by an NPN/N-MOSFET, or a dedicated load-switch IC like **TPS22917** with active-HIGH `ON` pin).
- When `GPIO 32 = HIGH`, the switched `3V3_PERIPH` rail powers both `INMP441` and `GPS`.
- When `GPIO 32 = LOW` (deep sleep), `3V3_PERIPH` drops to 0 V (0 µA leakage from Mic & GPS).

### 3.4 `INMP441` I2S MEMS Microphone
| `INMP441` Pin | Connection | `trata_config.h` | Notes |
|---|---|---|---|
| `VDD` | `3V3_PERIPH` | `kPinPeriphPwr = 32` | Switched 3.3 V rail |
| `GND` | `GND` | — | Common ground |
| `L/R` | `GND` | — | Selects Left I2S channel |
| `SCK` (`BCLK`) | `GPIO 16` | `kPinI2sSck = 16` | I2S Bit Clock |
| `WS` (`LRCLK`) | `GPIO 17` | `kPinI2sWs = 17` | I2S Word Select (`16 kHz`) |
| `SD` (`DOUT`) | `GPIO 34` | `kPinI2sSd = 34` | Input-only GPIO |

### 3.5 GPS Module (`NEO-6M` / `ATGM336H`, 9600 Baud UART2)
| GPS Pin | Connection | `trata_config.h` | Notes |
|---|---|---|---|
| `VCC` | `3V3_PERIPH` | `kPinPeriphPwr = 32` | Switched 3.3 V rail |
| `GND` | `GND` | — | Common ground |
| `TX` | `GPIO 13` | `kPinGpsRx = 13` | ESP32 `UART2 RX` |
| `RX` | `GPIO 15` | `kPinGpsTx = 15` | ESP32 `UART2 TX` (optional) |

### 3.6 Piezo Buzzer Driver (`GPIO 33`)
Never connect a 5 V buzzer directly to `GPIO 33`. Use a low-side NPN driver:
- `GPIO 33` (`kPinBuzzer = 33`) → **1 kΩ resistor** → **NPN Base** (`2N2222` / `S8050`).
- **NPN Emitter** → `GND`.
- **NPN Collector** → **Buzzer `-`**.
- **Buzzer `+`** → `5V` / `VIN` (or `3V3` if using a 3.3 V active piezo).
- **1N4148 flyback diode** across buzzer (`Cathode` to `+`, `Anode` to Collector).

### 3.7 Status LEDs, Battery ADC & Onboard Button
| Signal | `esp32dev` Pin | `trata_config.h` | Connection |
|---|---|---|---|
| Yellow LED | `GPIO 25` | `kPinLedYellow = 25` | `GPIO 25` → 220 Ω → Anode; Cathode → `GND` |
| Green LED | `GPIO 26` | `kPinLedGreen = 26` | `GPIO 26` → 220 Ω → Anode; Cathode → `GND` |
| Red LED | `GPIO 27` | `kPinLedRed = 27` | `GPIO 27` → 220 Ω → Anode; Cathode → `GND` |
| Battery ADC | `GPIO 36` | `kPinBattAdc = 36` | Midpoint of `100 kΩ` (to `VBAT+`) + `100 kΩ` (to `GND`) + `100 nF` cap to `GND` |
| `BOOT` Button | `GPIO 0` | `kPinBtn = 0` | Built-in onboard button (zero external wiring) |

---

## 4. Gateway / Base Node (`env:base`) Connections

1. Connect the **SX1276 / LoRa-02** module using the exact same VSPI pins as **§3.1** (`NSS=5, SCK=18, MISO=19, MOSI=23, RST=14, DIO0=4, VCC=3V3, GND=GND`).
2. Attach the **865–868 MHz antenna**.
3. Status LED uses the onboard LED on **`GPIO 2`** (`kPinBaseLed = 2`).
4. Connect via USB cable to the responder laptop running:
   ```sh
   python3 gateway/trata_gateway.py --port /dev/ttyUSB0
   ```

---

## 5. Deep-Sleep Current Budget (<20 µA Target)

| Subsystem | Sleep State | Typical Current |
|---|---|---|
| ESP32-WROOM-32 | Deep sleep (`ext0` on `GPIO 35`, Wi-Fi/BT/ADC off) | ~10 µA |
| MPU6050 | Cycle mode (`20 Hz`, gyro disabled, `TEMP_DIS=1`) | ~8–10 µA |
| SX1276 / SX1278 | `radio.sleep()` | ~0.2–1.0 µA |
| INMP441 + GPS | Cut off via `GPIO 32` load switch | 0 µA |
| 3.3 V LDO (MCP1700 / HT7333) | Quiescent current | ~1.6–2.5 µA |
| **Total** | *(Using bare ESP32 module + low-Iq LDO, without dev-kit USB-UART chip)* | **~18–22 µA** |

> **DevKit Note:** Standard `esp32dev` USB-UART dev boards draw ~1–10 mA in deep sleep due to the onboard CP2102/CH340 and AMS1117-3.3 regulator. For final <20 µA battery measurements, use a bare `ESP32-WROOM-32` + `MCP1700-3302E` LDO (or cut the USB-UART/LDO trace on the devkit).

---

## 6. Bench Bring-Up Checklist

1. **Verify 3.3 V rail** before plugging in LoRa, MPU6050, INMP441, or GPS.
2. **Attach 865–868 MHz antennas** on both Case and Gateway before powering on.
3. **Verify I2C scan** (`0x68` for MPU6050).
4. **Verify Buzzer polarity** and NPN driver on `GPIO 33` (double-beep on 3-tap, long beep at 10 s, triple-beep on ACK).
5. **Test Gateway end-to-end:** Flash `env:base`, run `trata_gateway.py --port ...`, then trigger 3 taps on the Case and confirm `RX_CASE` + English responder alert output.
