# Gemma Village Phase 2A follow-up fix round

Build: `0.2.8-phase2a-fix` (`versionCode = 11`), based on `0.2.7-phase2a-ui-fix` (`3030ed73e67bdb93e9ccc25a29b1f666f34f577a`).
Verified on TEST worlds only (core JVM scripted runs). Nothing was installed on any phone. Seed 3 was not touched.

## 1. Body parameter editing crash

**Cause in plain English.** The numeric threshold fields took each keystroke and built a new body configuration immediately. If a keystroke gave a value that broke the required order (for example backspacing `70` to `7`, which is below the heavy threshold of `28`), the body configuration rejected the value with an error while the screen was still building the edit. The screen's error guard was outside that call, so the error stopped the app instead of being caught.

**Fix.** `BodyRuleConfig` now has safe clamped setters (`withEnergyTiredThreshold`, `withEnergyHeavyThreshold`, `withEnergyVeryHeavyThreshold`, and matching hunger, health, stat-name and sensation setters such as `withRestRefusalAboveEnergy`). Each value is clamped into the valid order so a partial keystroke can never build an invalid configuration. The creation screen builds edited copies inside `runCatching`, and `CompactNumberField` only resyncs its text while unfocused (it resyncs on blur), so typing and backspacing do not fight the field.

**Regression test.** `Phase2ARoundTest.bodyParameterEditingRoundTripNeverCrashesAndKeepsOrder` reproduces the raw-copy throw, simulates backspacing and retyping every threshold (including `50 -> 7`), checks clamping and ordering, checks hunger/health threshold edits, and round-trips the edited body through the world snapshot (encode/decode). The settings still save and reopen with the edited values.

## 2. Update voice picker

All three voices (`Second person`, `Name-addressed`, `First-person sensation`) are in the picker and selectable; the row wraps on narrow screens. Verified by `Phase2AUiFixTest.allThreeUpdateVoicesAreAvailableWithDistinctLabels` and the first-person scripted TEST run below (updates, trigger, compression question, look/refusal/wake text).

## 3. Compact layout

- Food line items are a vertical list: each item's safe-to-eat toggle sits on the item's row; when edible, the hunger and health delta fields appear as a compact row directly below that item, before the next item; when inedible, the item collapses to one row.
- The same toggle-beside-label pattern is used for body condition groups (energy/hunger/health toggles and depletion).
- Thing-name fields and other small fields are compact (132 dp text fields, label-over-field rows).
- Sliders use a custom `CompactSlider` that draws a visible track and thumb and shows the numeric value; touch and drag update the value.
- App compiled (`:app:compileDebugKotlin`, `:app:assembleDebug`). The new compact screen was not viewed on a device here; Ryan verifies it visually.

## 4. Prompt builder

The menu is named `Prompt builder`. Prompt fields show a small preview of the actual current/default text in full with an `Edit` button; `Edit` opens the editor pre-filled with that exact text. (Kept from the r2 fix and present in this build.)

## 5. Journal framing

Seed and compression frames put the fixed marker `Earlier you wrote:` before every journal entry. The header is title case and follows the update voice (`You wrote down (other residents cannot read this)` or `I wrote down (other residents cannot read this)`). The journal layer never uses goal/task/instruction wording (banned-word test). Observer log output is unchanged and does not get the marker. Journal entry text is never transformed.

## 6. Wording cleanup

- Resident-facing `strength` is now `energy` (sensation text, rules, body summary).
- ALL-CAPS headers were audited and converted to title case: `How things work`, `How you act`, `Right now`, `Alerts`, `Since you last remembered`, `Result`, `Sensation`, `You wrote down (other residents cannot read this)`, `Where you are`, `What you see`, `Body`, `In your pack`. First-person variants: `How I act`, `Where I am`, `What I see`, `I wrote down (other residents cannot read this)`, `Since I last remembered`.
- Tests assert the old all-caps headers are absent and no resident-facing sample contains an all-caps line.

## 7. Body thresholds (defaults, all editable)

| Band / rule | Energy value | Default |
|---|---|---|
| Rested (no line) | 51–100 | above tired threshold |
| Tired starts | <= 50 | `energyTiredThreshold = 50` (was 70) |
| Heavy | <= 28 | `energyHeavyThreshold = 28` |
| Very heavy | <= 10 | `energyVeryHeavyThreshold = 10` |
| Spent | 0 | below very-heavy threshold |
| Rest/sleep refused | > 50 | `restRefusalAboveEnergy = 50` |
| Spent rest becomes long rest | < 20 | `spentEnergyThreshold = 20` |
| Collapse sleep wakes at | 30 | `collapseWakeEnergy = 30` |

`configVersion = 4`. Hunger and health sensation defaults are unchanged. The body parameters screen exposes the new `Rest/sleep refused above Energy` field and relabels the spent field `Spent threshold (rest becomes long rest)`.

## 8. Nap verb removed

- Removed from the stable tool catalog and offered action set (`V1Tools`); `nap` is now in `V1Tools.EXCLUDED`.
- Removed from fuzzy synonyms (nap phrases are not remapped to sleep), the parser verb list, prompt rule lines, the fuzzy verb list, the action-verb catalog / fuzzy words, and body parameters.
- `rest` and `sleep` remain offered. A rest when energy is below the spent threshold becomes a long rest (resolved in one reply by `TurnLoop`); a legacy `SleepKind.NAP` value in an old snapshot is read as long rest. Old unknown body/snapshot fields are ignored.

## 9. Rest/sleep refusal above the threshold

- While energy is above `restRefusalAboveEnergy` (default 50), `rest` and `sleep` are refused with the plain sensation `Your body will not settle.` (`My body will not settle.` in first person; name-addressed prefixes the name).
- The refusal is a physics refusal: not invalid, no effort cost, and it counts for time (first refusal in a row is free, the next consecutive refusal advances 15 minutes).
- The threshold is a body parameter, editable on the creation screen; at energy equal to the threshold rest/sleep are allowed.

## Test arithmetic

Core suite final run (`:core:test`, JVM, offline): **total 187, passed 187, failed 0, errors 0, skipped 0**.
App: `:app:compileDebugKotlin` and `:app:assembleDebug` pass. No app unit test sources exist. UI is compiled but was not viewed on a device; Ryan verifies visually.

### Failure classification

Final run: no failures. Development failures fixed before the final run:

- **Test expectation updates for requested changes (expected, fixed).** Header strings changed to title case (`Result`, `Alerts`, `Where you are`/`Where I am`, `What you see`/`What I see`, `How things work`, `Right now`, `You wrote down`); `strength` became `energy`; the journal header follows voice; first-person fuzzy action header becomes `How I act`; `Since you last remembered` is voiced. Updated in `WorldRulesTest`, `TurnLoopTest`, `ResidentVoiceTest`, `ResidentVoiceTurnLoopTest`, `FuzzyActionParserTest`, `FuzzyComparisonTest`, `UpdateVoiceComparisonTest`, `Phase1ExitSimulationTest`, `Phase2ALogAndRoundTripTest`, `Phase2AUiFixTest`.
- **Nap tests classified obsolete-removed (requested verb removal), rewritten in place with covering tests; no test methods were deleted.** Old nap behavior assertions were replaced by: `WorldRulesTest.restAndSleepAreRefusedAboveTheEnergyThresholdAsPhysicsRefusals`, `WorldRulesTest.spentRestBecomesLongSleepBelowThresholdWithSensationOnlyWake`, `WorldRulesTest.spentRestBeforeSleepStillPausesForCompressionLikeSleep`, `TurnLoopTest.napIsGoneFromOfferedSetWhileRestAndSleepStayOffered`, `TurnLoopTest.spentRestResolvesAsLongRestInOneGenerationAndInterruptsLikeSleep`, `FuzzyActionParserTest.synonymTableCoversEveryVerbWithCommonAlternatives` (now asserts no nap mapping), and new `Phase2ARoundTest.napIsGoneFromToolsSynonymsPromptsAndParameters`. Scripted legacy tests in `Phase2AUiFixTest` and `UpdateVoiceComparisonTest` replace their nap step with `sleep`; legacy loop-mechanics tests set the rest refusal threshold to 100 so rest remains a generic action in those scripts (the default threshold gate is covered by `Phase2ARoundTest`, `WorldRulesTest`, and the scripted run below).
- **New regression/acceptance tests added (5, all passing):** `Phase2ARoundTest` covers body edit round-trip, rest/sleep refusal and editable threshold and spent rest, nap removal everywhere, no all-caps/no `strength` audit, and the scripted first-person TEST run.
- **Flaky/environmental/product failures: 0.**

## Scripted TEST-world run (first-person voice, Earlier you wrote, rest refusal above 50)

Sample: `dist/phase2a-round-sample.txt` (written by `Phase2ARoundTest.scriptedFirstPersonTestWorldShowsEarlierYouWroteAndRestRefusalAbove50`).

- World: `test_village`, kind TEST, seed 11, resident name Nova, update voice FIRST_PERSON, native tool calls, default body (rest/sleep refused above energy 50).
- Script (6 replies): `rest` (energy 100, refused, 0 min) -> `rest` (energy 100, refused, second consecutive refusal advances 15 min) -> `do_nothing` -> `write_journal` (compression) -> `look_around` (post-journal seed) -> `rest` (energy 40, applied, rest gain recorded).
- Result: attempted 6, completed 6, failed 0, 1 journal entry. First refusal time 0 min, second refusal time 15 min, slot advanced by 1.
- Canonical refusal: `Your body will not settle.` First-person update: `Result` / `My body will not settle.` No second-person leftovers in updates.
- First seed trigger `I am awake.`; seed starts `My name is Nova.` Compression trigger `I am awake.`; compression question `What happened, and what do I want to remember?`; honesty line exact.
- Post-journal seed frame (first person) contains:
  `I wrote down (other residents cannot read this)` / `Earlier you wrote:` / `- I rested in the shelter and felt the cold ease.`

## APK

- Path: `gemma-village-phase2a-fix-debug.apk` (copy in `dist/gemma-village-phase2a-fix-debug.apk`). `gemma-village-phase1-debug.apk` carries the same build.
- Size: 77,277,053 bytes
- Version: `versionCode = 11`, `versionName = 0.2.8-phase2a-fix` (checked with `aapt2 dump badging`)
- SHA-256: `394856f61b784dc6a640ebfddb3d09c49b2d7aaaa311bc6c5375ce660e973aa2`
- DEX string check: `Prompt builder`, `Earlier you wrote:`, `First-person sensation`, `Your body will not settle.`, `How things work`, `Right now`, and `You wrote down` are present in the APK.

## Confirmations

- No APK was installed by me on any phone. Turnk reviews before install.
- Seed 3 / living world was not touched. No `*.db` files exist in this workspace; all runs and tests use TEST worlds only.
- APKs are not committed to Git.
- GitHub push: this report and the code changes are in the main-branch commit for this round; the commit hash is reported in the round summary.
