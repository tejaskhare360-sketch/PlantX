package com.plantx.smartwatering

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.google.firebase.database.ServerValue
import com.google.firebase.auth.FirebaseAuth

private val Forest = Color(0xFF214F3D)
private val ForestDeep = Color(0xFF173D30)
private val Sage = Color(0xFF91AD73)
private val PageBackground = Color(0xFFF4F7F1)
private val Ink = Color(0xFF27382E)
private val Muted = Color(0xFF89958B)
private val Line = Color(0xFFE6ECE3)
private val CardWhite = Color.White
private val Clay = Color(0xFFE4A077)
private const val ESP32_STATE_PATH = "devices/plantx-01/state"
private const val ESP32_PUMP_COMMAND_PATH = "devices/plantx-01/commands/pump"
private const val ESP32_PUMP_STATE_PATH = "devices/plantx-01/state/pump"
private const val ESP32_SCHEDULES_PATH = "devices/plantx-01/schedules"
private const val ESP32_ONLINE_WINDOW_MILLIS = 120_000L
private const val MAX_SCHEDULE_DURATION_SECONDS = 300
private const val WEEKLY_OCCURRENCE_HORIZON_DAYS = 730

private enum class FirebaseConnectionStatus { Checking, Connected, Disconnected, Error }

private data class SensorReading(
    val moisturePercent: Double,
    val rawAdc: Long?,
    val sampledAtMillis: Long?,
)

private data class WateringSchedule(
    val id: String,
    val kind: String,
    val date: String,
    val weekdays: List<Int>,
    val localTime: String,
    val timeZone: String,
    val durationSeconds: Int,
    val occurrences: Map<String, Long>,
    val revision: Long,
    val syncedRevision: Long?,
    val executionsByDate: Map<String, WateringExecution>,
    val lastRunKey: String?,
    val lastRunStatus: String?,
    val lastRunAtMillis: Long?,
    val lastRunReason: String?,
)

private data class ScheduleInput(
    val kind: String,
    val date: String,
    val weekdays: List<Int>,
    val localTime: String,
    val timeZone: String,
    val durationSeconds: Int,
)

private data class WateringExecution(
    val status: String,
    val startedAtMillis: Long?,
    val finishedAtMillis: Long?,
    val reason: String?,
)

private data class PlantXLiveState(
    val firebaseStatus: FirebaseConnectionStatus = FirebaseConnectionStatus.Checking,
    val sensorLoaded: Boolean = false,
    val sensorRecordExists: Boolean = false,
    val sensorReading: SensorReading? = null,
    val sensorError: Boolean = false,
    val lastSeenLoaded: Boolean = false,
    val lastSeenMillis: Long? = null,
    val lastSeenError: Boolean = false,
    val pumpCommandLoaded: Boolean = false,
    val pumpCommandState: Boolean? = null,
    val pumpCommandReadError: Boolean = false,
    val pumpCommandWritePending: Boolean = false,
    val pumpCommandPendingValue: Boolean? = null,
    val pumpCommandWriteError: Boolean = false,
    val pumpStateLoaded: Boolean = false,
    val pumpRelayConfigured: Boolean? = null,
    val pumpRelayOn: Boolean? = null,
    val pumpRelaySource: String? = null,
    val pumpStateError: Boolean = false,
    val schedulesLoaded: Boolean = false,
    val schedules: List<WateringSchedule> = emptyList(),
    val schedulesError: Boolean = false,
    val scheduleWritePending: Boolean = false,
    val scheduleWriteError: String? = null,
    val nowMillis: Long = System.currentTimeMillis(),
)

private enum class AppPage { Overview, Schedule }

class MainActivity : ComponentActivity() {
    private val liveState = mutableStateOf(PlantXLiveState())
    private val clockHandler = Handler(Looper.getMainLooper())
    private var connectionReference: DatabaseReference? = null
    private var sensorReference: DatabaseReference? = null
    private var lastSeenReference: DatabaseReference? = null
    private var pumpCommandReference: DatabaseReference? = null
    private var pumpStateReference: DatabaseReference? = null
    private var schedulesReference: DatabaseReference? = null
    private var connectionListener: ValueEventListener? = null
    private var sensorListener: ValueEventListener? = null
    private var lastSeenListener: ValueEventListener? = null
    private var pumpCommandListener: ValueEventListener? = null
    private var pumpStateListener: ValueEventListener? = null
    private var schedulesListener: ValueEventListener? = null
    private var activityStarted = false
    private var anonymousSignInInProgress = false
    private val extendingScheduleIds = mutableSetOf<String>()

    private val clockTicker = object : Runnable {
        override fun run() {
            liveState.value = liveState.value.copy(nowMillis = System.currentTimeMillis())
            clockHandler.postDelayed(this, 10_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            FirebaseDatabase.getInstance().setPersistenceEnabled(true)
        } catch (error: Exception) {
            Log.w("PlantXFirebase", "Realtime Database persistence was already configured", error)
        }
        setContent {
            PlantXTheme {
                PlantXApp(
                    liveState = liveState.value,
                    onPumpCommand = { writePumpCommand(it) },
                    onSaveSchedule = { input, existing, callback -> saveSchedule(input, existing, callback) },
                    onDeleteSchedule = { schedule, callback -> deleteSchedule(schedule, callback) },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        activityStarted = true
        clockHandler.removeCallbacks(clockTicker)
        clockHandler.post(clockTicker)
        ensureFirebaseAuthentication()
    }

    override fun onStop() {
        activityStarted = false
        clockHandler.removeCallbacks(clockTicker)
        detachFirebaseListeners()
        super.onStop()
    }

    private fun ensureFirebaseAuthentication() {
        try {
            val auth = FirebaseAuth.getInstance()
            if (auth.currentUser != null) {
                attachFirebaseListeners()
                return
            }
            if (anonymousSignInInProgress) return
            anonymousSignInInProgress = true
            auth.signInAnonymously().addOnCompleteListener { task ->
                anonymousSignInInProgress = false
                if (!activityStarted) return@addOnCompleteListener
                if (!task.isSuccessful) {
                    Log.e("PlantXFirebase", "Anonymous Firebase sign-in failed; attempting database connection", task.exception)
                }
                attachFirebaseListeners()
            }
        } catch (error: Exception) {
            Log.e("PlantXFirebase", "Firebase Authentication unavailable; attempting database connection", error)
            if (activityStarted) attachFirebaseListeners()
        }
    }

    private fun attachFirebaseListeners() {
        liveState.value = liveState.value.copy(firebaseStatus = FirebaseConnectionStatus.Checking)

        try {
            val database = FirebaseDatabase.getInstance()
            connectionReference = database.getReference(".info/connected")
            sensorReference = database.getReference("$ESP32_STATE_PATH/sensor")
            lastSeenReference = database.getReference("$ESP32_STATE_PATH/lastSeen")
            pumpCommandReference = database.getReference(ESP32_PUMP_COMMAND_PATH)
            pumpStateReference = database.getReference(ESP32_PUMP_STATE_PATH)
            schedulesReference = database.getReference(ESP32_SCHEDULES_PATH)

            connectionListener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val connected = snapshot.getValue(Boolean::class.java) == true
                    liveState.value = liveState.value.copy(
                        firebaseStatus = if (connected) FirebaseConnectionStatus.Connected else FirebaseConnectionStatus.Disconnected,
                    )
                    if (connected) refreshWeeklyOccurrenceHorizon()
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e("PlantXFirebase", "Firebase connection listener cancelled", error.toException())
                    liveState.value = liveState.value.copy(firebaseStatus = FirebaseConnectionStatus.Error)
                }
            }.also { connectionReference?.addValueEventListener(it) }

            sensorListener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val moisture = (snapshot.child("moisturePercent").value as? Number)?.toDouble()
                    val validFlag = snapshot.child("valid").getValue(Boolean::class.java)
                    val validReading = moisture
                        ?.takeIf { validFlag != false && it.isFinite() && it in 0.0..100.0 }

                    liveState.value = liveState.value.copy(
                        sensorLoaded = true,
                        sensorRecordExists = snapshot.exists(),
                        sensorReading = validReading?.let {
                            SensorReading(
                                moisturePercent = it,
                                rawAdc = snapshot.child("rawAdc").numberAsLong(),
                                sampledAtMillis = snapshot.child("sampledAt").numberAsLong()?.toEpochMillis(),
                            )
                        },
                        sensorError = false,
                    )
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e("PlantXFirebase", "Sensor listener cancelled", error.toException())
                    liveState.value = liveState.value.copy(
                        sensorLoaded = true,
                        sensorRecordExists = false,
                        sensorReading = null,
                        sensorError = true,
                    )
                }
            }.also { sensorReference?.addValueEventListener(it) }

            lastSeenListener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    liveState.value = liveState.value.copy(
                        lastSeenLoaded = true,
                        lastSeenMillis = snapshot.numberAsLong()?.toEpochMillis(),
                        lastSeenError = false,
                    )
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e("PlantXFirebase", "ESP32 lastSeen listener cancelled", error.toException())
                    liveState.value = liveState.value.copy(lastSeenLoaded = true, lastSeenError = true)
                }
            }.also { lastSeenReference?.addValueEventListener(it) }

            pumpCommandListener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val command = snapshot.getValue(Boolean::class.java)
                    liveState.value = liveState.value.copy(
                        pumpCommandLoaded = true,
                        pumpCommandState = command,
                        pumpCommandReadError = snapshot.exists() && command == null,
                    )
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e("PlantXFirebase", "Pump command listener cancelled", error.toException())
                    liveState.value = liveState.value.copy(
                        pumpCommandLoaded = true,
                        pumpCommandState = null,
                        pumpCommandReadError = true,
                    )
                }
            }.also { pumpCommandReference?.addValueEventListener(it) }

            pumpStateListener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    liveState.value = liveState.value.copy(
                        pumpStateLoaded = snapshot.exists(),
                        pumpRelayConfigured = snapshot.child("relayConfigured").getValue(Boolean::class.java),
                        pumpRelayOn = snapshot.child("relayOn").getValue(Boolean::class.java),
                        pumpRelaySource = snapshot.child("source").getValue(String::class.java),
                        pumpStateError = false,
                    )
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e("PlantXFirebase", "Pump relay state listener cancelled", error.toException())
                    liveState.value = liveState.value.copy(
                        pumpStateLoaded = true,
                        pumpRelayConfigured = null,
                        pumpRelayOn = null,
                        pumpRelaySource = null,
                        pumpStateError = true,
                    )
                }
            }.also { pumpStateReference?.addValueEventListener(it) }

            schedulesListener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    liveState.value = liveState.value.copy(
                        schedulesLoaded = true,
                        schedules = snapshot.children.mapNotNull { it.toWateringSchedule() },
                        schedulesError = false,
                    )
                    refreshWeeklyOccurrenceHorizon()
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e("PlantXFirebase", "Schedule listener cancelled", error.toException())
                    liveState.value = liveState.value.copy(schedulesLoaded = true, schedulesError = true)
                }
            }.also { schedulesReference?.addValueEventListener(it) }
        } catch (error: Exception) {
            Log.e("PlantXFirebase", "Unable to initialize Realtime Database", error)
            liveState.value = liveState.value.copy(
                firebaseStatus = FirebaseConnectionStatus.Error,
                sensorLoaded = true,
                sensorRecordExists = false,
                sensorReading = null,
                sensorError = true,
                lastSeenLoaded = true,
                lastSeenError = true,
                pumpCommandLoaded = true,
                pumpCommandState = null,
                pumpCommandReadError = true,
                pumpStateLoaded = true,
                pumpRelayConfigured = null,
                pumpRelayOn = null,
                pumpRelaySource = null,
                pumpStateError = true,
                schedulesLoaded = true,
                schedulesError = true,
            )
        }
    }

    private fun refreshWeeklyOccurrenceHorizon() {
        if (liveState.value.firebaseStatus != FirebaseConnectionStatus.Connected) return
        val schedules = schedulesReference ?: return
        val now = System.currentTimeMillis()
        liveState.value.schedules.filter { it.kind == "weekly" }.forEach { schedule ->
            if (schedule.id in extendingScheduleIds) return@forEach
            val lastOccurrence = schedule.occurrences.values.maxOrNull()
            if (lastOccurrence != null && lastOccurrence - now > 60L * 24L * 60L * 60L * 1000L) return@forEach

            val input = ScheduleInput(
                kind = schedule.kind,
                date = schedule.date,
                weekdays = schedule.weekdays,
                localTime = schedule.localTime,
                timeZone = schedule.timeZone,
                durationSeconds = schedule.durationSeconds,
            )
            val revision = maxOf(now, schedule.revision + 1L)
            extendingScheduleIds += schedule.id
            schedules.child(schedule.id).child("spec").updateChildren(
                mapOf(
                    "occurrences" to buildOccurrenceMap(input),
                    "revision" to revision,
                ),
            ).addOnCompleteListener { task ->
                extendingScheduleIds -= schedule.id
                if (!task.isSuccessful) {
                    Log.e("PlantXFirebase", "Could not extend weekly schedule horizon", task.exception)
                }
            }
        }
    }

    private fun saveSchedule(
        input: ScheduleInput,
        existing: WateringSchedule?,
        callback: (Boolean, String?) -> Unit,
    ) {
        val schedules = schedulesReference ?: return callback(false, "Firebase is not ready")
        val id = existing?.id ?: schedules.push().key ?: return callback(false, "Could not create a schedule ID")
        val revision = maxOf(System.currentTimeMillis(), (existing?.revision ?: 0L) + 1L)
        val spec = hashMapOf<String, Any>(
            "kind" to input.kind,
            "enabled" to true,
            "date" to input.date,
            "weekdays" to input.weekdays,
            "localTime" to input.localTime,
            "timeZone" to input.timeZone,
            "durationSeconds" to input.durationSeconds,
            "revision" to revision,
            "occurrences" to buildOccurrenceMap(input),
        )
        liveState.value = liveState.value.copy(scheduleWritePending = true, scheduleWriteError = null)
        try {
            schedules.child(id).updateChildren(
                mapOf(
                    "spec" to spec,
                    "meta/updatedAt" to ServerValue.TIMESTAMP,
                ),
            ).addOnCompleteListener { task ->
                liveState.value = liveState.value.copy(
                    scheduleWritePending = false,
                    scheduleWriteError = task.exception?.localizedMessage.takeUnless { task.isSuccessful },
                )
                callback(task.isSuccessful, task.exception?.localizedMessage)
            }
        } catch (error: Exception) {
            liveState.value = liveState.value.copy(scheduleWritePending = false, scheduleWriteError = error.localizedMessage)
            callback(false, error.localizedMessage)
        }
    }

    private fun deleteSchedule(schedule: WateringSchedule, callback: (Boolean, String?) -> Unit) {
        val reference = schedulesReference?.child(schedule.id) ?: return callback(false, "Firebase is not ready")
        liveState.value = liveState.value.copy(scheduleWritePending = true, scheduleWriteError = null)
        reference.removeValue().addOnCompleteListener { task ->
            liveState.value = liveState.value.copy(
                scheduleWritePending = false,
                scheduleWriteError = task.exception?.localizedMessage.takeUnless { task.isSuccessful },
            )
            callback(task.isSuccessful, task.exception?.localizedMessage)
        }
    }

    private fun writePumpCommand(isOn: Boolean) {
        val current = liveState.value
        if (current.firebaseStatus != FirebaseConnectionStatus.Connected || current.pumpCommandWritePending) return

        val reference = pumpCommandReference ?: return
        liveState.value = current.copy(
            pumpCommandWritePending = true,
            pumpCommandPendingValue = isOn,
            pumpCommandWriteError = false,
        )

        try {
            reference.setValue(isOn).addOnCompleteListener { task ->
                liveState.value = liveState.value.copy(
                    pumpCommandWritePending = false,
                    pumpCommandPendingValue = null,
                    pumpCommandWriteError = !task.isSuccessful,
                )
                if (!task.isSuccessful) {
                    Log.e("PlantXFirebase", "Unable to write pump command", task.exception)
                }
            }
        } catch (error: Exception) {
            Log.e("PlantXFirebase", "Unable to write pump command", error)
            liveState.value = liveState.value.copy(
                pumpCommandWritePending = false,
                pumpCommandPendingValue = null,
                pumpCommandWriteError = true,
            )
        }
    }

    private fun detachFirebaseListeners() {
        connectionListener?.let { listener -> connectionReference?.removeEventListener(listener) }
        sensorListener?.let { listener -> sensorReference?.removeEventListener(listener) }
        lastSeenListener?.let { listener -> lastSeenReference?.removeEventListener(listener) }
        pumpCommandListener?.let { listener -> pumpCommandReference?.removeEventListener(listener) }
        pumpStateListener?.let { listener -> pumpStateReference?.removeEventListener(listener) }
        schedulesListener?.let { listener -> schedulesReference?.removeEventListener(listener) }
        connectionListener = null
        sensorListener = null
        lastSeenListener = null
        pumpCommandListener = null
        pumpStateListener = null
        schedulesListener = null
        connectionReference = null
        sensorReference = null
        lastSeenReference = null
        pumpCommandReference = null
        pumpStateReference = null
        schedulesReference = null
    }
}

private fun DataSnapshot.numberAsLong(): Long? = (value as? Number)?.toLong()

private fun Long.toEpochMillis(): Long = if (this in 1..99_999_999_999L) this * 1_000L else this

private fun DataSnapshot.toWateringSchedule(): WateringSchedule? {
    val scheduleId = key ?: return null
    val spec = child("spec")
    val kind = spec.child("kind").getValue(String::class.java) ?: return null
    val date = spec.child("date").getValue(String::class.java) ?: return null
    val localTime = spec.child("localTime").getValue(String::class.java) ?: return null
    val durationSeconds = (spec.child("durationSeconds").value as? Number)?.toInt() ?: return null
    val weekdays = spec.child("weekdays").children.mapNotNull { (it.value as? Number)?.toInt() }
    val occurrences = spec.child("occurrences").children.mapNotNull { occurrence ->
        val timestamp = (occurrence.value as? Number)?.toLong() ?: return@mapNotNull null
        occurrence.key?.let { it to timestamp }
    }.toMap()
    val execution = child("execution")
    val executionsByDate = execution.children.mapNotNull { run ->
        val occurrenceDate = run.key?.takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
            ?: return@mapNotNull null
        val status = run.child("status").getValue(String::class.java) ?: return@mapNotNull null
        occurrenceDate to WateringExecution(
            status = status,
            startedAtMillis = run.child("startedAt").numberAsLong()?.toEpochMillis(),
            finishedAtMillis = run.child("finishedAt").numberAsLong()?.toEpochMillis(),
            reason = run.child("reason").getValue(String::class.java),
        )
    }.toMap()

    return WateringSchedule(
        id = scheduleId,
        kind = kind,
        date = date,
        weekdays = weekdays,
        localTime = localTime,
        timeZone = spec.child("timeZone").getValue(String::class.java) ?: TimeZone.getDefault().id,
        durationSeconds = durationSeconds,
        occurrences = occurrences,
        revision = spec.child("revision").numberAsLong() ?: 0L,
        syncedRevision = child("device").child("syncedRevision").numberAsLong(),
        executionsByDate = executionsByDate,
        lastRunKey = execution.child("lastRunKey").getValue(String::class.java),
        lastRunStatus = execution.child("status").getValue(String::class.java),
        lastRunAtMillis = execution.child("finishedAt").numberAsLong()?.toEpochMillis(),
        lastRunReason = execution.child("reason").getValue(String::class.java),
    )
}

private fun buildOccurrenceMap(input: ScheduleInput): Map<String, Long> {
    val occurrences = linkedMapOf<String, Long>()
    val startDate = calendarForDate(input.date, input.timeZone) ?: return occurrences
    if (input.kind == "once") {
        occurrences[input.date] = calendarAtScheduleTime(startDate, input.localTime).timeInMillis
        return occurrences
    }

    val today = Calendar.getInstance(TimeZone.getTimeZone(input.timeZone)).apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    val cursor = (startDate.clone() as Calendar).apply {
        if (timeInMillis < today.timeInMillis) timeInMillis = today.timeInMillis
    }
    repeat(WEEKLY_OCCURRENCE_HORIZON_DAYS) {
        if (isoWeekday(cursor) in input.weekdays) {
            val occurrenceDate = calendarDateKey(cursor)
            val timestamp = calendarAtScheduleTime(cursor, input.localTime).timeInMillis
            if (timestamp > System.currentTimeMillis()) occurrences[occurrenceDate] = timestamp
        }
        cursor.add(Calendar.DATE, 1)
    }
    return occurrences
}

private fun calendarForDate(dateKey: String, timeZone: String): Calendar? {
    val parts = dateKey.split('-').mapNotNull { it.toIntOrNull() }
    if (parts.size != 3) return null
    return Calendar.getInstance(TimeZone.getTimeZone(timeZone)).apply {
        clear()
        set(parts[0], parts[1] - 1, parts[2], 0, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }
}

private fun calendarAtScheduleTime(date: Calendar, localTime: String): Calendar {
    val timeParts = localTime.split(':').mapNotNull { it.toIntOrNull() }
    return (date.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, timeParts.getOrElse(0) { 0 })
        set(Calendar.MINUTE, timeParts.getOrElse(1) { 0 })
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
}

private fun calendarDateKey(calendar: Calendar): String = String.format(
    Locale.US,
    "%04d-%02d-%02d",
    calendar.get(Calendar.YEAR),
    calendar.get(Calendar.MONTH) + 1,
    calendar.get(Calendar.DAY_OF_MONTH),
)

private fun isoWeekday(calendar: Calendar): Int = (calendar.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1

private fun WateringSchedule.occursOn(dateKey: String, date: Calendar): Boolean = when (kind) {
    "once" -> this.date == dateKey
    "weekly" -> dateKey >= this.date && isoWeekday(date) in weekdays &&
        (occurrences.containsKey(dateKey) || date.timeInMillis <= System.currentTimeMillis())
    else -> false
}

private fun WateringSchedule.statusFor(dateKey: String, occurrenceAt: Long, nowMillis: Long): String = when {
    executionsByDate[dateKey]?.status == "completed" -> "Completed"
    executionsByDate[dateKey]?.status == "failed" -> "Failed"
    executionsByDate[dateKey]?.status == "running" -> "Running"
    lastRunKey == dateKey && lastRunStatus == "completed" -> "Completed"
    lastRunKey == dateKey && lastRunStatus == "failed" -> "Failed"
    lastRunKey == dateKey && lastRunStatus == "running" -> "Running"
    occurrenceAt > nowMillis -> "Upcoming"
    else -> "Awaiting device"
}

@Composable
private fun PlantXTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Forest,
            onPrimary = Color.White,
            secondary = Sage,
            background = PageBackground,
            surface = CardWhite,
            onSurface = Ink,
            surfaceVariant = Color(0xFFEDF3E7),
            onSurfaceVariant = Muted,
        ),
        content = content,
    )
}

@Composable
private fun PlantXApp(
    liveState: PlantXLiveState,
    onPumpCommand: (Boolean) -> Unit,
    onSaveSchedule: (ScheduleInput, WateringSchedule?, (Boolean, String?) -> Unit) -> Unit,
    onDeleteSchedule: (WateringSchedule, (Boolean, String?) -> Unit) -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(AppPage.Overview) }

    Scaffold(
        containerColor = PageBackground,
        bottomBar = {
            NavigationBar(containerColor = CardWhite, tonalElevation = 0.dp) {
                NavigationBarItem(
                    selected = page == AppPage.Overview,
                    onClick = { page = AppPage.Overview },
                    icon = { Text("⌂", fontSize = 20.sp, fontWeight = FontWeight.SemiBold) },
                    label = { Text("Home") },
                )
                NavigationBarItem(
                    selected = page == AppPage.Schedule,
                    onClick = { page = AppPage.Schedule },
                    icon = { Text("▦", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
                    label = { Text("Schedule") },
                )
            }
        },
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(PageBackground)
                .padding(contentPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            BrandHeader(liveState)
            when (page) {
                AppPage.Overview -> OverviewScreen(
                    liveState = liveState,
                    onPumpCommand = onPumpCommand,
                    onOpenSchedule = { page = AppPage.Schedule },
                )
                AppPage.Schedule -> ScheduleScreen(
                    liveState = liveState,
                    onSaveSchedule = onSaveSchedule,
                    onDeleteSchedule = onDeleteSchedule,
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun BrandHeader(liveState: PlantXLiveState) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFE7F0DE)),
                contentAlignment = Alignment.Center,
            ) {
                Text("✳", color = Forest, fontSize = 19.sp)
            }
            Spacer(Modifier.width(9.dp))
            Row {
                Text("plant", color = ForestDeep, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                Text("x", color = Sage, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
        StatusPill(
            label = when (liveState.firebaseStatus) {
                FirebaseConnectionStatus.Checking -> "FIREBASE CONNECTING"
                FirebaseConnectionStatus.Connected -> "FIREBASE CONNECTED"
                FirebaseConnectionStatus.Disconnected -> "FIREBASE DISCONNECTED"
                FirebaseConnectionStatus.Error -> "FIREBASE ERROR"
            },
            indicatorColor = when (liveState.firebaseStatus) {
                FirebaseConnectionStatus.Checking -> Color(0xFFC7AE63)
                FirebaseConnectionStatus.Connected -> Color(0xFF7EAA69)
                FirebaseConnectionStatus.Disconnected, FirebaseConnectionStatus.Error -> Color(0xFFBF786B)
            },
        )
    }
}

@Composable
private fun StatusPill(label: String, indicatorColor: Color) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(Color(0xFFE9EDE7))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(indicatorColor))
        Text(label, color = Color(0xFF6D796F), fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)
    }
}

@Composable
private fun OverviewScreen(
    liveState: PlantXLiveState,
    onPumpCommand: (Boolean) -> Unit,
    onOpenSchedule: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(17.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Garden overview", color = Ink, fontSize = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.7).sp)
            Text("Your plant care, all in one place.", color = Muted, fontSize = 12.sp)
        }

        WelcomeCard()
        ConnectionCard(liveState)

        SectionHeading(title = "LIVE SENSOR")
        MoistureCard(liveState)

        SectionHeading(title = "WATERING CONTROLS")
        PumpControlCard(liveState = liveState, onPumpCommand = onPumpCommand)
        AutomaticControlCard()

        SectionHeading(title = "YOUR ROUTINE", action = "View calendar", onAction = onOpenSchedule)
        SchedulePreviewCard(liveState, onOpenSchedule)
    }
}

@Composable
private fun WelcomeCard() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 184.dp)
            .clip(RoundedCornerShape(21.dp))
            .background(Brush.linearGradient(listOf(ForestDeep, Forest, Color(0xFF4A784A))))
            .padding(start = 20.dp, top = 19.dp, end = 10.dp, bottom = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("SMART PLANT CARE", color = Color(0xFFC9DEB1), fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            Text("A little care,\na lot of growth.", color = Color(0xFFF6F8F0), fontSize = 23.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp)
            Text("Connect your ESP32 to see live\nreadings and control watering.", color = Color(0xFFD3DFD0), fontSize = 10.sp, lineHeight = 15.sp)
        }
        PlantIllustration(Modifier.size(137.dp))
    }
}

@Composable
private fun PlantIllustration(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "plant-sway")
    val sway by transition.animateFloat(
        initialValue = -1.3f,
        targetValue = 1.3f,
        animationSpec = infiniteRepeatable(tween(2400), RepeatMode.Reverse),
        label = "plant-sway-angle",
    )

    Canvas(modifier.graphicsLayer { rotationZ = sway }) {
        val centerX = size.width * 0.5f
        val soilY = size.height * 0.72f
        drawLine(
            color = Color(0xFFD4E1B5),
            start = androidx.compose.ui.geometry.Offset(centerX, soilY),
            end = androidx.compose.ui.geometry.Offset(centerX, size.height * 0.18f),
            strokeWidth = 3.2f,
            cap = StrokeCap.Round,
        )
        drawLeaf(centerX, size.height * 0.56f, size.width * 0.19f, size.height * 0.25f, size.width * 0.19f, Color(0xFFB9D487))
        drawLeaf(centerX, size.height * 0.48f, size.width * 0.78f, size.height * 0.19f, size.width * 0.18f, Color(0xFFD5E6A8))
        drawLeaf(centerX, size.height * 0.39f, size.width * 0.28f, size.height * 0.06f, size.width * 0.15f, Color(0xFFD5E6A8))
        drawLeaf(centerX, size.height * 0.31f, size.width * 0.72f, size.height * 0.04f, size.width * 0.14f, Color(0xFFB9D487))
        drawLeaf(centerX, size.height * 0.64f, size.width * 0.35f, size.height * 0.42f, size.width * 0.13f, Color(0xFFB9D487))
        drawLeaf(centerX, size.height * 0.63f, size.width * 0.67f, size.height * 0.39f, size.width * 0.13f, Color(0xFFD5E6A8))

        drawRoundRect(
            color = Clay,
            topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.29f, soilY),
            size = androidx.compose.ui.geometry.Size(size.width * 0.42f, size.height * 0.23f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(9f, 9f),
        )
        drawRoundRect(
            color = Color(0xFFF0B18A),
            topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.26f, soilY - 4f),
            size = androidx.compose.ui.geometry.Size(size.width * 0.48f, size.height * 0.08f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(7f, 7f),
        )
    }
}

private fun DrawScope.drawLeaf(
    startX: Float,
    startY: Float,
    tipX: Float,
    tipY: Float,
    width: Float,
    color: Color,
) {
    val midX = (startX + tipX) / 2f
    val midY = (startY + tipY) / 2f
    val path = Path().apply {
        moveTo(startX, startY)
        quadraticTo(midX - width, midY, tipX, tipY)
        quadraticTo(midX + width, midY + width * 0.45f, startX, startY)
        close()
    }
    drawPath(path, color)
    drawLine(
        color = ForestDeep,
        start = androidx.compose.ui.geometry.Offset(startX, startY),
        end = androidx.compose.ui.geometry.Offset(tipX, tipY),
        strokeWidth = 1.5f,
        cap = StrokeCap.Round,
    )
}

@Composable
private fun ConnectionCard(liveState: PlantXLiveState) {
    val firebaseMessage = when (liveState.firebaseStatus) {
        FirebaseConnectionStatus.Checking -> "Connecting to Firebase"
        FirebaseConnectionStatus.Connected -> "Firebase connected"
        FirebaseConnectionStatus.Disconnected -> "Firebase disconnected"
        FirebaseConnectionStatus.Error -> "Firebase connection error"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFEDF3E7)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Box(
                modifier = Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFDDE9D2)),
                contentAlignment = Alignment.Center,
            ) {
                val dotColor = when (liveState.firebaseStatus) {
                    FirebaseConnectionStatus.Checking -> Color(0xFFC7AE63)
                    FirebaseConnectionStatus.Connected -> Color(0xFF7EAA69)
                    FirebaseConnectionStatus.Disconnected, FirebaseConnectionStatus.Error -> Color(0xFFBF786B)
                }
                Text("•", color = dotColor, fontSize = 20.sp)
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(firebaseMessage, color = ForestDeep, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(devicePresenceMessage(liveState), color = Muted, fontSize = 9.sp, lineHeight = 13.sp)
            }
        }
    }
}

@Composable
private fun SectionHeading(title: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, color = Color(0xFF8E9A8F), fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        if (action != null && onAction != null) {
            Text(
                text = action,
                modifier = Modifier.clip(RoundedCornerShape(7.dp)).clickable(onClick = onAction).padding(5.dp),
                color = Color(0xFF718B63),
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun MoistureCard(liveState: PlantXLiveState) {
    val reading = liveState.sensorReading
    val moistureText = reading?.let {
        String.format(Locale.getDefault(), "%.0f", it.moisturePercent)
    } ?: "—"
    val detailText = when {
        liveState.sensorError -> "Unable to read sensor data"
        !liveState.sensorLoaded && liveState.firebaseStatus == FirebaseConnectionStatus.Disconnected -> "Waiting for Firebase connection"
        !liveState.sensorLoaded -> "Connecting to sensor data…"
        reading != null && reading.sampledAtMillis != null -> "Last sample ${formatSampleTime(reading.sampledAtMillis)}"
        reading != null -> "Live reading received"
        liveState.firebaseStatus == FirebaseConnectionStatus.Disconnected -> "Waiting for Firebase connection"
        liveState.firebaseStatus == FirebaseConnectionStatus.Error -> "Sensor data unavailable"
        !liveState.sensorRecordExists -> "Waiting for first sensor reading"
        else -> "Sensor reading unavailable"
    }

    DataCard {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SmallIcon(background = Color(0xFFEAF1E3), foreground = Color(0xFF789667), glyph = "◌")
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Soil moisture", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(detailText, color = Muted, fontSize = 9.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(moistureText, color = Forest, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Text(if (reading == null) "" else " %", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(bottom = 4.dp))
            }
        }
    }
}

private fun devicePresenceMessage(liveState: PlantXLiveState): String {
    if (liveState.firebaseStatus != FirebaseConnectionStatus.Connected) {
        return when {
            liveState.firebaseStatus == FirebaseConnectionStatus.Checking -> "Checking ESP32 availability…"
            liveState.firebaseStatus == FirebaseConnectionStatus.Error -> "ESP32 availability cannot be checked"
            liveState.lastSeenMillis != null -> "ESP32 status unknown while Firebase is disconnected"
            else -> "ESP32 availability unknown while Firebase is disconnected"
        }
    }
    if (liveState.lastSeenError) return "ESP32 status unavailable"
    if (!liveState.lastSeenLoaded) return "Checking ESP32 heartbeat…"

    val lastSeen = liveState.lastSeenMillis ?: return "Waiting for first ESP32 heartbeat"
    val age = liveState.nowMillis - lastSeen
    if (age < 0) return "ESP32 heartbeat time is ahead of this device"

    val ageText = formatElapsed(age)
    return if (age <= ESP32_ONLINE_WINDOW_MILLIS) {
        "ESP32 online · last seen $ageText ago"
    } else {
        "ESP32 offline · last seen $ageText ago"
    }
}

private fun formatElapsed(milliseconds: Long): String = when {
    milliseconds < 60_000L -> "${(milliseconds / 1_000L).coerceAtLeast(1L)} sec"
    milliseconds < 3_600_000L -> "${milliseconds / 60_000L} min"
    else -> "${milliseconds / 3_600_000L} hr"
}

private fun formatSampleTime(timestampMillis: Long): String =
    SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(timestampMillis))

@Composable
private fun PumpControlCard(liveState: PlantXLiveState, onPumpCommand: (Boolean) -> Unit) {
    val canSendCommand = liveState.firebaseStatus == FirebaseConnectionStatus.Connected &&
        !liveState.pumpCommandWritePending
    val commandText = when {
        liveState.pumpCommandWritePending -> liveState.pumpCommandPendingValue?.let { if (it) "SENDING ON" else "SENDING OFF" } ?: "SENDING"
        liveState.pumpCommandReadError -> "UNAVAILABLE"
        !liveState.pumpCommandLoaded -> "LOADING"
        liveState.pumpCommandState == true -> "ON"
        liveState.pumpCommandState == false -> "OFF"
        else -> "—"
    }
    val detailText = when {
        liveState.pumpCommandWritePending -> "Sending ${if (liveState.pumpCommandPendingValue == true) "ON" else "OFF"} command…"
        liveState.pumpCommandWriteError -> "Command write failed; try again when connected."
        liveState.pumpCommandReadError -> "Unable to read the Firebase pump command."
        !liveState.pumpCommandLoaded -> "Waiting for the Firebase pump command…"
        liveState.pumpCommandState == true -> "ON command stored in Firebase"
        liveState.pumpCommandState == false -> "OFF command stored in Firebase"
        else -> "No pump command has been set."
    }
    val deviceHeartbeatAge = liveState.lastSeenMillis?.let { liveState.nowMillis - it }
    val deviceIsFresh = liveState.firebaseStatus == FirebaseConnectionStatus.Connected &&
        deviceHeartbeatAge != null && deviceHeartbeatAge in 0..ESP32_ONLINE_WINDOW_MILLIS
    val relayReportText = when {
        liveState.pumpStateError -> "UNAVAILABLE"
        !liveState.pumpStateLoaded -> "WAITING FOR ESP32"
        liveState.pumpRelayConfigured == false -> "NOT CONFIGURED"
        liveState.pumpRelayConfigured != true || liveState.pumpRelayOn == null -> "UNAVAILABLE"
        deviceIsFresh -> when {
            liveState.pumpRelayOn != true -> "OFF"
            liveState.pumpRelaySource == "scheduled" -> "ON · SCHEDULED"
            liveState.pumpRelaySource == "manual" -> "ON · MANUAL"
            else -> "ON"
        }
        else -> "LAST REPORTED ${if (liveState.pumpRelayOn == true) "ON" else "OFF"}"
    }
    val relayReportColor = if (deviceIsFresh && liveState.pumpRelayConfigured == true) Forest else Muted
    val mutedButtonColor = Forest.copy(alpha = 0.14f)
    val mutedButtonContentColor = Color(0xFF718078)
    val turnOnIsMuted = liveState.pumpCommandState == true
    val turnOffIsMuted = liveState.pumpCommandState != true
    val turnOnContainerColor by animateColorAsState(
        targetValue = if (turnOnIsMuted) mutedButtonColor else Forest,
        animationSpec = tween(durationMillis = 220),
        label = "turnOnContainerColor",
    )
    val turnOnContentColor by animateColorAsState(
        targetValue = if (turnOnIsMuted) mutedButtonContentColor else Color.White,
        animationSpec = tween(durationMillis = 220),
        label = "turnOnContentColor",
    )
    val turnOffContainerColor by animateColorAsState(
        targetValue = if (turnOffIsMuted) mutedButtonColor else Forest,
        animationSpec = tween(durationMillis = 220),
        label = "turnOffContainerColor",
    )
    val turnOffContentColor by animateColorAsState(
        targetValue = if (turnOffIsMuted) mutedButtonContentColor else Color.White,
        animationSpec = tween(durationMillis = 220),
        label = "turnOffContentColor",
    )

    DataCard {
        Column(modifier = Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column {
                    Text("Water pump command", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(detailText, color = Muted, fontSize = 9.sp, modifier = Modifier.padding(top = 4.dp))
                }
                Text(
                    commandText,
                    color = when (liveState.pumpCommandState) {
                        true -> Forest
                        false -> Muted
                        null -> Muted
                    },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("ESP32 relay report", color = Muted, fontSize = 9.sp)
                Text(relayReportText, color = relayReportColor, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Button(
                    onClick = { onPumpCommand(true) },
                    enabled = canSendCommand,
                    modifier = Modifier.weight(1f).height(40.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = turnOnContainerColor,
                        contentColor = turnOnContentColor,
                        disabledContainerColor = turnOnContainerColor,
                        disabledContentColor = turnOnContentColor,
                    ),
                ) { Text("TURN ON", fontSize = 9.sp, fontWeight = FontWeight.Bold) }
                Button(
                    onClick = { onPumpCommand(false) },
                    enabled = canSendCommand,
                    modifier = Modifier.weight(1f).height(40.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = turnOffContainerColor,
                        contentColor = turnOffContentColor,
                        disabledContainerColor = turnOffContainerColor,
                        disabledContentColor = turnOffContentColor,
                    ),
                ) { Text("TURN OFF", fontSize = 9.sp, fontWeight = FontWeight.Bold) }
            }
            Text(
                "Command controls need Firebase. Relay status is reported by the ESP32 and does not confirm water flow.",
                color = Muted,
                fontSize = 9.sp,
            )
        }
    }
}

@Composable
private fun AutomaticControlCard() {
    DataCard {
        Row(
            modifier = Modifier.fillMaxWidth().padding(15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Automatic watering", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("Mode and threshold unavailable", color = Muted, fontSize = 9.sp, lineHeight = 14.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Text("—", color = Muted, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
        }
    }
}

@Composable
private fun SchedulePreviewCard(liveState: PlantXLiveState, onOpenSchedule: () -> Unit) {
    DataCard(modifier = Modifier.clickable(onClick = onOpenSchedule)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Watering calendar", color = Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        liveState.schedulesError -> "Unable to read schedules from Firebase"
                        !liveState.schedulesLoaded -> "Loading saved schedules…"
                        liveState.schedules.isEmpty() -> "No watering scheduled"
                        else -> "${liveState.schedules.size} saved watering schedule${if (liveState.schedules.size == 1) "" else "s"}"
                    },
                    color = Muted,
                    fontSize = 9.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text("›", color = Sage, fontSize = 26.sp, fontWeight = FontWeight.Light)
        }
    }
}

@Composable
private fun DataCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        colors = CardDefaults.cardColors(containerColor = CardWhite),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFE6ECE3)),
        content = { content() },
    )
}

@Composable
private fun SmallIcon(background: Color, foreground: Color, glyph: String) {
    Box(
        modifier = Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(background),
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, color = foreground, fontSize = 22.sp)
    }
}

@Composable
private fun ScheduleScreen(
    liveState: PlantXLiveState,
    onSaveSchedule: (ScheduleInput, WateringSchedule?, (Boolean, String?) -> Unit) -> Unit,
    onDeleteSchedule: (WateringSchedule, (Boolean, String?) -> Unit) -> Unit,
) {
    var monthOffset by rememberSaveable { mutableIntStateOf(0) }
    val current = Calendar.getInstance()
    var selectedDay by rememberSaveable { mutableIntStateOf(current.get(Calendar.DAY_OF_MONTH)) }
    var showEditor by remember { mutableStateOf(false) }
    var editingSchedule by remember { mutableStateOf<WateringSchedule?>(null) }
    var scheduleToDelete by remember { mutableStateOf<WateringSchedule?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    var editorError by remember { mutableStateOf<String?>(null) }
    var actionMessage by remember { mutableStateOf<String?>(null) }

    val firstOfMonth = Calendar.getInstance().apply {
        set(Calendar.DAY_OF_MONTH, 1)
        add(Calendar.MONTH, monthOffset)
    }
    val monthDays = firstOfMonth.getActualMaximum(Calendar.DAY_OF_MONTH)
    val mondayOffset = (firstOfMonth.get(Calendar.DAY_OF_WEEK) + 5) % 7
    val rowCount = (mondayOffset + monthDays + 6) / 7
    val monthTitle = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(firstOfMonth.time)
    val selectedDate = Calendar.getInstance().apply {
        time = firstOfMonth.time
        set(Calendar.DAY_OF_MONTH, selectedDay.coerceIn(1, monthDays))
    }
    val selectedDateKey = calendarDateKey(selectedDate)
    val selectedDateLabel = SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(selectedDate.time)
    val selectedSchedules = liveState.schedules
        .filter { it.occursOn(selectedDateKey, selectedDate) }
        .sortedBy { it.occurrences[selectedDateKey] ?: Long.MAX_VALUE }

    Column(verticalArrangement = Arrangement.spacedBy(17.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Watering schedule", color = Ink, fontSize = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.7).sp)
            Text("One-time and weekly watering plans.", color = Muted, fontSize = 12.sp)
        }

        if (liveState.schedulesError) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF0EC))) {
                Text(
                    "Could not read schedules from Firebase. Check the connection and database rules.",
                    modifier = Modifier.padding(12.dp),
                    color = Color(0xFF9B584B),
                    fontSize = 10.sp,
                    lineHeight = 15.sp,
                )
            }
        } else if (actionMessage != null) {
            Text(actionMessage!!, color = Forest, fontSize = 10.sp)
        }

        DataCard {
            Column(modifier = Modifier.fillMaxWidth().padding(15.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(monthTitle, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        CalendarArrow("‹") { monthOffset -= 1; selectedDay = 1 }
                        CalendarArrow("›") { monthOffset += 1; selectedDay = 1 }
                    }
                }

                val weekdays = listOf("M", "T", "W", "T", "F", "S", "S")
                Row(modifier = Modifier.fillMaxWidth()) {
                    weekdays.forEach { day ->
                        Text(day, modifier = Modifier.weight(1f), color = Muted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(rowCount) { row ->
                        Row(modifier = Modifier.fillMaxWidth()) {
                            repeat(7) { column ->
                                val dayNumber = row * 7 + column - mondayOffset + 1
                                if (dayNumber in 1..monthDays) {
                                    val isSelected = dayNumber == selectedDay.coerceIn(1, monthDays)
                                    val cellDate = (firstOfMonth.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, dayNumber) }
                                    val cellDateKey = calendarDateKey(cellDate)
                                    val hasSchedule = liveState.schedules.any { it.occursOn(cellDateKey, cellDate) }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .aspectRatio(1f)
                                            .padding(2.dp)
                                            .clip(RoundedCornerShape(11.dp))
                                            .background(if (isSelected) Forest else Color.Transparent)
                                            .clickable { selectedDay = dayNumber },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = dayNumber.toString(),
                                                color = if (isSelected) Color.White else Ink,
                                                fontSize = 11.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                            )
                                            if (hasSchedule) {
                                                Box(
                                                    Modifier.size(4.dp).clip(CircleShape)
                                                        .background(if (isSelected) Color(0xFFDDE9C6) else Sage),
                                                )
                                            } else {
                                                Spacer(Modifier.size(4.dp))
                                            }
                                        }
                                    }
                                } else {
                                    Spacer(Modifier.weight(1f).aspectRatio(1f))
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.fillMaxWidth().height(1.dp).background(Line))
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(selectedDateLabel, color = Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        when {
                            liveState.schedulesError -> "Schedule data is unavailable because Firebase returned an error."
                            !liveState.schedulesLoaded -> "Loading schedules from Firebase…"
                            selectedSchedules.isEmpty() -> "No watering scheduled for this date."
                            else -> "${selectedSchedules.size} watering event${if (selectedSchedules.size == 1) "" else "s"} on this date."
                        },
                        color = Muted,
                        fontSize = 9.sp,
                        lineHeight = 14.sp,
                    )
                }
                Button(
                    onClick = {
                        editingSchedule = null
                        editorError = null
                        actionMessage = null
                        showEditor = true
                    },
                    enabled = !isSaving && !liveState.scheduleWritePending,
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                    shape = RoundedCornerShape(10.dp),
                ) { Text("ADD WATERING", fontSize = 9.sp, fontWeight = FontWeight.Bold) }
            }
        }

        SectionHeading(title = "SCHEDULED EVENTS")
        when {
            !liveState.schedulesLoaded && !liveState.schedulesError -> Text("Loading saved schedules…", color = Muted, fontSize = 10.sp)
            selectedSchedules.isEmpty() -> Text("Choose a date with a calendar marker to view its events.", color = Muted, fontSize = 10.sp)
            else -> selectedSchedules.forEach { schedule ->
                val occurrenceAt = schedule.occurrences[selectedDateKey]
                    ?: calendarAtScheduleTime(selectedDate, schedule.localTime).timeInMillis
                ScheduleEventCard(
                    schedule = schedule,
                    dateKey = selectedDateKey,
                    occurrenceAt = occurrenceAt,
                    nowMillis = liveState.nowMillis,
                    onEdit = {
                        editingSchedule = schedule
                        editorError = null
                        actionMessage = null
                        showEditor = true
                    },
                    onDelete = { scheduleToDelete = schedule },
                )
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFEDF3E7)),
        ) {
            Text(
                "Schedules are saved in Firebase and copied to the ESP32. The device reports execution results; an overdue event without a device result stays unconfirmed.",
                modifier = Modifier.padding(14.dp),
                color = Color(0xFF758474),
                fontSize = 9.sp,
                lineHeight = 14.sp,
            )
        }
    }

    if (showEditor) {
        ScheduleEditorDialog(
            initialDate = selectedDate,
            initialSchedule = editingSchedule,
            isSaving = isSaving || liveState.scheduleWritePending,
            errorMessage = editorError,
            onDismiss = { if (!isSaving && !liveState.scheduleWritePending) showEditor = false },
            onSave = { input ->
                isSaving = true
                editorError = null
                onSaveSchedule(input, editingSchedule) { success, error ->
                    isSaving = false
                    if (success) {
                        showEditor = false
                        actionMessage = "Saved to Firebase. Waiting for ESP32 sync confirmation."
                    } else {
                        editorError = error ?: "Firebase did not accept this schedule."
                    }
                }
            },
        )
    }

    scheduleToDelete?.let { schedule ->
        AlertDialog(
            onDismissRequest = { if (!isDeleting) scheduleToDelete = null },
            title = { Text("Delete watering schedule?") },
            text = { Text("This removes the schedule from Firebase. If the ESP32 is offline, it will receive the deletion when it reconnects.") },
            confirmButton = {
                TextButton(
                    enabled = !isDeleting && !liveState.scheduleWritePending,
                    onClick = {
                        isDeleting = true
                        onDeleteSchedule(schedule) { success, error ->
                            isDeleting = false
                            scheduleToDelete = null
                            actionMessage = if (success) "Schedule deleted from Firebase." else error ?: "Could not delete schedule."
                        }
                    },
                ) { Text(if (isDeleting) "DELETING…" else "DELETE", color = Color(0xFFB25E51)) }
            },
            dismissButton = {
                TextButton(enabled = !isDeleting, onClick = { scheduleToDelete = null }) { Text("CANCEL") }
            },
        )
    }
}

@Composable
private fun ScheduleEventCard(
    schedule: WateringSchedule,
    dateKey: String,
    occurrenceAt: Long,
    nowMillis: Long,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val status = schedule.statusFor(dateKey, occurrenceAt, nowMillis)
    val statusColor = when (status) {
        "Completed" -> Forest
        "Failed" -> Color(0xFFB25E51)
        "Running" -> Color(0xFFB0783C)
        "Upcoming" -> Color(0xFF718B63)
        else -> Color(0xFF9B8757)
    }
    val timeText = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(occurrenceAt))

    DataCard {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("$timeText · ${schedule.durationSeconds} sec", color = Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(if (schedule.kind == "weekly") "Weekly · ${weekdaySummary(schedule.weekdays)}" else "One-time watering", color = Muted, fontSize = 9.sp)
                }
                Text(status.uppercase(Locale.getDefault()), color = statusColor, fontSize = 8.sp, fontWeight = FontWeight.Bold)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(
                    if ((schedule.syncedRevision ?: -1L) >= schedule.revision) "Synced to ESP32" else "Waiting for ESP32 sync",
                    color = Muted,
                    fontSize = 9.sp,
                )
                Row {
                    TextButton(onClick = onEdit) { Text("EDIT", fontSize = 9.sp, color = Forest) }
                    TextButton(onClick = onDelete) { Text("DELETE", fontSize = 9.sp, color = Color(0xFFB25E51)) }
                }
            }
            val executionReason = schedule.executionsByDate[dateKey]?.reason
                ?: schedule.lastRunReason?.takeIf { schedule.lastRunKey == dateKey }
            if ((status == "Awaiting device" || status == "Failed") && executionReason != null) {
                Text("ESP32: $executionReason", color = Muted, fontSize = 9.sp)
            }
        }
    }
}

@Composable
private fun ScheduleEditorDialog(
    initialDate: Calendar,
    initialSchedule: WateringSchedule?,
    isSaving: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSave: (ScheduleInput) -> Unit,
) {
    val context = LocalContext.current
    val timeZone = initialSchedule?.timeZone ?: TimeZone.getDefault().id
    val initialDateKey = initialSchedule?.date ?: calendarDateKey(initialDate)
    val defaultTime = Calendar.getInstance().apply {
        add(Calendar.HOUR_OF_DAY, 1)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
    }
    val initialTimeParts = (initialSchedule?.localTime ?: String.format(
        Locale.US,
        "%02d:%02d",
        defaultTime.get(Calendar.HOUR_OF_DAY),
        defaultTime.get(Calendar.MINUTE),
    )).split(':').mapNotNull { it.toIntOrNull() }
    var date by remember(initialSchedule?.id, initialDateKey) { mutableStateOf(initialDateKey) }
    var kind by remember(initialSchedule?.id) { mutableStateOf(initialSchedule?.kind ?: "once") }
    var hour by remember(initialSchedule?.id) { mutableIntStateOf(initialTimeParts.getOrElse(0) { 8 }) }
    var minute by remember(initialSchedule?.id) { mutableIntStateOf(initialTimeParts.getOrElse(1) { 0 }) }
    var durationText by remember(initialSchedule?.id) { mutableStateOf((initialSchedule?.durationSeconds ?: 15).toString()) }
    var weekdays by remember(initialSchedule?.id) {
        mutableStateOf(initialSchedule?.weekdays?.toSet() ?: setOf(isoWeekday(initialDate)))
    }

    val duration = durationText.toIntOrNull()
    val localTime = String.format(Locale.US, "%02d:%02d", hour, minute)
    val input = ScheduleInput(kind, date, weekdays.sorted(), localTime, timeZone, duration ?: 0)
    val scheduledAt = calendarForDate(date, timeZone)?.let { calendarAtScheduleTime(it, localTime).timeInMillis }
    val isValid = duration != null && duration in 1..MAX_SCHEDULE_DURATION_SECONDS &&
        (kind == "weekly" && weekdays.isNotEmpty() || kind == "once" && (scheduledAt ?: 0L) > System.currentTimeMillis())
    val durationError = when {
        durationText.isEmpty() -> null
        duration == null || duration !in 1..MAX_SCHEDULE_DURATION_SECONDS -> "Use 1–$MAX_SCHEDULE_DURATION_SECONDS seconds."
        else -> null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialSchedule == null) "Add watering" else "Edit watering") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("once" to "One-time", "weekly" to "Weekly").forEach { (value, label) ->
                        Button(
                            onClick = { kind = value },
                            modifier = Modifier.weight(1f).height(38.dp),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (kind == value) Forest else Color(0xFFE8EDE6),
                                contentColor = if (kind == value) Color.White else Forest,
                            ),
                        ) { Text(label, fontSize = 10.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }

                Text(if (kind == "weekly") "Starts on" else "Date", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                OutlinedButton(
                    onClick = {
                        val selected = calendarForDate(date, timeZone) ?: Calendar.getInstance()
                        DatePickerDialog(
                            context,
                            { _, year, month, day ->
                                date = calendarDateKey(Calendar.getInstance(TimeZone.getTimeZone(timeZone)).apply {
                                    clear()
                                    set(year, month, day, 0, 0, 0)
                                })
                            },
                            selected.get(Calendar.YEAR),
                            selected.get(Calendar.MONTH),
                            selected.get(Calendar.DAY_OF_MONTH),
                        ).show()
                    },
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                    shape = RoundedCornerShape(10.dp),
                ) { Text(date, fontSize = 10.sp) }

                Text("Watering time", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                OutlinedButton(
                    onClick = {
                        TimePickerDialog(context, { _, selectedHour, selectedMinute ->
                            hour = selectedHour
                            minute = selectedMinute
                        }, hour, minute, true).show()
                    },
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                    shape = RoundedCornerShape(10.dp),
                ) { Text(localTime, fontSize = 10.sp) }

                if (kind == "weekly") {
                    Text("Repeat on", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    val labels = listOf("M", "T", "W", "T", "F", "S", "S")
                    Row(modifier = Modifier.fillMaxWidth()) {
                        (1..7).forEach { weekday ->
                            val selected = weekday in weekdays
                            Box(
                                modifier = Modifier.weight(1f).aspectRatio(1f).padding(2.dp)
                                    .clip(CircleShape)
                                    .background(if (selected) Forest else Color(0xFFE8EDE6))
                                    .clickable {
                                        weekdays = if (selected) weekdays - weekday else weekdays + weekday
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(labels[weekday - 1], color = if (selected) Color.White else Ink, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    if (weekdays.isEmpty()) Text("Select at least one day.", color = Color(0xFFB25E51), fontSize = 9.sp)
                }

                OutlinedTextField(
                    value = durationText,
                    onValueChange = { value -> durationText = value.filter(Char::isDigit).take(3) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Duration in seconds (max $MAX_SCHEDULE_DURATION_SECONDS)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = durationError != null,
                )
                durationError?.let { Text(it, color = Color(0xFFB25E51), fontSize = 9.sp) }
                if (kind == "once" && scheduledAt != null && scheduledAt <= System.currentTimeMillis()) {
                    Text("Choose a future date and time.", color = Color(0xFFB25E51), fontSize = 9.sp)
                }
                Text("Maximum run time is limited by the ESP32 safety cap.", color = Muted, fontSize = 9.sp)
                errorMessage?.let { Text(it, color = Color(0xFFB25E51), fontSize = 10.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = isValid && !isSaving, onClick = { onSave(input) }) {
                Text(if (isSaving) "SAVING…" else "SAVE", color = Forest)
            }
        },
        dismissButton = { TextButton(enabled = !isSaving, onClick = onDismiss) { Text("CANCEL") } },
    )
}

private fun weekdaySummary(weekdays: List<Int>): String {
    val labels = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    return weekdays.sorted().mapNotNull { labels.getOrNull(it - 1) }.joinToString(", ")
}

@Composable
private fun CalendarArrow(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(29.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFFF3F6F0))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Forest, fontSize = 21.sp, lineHeight = 21.sp)
    }
}
