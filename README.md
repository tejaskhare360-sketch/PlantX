# PlantX Smart Watering

PlantX is a native Android app built with Kotlin and Jetpack Compose for an ESP32 DevKit V1 watering project. The Android app connects to Firebase Realtime Database for live soil sensor data, manual pump commands, and one-time or weekly watering schedules.

## Android app

Open the project in Android Studio and build with **Build → Build APK(s)** or:

```sh
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The app uses Firebase Anonymous Authentication without a login screen. Enable the Anonymous provider in Firebase Authentication and set Realtime Database rules for authenticated clients.

## ESP32 firmware

The standalone schedule executor and setup instructions are under [`firmware/plantx_scheduled_watering`](firmware/plantx_scheduled_watering/README.md). It caches schedules locally, uses NTP-synchronized time, and reports actual device execution outcomes. The pump relay remains disabled until its GPIO and active polarity are configured from the physical relay module.

The separate [`firmware/sensor_calibration/sensor_calibration.ino`](firmware/sensor_calibration/sensor_calibration.ino) sketch prints raw YL-69 / FC-28 AO readings for calibration. Automatic moisture watering is intentionally not implemented until calibration readings and relay wiring details are available.

See [INTEGRATION_PLAN.md](INTEGRATION_PLAN.md) for the database contract and remaining hardware setup.
