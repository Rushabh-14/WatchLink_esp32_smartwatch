# ESP32 Smart Watch

[![Build Android APK](https://github.com/Rushabh-14/esp32-smartwatch/actions/workflows/build.yml/badge.svg)](https://github.com/Rushabh-14/WatchLink_esp32_smartwatch/actions/workflows/build.yml)
![Platform](https://img.shields.io/badge/firmware-ESP32%20(Arduino)-blue)
![Android](https://img.shields.io/badge/app-Android%209%2B-green)
![License](https://img.shields.io/badge/license-MIT-lightgrey)

A DIY smart watch built from an **ESP32 DevKit V1**, a **0.96" OLED** and a **single touch pad**, plus a companion **Android app** (Watch Link). The watch shows your phone's notifications and calls, lets you **answer or reject calls from your wrist**, counts steps with your phone's sensor, shows the weather, rings an alarm, and even has a game.

<p align="center">
  <img src="docs/images/watch.jpeg" alt="Finished ESP32 Smart Watch" width="350" height="350"/>
  <img src="docs/images/Second Screen Analog.jpeg" alt="Finished ESP32 Smart Watch" width="350" height="350"/>
</p>

---

## Table of contents
1. [Features](#features)
2. [How it works](#how-it-works)
3. [Hardware](#hardware)
4. [Getting started](#getting-started)
5. [Using the watch](#using-the-watch)
6. [Phone app](#phone-app)
7. [Bluetooth protocol](#bluetooth-protocol)
8. [Project structure](#project-structure)
9. [Troubleshooting](#troubleshooting)
10. [Known limitations](#known-limitations)
11. [Roadmap](#roadmap)
12. [License](#license)

---

## Features

**On the watch**
- Notifications from any app (WhatsApp, SMS, Gmail, ...) with a 5-second pop-up banner and vibration
- Incoming call screen with caller name and number, **answer / reject / hang up** from the watch
- Apple-Watch-style **icon app menu** (2 pages) and two watch faces (digital and analog with sweeping second hand)
- Steps (counted by the phone), distance, calories and a daily-goal bar
- Weather with a large icon and temperature (shown on the face too)
- Alarm with snooze (rings even in Do Not Disturb)
- Music controls with "now playing"
- Timer, torch, dice / coin flip, and a **Flappy Bird** game
- Find my phone (rings your phone loudly), Do Not Disturb, battery and phone-battery display
- The whole watch is controlled with **one touch pad** (tap, double tap, triple tap, hold)

**In the Android app (Watch Link)**
- Dark amber UI with Home, Steps, Faces, Tools and Setup tabs
- Live watch preview, one-tap sync, test message, reconnect
- Step ring, 7-day chart, adjustable daily goal
- Alarm, water and move reminders, Do Not Disturb sync, Find my watch
- Per-app switches to choose which notifications reach the watch
- Setup checklist with green ticks

<p align="center">
  <img src="docs/images/Home Page.jpeg" alt="Finished ESP32 Smart Watch" width="200" height="450"/>
  <img src="docs/images/Alarm and Notifications.jpeg" alt="Finished ESP32 Smart Watch" width="200" height="450"/>
  <img src="docs/images/Watch Faces.jpeg" alt="Finished ESP32 Smart Watch" width="200" height="450"/>
  <img src="docs/images/Steps Counting.jpeg" alt="Finished ESP32 Smart Watch" width="200" height="450"/>
</p>

---

## How it works

```mermaid
flowchart LR
  subgraph Phone["Android phone: Watch Link app"]
    N["Notifications"]
    C["Phone calls"]
    S["Step sensor"]
    W["Weather (Open-Meteo)"]
  end
  Phone <-->|"Bluetooth LE (GATT)"| ESP["ESP32 watch firmware"]
  ESP --> OLED["0.96 inch OLED"]
  TOUCH["TTP223B touch pad"] --> ESP
  ESP --> MOTOR["Vibration motor"]
```

The ESP32 acts as a BLE server named `ESP32-Watch`. The phone app scans for it, connects, and sends short text messages (time, notifications, steps, weather, ...). The watch sends commands back (answer call, play/pause, find phone, ...). No pairing in system Bluetooth settings is needed.

---

## Hardware

### Parts

| Part | Qty | Notes |
|---|---|---|
| ESP32 DevKit V1 | 1 | main board |
| 0.96" OLED, I2C, SSD1306 128x64 | 1 | 4 pins: VCC, GND, SCL, SDA (address 0x3C) |
| TTP223B touch module | 1 | leave solder pads A/B open |
| Coin vibration motor | 1 | optional |
| NPN transistor (BC547 / 2N2222) | 1 | motor driver, optional |
| 1 kOhm resistor | 1 | transistor base, optional |
| 1N4148 diode | 1 | across the motor, optional |
| 2 x 100 kOhm resistors | 2 | battery voltage divider, optional |
| 3.7 V LiPo + TP4056 + MT3608 (5 V boost) | 1 | for wireless use, optional |

### Wiring

| Part | Part pin | ESP32 pin |
|---|---|---|
| OLED | VCC | 3V3 |
| OLED | GND | GND |
| OLED | SDA | GPIO21 |
| OLED | SCL | GPIO22 |
| Touch pad | VCC | 3V3 |
| Touch pad | GND | GND |
| Touch pad | I/O | GPIO32 |
| Vibration motor driver | transistor base via 1k | GPIO33 |
| Battery sense (optional) | divider midpoint | GPIO34 |
| Extra buttons (optional) | UP / DOWN / OK to GND | GPIO25 / GPIO26 / GPIO27 |

<p align="center">
  <img src="docs/images/All Connections.jpeg" alt="Finished ESP32 Smart Watch" width="500" height="500"/>
</p>

**Vibration motor:** never connect the motor straight to a GPIO. Wire it like this: motor lead 1 to 3V3, motor lead 2 to the transistor collector, emitter to GND, GPIO33 to the base through 1 kOhm, and the 1N4148 diode across the motor (stripe towards 3V3).

**Battery sense:** LiPo+ to 100k to GPIO34 to 100k to GND. Without it the watch simply shows "USB".

**Power on battery:** LiPo to TP4056 (charging) to MT3608 set to 5 V to the ESP32 `VIN` pin. The DevKit's regulator needs about 5 V to run reliably. Handle LiPo cells carefully (never short, puncture or overcharge them).

> Do not touch the touch pad during power-up: the TTP223B calibrates for about one second.

---

## Getting started

### 1. Flash the firmware

1. Install the [Arduino IDE](https://www.arduino.cc/en/software) and add the **ESP32 board package** (Boards Manager, search "esp32" by Espressif).
2. Install these libraries from the Library Manager:
   - **U8g2** (by olikraus)
   - **NimBLE-Arduino version 1.4.3** (by h2zero). Use 1.4.x, version 2.x has a different API.
3. Open `firmware/smartwatch/smartwatch.ino`.
4. Select the board **ESP32 Dev Module** and your COM port.
5. Click **Verify**, then **Upload**. If upload hangs on "Connecting...", hold the **BOOT** button on the board until it starts.

If the OLED picture is shifted or noisy on the sides, your display uses the SH1106 chip: in the sketch, comment the SSD1306 line and uncomment the SH1106 line.

### 2. Get the Android app

**Option A: download the APK (easiest)**
Go to the **Releases** page of this repository and download `app-debug.apk`, or open the **Actions** tab, click the latest successful run and download the **WatchLink-apk** artifact (unzip it).

**Option B: build it yourself**
- *Android Studio:* open the `android/` folder, wait for Gradle sync, press Run.
- *Command line:* install JDK 17 and Gradle 8.7, then `cd android` and `gradle assembleDebug`. The APK appears in `android/app/build/outputs/apk/debug/`.
- *GitHub Actions:* fork or push this repo; the included workflow builds the APK on every push.

### 3. Install and set up the app

1. Copy the APK to your phone and open it. Allow "Install unknown apps" when asked.
2. Google Play Protect may say **"App blocked to protect your device"** (the app asks for call and notification access and is not from the Play Store). Open the Play Store, tap your profile picture, then **Play Protect**, tap the gear icon and turn off **Scan apps with Play Protect** for the install. Turn it back on afterwards.
3. Open **Watch Link** and go to the **Setup** tab. Tap each row until it shows a green tick:
   - **Permissions:** allow everything (Phone, Call logs, Contacts, Nearby devices, Physical activity, Location, Notifications)
   - **Notification access:** switch on Watch Link
   - **Watch service:** start it (a "Smartwatch link running" notification appears)
   - **Battery optimisation:** allow, so Android does not stop the app
4. Power the watch. Within a few seconds the Home tab shows **CONNECTED** and the OLED shows the time. Press **Sync everything** to send steps, weather, alarm and settings.

> On Xiaomi, Oppo, Vivo and similar phones, also enable **Autostart** for Watch Link.

---

## Using the watch

The watch is operated with **one touch pad**:

| Gesture | Meaning |
|---|---|
| 1 tap | NEXT |
| 2 quick taps | SELECT |
| 3 taps | ALT action |
| Hold (about 0.7 s) | BACK |

- **Watch face:** tap = switch digital / analog, 2 taps = open the app menu, 3 taps = find my phone
- **App menu:** tap = next icon, 2 taps = open, hold = back to the watch face. The menu has 2 pages and the selected icon is highlighted.
- **Inside an app:** hold = back to the app menu
- **Incoming call:** tap = **answer**, hold = **reject** (or hang up when connected)
- **Message pop-up:** tap = open it, hold = dismiss
- **Alarm ringing:** tap = dismiss, hold = snooze 5 minutes

| App | 1 tap | 2 taps | 3 taps |
|---|---|---|---|
| Msgs | scroll text | next message | clear all |
| Music | next track | play / pause | previous track |
| Timer | - | start / stop | reset |
| Steps | - | - | - |
| Temp (weather) | - | - | - |
| Alarm | - | switch on / off | - |
| Torch | - | - | - |
| Game (Flappy Bird) | flap | flap | flap |
| Dice | roll | roll | coin flip |
| Info | - | Do Not Disturb | - |

Optional physical buttons on GPIO25/26/27 also work: UP = previous / answer, DOWN = next / reject, OK = select.

---

## Phone app

| Tab | What it does |
|---|---|
| **Home** | Live watch preview and connection status, **Sync everything**, Test message, Reconnect, tiles for steps / goal / phone battery, weather card |
| **Steps** | Progress ring, distance, calories, 7-day bar chart, daily goal (+/- 500) |
| **Faces** | Choose the digital or analog watch face |
| **Tools** | Alarm (time picker), water reminder (30 min to 2 h), move reminder, Do Not Disturb, Find my watch, per-app notification switches |
| **Setup** | Permissions, notification access, service on/off, battery optimisation |

- **Steps** come from the phone's built-in step-counter sensor and are stored per day (history survives reboots).
- **Weather** uses the free [Open-Meteo](https://open-meteo.com) API (no account or key). Open the app once with Location allowed so your position is saved.
- **Notification apps** list fills in as apps send notifications; switch off the ones you do not want on the watch.

---

## Bluetooth protocol

Service UUID `6e400001-b5a3-f393-e0a9-e50e24dcca9e`, device name `ESP32-Watch`.

| Characteristic | UUID | Direction | Properties |
|---|---|---|---|
| RX | `6e400002-b5a3-f393-e0a9-e50e24dcca9e` | phone to watch | write |
| TX | `6e400003-b5a3-f393-e0a9-e50e24dcca9e` | watch to phone | notify |

Messages are ASCII text, fields separated by `|`, at most about 170 bytes.

**Phone to watch**

| Message | Meaning |
|---|---|
| `T\|<local epoch seconds>` | set the clock |
| `F\|0/1` | watch face (0 digital, 1 analog) |
| `N\|app\|title\|text` | notification |
| `C\|name\|number` / `CA` / `CE` | call ringing / call active / call ended |
| `M\|title\|artist` | now playing |
| `S\|steps\|goal` | steps today and daily goal |
| `B\|percent` | phone battery |
| `W\|temp\|category` | weather (0 clear, 1 cloudy, 2 fog, 3 rain, 4 snow, 5 storm) |
| `A\|hh\|mm\|on` | alarm |
| `D\|0/1` | Do Not Disturb |
| `V\|ms` | find my watch (vibrate) |

**Watch to phone:** `ANSWER`, `REJECT`, `HANGUP`, `FIND`, `PLAY`, `NEXT`, `PREV`, `VOLU`, `VOLD`.

---

## Project structure

```
esp32-smartwatch/
|-- firmware/
|   `-- smartwatch/
|       `-- smartwatch.ino        ESP32 Arduino sketch
|-- android/                      Android Studio / Gradle project
|   `-- app/src/main/
|       |-- AndroidManifest.xml
|       `-- java/com/example/watch/
|           |-- MainActivity.kt   5-tab UI
|           |-- WatchService.kt   BLE link, steps, weather, calls, reminders
|           |-- NotifListener.kt  forwards notifications
|           `-- Store.kt          settings and step history
|-- docs/
|   |-- GITHUB_GUIDE.md           how to publish this project on GitHub
|   `-- images/                   photos and screenshots
|-- .github/workflows/build.yml   builds the APK in the cloud
|-- LICENSE
`-- README.md
```

---

## Troubleshooting

| Problem | Fix |
|---|---|
| Arduino error `'Ev' does not name a type` | Use the sketch from this repo (types are declared before the first function). |
| Arduino error about `NimBLE` or `onWrite` | Install **NimBLE-Arduino 1.4.3**, not 2.x. |
| OLED blank | Check SDA (GPIO21) and SCL (GPIO22); check VCC is 3V3; try the SH1106 line. |
| OLED picture shifted or noisy edge | Switch to the SH1106 constructor in the sketch. |
| "App blocked to protect your device" | Temporarily turn off Play Protect scanning (see Getting started). |
| "App wasn't installed" | Uninstall the old Watch Link first. Each CI build is signed with a new debug key. |
| Watch shows "Waiting for phone..." | The link is up but the app has not finished setup. Open the app: the Home status line tells you where it stopped. Press **Sync everything** or **Reconnect**. |
| Status stuck on "Scanning for watch..." | Turn Bluetooth on, make sure the watch is powered, restart the app service. On Android 11 and older, turn Location on. |
| No notifications on the watch | Check Setup: notification access and battery optimisation; check the app is not switched off in Tools. |
| Calls show but answering does nothing | Allow the Phone permission (`ANSWER_PHONE_CALLS`) and remove battery restrictions. |
| Steps stay at 0 | Allow "Physical activity". Some phones have no step sensor. |
| Weather says unavailable | Allow Location once, open the app, check internet, tap Refresh. |
| Random taps on the watch | Do not touch the pad during power-up; check the touch module's GND connection. |

---

## Known limitations

- Android only. iPhones cannot run the companion app (an ANCS-based firmware would be needed).
- The OLED font is Latin only, so emoji, Hindi and Gujarati text are removed from notifications.
- The BLE service is open (no bonding or passkey), so anyone nearby could connect to the watch.
- The APK is signed with a debug key; use Android Studio to create a proper release build for distribution.
- Two-way phone-call voice is not supported (that needs Bluetooth call audio, a microphone and a speaker).

---

## Roadmap

- [ ] Microphone: sound meter and double-clap to find phone (with a preamp circuit)
- [ ] MPU6050: on-watch step counting and wrist-raise wake
- [ ] Heart-rate sensor (MAX30102)
- [ ] BLE bonding with a passkey
- [ ] Deep sleep and a screen-off mode that wakes reliably
- [ ] 3D-printed case and strap

---

## License

Released under the [MIT License](LICENSE). Libraries used: [U8g2](https://github.com/olikraus/u8g2), [NimBLE-Arduino](https://github.com/h2zero/NimBLE-Arduino). Weather data by [Open-Meteo](https://open-meteo.com).
