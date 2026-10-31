# RemindRx for Android (remindrx-android)

Android proof of concept for the medication loop (enter/scan → confirm → schedule → notify → Take/Snooze/Skip).
Plan of record: `PLAN.md`. Portfolio artifact; no monetization.

## Stack
- Language / runtime: Kotlin 2.4.21, Jetpack Compose (Material 3), JDK 17
- Build: Gradle 9.8.2 wrapper, AGP 9.4.1, version catalog `gradle/libs.versions.toml`
- Android: `applicationId` `com.minhtos.remindrx`, minSdk 26, targetSdk 36, compileSdk 36
- Toolchain (user space): `python3 -I scripts/setup-toolchain.py` → `~/opt/jdk-17`, `~/android-sdk`
- Verify: `./scripts/verify` (Stage L: JVM unit tests + assembleDebug)

## Conventions
- Single `:app` module until there is a real reason to split.
- UI uses `ui/theme/Tokens` only — no hex or dp literals in screens. Touch targets ≥ 48dp
  (`Tokens.MinTouchTarget`). Dose state never by color alone (icon + text too).
- Model mirrors FHIR R4 (MedicationRequest / MedicationDispense / MedicationAdministration); keep field
  names close to FHIR so the later FHIR-JSON CI test is a mapping, not a redesign.

## Project-specific rules
- Never modify `~/projects/remindrx-ios`. Read it as the blueprint only.
- Safety spec (non-negotiable):
  - The patient confirms EVERY parsed or entered schedule before it activates, including edits and rescans.
  - An unreadable frequency stays unset; the user defines it manually. Never default or guess a frequency.
  - Prescriber is not a modeled field.
- compileSdk is 36 by plan: Compose BOM must stay ≤ 2026.06.01, core-ktx ≤ 1.18.x, navigation-compose ≤ 2.9.8 and
  lifecycle ≤ 2.10.0 (newer need compileSdk 37). Room 2.8.5 + KSP 2.3.12 are fine.
- No network permission, no account, no analytics in V1.
- Two-stage gate: Stage L (`./scripts/verify`) before commit; Stage C (green CI push run on the exact head SHA,
  `android.yml`) before a PR is presented. `verify --ci` and `.project.json` `conventions.ci` opt-in are board task B-001.
- Camera, exact alarms and notifications need a real device; green CI does not cover them.
- `.work/` is gitignored (template convention): the board is local to this VM.

## Drug list and matcher (durable decisions)
- `drugs.json` entries may carry `k` (all strength components, 2..4 ingredients, every component parsed); `s`/`u` repeat the
  first. A strength is an unordered component set. Matcher: frame components equal to the entry's = full vote, proper
  subset = vote x0.85, a component the entry lacks = pruned. Name tokens are weighted 0.3..1.0 by document frequency over
  the asset's distinct names. Quantity `#<int>` (1..1000) qualifies only near the name line or on a Disp line; hyphenated
  pairs (`#10-3296`), chained `#` and Rx-governed `#` are rejected; a `#`-sourced count off the lattice (<=30, 100, multiples
  of 30 to 360) is kept but NEEDS_CLOSER_LOOK; explicit QTY/Disp values are never lattice-flagged.
- `scripts/supplement_overlay.json` is hand-curated (Prenatal Vitamins, Multivitamin; NOT NDC data) and merged by the
  generator; provenance must keep the NDC-derived / overlay split. A `k: []` entry is strength-unconstrained for the
  matcher. Additions are Minh's call, one justification each. The generator uses `.work/ndc-cache/ndctext.zip` when present.
- 2026-10-31 # zone (Minh): the `#<int>` zone also includes the line directly above and below any Disp line (Kelsey prints
  "#100" just above "Disp:..."); anchors run first, Rx-governed/furniture/address rejection and cross-zone ambiguity are unchanged.
- 2026-10-31 parser guards (Minh): quantity comes ONLY from an anchor (QTY / Quantity / Disp + a standalone integer, or the
  `#<int>` zone convention); an anchored digit run followed by `/` or `-` is the first fragment of a date ("Disp:04/21/26",
  "Disp:09/030") and is skipped; no anchor = null, never a bare number. A fill date is never after today (`parse(text, today)`
  seam): future candidates are skipped in both the labelled and unlabelled passes (the Discard After date can sit on a
  different OCR line than its words).

## Traps
- Format: trap -> cost -> correct move. Add an entry whenever an incident
  teaches something a future session would otherwise relearn the hard way.
  Never delete entries; correct them.
- Taking the newest AndroidX with compileSdk 36 -> cost: first scaffold verify failed in
  checkDebugAarMetadata (13 AARs need compileSdk 37) -> correct move: check `minCompileSdk` in the AAR's
  `META-INF/com/android/build/gradle/aar-metadata.properties` before bumping a dependency.
- `python3 *.py` is the allowed command shape; arguments after `.py` need approval in headless runs ->
  correct move: `scripts/setup-toolchain.py` takes no arguments (it installs whatever is missing).
- Brief assumed prenatal vitamins / multivitamins were missing from `drugs.json` only because of the single-strength
  filter -> cost: extending the generator to multi-component strengths added combinations (lisinopril/HCTZ) but ZERO
  vitamins; they sit under marketing category "unapproved drug other" (excluded on purpose), and the NDC Directory has no
  28 mg / 0.8 mg prenatal at all -> correct move: before promising an asset entry, grep the raw `product.txt`
  (`.work/explore_ndc.py`); a vitamin/supplement entry needs a decision on a curated overlay or the category filter.
- Added ML Kit text-recognition (bundled) for M2 -> cost: the merged manifest silently gained INTERNET and
  ACCESS_NETWORK_STATE from the library, breaking the "no network" claim without any source change -> correct move:
  check the merged manifest after adding any dependency; the app manifest strips both and `scripts/verify` greps
  the merged manifest. Pins that verified at compileSdk 36: CameraX 1.5.1, ML Kit text-recognition 16.0.1.
- Added navigation-compose 2.10.2 / lifecycle 2.11.0 (latest) at M1 -> cost: checkDebugAarMetadata failed again, same as
  the scaffold trap -> correct move: run `scripts/verify` right after any dependency add; fall back one minor
  (nav 2.9.8, lifecycle 2.10.0 verified).
