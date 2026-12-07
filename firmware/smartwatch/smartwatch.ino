/*
  ESP32 SMART WATCH v3  (ESP32 DevKit V1 + 0.96" SSD1306 OLED + 1x TTP223B touch pad)
  -----------------------------------------------------------------------------------
  Libraries: U8g2, NimBLE-Arduino 1.4.3        Board: "ESP32 Dev Module"

  WIRING
    OLED  VCC->3V3 GND->GND SDA->GPIO21 SCL->GPIO22
    Touch pad (TTP223B): VCC->3V3 GND->GND I/O->GPIO32
    Vibration motor: GPIO33 -> 1k -> NPN base ; motor 3V3<->collector ; diode across motor
    Battery sense (optional): LiPo+ -> 100k -> GPIO34 -> 100k -> GND
    OPTIONAL physical buttons: UP GPIO25, DOWN GPIO26, OK GPIO27 (to GND)
  Steps, weather, phone battery, alarm and time all come from the phone app.

  CONTROLS (ONE touch pad is enough for everything)
    1 tap = NEXT    2 taps = SELECT    3 taps = ALT action    hold = BACK
    Watch face : tap = digital/analog, 2 taps = app menu, 3 taps = find phone
    App menu   : tap = next icon, 2 taps = open, hold = back to watch face
    In an app  : hold = back to the app menu
    Game       : every tap flaps instantly
    Call       : tap = Answer, hold = Reject / Hang up
    Pop-up     : tap = open message, hold = dismiss
    Alarm ring : tap = dismiss, hold = snooze 5 min

  Phone -> watch (text lines split by '|'):
    T|epoch  F|0/1  N|app|title|text  C|name|num  CA  CE  M|title|artist
    S|steps|goal  B|phoneBattery  W|temp|cat(0-5)  A|hh|mm|on  D|0/1  V|ms
  Watch -> phone: ANSWER REJECT HANGUP FIND PLAY NEXT PREV VOLU VOLD
*/

#include <Arduino.h>
#include <Wire.h>
#include <U8g2lib.h>
#include <NimBLEDevice.h>
#include <time.h>
#include <math.h>

// ---------- pins ----------
#define PIN_TOUCH1 32
#define PIN_UP     25
#define PIN_DOWN   26
#define PIN_OK     27
#define PIN_MOTOR  33
#define PIN_BAT    34

#define SERVICE_UUID "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
#define RX_UUID      "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
#define TX_UUID      "6e400003-b5a3-f393-e0a9-e50e24dcca9e"

// ---------- types (MUST stay above the first function: Arduino auto-generates prototypes) ----------
enum Mode { M_FACE, M_LAUNCH, M_APP };
enum App { A_MSGS, A_MUSIC, A_TIMER, A_STEPS, A_WEATHER, A_ALARM, A_TORCH, A_GAME, A_DICE, A_INFO, NUM_APPS };
enum CallState { CALL_NONE, CALL_RINGING, CALL_ACTIVE };
enum Ev { EV_NONE, EV_SHORT, EV_LONG };
enum Inp { I_NONE, I_NEXT, I_PREV, I_SEL, I_SEL_LONG, I_BACK };
struct Notif { char app[16]; char title[24]; char text[128]; };
struct Btn { uint8_t pin; bool activeHigh; bool last; bool longFired; uint32_t downAt; };
struct Pipe { int16_t x; int16_t top; bool scored; };

const char *const APP_NAMES[NUM_APPS] = {"Msgs", "Music", "Timer", "Steps", "Temp", "Alarm", "Torch", "Game", "Dice", "Info"};
const char *const WEATHER_NAMES[6] = {"Clear", "Cloudy", "Fog", "Rain", "Snow", "Storm"};

// If the picture is shifted / noisy on the sides, use the SH1106 line instead.
U8G2_SSD1306_128X64_NONAME_F_HW_I2C u8g2(U8G2_R0, U8X8_PIN_NONE);
// U8G2_SH1106_128X64_NONAME_F_HW_I2C u8g2(U8G2_R0, U8X8_PIN_NONE);

// ---------- BLE ----------
NimBLECharacteristic *txChar = nullptr;
volatile bool bleConnected = false;

#define QN 8
#define QLEN 200
char inQ[QN][QLEN];
volatile uint8_t qHead = 0, qTail = 0;

void pushIn(const std::string &s) {
  uint8_t n = (qHead + 1) % QN;
  if (n == qTail) return;
  strncpy(inQ[qHead], s.c_str(), QLEN - 1);
  inQ[qHead][QLEN - 1] = 0;
  qHead = n;
}

class RxCb : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic *c) { pushIn(c->getValue()); }
};
class SrvCb : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer *s) { bleConnected = true; }
  void onDisconnect(NimBLEServer *s) { bleConnected = false; NimBLEDevice::startAdvertising(); }
};

void sendTx(const char *s) {
  if (!bleConnected || !txChar) return;
  txChar->setValue(std::string(s));
  txChar->notify();
}

// ---------- state ----------
int mode = M_FACE, curApp = A_MSGS, selApp = 0, faceStyle = 0;   // faceStyle 0 digital, 1 analog
CallState callState = CALL_NONE;
char callName[32] = "", callNum[32] = "";

#define NN 10
Notif nt[NN];
int ncount = 0, viewIdx = 0, scrollLn = 0, unread = 0;
uint32_t popupUntil = 0;

char musTitle[40] = "", musArtist[32] = "";
time_t baseEpoch = 0; uint32_t baseMs = 0; bool timeSet = false;
bool dnd = false;
uint32_t vibUntil = 0;

bool swRun = false; uint32_t swStart = 0, swAcc = 0;

// data from phone
uint32_t steps = 0; int stepGoal = 6000; bool stepsSeen = false, goalNotified = false;
int phoneBat = -1;
int wTemp = 0, wCat = -1;
int batPct = -1; float batV = 0;

// alarm
int alarmH = 7, alarmM = 0; bool alarmOn = false, alarmRinging = false;
int alarmFiredKey = -1; uint32_t alarmStart = 0; time_t snoozeAt = 0;

// dice / coin
uint8_t diceVal = 1, coinVal = 0; bool coinMode = false; uint32_t rollUntil = 0;

// game (flappy bird)
#define PIPE_W 10
#define GAP_H 28
#define BIRD_X 24
Pipe pipes[3];
float bY = 30, bV = 0;
int gScore = 0, gBest = 0; uint8_t gState = 0;   // 0 ready, 1 playing, 2 over
uint32_t gOverAt = 0;

// ---------- buttons / touch ----------
Btn bT1 = {PIN_TOUCH1, true};                     // the one touch pad
Btn bUp = {PIN_UP, false}, bDn = {PIN_DOWN, false}, bOk = {PIN_OK, false};
#define TAP_WINDOW 320                              // ms to wait for more taps
uint8_t tapCount = 0; uint32_t lastTap = 0;

Ev readBtn(Btn &b) {
  bool raw = digitalRead(b.pin);
  bool s = b.activeHigh ? raw : !raw;
  uint32_t now = millis();
  Ev e = EV_NONE;
  if (s && !b.last) { b.downAt = now; b.longFired = false; }
  else if (s && b.last) {
    if (!b.longFired && now - b.downAt > 650) { b.longFired = true; e = EV_LONG; }
  } else if (!s && b.last && !b.longFired && now - b.downAt > 40) e = EV_SHORT;
  b.last = s;
  return e;
}

Inp mapEv(int which, Ev e) {
  if (e == EV_NONE) return I_NONE;
  switch (which) {
    case 2: return e == EV_SHORT ? I_PREV : I_BACK;          // UP
    case 3: return e == EV_SHORT ? I_NEXT : I_NONE;          // DOWN
    case 4: return e == EV_SHORT ? I_SEL : I_SEL_LONG;       // OK
  }
  return I_NONE;
}

// ---------- helpers ----------
void vibrate(uint32_t ms) { if (!dnd) vibUntil = millis() + ms; }
time_t nowLocal() { return baseEpoch + (millis() - baseMs) / 1000; }

int split(char *s, char **f, int maxF) {
  int n = 0; f[n++] = s;
  for (char *p = s; *p && n < maxF; p++) if (*p == '|') { *p = 0; f[n++] = p + 1; }
  return n;
}

int buildLines(const char *t, int cols, int *st, int *ln, int maxL) {
  int n = 0, i = 0, L = strlen(t);
  while (i < L && n < maxL) {
    while (t[i] == ' ') i++;
    if (i >= L) break;
    int end = i + cols;
    if (end >= L) { st[n] = i; ln[n++] = L - i; break; }
    int b = end;
    while (b > i && t[b] != ' ') b--;
    if (b == i) b = end;
    st[n] = i; ln[n++] = b - i; i = b;
  }
  return n;
}

void drawSub(int x, int y, const char *t, int len) {
  char buf[40]; if (len > 39) len = 39;
  memcpy(buf, t, len); buf[len] = 0;
  u8g2.drawStr(x, y, buf);
}
void drawTrunc(int x, int y, const char *t, int maxChars) { drawSub(x, y, t, min((int)strlen(t), maxChars)); }

void header(const char *title) {
  u8g2.setFont(u8g2_font_6x10_tf);
  u8g2.drawStr(0, 9, title);
  u8g2.drawStr(110, 9, bleConnected ? "BT" : "--");
  u8g2.drawHLine(0, 11, 128);
}

int msgLineCount() {
  if (ncount == 0) return 0;
  int st[24], ln[24];
  return buildLines(nt[viewIdx].text, 21, st, ln, 24);
}

// ---------- incoming messages ----------
void addNotif(const char *app, const char *title, const char *text) {
  memmove(&nt[1], &nt[0], sizeof(Notif) * (NN - 1));
  strlcpy(nt[0].app, app, sizeof(nt[0].app));
  strlcpy(nt[0].title, title, sizeof(nt[0].title));
  strlcpy(nt[0].text, text, sizeof(nt[0].text));
  if (ncount < NN) ncount++;
  viewIdx = 0; scrollLn = 0; unread++;
  vibrate(250);
  bool inGame = (mode == M_APP && curApp == A_GAME);
  bool inMsgs = (mode == M_APP && curApp == A_MSGS);
  if (callState == CALL_NONE && !inGame && !inMsgs) popupUntil = millis() + 5000;   // pop-up banner
}

void handleMsg(char *m) {
  char *f[4]; int n = split(m, f, 4);
  if (!strcmp(f[0], "T") && n >= 2) { baseEpoch = (time_t)strtoll(f[1], NULL, 10); baseMs = millis(); timeSet = true; }
  else if (!strcmp(f[0], "N") && n >= 4) addNotif(f[1], f[2], f[3]);
  else if (!strcmp(f[0], "C") && n >= 2) {
    callState = CALL_RINGING;
    strlcpy(callName, f[1], sizeof(callName));
    strlcpy(callNum, n >= 3 ? f[2] : "", sizeof(callNum));
    popupUntil = 0;
  }
  else if (!strcmp(f[0], "CA")) callState = CALL_ACTIVE;
  else if (!strcmp(f[0], "CE")) callState = CALL_NONE;
  else if (!strcmp(f[0], "F") && n >= 2) faceStyle = atoi(f[1]) ? 1 : 0;
  else if (!strcmp(f[0], "M") && n >= 2) {
    strlcpy(musTitle, f[1], sizeof(musTitle));
    strlcpy(musArtist, n >= 3 ? f[2] : "", sizeof(musArtist));
  }
  else if (!strcmp(f[0], "S") && n >= 2) {                       // steps counted by the phone
    steps = strtoul(f[1], NULL, 10);
    if (n >= 3 && atoi(f[2]) > 0) stepGoal = atoi(f[2]);
    if (!stepsSeen) { stepsSeen = true; goalNotified = (steps >= (uint32_t)stepGoal); }
    else if (steps >= (uint32_t)stepGoal && !goalNotified) {
      goalNotified = true;
      char tx[40]; snprintf(tx, sizeof(tx), "You walked %lu steps today!", (unsigned long)steps);
      addNotif("Steps", "Goal reached!", tx);
      vibrate(500);
    }
    if (steps < (uint32_t)stepGoal) goalNotified = false;
  }
  else if (!strcmp(f[0], "B") && n >= 2) phoneBat = atoi(f[1]);
  else if (!strcmp(f[0], "W") && n >= 3) { wTemp = atoi(f[1]); wCat = constrain(atoi(f[2]), 0, 5); }
  else if (!strcmp(f[0], "A") && n >= 4) {
    alarmH = constrain(atoi(f[1]), 0, 23); alarmM = constrain(atoi(f[2]), 0, 59); alarmOn = atoi(f[3]) != 0;
  }
  else if (!strcmp(f[0], "D") && n >= 2) dnd = atoi(f[1]) != 0;
  else if (!strcmp(f[0], "V") && n >= 2) {                       // "find my watch"
    addNotif("Phone", "Found me!", "Your phone is looking for this watch.");
    vibUntil = millis() + (uint32_t)atoi(f[1]);
  }
}

// ---------- alarm ----------
void alarmTick() {
  static uint32_t t = 0;
  if (millis() - t < 500) return;
  t = millis();
  if (!timeSet) return;
  time_t now = nowLocal();
  if (alarmRinging) { if (millis() - alarmStart > 60000) alarmRinging = false; return; }
  if (snoozeAt && now >= snoozeAt) { snoozeAt = 0; alarmRinging = true; alarmStart = millis(); return; }
  if (!alarmOn) return;
  struct tm tm; gmtime_r(&now, &tm);
  int key = tm.tm_yday * 1440 + tm.tm_hour * 60 + tm.tm_min;
  if (tm.tm_hour == alarmH && tm.tm_min == alarmM && key != alarmFiredKey) {
    alarmFiredKey = key; alarmRinging = true; alarmStart = millis();
  }
}

// ---------- game: flappy bird ----------
void gameReset() {
  bY = 30; bV = 0; gScore = 0; gState = 0;
  for (int i = 0; i < 3; i++) { pipes[i].x = 140 + i * 56; pipes[i].top = random(8, 64 - GAP_H - 8); pipes[i].scored = false; }
}
void gameDie() { gState = 2; gOverAt = millis(); if (gScore > gBest) gBest = gScore; vibrate(150); }
void gameFlap() {
  if (gState == 0) { gState = 1; bV = -3.0f; }
  else if (gState == 1) bV = -3.0f;
  else if (gState == 2 && millis() - gOverAt > 500) gameReset();
}
void gameStep() {
  static uint32_t t = 0;
  if (!(mode == M_APP && curApp == A_GAME) || millis() - t < 40) return;
  t = millis();
  if (gState != 1) return;
  bV += 0.4f; bY += bV;
  for (int i = 0; i < 3; i++) {
    Pipe &p = pipes[i];
    p.x -= 2;
    if (p.x < -PIPE_W) { p.x += 168; p.top = random(8, 64 - GAP_H - 8); p.scored = false; }
    if (!p.scored && p.x + PIPE_W < BIRD_X - 3) { p.scored = true; gScore++; }
    if (BIRD_X + 3 > p.x && BIRD_X - 3 < p.x + PIPE_W) {
      if (bY - 3 < p.top || bY + 3 > p.top + GAP_H) gameDie();
    }
  }
  if (bY > 61 || bY < 3) gameDie();
}

// ---------- dice / coin ----------
void rollDice() { coinMode = false; rollUntil = millis() + 700; vibrate(60); }
void flipCoin() { coinMode = true; rollUntil = millis() + 700; vibrate(60); }

// ---------- icons (drawn with primitives, fit in a 16x16 box around cx,cy) ----------
void drawIcon(int id, int cx, int cy) {
  switch (id) {
    case A_MSGS:
      u8g2.drawFrame(cx - 8, cy - 5, 16, 11);
      u8g2.drawLine(cx - 8, cy - 5, cx, cy + 1);
      u8g2.drawLine(cx + 8, cy - 5, cx, cy + 1);
      break;
    case A_MUSIC:
      u8g2.drawDisc(cx - 3, cy + 5, 3);
      u8g2.drawVLine(cx - 1, cy - 7, 13);
      u8g2.drawLine(cx - 1, cy - 7, cx + 6, cy - 4);
      u8g2.drawLine(cx - 1, cy - 5, cx + 6, cy - 2);
      break;
    case A_TIMER:
      u8g2.drawCircle(cx, cy + 1, 7);
      u8g2.drawBox(cx - 2, cy - 8, 4, 2);
      u8g2.drawLine(cx, cy + 1, cx, cy - 4);
      u8g2.drawLine(cx, cy + 1, cx + 3, cy + 3);
      break;
    case A_STEPS:
      u8g2.drawDisc(cx - 4, cy - 3, 3);
      u8g2.drawDisc(cx - 4, cy + 3, 2);
      u8g2.drawDisc(cx + 4, cy + 1, 3);
      u8g2.drawDisc(cx + 4, cy + 7, 1);
      break;
    case A_WEATHER:
      u8g2.drawDisc(cx - 3, cy - 3, 3);
      u8g2.drawVLine(cx - 3, cy - 8, 2);
      u8g2.drawHLine(cx - 8, cy - 3, 2);
      u8g2.drawHLine(cx + 2, cy - 3, 2);
      u8g2.drawDisc(cx, cy + 3, 4);
      u8g2.drawDisc(cx + 5, cy + 4, 3);
      u8g2.drawBox(cx - 3, cy + 4, 11, 3);
      break;
    case A_ALARM:
      u8g2.drawCircle(cx, cy - 1, 6, U8G2_DRAW_UPPER_LEFT | U8G2_DRAW_UPPER_RIGHT);
      u8g2.drawVLine(cx - 6, cy - 1, 6);
      u8g2.drawVLine(cx + 6, cy - 1, 6);
      u8g2.drawHLine(cx - 8, cy + 5, 17);
      u8g2.drawDisc(cx, cy + 7, 1);
      u8g2.drawVLine(cx, cy - 8, 2);
      break;
    case A_TORCH:
      u8g2.drawTriangle(cx - 7, cy - 8, cx + 7, cy - 8, cx + 3, cy - 1);
      u8g2.drawTriangle(cx - 7, cy - 8, cx - 3, cy - 1, cx + 3, cy - 1);
      u8g2.drawBox(cx - 3, cy - 1, 7, 9);
      break;
    case A_GAME:
      u8g2.drawRFrame(cx - 8, cy - 4, 16, 10, 3);
      u8g2.drawHLine(cx - 6, cy, 5);
      u8g2.drawVLine(cx - 4, cy - 2, 5);
      u8g2.drawDisc(cx + 3, cy + 1, 1);
      u8g2.drawDisc(cx + 6, cy - 1, 1);
      break;
    case A_DICE:
      u8g2.drawRFrame(cx - 7, cy - 7, 15, 15, 3);
      u8g2.drawDisc(cx - 3, cy - 3, 1);
      u8g2.drawDisc(cx + 3, cy + 3, 1);
      u8g2.drawDisc(cx, cy, 1);
      u8g2.drawDisc(cx + 3, cy - 3, 1);
      u8g2.drawDisc(cx - 3, cy + 3, 1);
      break;
    case A_INFO:
      u8g2.drawCircle(cx, cy, 5);
      u8g2.drawDisc(cx, cy, 2);
      u8g2.drawBox(cx - 1, cy - 8, 3, 3);
      u8g2.drawBox(cx - 1, cy + 6, 3, 3);
      u8g2.drawBox(cx - 8, cy - 1, 3, 3);
      u8g2.drawBox(cx + 6, cy - 1, 3, 3);
      break;
  }
}

// big weather icon, about 40 px wide
void cloudShape(int cx, int cy) {
  u8g2.drawDisc(cx - 9, cy + 4, 6);
  u8g2.drawDisc(cx, cy - 1, 9);
  u8g2.drawDisc(cx + 10, cy + 4, 6);
  u8g2.drawBox(cx - 9, cy + 4, 20, 7);
}
void drawWeatherIcon(int cat, int cx, int cy) {
  switch (cat) {
    case 0:
      u8g2.drawDisc(cx, cy, 9);
      for (int i = 0; i < 8; i++) {
        float a = i * 0.7853982f;
        u8g2.drawLine(cx + (int)(cosf(a) * 13), cy + (int)(sinf(a) * 13), cx + (int)(cosf(a) * 18), cy + (int)(sinf(a) * 18));
      }
      break;
    case 1: cloudShape(cx, cy); break;
    case 2:
      for (int i = 0; i < 4; i++) u8g2.drawHLine(cx - 16 + (i % 2) * 6, cy - 12 + i * 8, 26);
      break;
    case 3:
      cloudShape(cx, cy - 7);
      for (int i = 0; i < 3; i++) u8g2.drawLine(cx - 10 + i * 10, cy + 9, cx - 13 + i * 10, cy + 16);
      break;
    case 4:
      cloudShape(cx, cy - 7);
      for (int i = 0; i < 3; i++) u8g2.drawDisc(cx - 10 + i * 10, cy + 12 + (i % 2) * 4, 1);
      break;
    case 5:
      cloudShape(cx, cy - 7);
      u8g2.drawLine(cx + 3, cy + 6, cx - 3, cy + 13);
      u8g2.drawLine(cx - 3, cy + 13, cx + 3, cy + 13);
      u8g2.drawLine(cx + 3, cy + 13, cx - 2, cy + 20);
      break;
  }
}

// ---------- drawing ----------
void drawBattery(int x, int y) {
  u8g2.setFont(u8g2_font_5x7_tr);
  if (batPct < 0) { u8g2.drawStr(x, y + 7, "USB"); return; }
  u8g2.drawFrame(x, y, 14, 7);
  u8g2.drawBox(x + 14, y + 2, 2, 3);
  u8g2.drawBox(x + 2, y + 2, batPct * 10 / 100, 3);
}

void handLine(int cx, int cy, float turns, int len, bool thick) {
  float a = turns * 6.2831853f - 1.5707963f;
  int x2 = cx + (int)roundf(cosf(a) * len), y2 = cy + (int)roundf(sinf(a) * len);
  u8g2.drawLine(cx, cy, x2, y2);
  if (thick) u8g2.drawLine(cx + 1, cy, x2 + 1, y2);
}

void drawFace() {
  struct tm tm; bool ok = timeSet;
  if (ok) { time_t t = nowLocal(); gmtime_r(&t, &tm); }

  if (faceStyle == 0) {                              // ---- digital ----
    u8g2.setFont(u8g2_font_6x10_tf);
    if (ok) {
      char d[16]; strftime(d, sizeof(d), "%a %d %b", &tm);
      for (char *p = d; *p; p++) *p = toupper(*p);
      u8g2.drawStr(0, 9, d);
    } else u8g2.drawStr(0, 9, "WATCH");
    u8g2.setFont(u8g2_font_5x7_tr);
    if (dnd) u8g2.drawStr(62, 8, "DND");
    if (alarmOn) u8g2.drawStr(79, 8, "AL");
    if (bleConnected) u8g2.drawStr(92, 8, "BT");
    drawBattery(110, 1);
    if (ok) {
      char hm[8]; snprintf(hm, sizeof(hm), "%02d:%02d", tm.tm_hour, tm.tm_min);
      u8g2.setFont(u8g2_font_logisoso28_tn);
      u8g2.drawStr((128 - u8g2.getStrWidth(hm)) / 2, 46, hm);
    } else {
      u8g2.setFont(u8g2_font_6x10_tf);
      u8g2.drawStr(4, 36, "Waiting for phone...");
    }
    u8g2.setFont(u8g2_font_6x10_tf);
    char b[24]; snprintf(b, sizeof(b), "S:%lu", (unsigned long)steps);
    u8g2.drawStr(0, 62, b);
    if (wCat >= 0) { snprintf(b, sizeof(b), "%dC", wTemp); u8g2.drawStr(54, 62, b); }
    u8g2.drawFrame(94, 55, 10, 8);                    // little envelope + unread count
    u8g2.drawLine(94, 55, 99, 59);
    u8g2.drawLine(103, 55, 99, 59);
    snprintf(b, sizeof(b), "%d", unread);
    u8g2.drawStr(107, 62, b);
  } else {                                            // ---- analog ----
    const int cx = 64, cy = 32;
    u8g2.drawCircle(cx, cy, 31);
    for (int i = 0; i < 12; i++) {
      float a = i * 0.5235988f; int l = (i % 3 == 0) ? 6 : 3;
      u8g2.drawLine(cx + (int)(cosf(a) * (30 - l)), cy + (int)(sinf(a) * (30 - l)),
                    cx + (int)(cosf(a) * 30), cy + (int)(sinf(a) * 30));
    }
    if (ok) {
      float sec = tm.tm_sec + ((millis() - baseMs) % 1000) / 1000.0f;
      float mn = tm.tm_min + sec / 60.0f;
      float hr = (tm.tm_hour % 12) + mn / 60.0f;
      handLine(cx, cy, hr / 12.0f, 15, true);
      handLine(cx, cy, mn / 60.0f, 23, false);
      handLine(cx, cy, sec / 60.0f, 27, false);
      u8g2.drawDisc(cx, cy, 2);
      u8g2.setFont(u8g2_font_5x7_tr);
      char d[16]; strftime(d, sizeof(d), "%a", &tm);
      for (char *p = d; *p; p++) *p = toupper(*p);
      u8g2.drawStr(2, 28, d);
      strftime(d, sizeof(d), "%d %b", &tm);
      u8g2.drawStr(2, 37, d);
    } else {
      u8g2.setFont(u8g2_font_5x7_tr);
      u8g2.drawStr(44, 50, "sync...");
    }
    drawBattery(110, 1);
    u8g2.setFont(u8g2_font_5x7_tr);
    if (bleConnected) u8g2.drawStr(100, 22, "BT");
    char b[12];
    if (wCat >= 0) { snprintf(b, sizeof(b), "%dC", wTemp); u8g2.drawStr(100, 42, b); }
    snprintf(b, sizeof(b), "M:%d", unread);
    u8g2.drawStr(100, 62, b);
  }
}

void drawLauncher() {
  int page = selApp / 8;
  for (int k = 0; k < 8; k++) {
    int i = page * 8 + k;
    if (i >= NUM_APPS) break;
    int x0 = (k % 4) * 32, y0 = (k / 4) * 32;
    bool sel = (i == selApp);
    if (sel) { u8g2.setDrawColor(1); u8g2.drawRBox(x0 + 1, y0 + 1, 30, 30, 5); u8g2.setDrawColor(0); }
    else u8g2.setDrawColor(1);
    drawIcon(i, x0 + 16, y0 + 11);
    u8g2.setFont(u8g2_font_5x7_tr);
    int w = u8g2.getStrWidth(APP_NAMES[i]);
    u8g2.drawStr(x0 + (32 - w) / 2, y0 + 27, APP_NAMES[i]);
    if (i == A_MSGS && unread > 0) { char b[4]; snprintf(b, sizeof(b), "%d", unread > 9 ? 9 : unread); u8g2.drawStr(x0 + 24, y0 + 8, b); }
  }
  u8g2.setDrawColor(1);
  int pages = (NUM_APPS + 7) / 8;                     // page marker on the right edge
  for (int pg = 0; pg < pages; pg++) u8g2.drawVLine(127, 26 + pg * 8, pg == page ? 6 : 2);
}

void drawCall() {
  u8g2.setFont(u8g2_font_6x10_tf);
  u8g2.drawStr(0, 9, callState == CALL_RINGING ? "INCOMING CALL" : "IN CALL");
  u8g2.drawHLine(0, 11, 128);
  u8g2.setFont(u8g2_font_8x13B_tf);
  drawTrunc(0, 32, callName, 16);
  u8g2.setFont(u8g2_font_6x10_tf);
  drawTrunc(0, 46, callNum, 21);
  if (callState == CALL_RINGING) {
    u8g2.drawStr(0, 62, "Hold:Reject");
    const char *a = "Tap:Answer";
    u8g2.drawStr(128 - u8g2.getStrWidth(a), 62, a);
  } else u8g2.drawStr(0, 62, "Hold: Hang up");
}

void drawAlarmRing() {
  if ((millis() / 500) % 2 == 0) {
    u8g2.setFont(u8g2_font_8x13B_tf);
    u8g2.drawStr(40, 14, "ALARM");
  }
  char hm[8]; snprintf(hm, sizeof(hm), "%02d:%02d", alarmH, alarmM);
  u8g2.setFont(u8g2_font_logisoso28_tn);
  u8g2.drawStr((128 - u8g2.getStrWidth(hm)) / 2, 50, hm);
  u8g2.setFont(u8g2_font_5x7_tr);
  u8g2.drawStr(0, 63, "Tap:Dismiss  Hold:Snooze 5m");
}

void drawPopup() {
  Notif &n = nt[0];
  u8g2.setDrawColor(0); u8g2.drawBox(2, 2, 124, 60);
  u8g2.setDrawColor(1); u8g2.drawRFrame(2, 2, 124, 60, 4);
  u8g2.drawRBox(4, 4, 120, 12, 3);
  u8g2.setFont(u8g2_font_6x10_tf);
  u8g2.setDrawColor(0); drawTrunc(8, 14, n.app, 18); u8g2.setDrawColor(1);
  drawTrunc(8, 28, n.title, 19);
  int st[6], ln[6];
  int cnt = buildLines(n.text, 19, st, ln, 6);
  for (int i = 0; i < 2 && i < cnt; i++) drawSub(8, 38 + i * 10, n.text + st[i], ln[i]);
  u8g2.setFont(u8g2_font_5x7_tr);
  u8g2.drawStr(8, 58, "Tap:open  Hold:close");
}

void drawMessages() {
  if (ncount == 0) { header("Messages"); u8g2.drawStr(0, 36, "No messages"); return; }
  unread = 0;
  Notif &n = nt[viewIdx];
  char h[24]; snprintf(h, sizeof(h), "%d/%d %.10s", viewIdx + 1, ncount, n.app);
  header(h);
  drawTrunc(0, 22, n.title, 21);
  u8g2.drawHLine(0, 24, 128);
  int st[24], ln[24];
  int cnt = buildLines(n.text, 21, st, ln, 24);
  int maxScroll = max(0, cnt - 4);
  if (scrollLn > maxScroll) scrollLn = maxScroll;
  for (int i = 0; i < 4 && scrollLn + i < cnt; i++) drawSub(0, 35 + i * 10, n.text + st[scrollLn + i], ln[scrollLn + i]);
  if (scrollLn < maxScroll) u8g2.drawStr(120, 62, "v");
  if (scrollLn > 0) u8g2.drawStr(120, 35, "^");
}

void drawMusic() {
  header("Music");
  if (!musTitle[0]) u8g2.drawStr(0, 36, "Nothing playing");
  else {
    int st[4], ln[4];
    int cnt = buildLines(musTitle, 21, st, ln, 3);
    for (int i = 0; i < cnt; i++) drawSub(0, 24 + i * 10, musTitle + st[i], ln[i]);
    drawTrunc(0, 52, musArtist, 21);
  }
  u8g2.setFont(u8g2_font_5x7_tr);
  u8g2.drawStr(0, 63, "1x:Next 2x:Play 3x:Prev");
}

void drawTimer() {
  header("Timer");
  uint32_t e = swAcc + (swRun ? millis() - swStart : 0);
  char b[12]; snprintf(b, sizeof(b), "%02lu:%02lu", (unsigned long)((e / 60000) % 100), (unsigned long)((e / 1000) % 60));
  u8g2.setFont(u8g2_font_logisoso28_tn);
  u8g2.drawStr(8, 50, b);
  u8g2.setFont(u8g2_font_6x10_tf);
  snprintf(b, sizeof(b), ".%02lu", (unsigned long)((e % 1000) / 10)); u8g2.drawStr(98, 50, b);
  u8g2.setFont(u8g2_font_5x7_tr);
  u8g2.drawStr(0, 63, "2x:Start/Stop 3x:Reset");
}

void drawSteps() {
  header("Steps");
  char b[32];
  u8g2.setFont(u8g2_font_logisoso20_tn);
  snprintf(b, sizeof(b), "%lu", (unsigned long)steps);
  u8g2.drawStr(0, 38, b);
  int w = u8g2.getStrWidth(b);
  u8g2.setFont(u8g2_font_6x10_tf);
  snprintf(b, sizeof(b), "/%d", stepGoal);
  u8g2.drawStr(w + 4, 38, b);
  u8g2.drawFrame(0, 43, 128, 8);
  u8g2.drawBox(0, 43, min(128, (int)((uint64_t)steps * 128 / max(1, stepGoal))), 8);
  snprintf(b, sizeof(b), "%.2f km  %d kcal", steps * 0.00075f, (int)(steps * 0.04f));
  u8g2.drawStr(0, 62, b);
}

void drawWeather() {
  header("Weather");
  if (wCat < 0) {
    u8g2.drawStr(0, 34, "No weather yet");
    u8g2.setFont(u8g2_font_5x7_tr);
    u8g2.drawStr(0, 50, "Open the phone app");
    u8g2.drawStr(0, 60, "and tap Sync");
    return;
  }
  drawWeatherIcon(wCat, 30, 38);
  char b[8]; snprintf(b, sizeof(b), "%d", wTemp);
  u8g2.setFont(u8g2_font_logisoso28_tn);
  int w = u8g2.getStrWidth(b);
  u8g2.drawStr(66, 46, b);
  u8g2.setFont(u8g2_font_8x13B_tf);
  u8g2.drawStr(66 + w + 3, 28, "C");
  u8g2.setFont(u8g2_font_6x10_tf);
  u8g2.drawStr(66, 62, WEATHER_NAMES[wCat]);
}

void drawAlarmApp() {
  header("Alarm");
  u8g2.setFont(u8g2_font_6x10_tf);
  u8g2.drawStr(0, 23, alarmOn ? "Alarm is ON" : "Alarm is OFF");
  char hm[8]; snprintf(hm, sizeof(hm), "%02d:%02d", alarmH, alarmM);
  u8g2.setFont(u8g2_font_logisoso28_tn);
  u8g2.drawStr((128 - u8g2.getStrWidth(hm)) / 2, 54, hm);
  u8g2.setFont(u8g2_font_5x7_tr);
  u8g2.drawStr(0, 63, "2x:On/Off  Set time in app");
}

void drawPips(int x, int y, int s, int v) {
  int a = s / 4, m = s / 2, b = s - s / 4;
  if (v & 1) u8g2.drawDisc(x + m, y + m, 3);
  if (v >= 2) { u8g2.drawDisc(x + a, y + a, 3); u8g2.drawDisc(x + b, y + b, 3); }
  if (v >= 4) { u8g2.drawDisc(x + b, y + a, 3); u8g2.drawDisc(x + a, y + b, 3); }
  if (v == 6) { u8g2.drawDisc(x + a, y + m, 3); u8g2.drawDisc(x + b, y + m, 3); }
}

void drawDice() {
  header(coinMode ? "Coin" : "Dice");
  if ((int32_t)(rollUntil - millis()) > 0) { diceVal = random(1, 7); coinVal = random(0, 2); }
  if (!coinMode) {
    u8g2.drawRFrame(44, 16, 40, 40, 6);
    drawPips(44, 16, 40, diceVal);
  } else {
    u8g2.drawCircle(64, 35, 20);
    u8g2.drawCircle(64, 35, 17);
    u8g2.setFont(u8g2_font_8x13B_tf);
    const char *t = coinVal ? "TAILS" : "HEADS";
    u8g2.drawStr(64 - u8g2.getStrWidth(t) / 2, 40, t);
  }
  u8g2.setFont(u8g2_font_5x7_tr);
  u8g2.drawStr(0, 63, "1x/2x:Roll  3x:Coin");
}

void drawGame() {
  for (int i = 0; i < 3; i++) {
    Pipe &p = pipes[i];
    u8g2.drawBox(p.x, 0, PIPE_W, p.top);
    u8g2.drawBox(p.x - 1, p.top - 3, PIPE_W + 2, 3);
    u8g2.drawBox(p.x, p.top + GAP_H, PIPE_W, 64 - (p.top + GAP_H));
    u8g2.drawBox(p.x - 1, p.top + GAP_H, PIPE_W + 2, 3);
  }
  u8g2.drawDisc(BIRD_X, (int)bY, 3);
  u8g2.setDrawColor(0); u8g2.drawPixel(BIRD_X + 1, (int)bY - 1); u8g2.setDrawColor(1);
  u8g2.setFont(u8g2_font_6x10_tf);
  char b[12]; snprintf(b, sizeof(b), "%d", gScore);
  u8g2.setDrawColor(0); u8g2.drawBox(0, 0, 8 + 6 * strlen(b), 11);
  u8g2.setDrawColor(1); u8g2.drawStr(2, 9, b);
  if (gState == 0) {
    u8g2.setDrawColor(0); u8g2.drawBox(14, 26, 100, 14);
    u8g2.setDrawColor(1); u8g2.drawFrame(14, 26, 100, 14); u8g2.drawStr(24, 37, "TAP TO START");
  } else if (gState == 2) {
    u8g2.setDrawColor(0); u8g2.drawBox(10, 14, 108, 38);
    u8g2.setDrawColor(1); u8g2.drawRFrame(10, 14, 108, 38, 4);
    u8g2.drawStr(34, 27, "GAME OVER");
    char l[28]; snprintf(l, sizeof(l), "Score %d  Best %d", gScore, gBest);
    u8g2.drawStr(18, 40, l);
    u8g2.setFont(u8g2_font_5x7_tr); u8g2.drawStr(24, 49, "tap=retry  hold=exit");
  }
}

void drawInfo() {
  header("Info");
  char b[32];
  snprintf(b, sizeof(b), "Phone: %s", bleConnected ? "connected" : "searching"); u8g2.drawStr(0, 22, b);
  if (phoneBat >= 0) snprintf(b, sizeof(b), "Phone batt: %d%%", phoneBat); else snprintf(b, sizeof(b), "Phone batt: --");
  u8g2.drawStr(0, 32, b);
  snprintf(b, sizeof(b), "Watch: %.2fV %d%%", batV, batPct < 0 ? 0 : batPct); u8g2.drawStr(0, 42, b);
  snprintf(b, sizeof(b), "DND: %s (2 taps)", dnd ? "ON" : "off"); u8g2.drawStr(0, 52, b);
  snprintf(b, sizeof(b), "Uptime: %lum", (unsigned long)(millis() / 60000)); u8g2.drawStr(0, 62, b);
}

void drawApp() {
  switch (curApp) {
    case A_MSGS: drawMessages(); break;
    case A_MUSIC: drawMusic(); break;
    case A_TIMER: drawTimer(); break;
    case A_STEPS: drawSteps(); break;
    case A_WEATHER: drawWeather(); break;
    case A_ALARM: drawAlarmApp(); break;
    case A_TORCH: u8g2.drawBox(0, 0, 128, 64); break;
    case A_GAME: drawGame(); break;
    case A_DICE: drawDice(); break;
    case A_INFO: drawInfo(); break;
  }
}

bool popupVisible() { return popupUntil && (int32_t)(popupUntil - millis()) > 0 && callState == CALL_NONE; }

void render() {
  u8g2.clearBuffer();
  u8g2.setDrawColor(1);
  if (callState != CALL_NONE) drawCall();
  else if (alarmRinging) drawAlarmRing();
  else {
    if (mode == M_FACE) drawFace();
    else if (mode == M_LAUNCH) drawLauncher();
    else drawApp();
    if (popupVisible()) drawPopup();
  }
  u8g2.sendBuffer();
}

// ---------- input handling ----------
void openApp(int a) {
  mode = M_APP; curApp = a; selApp = a; scrollLn = 0;
  if (a == A_GAME) gameReset();
}

void handleInput(Inp in) {
  if (in == I_NONE) return;

  if (callState == CALL_RINGING) {
    if (in == I_SEL || in == I_PREV) sendTx("ANSWER");
    else if (in == I_NEXT || in == I_BACK) sendTx("REJECT");
    return;
  }
  if (callState == CALL_ACTIVE) { if (in == I_NEXT || in == I_BACK) sendTx("HANGUP"); return; }

  if (alarmRinging) {
    alarmRinging = false;
    snoozeAt = (in == I_BACK) ? nowLocal() + 300 : 0;       // hold = snooze 5 min, tap = dismiss
    return;
  }

  if (popupVisible()) {                               // any input dismisses the pop-up
    popupUntil = 0;
    if (in == I_SEL) { viewIdx = 0; openApp(A_MSGS); }
    return;
  }

  if (mode == M_FACE) {
    if (in == I_NEXT || in == I_PREV) faceStyle ^= 1;
    else if (in == I_SEL) mode = M_LAUNCH;
    else if (in == I_SEL_LONG) { sendTx("FIND"); vibrate(100); }
    return;
  }
  if (mode == M_LAUNCH) {
    if (in == I_NEXT) selApp = (selApp + 1) % NUM_APPS;
    else if (in == I_PREV) selApp = (selApp + NUM_APPS - 1) % NUM_APPS;
    else if (in == I_SEL) openApp(selApp);
    else if (in == I_BACK) mode = M_FACE;
    return;
  }

  // ---- inside an app ----
  if (in == I_BACK) { mode = M_LAUNCH; return; }
  switch (curApp) {
    case A_MSGS:
      if (ncount == 0) break;
      if (in == I_NEXT) { int mx = max(0, msgLineCount() - 4); scrollLn = (scrollLn >= mx) ? 0 : scrollLn + 1; }
      if (in == I_PREV && scrollLn > 0) scrollLn--;
      if (in == I_SEL) { viewIdx = (viewIdx + 1) % ncount; scrollLn = 0; }
      if (in == I_SEL_LONG) { ncount = 0; unread = 0; viewIdx = 0; }
      break;
    case A_MUSIC:
      if (in == I_NEXT) sendTx("NEXT");
      if (in == I_PREV || in == I_SEL_LONG) sendTx("PREV");
      if (in == I_SEL) sendTx("PLAY");
      break;
    case A_TIMER:
      if (in == I_SEL) { if (swRun) { swAcc += millis() - swStart; swRun = false; } else { swStart = millis(); swRun = true; } }
      if (in == I_SEL_LONG) { swRun = false; swAcc = 0; }
      break;
    case A_ALARM:
      if (in == I_SEL) alarmOn = !alarmOn;
      break;
    case A_GAME:
      gameFlap();                                     // every input (except BACK) flaps
      break;
    case A_DICE:
      if (in == I_NEXT || in == I_SEL) rollDice();
      if (in == I_SEL_LONG) flipCoin();
      break;
    case A_INFO:
      if (in == I_SEL) dnd = !dnd;
      break;
    default: break;
  }
}

// ---------- setup / loop ----------
void setup() {
  pinMode(PIN_TOUCH1, INPUT_PULLDOWN);
  pinMode(PIN_UP, INPUT_PULLUP); pinMode(PIN_DOWN, INPUT_PULLUP); pinMode(PIN_OK, INPUT_PULLUP);
  pinMode(PIN_MOTOR, OUTPUT); digitalWrite(PIN_MOTOR, LOW);

  u8g2.begin();
  u8g2.setBusClock(400000);
  u8g2.setFont(u8g2_font_6x10_tf);
  u8g2.clearBuffer(); u8g2.drawStr(30, 36, "Starting..."); u8g2.sendBuffer();
  randomSeed(analogRead(PIN_BAT) ^ micros());
  gameReset();

  NimBLEDevice::init("ESP32-Watch");
  NimBLEDevice::setMTU(185);
  NimBLEServer *srv = NimBLEDevice::createServer();
  srv->setCallbacks(new SrvCb());
  NimBLEService *svc = srv->createService(SERVICE_UUID);
  NimBLECharacteristic *rx = svc->createCharacteristic(RX_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  rx->setCallbacks(new RxCb());
  txChar = svc->createCharacteristic(TX_UUID, NIMBLE_PROPERTY::NOTIFY);
  svc->start();
  NimBLEAdvertising *adv = NimBLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE_UUID);
  adv->setScanResponse(true);
  adv->start();
}

void loop() {
  while (qTail != qHead) {
    char buf[QLEN]; strcpy(buf, inQ[qTail]);
    qTail = (qTail + 1) % QN;
    handleMsg(buf);
  }

  Ev e0 = readBtn(bT1), e2 = readBtn(bUp), e3 = readBtn(bDn), e4 = readBtn(bOk);
  if (millis() > 1500) {                              // touch module needs ~1 s to calibrate at power-up
    // single touch pad: 1 tap = NEXT, 2 taps = SELECT, 3 taps = ALT, hold = BACK
    if (e0 == EV_LONG) { tapCount = 0; handleInput(I_BACK); }
    else if (e0 == EV_SHORT) {
      bool instant = (callState != CALL_NONE) || alarmRinging || popupVisible() || (mode == M_APP && curApp == A_GAME);
      if (instant) { tapCount = 0; handleInput(I_SEL); }          // calls, alarm, pop-up, game: no waiting
      else { tapCount++; lastTap = millis(); }
    }
    if (tapCount && millis() - lastTap > TAP_WINDOW) {
      handleInput(tapCount == 1 ? I_NEXT : (tapCount == 2 ? I_SEL : I_SEL_LONG));
      tapCount = 0;
    }
    handleInput(mapEv(2, e2)); handleInput(mapEv(3, e3)); handleInput(mapEv(4, e4));
  }

  alarmTick();
  gameStep();

  static uint32_t tBat = 0;
  if (millis() - tBat > 5000 || tBat == 0) {
    tBat = millis();
    batV = analogReadMilliVolts(PIN_BAT) * 2.0f / 1000.0f;
    batPct = batV < 2.5f ? -1 : constrain((int)((batV - 3.3f) / (4.15f - 3.3f) * 100), 0, 100);
  }

  if (popupUntil && (int32_t)(popupUntil - millis()) <= 0) popupUntil = 0;

  bool ring = (callState == CALL_RINGING) && !dnd && ((millis() / 500) % 2 == 0);
  bool alarmBuzz = alarmRinging && ((millis() / 400) % 2 == 0);     // alarm ignores Do Not Disturb
  bool oneShot = (int32_t)(vibUntil - millis()) > 0;
  digitalWrite(PIN_MOTOR, (ring || alarmBuzz || oneShot) ? HIGH : LOW);

  static uint32_t tDraw = 0;
  uint32_t interval = (mode == M_APP && curApp == A_GAME) ? 40 : 70;
  if (millis() - tDraw > interval) { tDraw = millis(); render(); }
  delay(2);
}
