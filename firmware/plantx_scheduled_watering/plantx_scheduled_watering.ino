// PlantX schedule executor for ESP32 DevKit V1 / ESP32-WROOM-32.
// It uses only the schedule's absolute epoch occurrences; no soil thresholds
// or sensor GPIO are assumed here.

#define ENABLE_USER_AUTH
#define ENABLE_DATABASE

#include <Arduino.h>
#include <WiFi.h>
#include <WiFiClientSecure.h>
#include <FirebaseClient.h>
#include <ArduinoJson.h>
#include <LittleFS.h>
#include <Preferences.h>

#if __has_include("plantx_config.h")
#include "plantx_config.h"
#else
#define PLANTX_WIFI_SSID ""
#define PLANTX_WIFI_PASSWORD ""
#define PLANTX_FIREBASE_API_KEY ""
#define PLANTX_FIREBASE_USER_EMAIL ""
#define PLANTX_FIREBASE_USER_PASSWORD ""
#define PLANTX_DATABASE_URL ""
#define PLANTX_RELAY_GPIO -1
#define PLANTX_RELAY_ACTIVE_LEVEL -1
#endif

#include "google_root_ca.h"

namespace {
constexpr char DEVICE_ID[] = "plantx-01";
constexpr char DEVICE_ROOT[] = "/devices/plantx-01";
constexpr char SCHEDULE_PATH[] = "/devices/plantx-01/schedules";
constexpr char MANUAL_PUMP_PATH[] = "/devices/plantx-01/commands/pump";
constexpr uint32_t SCHEDULE_REFRESH_MS = 30'000;
constexpr uint32_t REPORT_RETRY_MS = 15'000;
constexpr uint32_t HEARTBEAT_INTERVAL_MS = 60'000;
constexpr uint32_t SCHEDULER_INTERVAL_MS = 250;
constexpr uint32_t MAX_PUMP_RUNTIME_SECONDS = 300;
constexpr uint32_t MAX_SCHEDULE_START_DELAY_SECONDS = 300;
constexpr time_t MIN_VALID_EPOCH = 1'735'689'600;  // 2025-01-01 UTC
constexpr char SCHEDULE_CACHE_FILE[] = "/schedules.json";
constexpr char EXECUTION_QUEUE_FILE[] = "/execution-queue.json";
constexpr char EXECUTION_LEDGER_FILE[] = "/executed-occurrences.json";
constexpr char TEMP_FILE[] = "/plantx.tmp";
constexpr char BACKUP_FILE[] = "/plantx.bak";

WiFiClientSecure firebaseTlsClient;
WiFiClientSecure streamTlsClient;
AsyncClientClass firebaseClient(firebaseTlsClient);
AsyncClientClass streamClient(streamTlsClient);
UserAuth userAuth(
    PLANTX_FIREBASE_API_KEY,
    PLANTX_FIREBASE_USER_EMAIL,
    PLANTX_FIREBASE_USER_PASSWORD,
    3000);
FirebaseApp firebaseApp;
RealtimeDatabase database;
Preferences preferences;

JsonDocument cachedSchedules;
JsonDocument executionQueue;
JsonDocument executionLedger;

bool filesystemReady = false;
bool firebaseInitialized = false;
bool pumpStreamStarted = false;
bool scheduleFetchPending = false;
bool manualCommandReceived = false;
bool manualCommandOn = false;
bool manualCommandLatched = false;
bool manualTimeoutOffPending = false;
bool pumpIsOn = false;
bool terminalReportPending = false;
bool initialPumpStatePublished = false;
uint32_t lastScheduleRefreshMs = 0;
uint32_t lastHeartbeatMs = 0;
uint32_t lastReportRetryMs = 0;
uint32_t lastSchedulerRunMs = 0;
uint32_t pumpStartedMs = 0;
uint32_t pumpDurationSeconds = 0;
uint32_t pendingReportStartedMs = 0;
uint32_t lastTerminalReportAttemptMs = 0;
uint32_t lastManualTimeoutOffAttemptMs = 0;
String pendingReportScheduleId;
String pendingReportQueueId;
String pendingReportTaskId;
String pendingReportStatus;
String pendingReportOccurrenceKey;
int64_t pendingReportFinishedAt = 0;
int64_t pendingTerminalFinishedAt = 0;
String pendingTerminalStatus;
String pendingTerminalReason;
String activeScheduleId;
String activeOccurrenceKey;

enum class PumpSource { None, Manual, Schedule };
PumpSource pumpSource = PumpSource::None;
}

void processFirebaseResult(AsyncResult &result);
void runScheduler();
void stopPump(bool completed, const char *reason, bool manualTimeout = false);
void flushPendingTerminalReport();
void flushManualTimeoutOff();

bool relayConfigured() {
  return PLANTX_RELAY_GPIO >= 0 &&
         (PLANTX_RELAY_ACTIVE_LEVEL == HIGH || PLANTX_RELAY_ACTIVE_LEVEL == LOW);
}

bool clockIsValid() {
  return time(nullptr) >= MIN_VALID_EPOCH;
}

int64_t nowEpochMillis() {
  return clockIsValid() ? static_cast<int64_t>(time(nullptr)) * 1000LL : 0LL;
}

bool writeJsonFile(const char *path, JsonDocument &document) {
  if (!filesystemReady) return false;
  LittleFS.remove(TEMP_FILE);
  File temp = LittleFS.open(TEMP_FILE, "w");
  if (!temp) return false;
  const size_t written = serializeJson(document, temp);
  temp.flush();
  temp.close();
  if (written == 0) {
    LittleFS.remove(TEMP_FILE);
    return false;
  }

  LittleFS.remove(BACKUP_FILE);
  if (LittleFS.exists(path) && !LittleFS.rename(path, BACKUP_FILE)) {
    LittleFS.remove(TEMP_FILE);
    return false;
  }
  if (!LittleFS.rename(TEMP_FILE, path)) {
    if (LittleFS.exists(BACKUP_FILE)) LittleFS.rename(BACKUP_FILE, path);
    return false;
  }
  LittleFS.remove(BACKUP_FILE);
  return true;
}

bool loadJsonFile(const char *path, JsonDocument &document) {
  if (!filesystemReady) return false;
  const char *loadPath = LittleFS.exists(path) ? path : BACKUP_FILE;
  if (!LittleFS.exists(loadPath)) return false;
  File file = LittleFS.open(loadPath, "r");
  if (!file) return false;
  const DeserializationError error = deserializeJson(document, file);
  file.close();
  return !error;
}

void persistScheduleCache() {
  if (!writeJsonFile(SCHEDULE_CACHE_FILE, cachedSchedules)) {
    Serial.println("ERROR: schedule cache could not be written to flash");
  }
}

bool persistExecutionQueue() {
  if (!writeJsonFile(EXECUTION_QUEUE_FILE, executionQueue)) {
    Serial.println("ERROR: execution report queue could not be written to flash");
    return false;
  }
  return true;
}

void persistExecutionLedger() {
  if (!writeJsonFile(EXECUTION_LEDGER_FILE, executionLedger)) {
    Serial.println("ERROR: occurrence ledger could not be written to flash");
  }
}

void prepareRelayOutput() {
  if (!relayConfigured()) {
    Serial.println("Relay output is disabled: set PLANTX_RELAY_GPIO and PLANTX_RELAY_ACTIVE_LEVEL first.");
    return;
  }
  const int inactiveLevel = PLANTX_RELAY_ACTIVE_LEVEL == HIGH ? LOW : HIGH;
  digitalWrite(PLANTX_RELAY_GPIO, inactiveLevel);
  pinMode(PLANTX_RELAY_GPIO, OUTPUT);
  digitalWrite(PLANTX_RELAY_GPIO, inactiveLevel);
}

String pumpSourceName() {
  switch (pumpSource) {
    case PumpSource::Manual: return "manual";
    case PumpSource::Schedule: return "scheduled";
    default: return "off";
  }
}

void writePumpState() {
  if (!firebaseInitialized || !firebaseApp.ready()) return;
  const bool configured = relayConfigured();
  JsonWriter writer;
  object_t configuredField, onField, sourceField, timeField, payload;
  writer.create(configuredField, "relayConfigured", configured);
  writer.create(sourceField, "source", configured ? pumpSourceName().c_str() : "unconfigured");
  writer.create(timeField, "updatedAt", nowEpochMillis());
  if (configured) {
    writer.create(onField, "relayOn", pumpIsOn);
    writer.join(payload, 4, configuredField, onField, sourceField, timeField);
  } else {
    writer.join(payload, 3, configuredField, sourceField, timeField);
  }
  database.set<object_t>(
      firebaseClient,
      "/devices/plantx-01/state/pump",
      payload,
      processFirebaseResult,
      "pumpStateWrite");
}

void writeHeartbeat() {
  if (!firebaseInitialized || !firebaseApp.ready() || !clockIsValid()) return;
  database.set<int64_t>(
      firebaseClient,
      "/devices/plantx-01/state/lastSeen",
      nowEpochMillis(),
      processFirebaseResult,
      "heartbeatWrite");
}

void writeScheduleSyncAck(const String &scheduleId, int64_t revision) {
  if (!firebaseInitialized || !firebaseApp.ready()) return;
  const String base = String(SCHEDULE_PATH) + "/" + scheduleId + "/device";
  database.set<int64_t>(
      firebaseClient,
      base + "/syncedRevision",
      revision,
      processFirebaseResult,
      "scheduleAckRevision");
  database.set<int64_t>(
      firebaseClient,
      base + "/syncedAt",
      nowEpochMillis(),
      processFirebaseResult,
      "scheduleAckTime");
}

bool queueExecutionReport(
    const String &scheduleId,
    const String &occurrenceKey,
    const char *status,
    int64_t startedAt,
    int64_t finishedAt,
    const char *reason) {
  const String queueId = scheduleId + "|" + occurrenceKey;
  JsonObject report = executionQueue[queueId].to<JsonObject>();
  report["scheduleId"] = scheduleId;
  report["occurrenceKey"] = occurrenceKey;
  report["lastRunKey"] = occurrenceKey;
  report["status"] = status;
  report["startedAt"] = startedAt;
  report["finishedAt"] = finishedAt;
  report["reason"] = reason;
  report["deviceId"] = DEVICE_ID;
  if (persistExecutionQueue()) return true;
  executionQueue.clear();
  if (!loadJsonFile(EXECUTION_QUEUE_FILE, executionQueue)) executionQueue.to<JsonObject>();
  return false;
}

void sendExecutionReport(const String &queueId, JsonObjectConst report) {
  if (!firebaseInitialized || !firebaseApp.ready()) return;
  JsonWriter writer;
  object_t keyField, statusField, startedField, finishedField, reasonField, payload;
  const String scheduleId = report["scheduleId"] | "";
  const String key = report["occurrenceKey"] | "";
  const String status = report["status"] | "failed";
  const String reason = report["reason"] | "";
  const int64_t startedAt = report["startedAt"] | 0LL;
  const int64_t finishedAt = report["finishedAt"] | 0LL;
  writer.create(keyField, "lastRunKey", key.c_str());
  writer.create(statusField, "status", status.c_str());
  writer.create(startedField, "startedAt", startedAt);
  writer.create(finishedField, "finishedAt", finishedAt);
  writer.create(reasonField, "reason", reason.c_str());
  writer.join(payload, 5, keyField, statusField, startedField, finishedField, reasonField);

  pendingReportScheduleId = scheduleId;
  pendingReportQueueId = queueId;
  pendingReportStatus = status;
  pendingReportOccurrenceKey = key;
  pendingReportFinishedAt = finishedAt;
  pendingReportStartedMs = millis();
  pendingReportTaskId = String("executionReport_") + scheduleId + "_" + String(pendingReportStartedMs);
  database.set<object_t>(
      firebaseClient,
      String(SCHEDULE_PATH) + "/" + scheduleId + "/execution/" + key,
      payload,
      processFirebaseResult,
      pendingReportTaskId.c_str());
}

void flushOneExecutionReport() {
  if (!firebaseInitialized || !firebaseApp.ready()) return;
  if (pendingReportScheduleId.length() > 0) {
    if (millis() - pendingReportStartedMs < REPORT_RETRY_MS) return;
    pendingReportScheduleId = "";
    pendingReportQueueId = "";
    pendingReportTaskId = "";
  }
  if (millis() - lastReportRetryMs < REPORT_RETRY_MS) return;
  lastReportRetryMs = millis();
  for (JsonPairConst entry : executionQueue.as<JsonObjectConst>()) {
    const String queueId = entry.key().c_str();
    sendExecutionReport(queueId, entry.value().as<JsonObjectConst>());
    return;
  }
}

void reportExecutionFailure(const String &scheduleId, const String &occurrenceKey, const char *reason) {
  const int64_t nowMs = nowEpochMillis();
  if (!queueExecutionReport(scheduleId, occurrenceKey, "failed", nowMs, nowMs, reason)) {
    Serial.println("Execution failure report could not be persisted to flash.");
  }
}

bool markOccurrenceConsumed(const String &scheduleId, const String &occurrenceKey) {
  if (!executionLedger[scheduleId].is<JsonObject>()) {
    executionLedger[scheduleId].to<JsonObject>();
  }
  executionLedger[scheduleId][occurrenceKey] = true;
  if (!writeJsonFile(EXECUTION_LEDGER_FILE, executionLedger)) {
    Serial.println("Occurrence ledger could not be persisted; watering will not start.");
    return false;
  }
  return executionLedger[scheduleId][occurrenceKey] | false;
}

bool occurrenceWasConsumed(const String &scheduleId, const String &occurrenceKey) {
  const JsonVariantConst scheduleLedger = executionLedger[scheduleId];
  return scheduleLedger[occurrenceKey] | false;
}

bool setRelay(bool enabled) {
  if (!relayConfigured()) return false;
  const int activeLevel = PLANTX_RELAY_ACTIVE_LEVEL;
  const int inactiveLevel = activeLevel == HIGH ? LOW : HIGH;
  digitalWrite(PLANTX_RELAY_GPIO, enabled ? activeLevel : inactiveLevel);
  return true;
}

bool startPump(PumpSource source, uint32_t durationSeconds) {
  if (pumpIsOn || durationSeconds == 0 || durationSeconds > MAX_PUMP_RUNTIME_SECONDS) return false;
  if (!setRelay(true)) return false;
  pumpIsOn = true;
  pumpSource = source;
  pumpStartedMs = millis();
  pumpDurationSeconds = durationSeconds;
  writePumpState();
  Serial.printf("Pump relay ON (%s) for %lu seconds\n", pumpSourceName().c_str(), durationSeconds);
  return true;
}

void stopPump(bool completed, const char *reason, bool manualTimeout) {
  if (!pumpIsOn) return;
  setRelay(false);
  const PumpSource priorSource = pumpSource;
  pumpIsOn = false;
  pumpSource = PumpSource::None;

  if (priorSource == PumpSource::Schedule) {
    const int64_t finishedAt = nowEpochMillis();
    const bool saved = queueExecutionReport(
        activeScheduleId,
        activeOccurrenceKey,
        completed ? "completed" : "failed",
        preferences.getLong64("activeStart", 0),
        finishedAt,
        completed ? "" : reason);
    if (saved) {
      preferences.remove("activeId");
      preferences.remove("activeKey");
      preferences.remove("activeStart");
      activeScheduleId = "";
      activeOccurrenceKey = "";
    } else {
      terminalReportPending = true;
      pendingTerminalStatus = completed ? "completed" : "failed";
      pendingTerminalReason = completed ? "" : reason;
      pendingTerminalFinishedAt = finishedAt;
      Serial.println("Run is stopped; retrying its terminal report persistence.");
    }
  }

  writePumpState();
  Serial.printf("Pump relay OFF%s\n", completed ? " (watering duration ended)" : " (safety/stop)");

  if (manualTimeout) {
    manualTimeoutOffPending = true;
    if (firebaseInitialized && firebaseApp.ready()) {
      database.set<bool>(firebaseClient, MANUAL_PUMP_PATH, false, processFirebaseResult, "manualTimeoutOff");
      lastManualTimeoutOffAttemptMs = millis();
    }
  }
}

void startScheduledWatering(const String &scheduleId, const String &occurrenceKey, uint32_t durationSeconds) {
  if (pumpIsOn) {
    reportExecutionFailure(scheduleId, occurrenceKey, "pump_busy");
    return;
  }
  if (!relayConfigured()) {
    reportExecutionFailure(scheduleId, occurrenceKey, "relay_configuration_missing");
    return;
  }
  if (durationSeconds == 0 || durationSeconds > MAX_PUMP_RUNTIME_SECONDS) {
    reportExecutionFailure(scheduleId, occurrenceKey, "duration_outside_safety_limit");
    return;
  }

  const int64_t nowMs = nowEpochMillis();
  preferences.putString("activeId", scheduleId);
  preferences.putString("activeKey", occurrenceKey);
  preferences.putLong64("activeStart", nowMs);
  activeScheduleId = scheduleId;
  activeOccurrenceKey = occurrenceKey;
  if (!queueExecutionReport(scheduleId, occurrenceKey, "running", nowMs, 0, "")) {
    preferences.remove("activeId");
    preferences.remove("activeKey");
    preferences.remove("activeStart");
    activeScheduleId = "";
    activeOccurrenceKey = "";
    Serial.println("Scheduled run skipped: execution report could not be saved to flash.");
    return;
  }
  if (!startPump(PumpSource::Schedule, durationSeconds)) {
    preferences.remove("activeId");
    preferences.remove("activeKey");
    preferences.remove("activeStart");
    activeScheduleId = "";
    activeOccurrenceKey = "";
    reportExecutionFailure(scheduleId, occurrenceKey, "relay_did_not_start");
  }
}

String utcDateKey(time_t epochSeconds) {
  struct tm timeInfo;
  gmtime_r(&epochSeconds, &timeInfo);
  char value[11];
  strftime(value, sizeof(value), "%Y-%m-%d", &timeInfo);
  return String(value);
}

void runScheduler() {
  if (!clockIsValid() || !filesystemReady || millis() - lastSchedulerRunMs < SCHEDULER_INTERVAL_MS) return;
  lastSchedulerRunMs = millis();
  const int64_t nowMs = nowEpochMillis();
  const JsonObjectConst schedules = cachedSchedules.as<JsonObjectConst>();

  for (JsonPairConst schedulePair : schedules) {
    const String scheduleId = schedulePair.key().c_str();
    const JsonObjectConst spec = schedulePair.value()["spec"].as<JsonObjectConst>();
    if (spec.isNull() || !(spec["enabled"] | false)) continue;
    const uint32_t durationSeconds = spec["durationSeconds"] | 0U;
    const JsonObjectConst occurrences = spec["occurrences"].as<JsonObjectConst>();

    for (JsonPairConst occurrence : occurrences) {
      const String occurrenceKey = occurrence.key().c_str();
      const int64_t scheduledAt = occurrence.value().as<int64_t>();
      if (scheduledAt <= 0 || scheduledAt > nowMs) continue;
      if (occurrenceWasConsumed(scheduleId, occurrenceKey)) continue;
      if (!markOccurrenceConsumed(scheduleId, occurrenceKey)) continue;

      const int64_t lateBy = nowMs - scheduledAt;
      if (lateBy > static_cast<int64_t>(MAX_SCHEDULE_START_DELAY_SECONDS) * 1000LL) {
        reportExecutionFailure(scheduleId, occurrenceKey, "start_window_missed");
      } else {
        startScheduledWatering(scheduleId, occurrenceKey, durationSeconds);
      }
    }
  }
}

void applyManualCommand() {
  if (!manualCommandReceived) return;
  manualCommandReceived = false;
  if (manualCommandOn) {
    if (manualCommandLatched) return;
    manualCommandLatched = true;
    if (!pumpIsOn) {
      if (!relayConfigured()) {
        Serial.println("Manual ON ignored: relay pin/polarity is not configured.");
        return;
      }
      startPump(PumpSource::Manual, MAX_PUMP_RUNTIME_SECONDS);
    }
    return;
  }

  manualCommandLatched = false;
  manualTimeoutOffPending = false;
  if (pumpSource == PumpSource::Manual) {
    stopPump(false, "manual_off", false);
  } else if (pumpSource == PumpSource::Schedule) {
    stopPump(false, "stopped_by_manual_off", false);
  }
}

void enforcePumpRuntimeLimit() {
  if (pumpIsOn && millis() - pumpStartedMs >= pumpDurationSeconds * 1000UL) {
    stopPump(true, "", pumpSource == PumpSource::Manual);
  }
}

void startFirebase() {
  firebaseTlsClient.setCACert(GTS_ROOT_R1);
  streamTlsClient.setCACert(GTS_ROOT_R1);
  firebaseTlsClient.setBufferSizes(2048, 1024);
  streamTlsClient.setBufferSizes(2048, 1024);

  initializeApp(firebaseClient, firebaseApp, getAuth(userAuth), processFirebaseResult, "firebaseAuth");
  firebaseApp.getApp<RealtimeDatabase>(database);
  database.url(PLANTX_DATABASE_URL);
  firebaseInitialized = true;
  Serial.println("Firebase client initialized; waiting for authenticated connection.");
}

bool applyScheduleSnapshot(const char *payload) {
  JsonDocument incoming;
  const DeserializationError error = deserializeJson(incoming, payload);
  if (error) {
    Serial.printf("Schedule JSON parse failed: %s\n", error.c_str());
    return false;
  }
  if (incoming.isNull()) incoming.to<JsonObject>();
  if (!incoming.is<JsonObject>()) {
    Serial.println("Schedule snapshot was not an object; retaining previous cache.");
    return false;
  }

  for (JsonPairConst schedulePair : incoming.as<JsonObjectConst>()) {
    const String scheduleId = schedulePair.key().c_str();
    const JsonObjectConst execution = schedulePair.value()["execution"].as<JsonObjectConst>();
    for (JsonPairConst run : execution) {
      const String occurrenceKey = run.key().c_str();
      if (occurrenceKey.length() != 10 || occurrenceKey.charAt(4) != '-' || occurrenceKey.charAt(7) != '-') continue;
      if (!executionLedger[scheduleId].is<JsonObject>()) executionLedger[scheduleId].to<JsonObject>();
      executionLedger[scheduleId][occurrenceKey] = true;
    }
  }
  if (!writeJsonFile(EXECUTION_LEDGER_FILE, executionLedger)) {
    Serial.println("Execution ledger could not be saved; retaining the prior schedule snapshot.");
    return false;
  }

  if (!writeJsonFile(SCHEDULE_CACHE_FILE, incoming)) {
    Serial.println("Schedule snapshot could not be saved; no sync acknowledgement sent.");
    return false;
  }
  cachedSchedules.clear();
  cachedSchedules.set(incoming);
  Serial.printf("Cached %u schedule record(s) in flash.\n", cachedSchedules.as<JsonObjectConst>().size());

  for (JsonPairConst schedulePair : cachedSchedules.as<JsonObjectConst>()) {
    const String scheduleId = schedulePair.key().c_str();
    const JsonObjectConst record = schedulePair.value().as<JsonObjectConst>();
    const JsonObjectConst spec = record["spec"].as<JsonObjectConst>();
    if (spec.isNull() || !(spec["enabled"] | false)) continue;
    const int64_t revision = spec["revision"] | 0LL;
    const int64_t syncedRevision = record["device"]["syncedRevision"] | -1LL;
    if (revision > 0 && syncedRevision != revision) writeScheduleSyncAck(scheduleId, revision);
  }
  return true;
}

void requestScheduleSync() {
  if (!firebaseApp.ready() || scheduleFetchPending) return;
  scheduleFetchPending = true;
  lastScheduleRefreshMs = millis();
  database.get(firebaseClient, SCHEDULE_PATH, processFirebaseResult, "scheduleFetch");
}

void processFirebaseResult(AsyncResult &result) {
  if (!result.isResult()) return;
  const String uid = result.uid().c_str();

  if (result.isError()) {
    Serial.printf("Firebase task %s failed: %s\n", uid.c_str(), result.error().message().c_str());
    if (uid == "scheduleFetch") scheduleFetchPending = false;
    if (uid == pendingReportTaskId) {
      pendingReportScheduleId = "";
      pendingReportQueueId = "";
      pendingReportTaskId = "";
    }
    return;
  }

  if (!result.available()) return;

  if (uid == "scheduleFetch") {
    scheduleFetchPending = false;
    applyScheduleSnapshot(result.c_str());
    return;
  }

  if (uid == "pumpCommandStream") {
    RealtimeDatabaseResult &stream = result.to<RealtimeDatabaseResult>();
    if (stream.isStream() && stream.event() != "keep-alive" && stream.event() != "cancel") {
      manualCommandOn = stream.to<bool>();
      manualCommandReceived = true;
      Serial.printf("Manual pump command received: %s\n", manualCommandOn ? "ON" : "OFF");
    }
    return;
  }

  if (uid.startsWith("executionReport_") && uid == pendingReportTaskId) {
    JsonObjectConst queued = executionQueue[pendingReportQueueId].as<JsonObjectConst>();
    const String queuedStatus = queued["status"] | "";
    const String queuedKey = queued["occurrenceKey"] | "";
    const int64_t queuedFinishedAt = queued["finishedAt"] | 0LL;
    if (queuedStatus == pendingReportStatus && queuedKey == pendingReportOccurrenceKey &&
        queuedFinishedAt == pendingReportFinishedAt) {
      executionQueue.as<JsonObject>().remove(pendingReportQueueId);
      persistExecutionQueue();
    }
    pendingReportScheduleId = "";
    pendingReportQueueId = "";
    pendingReportTaskId = "";
    return;
  }

  if (uid == "manualTimeoutOff") {
    manualTimeoutOffPending = false;
  }
}

void startPumpCommandStream() {
  streamClient.setSSEFilters("get,put,patch,keep-alive,cancel,auth_revoked");
  database.get(streamClient, MANUAL_PUMP_PATH, processFirebaseResult, true, "pumpCommandStream");
  pumpStreamStarted = true;
  Serial.println("Listening for Firebase manual pump commands.");
}

void checkInterruptedRun() {
  const String scheduleId = preferences.getString("activeId", "");
  if (scheduleId.isEmpty()) return;
  const String occurrenceKey = preferences.getString("activeKey", "");
  const int64_t startedAt = preferences.getLong64("activeStart", 0);
  const int64_t finishedAt = nowEpochMillis();
  if (queueExecutionReport(scheduleId, occurrenceKey, "failed", startedAt, finishedAt, "power_interruption")) {
    preferences.remove("activeId");
    preferences.remove("activeKey");
    preferences.remove("activeStart");
  } else {
    activeScheduleId = scheduleId;
    activeOccurrenceKey = occurrenceKey;
    terminalReportPending = true;
    pendingTerminalStatus = "failed";
    pendingTerminalReason = "power_interruption";
    pendingTerminalFinishedAt = finishedAt;
  }
  Serial.println("Previous watering was marked failed after reboot; its occurrence remains consumed.");
}

void flushPendingTerminalReport() {
  if (!terminalReportPending || millis() - lastTerminalReportAttemptMs < REPORT_RETRY_MS) return;
  lastTerminalReportAttemptMs = millis();
  if (!queueExecutionReport(
          activeScheduleId,
          activeOccurrenceKey,
          pendingTerminalStatus.c_str(),
          preferences.getLong64("activeStart", 0),
          pendingTerminalFinishedAt,
          pendingTerminalReason.c_str())) {
    return;
  }
  preferences.remove("activeId");
  preferences.remove("activeKey");
  preferences.remove("activeStart");
  activeScheduleId = "";
  activeOccurrenceKey = "";
  pendingTerminalStatus = "";
  pendingTerminalReason = "";
  terminalReportPending = false;
}

void flushManualTimeoutOff() {
  if (!manualTimeoutOffPending || !firebaseInitialized || !firebaseApp.ready() ||
      millis() - lastManualTimeoutOffAttemptMs < REPORT_RETRY_MS) {
    return;
  }
  lastManualTimeoutOffAttemptMs = millis();
  database.set<bool>(firebaseClient, MANUAL_PUMP_PATH, false, processFirebaseResult, "manualTimeoutOff");
}

void setup() {
  Serial.begin(115200);
  delay(200);

  prepareRelayOutput();
  preferences.begin("plantx", false);
  const bool firstFilesystemBoot = !preferences.getBool("fsInitialized", false);
  filesystemReady = LittleFS.begin(firstFilesystemBoot);
  if (!filesystemReady) {
    Serial.println("ERROR: LittleFS unavailable; schedules will not run without a durable cache.");
  } else {
    if (firstFilesystemBoot) preferences.putBool("fsInitialized", true);
    if (!loadJsonFile(SCHEDULE_CACHE_FILE, cachedSchedules)) cachedSchedules.to<JsonObject>();
    if (!loadJsonFile(EXECUTION_QUEUE_FILE, executionQueue)) executionQueue.to<JsonObject>();
    if (!loadJsonFile(EXECUTION_LEDGER_FILE, executionLedger)) executionLedger.to<JsonObject>();
  }

  checkInterruptedRun();

  WiFi.mode(WIFI_STA);
  WiFi.setAutoReconnect(true);
  if (strlen(PLANTX_WIFI_SSID) == 0) {
    Serial.println("Wi-Fi is not configured. Copy plantx_config.h.example to plantx_config.h and fill it in.");
  } else {
    WiFi.begin(PLANTX_WIFI_SSID, PLANTX_WIFI_PASSWORD);
  }
  Serial.println("PlantX schedule executor ready; pump remains OFF until a command or schedule is accepted.");
}

void loop() {
  if (!firebaseInitialized && WiFi.status() == WL_CONNECTED && strlen(PLANTX_DATABASE_URL) > 0) {
    configTime(0, 0, "pool.ntp.org", "time.google.com", "time.cloudflare.com");
    startFirebase();
  }

  if (firebaseInitialized) {
    firebaseApp.loop();
    database.loop();
  }

  if (firebaseInitialized && firebaseApp.ready()) {
    if (!initialPumpStatePublished) {
      writePumpState();
      initialPumpStatePublished = true;
    }
    if (!pumpStreamStarted) {
      startPumpCommandStream();
      requestScheduleSync();
    } else if (!scheduleFetchPending && millis() - lastScheduleRefreshMs >= SCHEDULE_REFRESH_MS) {
      requestScheduleSync();
    }
    if (millis() - lastHeartbeatMs >= HEARTBEAT_INTERVAL_MS && clockIsValid()) {
      lastHeartbeatMs = millis();
      writeHeartbeat();
    }
    flushOneExecutionReport();
  }

  applyManualCommand();
  runScheduler();
  enforcePumpRuntimeLimit();
  flushPendingTerminalReport();
  flushManualTimeoutOff();
  delay(10);
}
