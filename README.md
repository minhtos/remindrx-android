# RemindRx for Android (remindrx-android)

Android proof-of-concept companion to the iOS app `remindrx-ios`: enter a
prescription's directions, confirm the schedule, get a dose notification,
and answer it with Take / Snooze / Skip. Fully local — no account, no network.

Status: **scaffold only.** The app is a placeholder Compose screen. See
[`PLAN.md`](PLAN.md) for the approved plan and milestones.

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
