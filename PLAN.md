# PLAN — remindrx-android (plan of record)

Approved by Minh before scaffolding (relayed 2026-10-25). Changes to this plan
need Minh's explicit approval; record them in the "Change log" at the bottom.

## Purpose
- **Proof of concept only.** Validate the medication loop on Android:
  enter/scan a label → parse directions → patient confirms → schedule →
  dose notification fires → Take / Snooze / Skip.
- No monetization planned (crowded category). It is a portfolio artifact.
- The iOS project `remindrx-ios` (23 PRs, 203 tests) is the full-feature
  blueprint. It stays untouched; this repo never modifies it.

## Stack
- Native Kotlin + Jetpack Compose (Material 3), Room, AlarmManager exact
  alarms, ML Kit on-device OCR (M2).
- `applicationId` `com.minhtos.remindrx`; minSdk 26, targetSdk 36
  (Android 16), compileSdk 36.

## V1 scope (basic functions)
- Manual entry; scanning arrives in M2.
- Sig parse with the **NEVER-GUESS rule**: if the frequency is unreadable, the
  app says it cannot determine it and the user defines it manually. A
  frequency is never defaulted.
- **Patient CONFIRMS every parsed or entered schedule before it activates.**
  Safety gate, non-negotiable.
- Core scheduling: QD / BID / TID / QID anchored to wake / meals / bedtime;
  weekly patterns; every-other-day.
- Notifications with Take / Snooze / Skip actions.
- Today list; medication list with edit / delete.

## FHIR Level 1 (adopted)
The data model mirrors FHIR R4 resources:
- **MedicationRequest** — `dosageInstruction.timing` is what the parser
  (or manual entry) produces.
- **MedicationDispense** — `quantityDispensed` + fill date (`whenHandedOver`),
  captured on the confirm form.
- **MedicationAdministration** — one per Take / Snooze / Skip.
- RxNorm coding field on the medication.
- A CI test (later) serializes the model to FHIR JSON and validates it.
- No FHIR UI or export in V1 (Bundle export is an M3 stretch / V2).
  SMART on FHIR is out of scope.

## Deferred to V2
- Refill mechanism (days-supply, −7 / −5 day alerts, renewal ladder, RefillSync).
- Special-timing rules.
- PRN guard.
- Horizon notice.
- FHIR Bundle export / import.
- **Prescriber is NOT a data field** (decided on the iOS project); generic copy only.

## Milestones
- **M1 — alarm loop, manual entry only.** No scanning, no parser. Directions
  are entered through structured pickers; the confirm gate still applies.
- **M2 — scan.** Camera + ML Kit OCR + sig parser (never-guess) + confirm.
- **M3 — field test.** 7-day self-test on the Play internal testing track,
  POC verdict, portfolio assets.

## Design
- Calm and high-legibility, like the iOS app. Primary `#0066cc`. Material 3.
- Touch targets at least 48dp. Dose state is never conveyed by color alone.
- No account. No network features in V1 — fully local.

## Process
- Narrow feature branches (`feat/…`, `fix/…`, `chore/…`), draft PRs; Minh merges.
- Two-stage gate:
  - **Stage L** — `./scripts/verify` clean locally before every commit.
  - **Stage C** — a green CI **push** run on the exact head SHA before a PR
    is presented (GitHub Actions, ubuntu runners).
- CI workflow (`.github/workflows/android.yml`): on push, JVM unit tests +
  `assembleDebug`.

## Change log
- 2026-10-25 — scaffold. No plan changes. Implementation note (not a plan
  change): because compileSdk is fixed at 36, AndroidX is pinned below the
  releases that require compileSdk 37 (Compose BOM 2026.06.01, core-ktx
  1.18.0). See README "Toolchain".
