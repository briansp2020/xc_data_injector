# Health Connect Data Seeder

A minimal single-Activity Android app that injects a bundled health dataset
(`seed.json`) into **Health Connect** on an emulator, so another app can read it.

- **Language:** Kotlin, one `MainActivity`.
- **Data source:** `seed.json` is bundled as an app asset
  (`app/src/main/assets/seed.json`) and read at runtime with `assets.open(...)`.
- **Health Connect SDK:** `androidx.health.connect:connect-client:1.1.0`.
- **Runtime:** a Pixel emulator at **API 34+** (Android 14+), where Health Connect is
  part of the framework — nothing extra to install. Below API 34 the app degrades
  gracefully ("Health Connect is not available").

## Doubles as an environment check

This project's build toolchain and SDK levels deliberately **match
[briansp2020/xc_training_app](https://github.com/briansp2020/xc_training_app)**, so if
you can build this seeder and seed the emulator, your Android build/run environment is
set up correctly for the training app:

| Setting | Value (matches the training app) |
| --- | --- |
| Android Gradle Plugin | **9.0.1** |
| Gradle | **9.1.0** |
| Kotlin | **2.3.20** |
| JDK | **17** (e.g. Android Studio's bundled JBR) |
| `compileSdk` / `targetSdk` | **36** |
| `minSdk` | **28** |

> Scope: building this seeder validates the Android SDK platform 36, build-tools, JDK,
> Gradle, AGP and Kotlin. It does **not** validate the Flutter SDK or the Flutter-required
> NDK — those are Flutter-specific and the seeder is plain Android. Install the Flutter SDK
> separately for the training app itself.

## What it does

On launch the app:

1. Checks that Health Connect is available (clear message if not).
2. Requests the WRITE permissions for exactly the record types present in the dataset.
3. Enables the **Seed Data** button once permissions are granted.
4. On tap, streams `seed.json`, maps every record to its Health Connect type,
   writes them in batches, and shows **"Wrote N records"** (or an error).

> The ~21 MB JSON is parsed with a streaming reader (Gson `JsonReader`) so the whole
> file is never held in memory at once, and inserts are done in batches.
>
> `seed.json` has been trimmed to only the fields the app reads (the original export's
> per-record `uuid`/`unit`/`source`, the workout aggregate fields, and the empty
> `active_energy_samples` array were dropped). All records/measurements are preserved.

## Build a debug APK

From the project root:

```bash
./gradlew assembleDebug
```

On Windows:

```bat
gradlew.bat assembleDebug
```

The APK lands at:

```
app/build/outputs/apk/debug/app-debug.apk
```

## Install on a running emulator

Start your Pixel / API 34 emulator, then:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

(`-r` reinstalls over an existing copy.) Launch **Health Connect Seeder**, grant the
permissions when prompted, and tap **Seed Data**.

## Re-running / idempotency

Each run inserts **new** records, so running the seeder twice **duplicates** the data —
that is intentional and fine for a classroom seeder. To make it a true upsert you would
pass each record's `uuid` as `clientRecordId` to the `Metadata` factory; Health Connect
would then replace instead of duplicate. (See the note in `HealthConnectSeeder.kt`.)

## Record types and write permissions

The dataset maps to the following Health Connect record classes and write permissions
(`active_energy_samples` is empty in this export, so its permission is intentionally
**not** declared):

| JSON array | Health Connect record | Write permission |
| --- | --- | --- |
| `workouts` | `ExerciseSessionRecord` | `android.permission.health.WRITE_EXERCISE` |
| `heart_rate_samples` | `HeartRateRecord` (samples) | `android.permission.health.WRITE_HEART_RATE` |
| `hrv_rmssd_samples` | `HeartRateVariabilityRmssdRecord` | `android.permission.health.WRITE_HEART_RATE_VARIABILITY` |
| `resting_heart_rate_samples` | `RestingHeartRateRecord` | `android.permission.health.WRITE_RESTING_HEART_RATE` |
| `respiratory_rate_samples` | `RespiratoryRateRecord` | `android.permission.health.WRITE_RESPIRATORY_RATE` |
| `step_samples` | `StepsRecord` | `android.permission.health.WRITE_STEPS` |
| `distance_samples` | `DistanceRecord` | `android.permission.health.WRITE_DISTANCE` |
| `total_calorie_samples` | `TotalCaloriesBurnedRecord` | `android.permission.health.WRITE_TOTAL_CALORIES_BURNED` |
| `sleep_sessions` (+ `sleep_deep/rem/light/awake_samples` as stages) | `SleepSessionRecord` with `Stage`s | `android.permission.health.WRITE_SLEEP` |

### How the mapping works (notes for students)

- **Timestamps** in the dataset are ISO-8601 UTC (e.g. `2026-06-06T15:53:49.000Z`),
  parsed with `Instant.parse(...)`. Because they're all UTC, every record uses
  `ZoneOffset.UTC` where a zone offset is required.
- **Heart rate** has ~274k samples. A single `HeartRateRecord` can hold many
  timestamped samples, so samples are packed (1000 per record) and the record's
  start/end span is derived from its samples.
- **Sleep stages** (`deep`, `rem`, `light`, `awake`) live in separate arrays but each
  references its parent session via the same `uuid`. They are grouped by `uuid` and
  attached to their `SleepSessionRecord` as `SleepSessionRecord.Stage`s.
- **Recording method** maps to a `Metadata` factory: `"automatic"` →
  `Metadata.autoRecorded(device = ...)`, everything else →
  `Metadata.unknownRecordingMethod()`. (In connect-client 1.1.0 the public `Metadata`
  constructor is internal, so factories are mandatory.)

## Project layout

```
app/
  build.gradle.kts
  src/main/
    AndroidManifest.xml
    assets/seed.json                 <- the bundled dataset
    java/com/example/hcseeder/
      MainActivity.kt                <- UI, availability + permission flow
      HealthConnectSeeder.kt         <- parsing + mapping + batched insert
    res/layout/activity_main.xml
    res/values/strings.xml
build.gradle.kts, settings.gradle.kts, gradle/  <- Gradle (Kotlin DSL) + wrapper
```
