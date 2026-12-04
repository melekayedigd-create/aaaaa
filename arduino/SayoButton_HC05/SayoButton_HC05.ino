// SayoButton_HC05.ino — v2 — Arduino Nano + HC-05 + 1 button (no resistors)
//
// Wiring (direct, no resistors):
//   HC-05 VCC  -> Nano 5V
//   HC-05 GND  -> Nano GND
//   HC-05 RXD  -> Nano D11
//   HC-05 TXD  -> Nano D10
//   HC-05 EN / STATE -> not connected
//   Button     -> one leg to D2, the diagonally opposite leg to GND
//
// Sends to the tablet:
//   'D' = button pressed
//   'U' = button released
//   'P' = heartbeat every 500 ms (lets the app show the link is alive)
//
// The built-in "L" LED lights while the button is held.

#include <SoftwareSerial.h>

SoftwareSerial bt(10, 11);   // RX = D10 (from HC-05 TXD), TX = D11 (to HC-05 RXD)

const int BUTTON_PIN = 2;
const unsigned long DEBOUNCE_MS = 5;
const unsigned long HEARTBEAT_MS = 500;

bool lastState = HIGH;
unsigned long lastChange = 0;
unsigned long lastBeat = 0;

void setup() {
  pinMode(BUTTON_PIN, INPUT_PULLUP);
  pinMode(LED_BUILTIN, OUTPUT);
  digitalWrite(LED_BUILTIN, LOW);

  bt.begin(9600);          // HC-05 default data speed
  Serial.begin(9600);      // Serial Monitor, for testing on the PC
  Serial.println("Sayo button v2 ready");
}

void loop() {
  // Button -> 'D' / 'U'
  bool state = digitalRead(BUTTON_PIN);
  if (state != lastState && millis() - lastChange > DEBOUNCE_MS) {
    lastChange = millis();
    lastState = state;
    if (state == LOW) {
      bt.write('D');
      digitalWrite(LED_BUILTIN, HIGH);
      Serial.println("D (pressed)");
    } else {
      bt.write('U');
      digitalWrite(LED_BUILTIN, LOW);
      Serial.println("U (released)");
    }
  }

  // Heartbeat -> 'P'
  if (millis() - lastBeat >= HEARTBEAT_MS) {
    lastBeat = millis();
    bt.write('P');
  }
}
