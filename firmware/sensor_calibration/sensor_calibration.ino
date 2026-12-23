// PlantX YL-69 / FC-28 analog sensor calibration reader
// Connect sensor AO to GPIO34 (ADC1_CH6) and connect sensor GND to ESP32 GND.
// Keep AO within the ESP32 input voltage range; power the sensor module from
// 3V3 for this calibration sketch, or use a voltage divider if powered at 5V.

constexpr uint8_t SOIL_SENSOR_AO_PIN = 34;
constexpr unsigned long SAMPLE_INTERVAL_MS = 1000;

void setup() {
  Serial.begin(115200);
  analogReadResolution(12);  // Raw readings are in the 0-4095 range.
  analogSetPinAttenuation(SOIL_SENSOR_AO_PIN, ADC_11db);
  pinMode(SOIL_SENSOR_AO_PIN, INPUT);

  delay(300);
  Serial.println("PlantX soil sensor calibration");
  Serial.println("Raw ADC readings (0-4095), one per second:");
}

void loop() {
  const uint16_t rawAdc = analogRead(SOIL_SENSOR_AO_PIN);
  Serial.println(rawAdc);
  delay(SAMPLE_INTERVAL_MS);
}
