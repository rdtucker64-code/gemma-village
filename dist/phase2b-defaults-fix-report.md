# Phase 2B prompt-default migration and food defaults

Date: 2026-12-27. Version: `0.3.2-phase2b-defaults` (`versionCode = 15`). TEST worlds only; no living world was loaded or migrated, and seed 3 was untouched.

## 1. Bug and cause

Pre-2B saved prompt defaults stored `offeredActionVerbs` without the Phase 2B verbs. `PromptConfig.fromJsonOrFactory` normalized the saved list against the current catalog but never added the new verbs. A new world created from those saved defaults therefore kept the old list, so `examine`, `combine`, `place`, `put_in_ground`, and `write_journal` were never offered in action turns. The same gap existed for old prompt blocks decoded from stored world configs and old snapshots.

## 2. Fix

- `PromptConfig` now stores `verbSetVersion` (current value `2`). Pre-2B saved JSON has no marker.
- `PromptConfig.fromJsonOrFactory`, `WorldConfig.fromJson`, and `WorldSnapshot.decode` detect a missing or older marker and migrate the prompt config. Migration adds the Phase 2B action verbs (`examine`, `combine`, `place`, `put_in_ground`, `write_journal`) and missing journal verbs unless the verb is in `hiddenVerbs`.
- `PromptConfig.normalized()` performs the same migration when `verbSetVersion < 2`; current saved prompt sets carry `verbSetVersion = 2`, so custom offered lists are kept without re-migration.
- Default food values: `ItemCatalog.DEFAULT_EDIBLE` now marks `seeds` and `fiber_strands` edible; `DEFAULT_HUNGER` sets seeds to 3 and fiber strands to 4; `DEFAULT_HEALTH` sets both to 0. `FoodConfig` and `WorldGenConfig` take these as new creation defaults.
- Eating text is unchanged: `You ate the <label>.` plus the existing plain sensation line (`The hollow feeling eases a little.` and so on). No use-label words are added.
- `PromptBudget.VERSION` is `phase2b-defaults-2026-12-27.1`.

## 3. Tests

Final core JVM suite (`./gradlew :core:test --offline`): **total 212, passed 212, failed 0, errors 0, skipped 0** (previous 210 + 2 new tests).

- `PromptConfigTest.legacySavedDefaultsAddPhase2BVerbsUnlessHidden`:
  - Old pre-2B saved defaults (no `verbSetVersion`, old offered list) load and produce a new world whose action offer equals `V1Tools.PHASE_5_ACTION_VERBS` (all 14 Phase 2B action verbs) and whose journal offer is `write_journal`.
  - Legacy defaults with `hiddenVerbs = ["examine", "place", "sleep"]` keep those verbs hidden while the other new verbs are added.
  - Current custom offered lists (with `verbSetVersion = 2`) are respected as-is.
  - A legacy prompt block in `WorldConfig.fromJson` and a legacy snapshot without the marker both migrate on load.
- `WorldGenConfigTest.seedsAndFiberStrandsAreSmallPlainFoodsByDefault`:
  - Defaults: seeds and fiber strands edible, hunger relief 3 and 4, health 0.
  - Eating each reduces hunger by its relief, leaves health unchanged, consumes one item, and returns plain sensation text with no `food`, `edible`, `hunger`, `use`, `useful`, `nutrition`, `plant`, or `should` wording.
- `WorldGenConfigTest.defaultWorldGenConfigMatchesCurrentBehaviorAndSummaryListsEveryParameter` now also checks the seeds and fiber strand defaults in the run-log summary.

The app was compiled with `:app:assembleDebug --offline`; UI was not viewed or clicked, and no APK was installed on any phone.

## 4. APK

- Path: `gemma-village-phase2b-defaults-debug.apk` (also `dist/gemma-village-phase2b-defaults-debug.apk`).
- Size: 77,391,745 bytes.
- Package: `com.gemmavillage.app`; version `0.3.2-phase2b-defaults` (`versionCode = 15`); debug build, minSdk 26, targetSdk 36.
- SHA-256: `0fef1da6d1fba41c3b76b543f0ce5d9f0aefabe40592c21f44b7f24a2600cf06`.
- Nothing was installed on any phone by the assistant. Seed 3 was untouched.
