# Gemma Village Phase 2A UI fix round

Build: `0.2.6-phase2a-ui-fix` (`versionCode = 9`), based on `0.2.5-phase2a-config` (`4c5ec007f92dfe2769f384890887e3e2457ab8c4`).
Addendum r2 build: `0.2.7-phase2a-ui-fix` (`versionCode = 10`); see the Addendum section at the end.
Verified on TEST worlds only (core JVM scripted runs). Nothing was installed on any phone. Seed 3 was not touched.

## Fixes in this round

1. **Update voice picker** — The three voice buttons now wrap onto a second line when the screen is narrow, so `First-person sensation` is always visible. The option list still comes from `ResidentUpdateVoice.entries` (all three entries). Core verification: the scripted first-person TEST run checks the first-person updates, trigger `I am awake.`, compression question `What happened, and what do I want to remember?`, and the exact journal honesty line.
2. **Compact fields** — `World parameters` and `Body parameters` use compact label-over-field items in wrapping rows. Each item shows its control with its value right under it: each food item shows its safe-to-eat toggle with the hunger and health delta fields directly underneath; each weather weight sits directly under its label; numeric fields, toggles, choice buttons, sliders, and sensation text follow the same compact pattern. No full-width text boxes.
3. **Prompt fields** — The five `Prompt builder` text fields show a one- or two-line preview of the current text (or the built-in default) with an `Edit` button. `Edit` opens a dialog with a text editor, `Save`, and `Cancel`. A blank saved value returns to the built-in default.
4. **Menu rename** — `Advanced model` is renamed to `Prompt builder`.
5. **Journal framing** — In seed and compression frames, each journal entry is now marked as past:
   `OWN JOURNAL (other residents cannot read this)` / `Earlier you wrote:` / `- <entry>`.
   The journal layer has no goal, task, or instruction wording (test checks a banned-word list). Observer log output is unchanged and does not include the prompt-only marker.

UI checks: the app compiles (`:app:compileDebugKotlin`, `:app:assembleDebug`). The new compact layouts and Edit dialog were not viewed on a device here; Ryan verifies them visually.

## Test arithmetic

Final run: `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug --offline`

- Core tests: **total 182, passed 182, failed 0, errors 0, skipped 0**
- Before this round: 179 tests (commit `4c5ec00`). Added 3 tests in `Phase2AUiFixTest`: voice label list, scripted first-person + `Earlier you wrote:` run with observer-log check, and per-entry marker check in seed/compression frames. 179 + 3 = 182.
- App unit tests: no test sources (`NO-SOURCE`).
- One existing assertion was updated, not deleted: `ResidentPromptsTest.compressionFrameHasRulesJournalEventsStateExactQuestionInSystemVoice` expects the new `Earlier you wrote:` layout. `ResidentVoiceTest` now lists the fixed `Earlier you wrote:` label as an allowed line in the first-person leftover audit (the assertion is unchanged).

### Failure classification

Final run: no failures. Development failures fixed before the final run:

- **Production code (app compile): 1 issue, 2 errors.** `CompactItem` took a `Dp` width while callers passed a `Modifier` (`WorldConfigUi.kt`). Fixed by making `CompactItem` accept a `Modifier`; the app then compiled.
- **Test expectation: 1 failure.** `Phase2AUiFixTest` expected 1 information reply, but the script has two `look_around` turns (the extra one after the journal turn). Corrected the expected count to 2.
- **Test audit list: 1 failure.** `ResidentVoiceTest`'s first-person leftover audit flagged the fixed past label `Earlier you wrote:` as a second-person leftover. The label is intentional and fixed in all voices (requested wording); added it to the allowed fixed labels next to the honesty line. No assertion was weakened or removed.
- **Flaky/environmental/product failures: 0.**

## Scripted TEST-world run (first-person voice + journal framing)

Sample: `dist/phase2a-ui-fix-first-person-sample.txt`

- World: `test_village`, kind TEST, seed 11, native tool calls, update voice FIRST_PERSON, resident name Nova.
- Script: `look_around -> take -> do_nothing -> walk_to -> eat -> rest -> nap -> write_journal -> look_around -> do_nothing -> rest` (11 replies).
- Result: 11 attempted, 11 completed, 0 failed, 11 valid actions, 1 refusal, 2 information replies, 1 journal entry; final slot 11, energy 100, hunger 40.
- First seed trigger `I am awake.`; every session frame trigger is `I am awake.`
- First updates: `WHERE I AM` / `I am in a dry shelter in a meadow.` … `I see a berry bush at my feet…`, `I take 2 berries from the berry bush.`, `I stay still. Nothing happens.` + `- My stomach feels empty.` No second-person leftovers in updates.
- Compression frame in the run asks `What happened, and what do I want to remember?` and keeps the honesty line exact.
- Post-journal seed frame and compression frame contain:
  `OWN JOURNAL (other residents cannot read this)` / `Earlier you wrote:` / `- Today I looked around and picked two berries. The air felt cold.`
- Banned goal/task wording check on the journal layer: none found.
- Observer log check: journal text is verbatim, and `Earlier you wrote:` is not added to the observer log.

## APK

- Path: `gemma-village-phase2a-ui-fix-debug.apk` (copy in `dist/gemma-village-phase2a-ui-fix-debug.apk`). `gemma-village-phase1-debug.apk` carries the same build.
- Size: 77,260,673 bytes
- Version: `versionCode = 9`, `versionName = 0.2.6-phase2a-ui-fix` (checked with `aapt2 dump badging`)
- SHA-256: `e415eebf8999070a28fce0254a7736193fef74b9fb4a282121e3efcb8ace4a27`
- DEX string check: `Prompt builder`, `Earlier you wrote:`, `First-person sensation`, and `Leave blank to use the default` are present in the APK.

## Confirmations

- No APK was installed by me. Turnk reviews before install.
- Seed 3 / living world was not touched. No `*.db` files exist in this workspace; tests use TEST worlds only.
- APKs are not committed to Git.
- GitHub push: this report and the code changes are in the main-branch commit for this round; the commit hash is reported in the round summary.

## Addendum r2: prompt previews show the real text

- `Prompt builder` previews now show the actual current text, or the actual built-in default text when no custom text is set, in full with small text. There is no placeholder text.
- The seed frame preview is the full generated seed frame for the current seed, action format, voice, resident name, world/body settings, and current prompt settings.
- The trigger preview uses the recorded name for the current name mode and seed (for example `Nova, you are awake.`).
- `Edit` opens the editor pre-filled with that exact current or default text. Small changes can be made to the real default.
- Saving the unchanged default text stores blank, so the field keeps following the built-in default (for example, the default trigger still follows seed or name changes). Saving blank also returns to the default.
- The same full-preview and pre-filled editor behavior applies to the editable sensation text fields in `Body parameters`.

### Addendum tests

- Core tests: **total 182, passed 182, failed 0, errors 0, skipped 0** (same suite; no core logic changed).
- App: `:app:compileDebugKotlin` and `:app:assembleDebug` pass. No app unit test sources exist. UI compiled but not viewed on a device; Ryan verifies visually.
- Failures: 0 in the final run. No test was changed or removed.

### Addendum APK

- Path: `gemma-village-phase2a-ui-fix-r2-debug.apk` (copy in `dist/gemma-village-phase2a-ui-fix-r2-debug.apk`). `gemma-village-phase1-debug.apk` carries the same build.
- Size: 77,260,673 bytes
- Version: `versionCode = 10`, `versionName = 0.2.7-phase2a-ui-fix` (checked with `aapt2 dump badging`)
- SHA-256: `0cd1a59dcf69dc665e0eb0ca1e83104bdd50711e2a6c50d95fc35f9035f2daf8`
- DEX check: the new editor helper text is present in the APK.
