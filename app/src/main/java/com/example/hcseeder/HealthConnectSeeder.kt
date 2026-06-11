package com.example.hcseeder

import android.content.res.AssetManager
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import com.google.gson.stream.JsonReader
import java.io.InputStreamReader
import java.time.Instant
import java.time.ZoneOffset

/**
 * Reads the bundled `seed.json` asset and writes its contents into Health Connect.
 *
 * The JSON is one large object whose top-level keys are arrays of samples
 * (heart_rate_samples, step_samples, sleep_sessions, ...). We map each array to the
 * matching Health Connect record class.
 *
 * NOTE ON IDEMPOTENCY: every run inserts brand-new records, so running the app twice
 * duplicates the data. That is intentional and fine for a classroom seeder. If you ever
 * wanted true upsert behaviour, you would pass the record's `uuid` as `clientRecordId`
 * to the Metadata factory (e.g. `Metadata.autoRecorded(clientRecordId = uuid, device = ...)`),
 * and Health Connect would replace instead of duplicate.
 */
class HealthConnectSeeder(
    private val client: HealthConnectClient,
    private val assets: AssetManager,
) {
    companion object {
        const val ASSET_NAME = "seed.json"

        /**
         * The WRITE permissions this app needs — one per record type that actually appears
         * in seed.json. `active_energy_samples` is empty in the dataset, so we deliberately
         * do NOT request WRITE_ACTIVE_CALORIES_BURNED. These map 1:1 to the
         * <uses-permission> entries in AndroidManifest.xml.
         */
        val PERMISSIONS: Set<String> = setOf(
            HealthPermission.getWritePermission(ExerciseSessionRecord::class),
            HealthPermission.getWritePermission(HeartRateRecord::class),
            HealthPermission.getWritePermission(HeartRateVariabilityRmssdRecord::class),
            HealthPermission.getWritePermission(RestingHeartRateRecord::class),
            HealthPermission.getWritePermission(RespiratoryRateRecord::class),
            HealthPermission.getWritePermission(StepsRecord::class),
            HealthPermission.getWritePermission(DistanceRecord::class),
            HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class),
            HealthPermission.getWritePermission(SleepSessionRecord::class),
        )

        // Heart-rate data is huge (~274k samples). A single HeartRateRecord can hold many
        // timestamped samples, so we pack this many samples into each record to keep the
        // total record count (and memory) reasonable.
        private const val HR_SAMPLES_PER_RECORD = 1000

        // Health Connect limits how much you can write in one insertRecords() call, so we
        // flush in batches: cap both the number of records AND the number of HR samples.
        private const val MAX_RECORDS_PER_INSERT = 500
        private const val MAX_SAMPLES_PER_INSERT = 20_000
    }

    /** All timestamps in the dataset are UTC ("...Z"), so every record uses this offset. */
    private val utc = ZoneOffset.UTC

    /** A generic device used for "automatic" records (the export doesn't name a real device). */
    private val device = Device(type = Device.TYPE_UNKNOWN)

    /**
     * Parse the asset and write everything to Health Connect.
     * @param progress called with human-readable status updates (already throttled to batches).
     * @return the total number of records written.
     */
    suspend fun seed(progress: (String) -> Unit): Int {
        progress("Reading and parsing seed.json …")
        val records = parseRecords()
        progress("Parsed ${records.size} records. Writing to Health Connect …")

        var written = 0
        val batch = ArrayList<Record>(MAX_RECORDS_PER_INSERT)
        var batchSamples = 0

        for (record in records) {
            // HeartRateRecords are "heavy" (many samples); weight them by sample count.
            val weight = if (record is HeartRateRecord) record.samples.size else 1
            val full = batch.size >= MAX_RECORDS_PER_INSERT ||
                batchSamples + weight > MAX_SAMPLES_PER_INSERT
            if (batch.isNotEmpty() && full) {
                client.insertRecords(batch)
                written += batch.size
                progress("Wrote $written / ${records.size} records …")
                batch.clear()
                batchSamples = 0
            }
            batch.add(record)
            batchSamples += weight
        }
        if (batch.isNotEmpty()) {
            client.insertRecords(batch)
            written += batch.size
        }
        return written
    }

    // ---------------------------------------------------------------------------------------
    // Parsing. We STREAM the 52 MB file with Gson's JsonReader instead of loading the whole
    // JSON tree into memory, building Health Connect records as we go.
    // ---------------------------------------------------------------------------------------

    private fun parseRecords(): List<Record> {
        val out = ArrayList<Record>()

        // Sleep stages (deep/rem/light/awake) live in separate arrays but reference their
        // parent session by `uuid`. We collect the (small) sleep data while streaming, then
        // assemble SleepSessionRecords with their stages at the end.
        val sleepSessions = ArrayList<Span>()
        val sleepStages = ArrayList<StageRow>()

        JsonReader(InputStreamReader(assets.open(ASSET_NAME), Charsets.UTF_8)).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "workouts" -> readArray(reader) { out.add(readWorkout(reader)) }

                    // One HeartRateRecord holds many samples; chunked for size.
                    "heart_rate_samples" -> readHeartRate(reader, out)

                    "hrv_rmssd_samples" -> readArray(reader) {
                        val s = readInstant(reader)
                        out.add(
                            HeartRateVariabilityRmssdRecord(
                                time = s.time,
                                zoneOffset = utc,
                                heartRateVariabilityMillis = s.value,
                                metadata = metadataFor(s.method),
                            )
                        )
                    }

                    "resting_heart_rate_samples" -> readArray(reader) {
                        val s = readInstant(reader)
                        out.add(
                            RestingHeartRateRecord(
                                time = s.time,
                                zoneOffset = utc,
                                beatsPerMinute = s.value.toLong(),
                                metadata = metadataFor(s.method),
                            )
                        )
                    }

                    "respiratory_rate_samples" -> readArray(reader) {
                        val s = readInstant(reader)
                        out.add(
                            RespiratoryRateRecord(
                                time = s.time,
                                zoneOffset = utc,
                                rate = s.value,
                                metadata = metadataFor(s.method),
                            )
                        )
                    }

                    "step_samples" -> readArray(reader) {
                        val s = readSpan(reader)
                        out.add(
                            StepsRecord(
                                startTime = s.start,
                                startZoneOffset = utc,
                                endTime = s.endAfterStart(),
                                endZoneOffset = utc,
                                // Steps count must be >= 1.
                                count = s.value.toLong().coerceAtLeast(1),
                                metadata = metadataFor(s.method),
                            )
                        )
                    }

                    "distance_samples" -> readArray(reader) {
                        val s = readSpan(reader)
                        out.add(
                            DistanceRecord(
                                startTime = s.start,
                                startZoneOffset = utc,
                                endTime = s.endAfterStart(),
                                endZoneOffset = utc,
                                distance = Length.meters(s.value),
                                metadata = metadataFor(s.method),
                            )
                        )
                    }

                    "total_calorie_samples" -> readArray(reader) {
                        val s = readSpan(reader)
                        out.add(
                            TotalCaloriesBurnedRecord(
                                startTime = s.start,
                                startZoneOffset = utc,
                                endTime = s.endAfterStart(),
                                endZoneOffset = utc,
                                energy = Energy.kilocalories(s.value),
                                metadata = metadataFor(s.method),
                            )
                        )
                    }

                    // Collect sleep pieces now, assemble after the stream finishes.
                    "sleep_sessions" -> readArray(reader) { sleepSessions.add(readSpan(reader)) }
                    "sleep_deep_samples" ->
                        readArray(reader) { sleepStages.add(readStage(reader, SleepSessionRecord.STAGE_TYPE_DEEP)) }
                    "sleep_rem_samples" ->
                        readArray(reader) { sleepStages.add(readStage(reader, SleepSessionRecord.STAGE_TYPE_REM)) }
                    "sleep_light_samples" ->
                        readArray(reader) { sleepStages.add(readStage(reader, SleepSessionRecord.STAGE_TYPE_LIGHT)) }
                    "sleep_awake_samples" ->
                        readArray(reader) { sleepStages.add(readStage(reader, SleepSessionRecord.STAGE_TYPE_AWAKE)) }

                    // Top-level metadata fields (type, athlete_id, ...) and the empty
                    // active_energy_samples array are ignored.
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
        }

        out.addAll(buildSleepSessions(sleepSessions, sleepStages))
        return out
    }

    /** Group stage rows by session uuid and emit one SleepSessionRecord per session. */
    private fun buildSleepSessions(sessions: List<Span>, stages: List<StageRow>): List<SleepSessionRecord> {
        val stagesByUuid = stages.groupBy { it.uuid }
        return sessions.map { session ->
            val sessionStages = stagesByUuid[session.uuid].orEmpty()
                .sortedBy { it.start } // Health Connect expects stages in chronological order
                .map {
                    SleepSessionRecord.Stage(
                        startTime = it.start,
                        endTime = if (it.end.isAfter(it.start)) it.end else it.start.plusMillis(1),
                        stage = it.stageType,
                    )
                }
            SleepSessionRecord(
                startTime = session.start,
                startZoneOffset = utc,
                endTime = session.endAfterStart(),
                endZoneOffset = utc,
                stages = sessionStages,
                metadata = metadataFor(session.method),
            )
        }
    }

    /**
     * Heart-rate samples are streamed and packed into HeartRateRecords of [HR_SAMPLES_PER_RECORD]
     * samples each. Each record's start/end span is derived from its samples' timestamps.
     */
    private fun readHeartRate(reader: JsonReader, out: MutableList<Record>) {
        reader.beginArray()
        var samples = ArrayList<HeartRateRecord.Sample>(HR_SAMPLES_PER_RECORD)
        var method = "unknown"
        while (reader.hasNext()) {
            var time = Instant.EPOCH
            var bpm = 0L
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "time" -> time = Instant.parse(reader.nextString())
                    "value" -> bpm = reader.nextDouble().toLong() // bpm is an integer in practice
                    "recording_method" -> method = reader.nextString()
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            samples.add(HeartRateRecord.Sample(time = time, beatsPerMinute = bpm))
            if (samples.size >= HR_SAMPLES_PER_RECORD) {
                out.add(buildHeartRate(samples, method))
                samples = ArrayList(HR_SAMPLES_PER_RECORD)
            }
        }
        if (samples.isNotEmpty()) out.add(buildHeartRate(samples, method))
        reader.endArray()
    }

    private fun buildHeartRate(samples: List<HeartRateRecord.Sample>, method: String): HeartRateRecord {
        val start = samples.minOf { it.time }
        var end = samples.maxOf { it.time }
        if (!end.isAfter(start)) end = start.plusMillis(1) // record span must be non-empty
        return HeartRateRecord(
            startTime = start,
            startZoneOffset = utc,
            endTime = end,
            endZoneOffset = utc,
            samples = samples,
            metadata = metadataFor(method),
        )
    }

    private fun readWorkout(reader: JsonReader): ExerciseSessionRecord {
        var start = Instant.EPOCH
        var end = Instant.EPOCH
        var activity = "OTHER"
        var method = "unknown"
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "start_time" -> start = Instant.parse(reader.nextString())
                "end_time" -> end = Instant.parse(reader.nextString())
                "activity_type" -> activity = reader.nextString()
                "recording_method" -> method = reader.nextString()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (!end.isAfter(start)) end = start.plusMillis(1)
        return ExerciseSessionRecord(
            startTime = start,
            startZoneOffset = utc,
            endTime = end,
            endZoneOffset = utc,
            exerciseType = exerciseType(activity),
            metadata = metadataFor(method),
        )
    }

    private fun exerciseType(activity: String): Int = when (activity.uppercase()) {
        "RUNNING" -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
        "WALKING" -> ExerciseSessionRecord.EXERCISE_TYPE_WALKING
        else -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
    }

    /**
     * Map the dataset's `recording_method` to a Metadata factory. In connect-client 1.1.0
     * the public Metadata constructor is internal, so a factory (which forces you to state
     * the recording method) is the only way to build it.
     */
    private fun metadataFor(method: String): Metadata = when (method) {
        "automatic" -> Metadata.autoRecorded(device = device)
        else -> Metadata.unknownRecordingMethod() // "unknown", "manual", etc.
    }

    // ---- small streaming helpers + row holders ------------------------------------------

    private inline fun readArray(reader: JsonReader, readItem: () -> Unit) {
        reader.beginArray()
        while (reader.hasNext()) readItem()
        reader.endArray()
    }

    /** An instantaneous sample: { time, value, recording_method, ... }. */
    private class Instantaneous(val time: Instant, val value: Double, val method: String)

    private fun readInstant(reader: JsonReader): Instantaneous {
        var time = Instant.EPOCH
        var value = 0.0
        var method = "unknown"
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "time" -> time = Instant.parse(reader.nextString())
                "value" -> value = reader.nextDouble()
                "recording_method" -> method = reader.nextString()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return Instantaneous(time, value, method)
    }

    /** An interval sample: { uuid, start, end, value, recording_method, ... }. */
    private class Span(
        val uuid: String,
        val start: Instant,
        val end: Instant,
        val value: Double,
        val method: String,
    ) {
        /** Health Connect requires start < end for interval records. */
        fun endAfterStart(): Instant = if (end.isAfter(start)) end else start.plusMillis(1)
    }

    private fun readSpan(reader: JsonReader): Span {
        var uuid = ""
        var start = Instant.EPOCH
        var end = Instant.EPOCH
        var value = 0.0
        var method = "unknown"
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "uuid" -> uuid = reader.nextString()
                "start" -> start = Instant.parse(reader.nextString())
                "end" -> end = Instant.parse(reader.nextString())
                "value" -> value = reader.nextDouble()
                "recording_method" -> method = reader.nextString()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return Span(uuid, start, end, value, method)
    }

    /** A sleep stage row tagged with the Health Connect STAGE_TYPE_* it belongs to. */
    private class StageRow(val uuid: String, val start: Instant, val end: Instant, val stageType: Int)

    private fun readStage(reader: JsonReader, stageType: Int): StageRow {
        val s = readSpan(reader)
        return StageRow(s.uuid, s.start, s.end, stageType)
    }
}
