# Gemma Village Phase 2B report (material, carry, and fire rules)

Date: 2026-12-27. Version: `0.3.0-phase2b` (`versionCode = 13`). TEST worlds only; no living world was loaded or migrated.

## 1. Approved decisions applied

1. **Fire effort cut, tools survive.** Defaults: `l3_sparks` 2 rounds, `l3_smoking_fiber` 2, `l3_friction_smoking_fiber` 3, `l3_burning_stick` 2, `l3_cooked_berries` 2. Striking inputs (sharp stone and rock node) and friction inputs (fallen stick and fallen log) have `keep = true`, so they stay in hand/pack/ground. Ingredients (twisted fiber, the stick used against smoking fiber, berries, fuel) are consumed.
2. **Woven shapes are passive.** `woven_hollow_shape` (+6 pack capacity) and `bigger_woven_hollow_shape` (+12) are `ItemSize.SMALL`, `passiveCarried = true`, stored in the pack. They never occupy the hand; she can carry a log and a basket at once.
3. **No living-world migration.** `WorldSnapshot.decode` throws `WorldMigrationRequiredException` for schema-3 `WorldKind.LIVING` snapshots and leaves them untouched. Schema-3 TEST fixtures migrate on load. `WorldMigration.toV4(state, allowLiving = true)` is the explicit API and is not called on any living world. Seed 3 was not opened or modified. Migration moves legacy `wood/fiber/stone` to `fallen_stick/fiber_strands/pebble`, fills node item ids/max amounts, and never deletes overflow even past pack capacity.
4. **Cooked berries are a designed incentive.** `cooked_berries` hunger 20 vs raw `berries` hunger 12 (health 2 vs 1). Recorded as a designed incentive in `FoodConfig`/`WorldGenConfig.summary`, not neutral physics.

### `check_body` addendum

With energy and hunger above the first thresholds and no sensations, `check_body` says plainly `You aren't tired.` (first person: `I am not tired.`; name-addressed: `Calla — you aren't tired.`). Below thresholds, the existing sensation lines are unchanged and the addendum is not added.

## 2. Other Phase 2B behavior verified

- **Plain look and examine.** Look shows no internal ids and no counts (`- A bush at your feet.`). `examine bush` returns `The bush has red berries on it.`; unknown targets refuse with `Nothing like that is in view.`
- **Walk targets.** Compass directions (`east`), landmarks (`woods`), the shelter, and plain thing names resolve to plain labels. Internal ids (`berry_bush_1`) work only as hidden aliases after a prior look. Unknown places refuse with `You do not know that place.`
- **Free-first info timing.** `examine` joins `look_around`, `check_body`, and `check_pack` as an information verb; info replies stay free and reset the refusal streak. Action-turn `write_journal` is offered as a normal action and does not reset compression or conversation seeding.
- **Combine table and precedence.** Declarative `TechTree` (L1/L2/L3 rows) with `CombineResolver`: conditional exact pair first (for example sharp stone + rock with no fiber here is `l3_sparks`; with twisted fiber placed here it is `l3_smoking_fiber`), then most specific exact pair, then family/tag. Representative pairs have one top-ranked row (no top ties).
- **Progress and slip.** Multi-round work is stored in `resident.work` and resumes. The loose sharp-head stick uses a seeded roll (`rngCounter`, 20% default); a slip disassembles it into sharp stone + fallen stick and returns the plain line `The stone slides from the stick.` Partial progress is kept.
- **Sizes, carry, routing.** Small goes to the pack (capacity 30 + woven bonus, carry limit 20), medium to the one free hand, large is refused. Pack-full and arms-full refusals leave the node amount unchanged. Overflow results route to the ground at her feet with the full count preserved and are never deleted.
- **Take-all, depletion, regrowth.** Berries and fiber take all up to effective yield even when a count is stated. Depletion is on by default (yield 6, regrowth 1.0 per whole in-world hour, capped at node max).
- **Place and put in ground.** `place` drops an item at her feet (or places a burning stick on fuel to start a fire, or on bare ground as a short-lived ground burning stick). `put_in_ground` plants seeds (`PLANTED_SEEDS`) or buries an item. `WorldTick` fades sparks/smoke/heat/fires and grows planted seeds on whole hours.
- **Result observer detail.** Combine progress/recipe/slip and place/put/fire outcomes carry `observerDetail`; the app stores it as `[observer: detail]` after the resident-facing result text.
- **Fire chain.** Sharp stone + rock -> sparks (2 rounds, tools survive); with twisted fiber placed -> smoke anchored to the fiber (3 rounds); smoking fiber + stick -> burning stick (2 rounds, fiber and stick consumed, sharp stone survives); burning stick on fuel -> fire; stick fed to fire adds fuel rounds up to the cap; berries + fire -> cooked berries (2 rounds). Friction stick + log -> smoke in 3 rounds with both wood pieces surviving.

## 3. Migration fixtures

- Schema-3 LIVING snapshot: `WorldSnapshot.decode` refuses with `Living world schema 3 was not migrated. Migration needs explicit approval.` `WorldSnapshot.decodeRaw` still shows schema 3 and the original legacy inventory.
- Schema-3 TEST snapshot: `WorldSnapshot.decode` migrates to schema 4, fills node yield ids/max amounts, clears legacy inventory into the pack, and records `Explicit schema 3 to 4 migration (TEST).`
- Explicit LIVING migration (`allowLiving = true`): schema 4, legacy overflow (`wood` 100 -> 100 fallen sticks) kept in the pack even past capacity.
- No living snapshot was loaded, migrated, or written. Seed 3 is untouched.

## 4. Tests

Final core JVM suite (`./gradlew :core:test --offline`): **total 207, passed 207, failed 0, errors 0, skipped 0**.

- New `Phase2BTest` (13 tests): fire effort/tool survival; full fire chain and cooked incentive; woven passive capacity; `check_body` addendum and voices; plain look/examine; walk directions/landmarks/hidden ids; combine precedence and no top ties; seeded slip plus persisted progress; take-all/depletion/regrowth and pack/hand limits; result routing overflow; place/put/seed growth/ground burning stick; migration gating; scripted TEST sample writer.
- Existing tests updated for Phase 2B behavior (not weakened): take-all result wording, plain look lines, default yield/regrowth, carry limits, `check_body`, tool/verb lists, action-turn journal timing, and fuzzy parsing of plain names. Real issues found and fixed while updating: legacy item labels in `WorldNames.itemLabel`, legacy food handling in `V1Tools.hasEdibleCarried`, plural node line formatting, first-person plain noun wording, out-of-reach wording, action-turn fuzzy `write_journal` parsing, plain `stone/stones` resolving to loose stone, legacy flat `wood` label when eating a carried legacy item, and singular counted words. App compile produced one warning at `WorldRepository.kt:257` for a pre-existing non-null Elvis (`arguments ?: emptyMap`); no app compile error.
- Not run / limits: live LiteRT-LM generation cannot run on Linux; Android UI was compiled (`:app:assembleDebug`) but not viewed or clicked; no APK was installed on any phone; the SQLite reopen path is compiled and uses the tested snapshot codec.

## 5. Scripted TEST sample

`dist/phase2b-sample.txt` (TEST world `test_village`, seed 7): plain look, examine bush, the full 2-round spark/smoking-fiber/burning-stick/fire/cooked-berries script with observer detail, and blocked-living versus migrated-TEST fixture output.

## 6. APK

- Path: `gemma-village-phase2b-debug.apk` (also `dist/gemma-village-phase2b-debug.apk`).
- Size: 77,612,719 bytes.
- Package: `com.gemmavillage.app`; version `0.3.0-phase2b` (`versionCode = 13`); debug build, minSdk 26, targetSdk 36.
- SHA-256: `82f1cac78af586a86365fb3f97a5649999c9f5d03f7ad0bdec69629174524771`.
- Nothing was installed on any phone by the assistant. Seed 3 was untouched.
