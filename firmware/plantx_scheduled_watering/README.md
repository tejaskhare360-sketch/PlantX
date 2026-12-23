# PlantX ESP32 schedule executor

This Arduino sketch synchronizes PlantX schedules from Realtime Database, caches them in ESP32 flash, and executes them locally. It also consumes the existing manual boolean command at `devices/plantx-01/commands/pump`. It does not implement moisture-threshold watering and does not read the soil sensor; the separate `firmware/sensor_calibration` sketch is for collecting raw readings.

## Setup

1. In Arduino IDE, install the ESP32 Arduino board package, **FirebaseClient**, and **ArduinoJson 7**.
2. Copy `plantx_config.h.example` to `plantx_config.h` in this folder. Fill in Wi-Fi, Firebase API key, Firebase database URL, and a dedicated Firebase Authentication email/password for the ESP32. `plantx_config.h` is ignored by Git.
3. In Firebase Console, enable **Anonymous** authentication for the Android app and **Email/Password** authentication for the ESP32 account. The app signs in anonymously without adding a login screen; the firmware uses the dedicated device account.
4. Set Realtime Database rules so authenticated app and device clients can access `devices/plantx-01`. Do not use public read/write rules. The current app and device use different Firebase Auth accounts.
5. Select **ESP32 Dev Module**, open `plantx_scheduled_watering.ino`, and upload it. Open Serial Monitor at 115200 baud.

The checked-in defaults intentionally leave the relay unconfigured. Before any water can be switched, set `PLANTX_RELAY_GPIO` and `PLANTX_RELAY_ACTIVE_LEVEL` in your local config after identifying the relay input pin and whether the module is active-high or active-low. Until then, manual ON is ignored and a due schedule is reported as failed with `relay_configuration_missing`; no GPIO is guessed. The ESP32 GPIO must control the relay input only, never the pump directly. Confirm the relay module accepts 3.3 V logic and use a separate suitable pump supply.

The firmware currently caps **all** continuous pump runs at 300 seconds (5 minutes), including manual ON. The Android editor applies the same 1–300 second schedule limit. Change this shared safety cap only after measuring the pump and watering flow on the actual setup.

On its first boot, the firmware formats LittleFS if it is not yet initialized. Later mount failures do not trigger automatic reformatting; the schedule cache and deduplication ledger are kept fail-closed instead of being erased.

## Database contract

Android writes each schedule under `devices/plantx-01/schedules/{scheduleId}/spec`:

```json
{
  "kind": "once or weekly",
  "enabled": true,
  "date": "YYYY-MM-DD",
  "weekdays": [1, 3, 5],
  "localTime": "07:30",
  "timeZone": "Asia/Kolkata",
  "durationSeconds": 15,
  "revision": 1790000000000,
  "occurrences": {
    "2027-01-04": 1790000000000
  }
}
```

`weekdays` use ISO numbering (Monday=1 through Sunday=7). For one-time schedules, `occurrences` has one date-to-epoch-milliseconds entry. For weekly schedules Android generates the next 730 days of absolute occurrences using the selected IANA timezone, including daylight-saving changes. The device compares only UTC epoch time, so it needs no assumed timezone or DST rule.

The ESP32 polls the schedule path every 30 seconds while connected. It writes `device/syncedRevision` only after saving the snapshot to LittleFS. Each actual execution result is written under `execution/{YYYY-MM-DD}` with `status` (`running`, `completed`, or `failed`), `startedAt`, `finishedAt`, and `reason`. The Android UI labels a past event without a device result **Awaiting device**; it never marks an event complete from the planned time alone.

The ESP32 saves the schedule snapshot, pending execution reports, and a per-occurrence deduplication ledger in flash. It records an occurrence as consumed before enabling the relay, so a repeated database event or reboot does not start it twice. Reports are queued separately by schedule and date, so multiple weekly runs while offline are not collapsed into one result. Each result is stored at `execution/{YYYY-MM-DD}` and the calendar reads status per occurrence. If power is interrupted during a scheduled run, the relay is set OFF during boot and that occurrence is reported as failed when connectivity returns. A missed occurrence is failed rather than started more than five minutes late.

## Offline and hardware limits

- After an initial NTP synchronization, schedules run while Wi-Fi is disconnected as long as the ESP32 stays powered and its clock continues running.
- After a full power loss, the ESP32 waits for NTP again before executing anything. The DevKit V1 has no battery-backed clock in this project; execution across a reboot while Wi-Fi remains unavailable requires an RTC module.
- Weekly occurrences are precomputed 730 days ahead. The phone must reconnect and refresh schedules before that horizon expires if the device has remained offline.
- A deletion or edit cannot reach an ESP32 that is already offline. Its cached copy remains in force until the next successful Firebase synchronization.
- `Completed` means the firmware turned the relay output off at the requested duration. No flow/current sensor is present, so this does not confirm that water physically flowed.
- Sensor calibration values and analog pin assignments are intentionally absent. Moisture-based automatic watering remains separate and unimplemented here.

## Firebase Auth and database rules

The device needs a dedicated Email/Password Auth user and the Web API key from the Firebase project settings (also present in the Android `google-services.json`). The Android app uses Firebase Anonymous Auth so the existing dashboard can retain its no-login UI. Enable both providers before using authenticated rules. Rules must permit the app's anonymous user and the device's authenticated user on this device path; adjust them to your project's existing rules rather than opening the database publicly.

`google_root_ca.h` contains Google Trust Services GTS Root R1 for TLS verification. The sketch does not disable certificate verification.
