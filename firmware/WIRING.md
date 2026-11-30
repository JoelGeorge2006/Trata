# Trata Firmware Wiring Guide (`esp32dev` + LoRa-02 `SX1278` @ `433.0 MHz`)

Target board for both **base** (`env:base`) and **case** (`env:case`): **38-pin `esp32dev` (ESP32-WROOM-32)** paired with an **Ai-Thinker LoRa-02 (`SX1278`, 433 MHz)** transceiver module.

> **CRITICAL SAFETY CHECKS BEFORE POWERING ON:**
> 1. **Attach the 433 MHz antenna** to the IPEX/U.FL or SMA connector on **both** LoRa-02 modules before powering on or running any LoRa TX test. Transmitting without a tuned 433 MHz antenna can permanently damage the `SX1278` PA.
> 2. **Power LoRa-02 from 3.3 V ONLY (`3V3`).** The `SX1278` is NOT 5 V tolerant on `VCC` or any SPI/control pin.
> 3. **Do NOT drive a 5 V buzzer directly from GPIO 33.** ESP32 GPIOs output 3.3 V with low current capacity (~12–20 mA recommended, 40 mA abs max) and are **not 5 V tolerant**. Always use a low-side NPN transistor or N-MOSFET driver powered from `5V`/`VIN` (plus a flyback diode if the buzzer is inductive/electromagnetic — see §3.5).
> 4. **Base board requires NO external peripherals** beyond the LoRa-02 module, 433 MHz antenna, and USB cable to the laptop (`115200 8N1`). Base uses the on-board blue LED on **GPIO 2** (`kPinBaseLed`).

---

## 1. Radio Wiring: LoRa-02 (`SX1278` @ `433.0 MHz`) — Base & Case

Both `env:base` and `env:case` share the exact same VSPI wiring to the LoRa-02 (`SX1278`) module. The `SX1278` has **no `BUSY` pin** (unlike `SX1262`); `DIO0` is used for TX-done / RX-done interrupts.

Locked RF parameters (`trata_config.h`): `433.0 MHz`, `SF9`, `BW 125 kHz`, `CR 4/5`, sync word `0x12`, preamble `8`, explicit header, CRC ON, `14 dBm`.

| LoRa-02 Pin | `esp32dev` Pin | `trata_config.h` Constant | Notes |
|---|---|---|---|
| `3.3V` / `VCC` | **3V3** | — | 3.3 V regulated supply only (add 10 µF decoupling cap if breadboarding) |
| `GND` | **GND** | — | Common ground |
| `SCK` | **GPIO 18** | `kPinLoraSck = 18` | VSPI SCK |
| `MISO` | **GPIO 19** | `kPinLoraMiso = 19` | VSPI MISO |
| `MOSI` | **GPIO 23** | `kPinLoraMosi = 23` | VSPI MOSI |
| `NSS` (`CS`) | **GPIO 5** | `kPinLoraNss = 5` | VSPI CS |
| `RESET` (`RST`) | **GPIO 14** | `kPinLoraRst = 14` | Active-LOW reset |
| `DIO0` | **GPIO 4** | `kPinLoraDio0 = 4` | Packet TX/RX IRQ (`RISING`) |
| `DIO1` / `DIO2` | *Not connected* | — | Leave unconnected |

---

## 2. Base Board Wiring (`env:base`)

1. Wire the LoRa-02 (`SX1278`) module per **§1** and attach its 433 MHz antenna.
2. Connect USB-UART to the laptop (`115200 8N1`).
3. **Status LED**: Uses the `esp32dev` on-board LED on **GPIO 2** (`kPinBaseLed = 2`), active HIGH. Blinks on LoRa RX and `TXOK`. No external LED wiring is required.

---

## 3. Case Board External Wiring (`env:case`)

In addition to the LoRa-02 module in **§1**, wire the following bench peripherals to the `esp32dev` case board.

### 3.1 Shared I2C Bus (`OLED 0x3C`, `BMP280 0x76`, `MPU6050 0x68`)

All three I2C devices share the hardware I2C bus on `SDA = GPIO 21` and `SCL = GPIO 22` (`Wire.begin(kPinI2cSda, kPinI2cScl)`).

| Signal | `esp32dev` Pin | `trata_config.h` Constant | Notes |
|---|---|---|---|
| `SDA` | **GPIO 21** | `kPinI2cSda = 21` | Shared I2C data (ensure 3.3 V logic) |
| `SCL` | **GPIO 22** | `kPinI2cScl = 22` | Shared I2C clock (most breakout boards include pull-ups) |
| `VCC` | **3V3** | — | 3.3 V power for all I2C breakouts |
| `GND` | **GND** | — | Common ground |

| I2C Device | 7-bit Address | `trata_config.h` Constant | Purpose & Notes |
|---|---|---|---|
| `0.96" OLED` (SSD1306 128×64) | **`0x3C`** | `kI2cAddrOled = 0x3C` | Displays live state (`IDLE / SENDING / RETRY / RECEIVED / RESCUE ACK / BEACON`), `device_id`, `seq`, `ETA` |
| `BMP280` Barometer | **`0x76`** | `kI2cAddrBmp280 = 0x76` | §6.5 floor estimator (verify `SDO` tied to `GND` for `0x76`; `VCC` gives `0x77`). Chip ID `0x58` |
| `MPU6050` 6-axis IMU | **`0x68`** | `kI2cAddrMpu6050 = 0x68` | Backup physical-tap / motion sensor (`AD0` tied to `GND` or floating low for `0x68`) |

### 3.2 `INMP441` I2S Microphone (Knock Detector, §6.6)

| `INMP441` Pin | `esp32dev` Pin | `trata_config.h` Constant | Notes |
|---|---|---|---|
| `VDD` | **3V3** | — | 3.3 V only |
| `GND` | **GND** | — | Common ground |
| `L/R` | **GND** | — | Selects **Left** I2S channel |
| `SCK` (`BCLK`) | **GPIO 16** | `kPinI2sSck = 16` | I2S bit clock |
| `WS` (`LRCLK`) | **GPIO 17** | `kPinI2sWs = 17` | I2S word select (`16 kHz`) |
| `SD` (`DOUT`) | **GPIO 34** | `kPinI2sSd = 34` | I2S serial data (`GPIO 34` is input-only — ideal for I2S `DIN`) |

> **Hardware Notes:**
> - `GPIO 16` and `GPIO 17` are free general-purpose GPIOs on **ESP32-WROOM-32 (`esp32dev`)**. *(Do not confuse with ESP32-WROVER modules where GPIOs 16/17 are reserved for PSRAM.)*
> - `GPIO 34` is **input-only** on ESP32 (no internal pull-up/pull-down) and is used strictly as the I2S data input (`SD`).

### 3.3 Discrete Active-HIGH Status LEDs

Wire each LED anode through a **220 Ω – 330 Ω** current-limiting resistor to its assigned GPIO, and connect all cathodes to **GND** (active HIGH: `HIGH` = ON, `LOW` = OFF).

| LED Color | Resistor | `esp32dev` Pin | `trata_config.h` Constant | Meaning |
|---|---|---|---|---|
| **Yellow** | 220 Ω – 330 Ω | **GPIO 25** | `kPinLedYellow = 25` | Sending / waiting (SOS or normal beacon) |
| **Green** | 220 Ω – 330 Ω | **GPIO 26** | `kPinLedGreen = 26` | `RECEIVED` (solid 3 s then periodic blink) / `RESCUE_ACK` (double-flash) |
| **Red** | 220 Ω – 330 Ω | **GPIO 27** | `kPinLedRed = 27` | Retrying (2 Hz) / forced-dead beacon (1 Hz) |
| Cathodes (`-`) | — | **GND** | — | Common ground |

### 3.4 Onboard Push Button — ESP32 `BOOT` (`GPIO 0`, `ext0` Wake & Gestures, Zero External Wiring)

No external push button wiring is required. The case firmware uses the **onboard `BOOT` button** built into the 38-pin `esp32dev` board on **`GPIO 0`** (`kPinBtn = 0`), configured as `INPUT_PULLUP` and **active LOW** (`0` = pressed).

| Control | `esp32dev` Pin | `trata_config.h` Constant | External Wiring | Notes |
|---|---|---|---|---|
| Onboard `BOOT` button | **GPIO 0** | `kPinBtn = 0` | **None** (built-in) | `INPUT_PULLUP`, active LOW (`0` = pressed), `RTC_GPIO11` (`esp_sleep_enable_ext0_wakeup(GPIO_NUM_0, 0)`) |

> **ESP32 Strapping-Pin & Deep-Sleep Note (`GPIO 0`):**
> - `GPIO 0` is an ESP32 boot strapping pin with an internal pull-up (pulled **HIGH** at boot). The ESP32 enters serial download mode **only** if `GPIO 0` is held **LOW** during reset or power-up.
> - After boot completes, `GPIO 0` is safe to use as an `INPUT_PULLUP` push button (do not press `BOOT` while resetting/powering on unless intentionally flashing).
> - `GPIO 0` is **`RTC_GPIO11`**, so deep-sleep `ext0` wake (`esp_sleep_enable_ext0_wakeup(GPIO_NUM_0, 0)`) continues to work cleanly.

Gestures (optional manual override alongside automatic 30 s BLE heartbeat loss / disconnect): **Short press** = voice SOS / beacon; **Long press (`>= 2 s`)** = forced phone-dead beacon; **Very-long press (`>= 8 s`)** = local stand-down.

### 3.5 5 V Buzzer (`GPIO 33` — Transistor Driver Required)

> **SAFETY WARNING — DO NOT CONNECT A 5 V BUZZER DIRECTLY TO GPIO 33:**
> Driving a 5 V active or passive buzzer directly from a 3.3 V ESP32 GPIO pin can fail to actuate the buzzer, draw excessive current (>40 mA), or expose `GPIO 33` to 5 V / inductive flyback spikes and permanently damage the ESP32.

Use a **low-side NPN transistor** (e.g., `2N2222`, `S8050`, or `BC547`) or logic-level **N-MOSFET** (e.g., `2N7000` / `AO3400`):

- **Base / Gate**: `GPIO 33` (`kPinBuzzer = 33`) → **1 kΩ resistor** → NPN Base (or ~220 Ω gate resistor + 10 kΩ pull-down to `GND` for N-MOSFET).
- **Emitter / Source**: `GND`.
- **Collector / Drain**: Buzzer `-` terminal.
- **Buzzer `+` terminal**: **`5V` / `VIN`** rail.
- **Flyback diode** *(mandatory for electromagnetic/inductive buzzers; good practice for all 5 V buzzers)*: `1N4148` or `1N5819` across the buzzer terminals (**cathode to `5V`/`VIN`**, **anode to Collector/Drain**).

| Signal | `esp32dev` Pin | `trata_config.h` Constant | Behavior |
|---|---|---|---|
| Buzzer Drive (active HIGH at transistor base/gate) | **GPIO 33** | `kPinBuzzer = 33` | Short chirp on `RECEIVED`; double-beep on `RESCUE_ACK` |

---

## 4. Pin Summary Verification (`esp32dev`)

Reserved / strapping / flash GPIOs avoided for external wiring: `GPIO 1, 3, 6–11, 12, 15` (`GPIO 0` is used strictly via the onboard `BOOT` button after boot, with zero external wiring).
All active pins: `0` (Case onboard `BOOT` button, `RTC_GPIO11`, `INPUT_PULLUP` active LOW), `2` (Base LED), `4, 5, 14, 18, 19, 23` (LoRa-02 SPI + RST/DIO0), `16, 17, 34` (INMP441 I2S), `21, 22` (I2C: OLED `0x3C`, BMP280 `0x76`, MPU6050 `0x68`), `25, 26, 27` (Yellow/Green/Red LEDs), `33` (Buzzer driver).
