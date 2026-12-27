# Phase 2B journal seed fix (custom seed frame memory)

Date: 2026-12-27. Version: `0.3.1-phase2b-journal-seed` (`versionCode = 14`). TEST worlds only; no living world was loaded or migrated, and seed 3 was untouched.

## 1. Bug and cause

When a custom `seedFrameOverride` was set, `ResidentPrompts.buildSeedFrame` returned the override text early. That bypassed `selectJournalLayer`, so the next seed frame after compression had no journal layer and no `Earlier you wrote:` entries. Prompt editing could therefore silently remove her memory. The compression frame already built the journal layer correctly.

## 2. Fix

- The seed frame now always computes and includes the journal layer, even with a custom seed frame override.
- `{journal}` is supported as a placeholder in the override. It is replaced in place by the full journal layer (voice-adjusted header plus entries).
- If the override has no `{journal}` placeholder, the journal layer is appended after the override with a blank line. It is always present, even when there are no entries yet (`(none)`).
- Selection is unchanged and identical with or without an override: newest `journalAlwaysEntries` (default 2) entries are always kept whole; older entries enter by current-place relevance, then recency; each entry is rendered as `Earlier you wrote:\n- <text>` with entry text untransformed.
- Journal text is never transformed by voice; the header follows the voice (`You wrote down...` / `I wrote down...`).
- `PromptConfig` docs and the World creation helper text now state that `{journal}` is optional and that omitting it appends the journal.
- `PromptBudget.VERSION` is `phase2b-journal-seed-2026-12-27.1`.

## 3. Tests and arithmetic

Final core JVM suite (`./gradlew :core:test --offline`): **total 210, passed 210, failed 0, errors 0, skipped 0** (previous 207 + 3 new regression tests).

New `JournalSeedRegressionTest`:

1. **End-to-end compression-to-seed matrix.** 3 override modes (none, custom override without placeholder, custom override with `{journal}`) x 2 action formats (native, fuzzy) x 3 voices (second person, name-addressed, first person) = **18 runs**.
   - Each run runs **24 awake action turns** (`do_nothing`, native call or fuzzy `I do nothing.`) until `WorldRules.turnKindDue` is `JOURNAL`: 18 x 24 = **432 action turns**.
   - Then **1 journal/compression turn** per run writes a unique entry: **18 journal turns**.
   - Then **1 next action turn** starts the post-compression conversation and captures the seed frame: **18 post-compression seed frames checked**.
   - Total TurnLoop rounds exercised: 18 x (24 + 1 + 1) = **468 rounds**.
   - Every run asserts: the compression outcome has the entry text, compression resets `conversationSeeded`, the next frame is a seed frame, the entry text appears under `Earlier you wrote:` with no `(none)`, custom override text is kept, `{journal}` is gone when used, and append mode puts the journal at the end.
2. **Override selection test.** 6 fixture entries: 2 newest always kept, 1 same-place older kept, 1 far large older dropped by the 760-token journal budget, 1 other-resident and 1 other-world entry excluded; 3 kept entries appear chronologically with 3 `Earlier you wrote:` markers.
3. **Placeholder test.** 2 fixtures: `{journal}` inserted in place (one journal block, placeholder gone, text before and after kept); absent placeholder appended after the override.

Updated existing `PromptConfigTest.seedFrameOverrideReplacesTheSeedBodyAndUsesNamePlaceholder`: with no entries the custom override now ends with the journal layer `You wrote down (other residents cannot read this)\n(none)` instead of silently dropping it.

No other existing test failed. The app was compiled with `:app:assembleDebug --offline`; UI was not viewed or clicked, and no APK was installed on any phone.

## 4. Sample seed frame showing entries

Full sample: `dist/phase2b-journal-seed-fix-sample.txt` (4,630 bytes) with native-format frames for all voices, no override and custom override. Example from the end-to-end matrix, first person, custom override without placeholder:

```
=== FIRST_PERSON | NATIVE_TOOL_CALLS | override=append ===
A custom seed frame for Calla.

I wrote down (other residents cannot read this)
Earlier you wrote:
- Today I gathered berries and rested. Memory NATIVE_TOOL_CALLS_FIRST_PERSON_append.
```

Default seed frame excerpt (second person, native, no override), showing the entry after compression:

```
You wrote down (other residents cannot read this)
Earlier you wrote:
- Today I gathered berries and rested. Memory NATIVE_TOOL_CALLS_SECOND_PERSON_none.
```

## 5. APK

- Path: `gemma-village-phase2b-journal-seed-debug.apk` (also `dist/gemma-village-phase2b-journal-seed-debug.apk`).
- Size: 77,391,745 bytes.
- Package: `com.gemmavillage.app`; version `0.3.1-phase2b-journal-seed` (`versionCode = 14`); debug build, minSdk 26, targetSdk 36.
- SHA-256: `e788d16efe2dbbfdb851fdb0c3b309d863f9813efb20a3d1399d37e9f5b7b85d`.
- Nothing was installed on any phone by the assistant. Seed 3 was untouched.
