# RemindRx for Android (remindrx-android)

Android proof-of-concept companion to the iOS app `remindrx-ios`: enter a
prescription's directions, confirm the schedule, get a dose notification,
and answer it with Take / Snooze / Skip. Fully local — no account, no network.

Status: **M1 (alarm loop, manual entry) implemented; alarms verified by build and JVM tests only, not on
hardware.** See [`PLAN.md`](PLAN.md) for the approved plan and milestones.

## M1 behaviour

- **Entry**: name, optional strength/form/amount, frequency (Once/Twice/Three/Four times daily, Once weekly,
  Every other day), meal relation, editable dose times, optional quantity + fill date. No frequency is ever
  pre-selected; weekly needs a weekday and every-other-day needs a today/tomorrow start.
- **Confirm gate**: a summary screen; nothing is saved or scheduled until Confirm. Edits go through it again
  (the old reminders stay until then).
- **Anchors** (Settings): wake 7:00, breakfast 8:00, lunch 12:30, dinner 18:00, bedtime 22:30. QD = breakfast;
  BID = breakfast + dinner; TID = breakfast + lunch + dinner; QID = wake (breakfast if tied to a meal) + lunch +
  dinner + bedtime. Before/after a meal shifts meal times by -30/+30 min. Confirmed times are stored per
  medication, so changing Settings never moves an already-confirmed schedule.
- **Alarms**: a rolling 7-day window per medication; each fired alarm tops the window up (self-perpetuating).
  App launch, boot, app update, clock/time-zone change and exact-alarm permission change rebuild everything.
  Edit/delete cancel and rebuild. Snooze is 10 minutes. A dose unanswered for 2 hours shows as Missed (derived
  for display, not stored).
- **Data model** (Room, FHIR R4 shaped; `data/Entities.kt`): `medication` (Medication, nullable RxNorm code),
  `medication_request` (MedicationRequest + dosageInstruction.timing), `medication_dispense`
  (MedicationDispense), `dose_event` (MedicationAdministration), plus a non-FHIR `scheduled_alarm` table that
  mirrors what AlarmManager holds. Schema exported to `app/schemas/`.

## M2 behaviour (scan)

- **Add** opens a scan step: take a photo (CameraX), choose an existing photo (system photo picker, no storage
  permission), or enter it yourself. Camera permission is requested when "Take a photo" is tapped; denial leaves
  gallery and manual entry working. Camera photos are deleted from the app cache once read.
- **OCR**: ML Kit Text Recognition, bundled on-device model. The text is shown verbatim under "What the camera
  read" (form and confirm screens).
- **Parser** (`domain/LabelParser.kt`, pure Kotlin, port of the iOS rule-based interpreter limited to what the M1
  engine schedules): name + strength, amount ("1 tablet", "1/2 tablet"), frequency (once/twice/three/four times
  daily incl. QD/BID/TID/QID, once weekly, every other day), meal relation, bedtime/morning/evening wording
  (pre-picks the dose time for a once-daily dose only), quantity, fill date (month-first numeric, ISO, "Sep 15, 2026").
- **Never guess**: anything else (as needed, every N hours, 5 times daily, taper, monthly, twice weekly...) leaves
  frequency unset, shows the iOS notice, and the form stays blocked until the patient picks. OCR-confusable
  amounts/strengths/quantities ("l", "O", "1O", "3O") are left blank, never repaired. Ambiguous dates are read
  month-first (US labels), as on iOS.
- Prefilled fields carry an icon + "From your label. Check it." until the patient edits them. Nothing is saved or
  scheduled until Confirm on the confirm screen.

## Permissions

- `SCHEDULE_EXACT_ALARM` (not `USE_EXACT_ALARM`). If not granted (Android 12+), Today shows a persistent banner
  "Exact alarms are off — reminders may be late. Tap to allow." that opens the system setting, and alarms fall
  back to inexact (`setAndAllowWhileIdle`).
- `POST_NOTIFICATIONS` (API 33+) is requested right after the first Confirm. If denied, Today shows a banner
  that opens the app's notification settings.
- `RECEIVE_BOOT_COMPLETED` to re-arm alarms.
- `CAMERA`, requested in context when scanning (camera hardware is optional).
- **No network permission.** ML Kit's bundled recognizer drags `INTERNET` and `ACCESS_NETWORK_STATE` into the
  merged manifest; the app manifest removes them (`tools:node="remove"`) and `scripts/verify` fails if either
  reappears.

## Toolchain

Verified on the dev VM on 2026-10-25:

| Component | Version | Where |
|---|---|---|
| JDK | Eclipse Temurin 17.0.21+9 | `~/opt/jdk-17` |
| Android cmdline-tools | 23.0 (`sdkmanager` now fronts Android CLI 1.1.16717390) | `~/android-sdk/cmdline-tools/latest` |
| Android SDK Platform | android-36 (rev 2) | `~/android-sdk/platforms/android-36` |
| Build-tools | 36.1.0 (pinned via `buildToolsVersion`) | `~/android-sdk/build-tools/36.1.0` |
| Platform-tools | 37.0.1 | `~/android-sdk/platform-tools` |
| Gradle | 9.8.2 (wrapper, SHA-256 pinned) | `gradle/wrapper/` |
| Android Gradle Plugin | 9.4.1 | `gradle/libs.versions.toml` |
| Kotlin (Compose compiler plugin) | 2.4.21 | `gradle/libs.versions.toml` |
| Compose BOM | 2026.06.01 (Compose 1.11.4, Material 3 1.4.0) | `gradle/libs.versions.toml` |
| androidx.core:core-ktx | 1.18.0 | `gradle/libs.versions.toml` |
| androidx.activity:activity-compose | 1.13.0 | `gradle/libs.versions.toml` |
| JUnit | 4.13.2 | `gradle/libs.versions.toml` |

**compileSdk is fixed at 36 by the plan.** Compose 1.12+ (BOM ≥ 2026.08.00)
and core 1.19+ need compileSdk 37 and fail `checkDebugAarMetadata` on 36, so
do not bump them without a plan change.

### Install (user space, no sudo)

```bash
python3 -I scripts/setup-toolchain.py
```

The script downloads pinned artifacts, checks their SHA-256 / SHA-1 against
values in the script, installs the JDK to `~/opt/jdk-17` and the SDK to
`~/android-sdk`, then installs the SDK packages through `sdkmanager` (which
accepts the Android SDK license). If the repo has no `gradlew` it also
bootstraps Gradle once to generate the wrapper. It skips anything already
installed.

Note: cmdline-tools 23.0's `sdkmanager` is a deprecation shim that downloads
Google's Android CLI on first use; that CLI collects usage metrics unless run
with `--no-metrics`.

## Verify

```bash
./scripts/verify
```

Runs `testDebugUnitTest` and `assembleDebug` through the wrapper, prints the
real unit-test count from the JUnit XML (fails on zero tests), and refreshes
`.claude/verify-ok` only on success. It uses `~/opt/jdk-17` and
`~/android-sdk` unless `JAVA_HOME` / `ANDROID_HOME` are already set.

CI (`.github/workflows/android.yml`) runs the same script on every push and
uploads the test report and debug APK.

## Run on a device

```bash
./gradlew installDebug   # needs a device/emulator visible to adb
```

Exact alarms, notifications and the camera need a real device; CI does not
cover them.
