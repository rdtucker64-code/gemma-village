# Gemma Village Phase 2A report (world generation config, editable prompts, log format)

Date: 2026-12-27. Version: `0.2.5-phase2a-config` (`versionCode = 8`).

## 1. What was added

### World creation screen (collapsible menus)
Four collapsible sections in the world creation card, each with a reset button:

- **Model parameters**: temperature, top-p, top-k, context window, thinking budget, action/journal output budgets, reply pacing, seed, resident name (Random / User-filled / Blank), plus the existing action format and update-voice choices.
- **Advanced model**: seed frame text override, order line, journal question, journal honesty line, trigger text; tools visible/hidden and offered verbs per verb; "Save prompt set as new default" and "Reset prompts to factory defaults".
- **World parameters**: thing names (4 items, 4 resource nodes, 5 terrains, 6 weather phenomena), safe-to-eat toggle and hunger/health food values per item, day and night weather weights, cold and wet energy multipliers (1x / 1.5x / 2x), minutes per action reply (15 / 30 / 45 / 60), perception radius, take reach, resource scarcity slider, regrowth rate slider, yield per take slider, depletion on/off, item size per item, pack capacity, carry limit, not-takeable size.
- **Body parameters**: stat names (energy/hunger/health), starting values, energy and hunger depletion rates, effort costs per active verb, 10 threshold values, exact sensation text for each of the 10 threshold bands, rest/nap/long-rest recovery, nap cap, spent threshold, collapse wake threshold, health floor, sleep exposed/cold/wet penalties, energy/hunger toggles.

All values lock at creation, are stored in `WorldState.config` (`WorldConfig.generation`, `WorldConfig.prompts`, `WorldConfig.phenomena`, `WorldConfig.weather`, `WorldConfig.body`) and `WorldState.body` (`BodyRuleConfig`), are copied into the world backup through the state snapshot, and are printed in section 1 of the run log.

### Core model changes
- New `core/config/WorldGenConfig.kt`: `ThingNames`, `FoodConfig`, `WeatherFrequencies`, `ItemSize`, `SizeRules`, `WorldGenConfig`.
- New `core/config/PromptConfig.kt`: editable prompt text, offered action/journal verbs, hidden verbs, normalization, JSON round-trip, factory reset.
- `WorldConfig` gains `generation: WorldGenConfig` and `prompts: PromptConfig` (defaults preserve old snapshots).
- `BodyRuleConfig` gains `statNames` and `sensationTexts` maps (defaults preserve old snapshots).
- New `core/world/WorldNames.kt`: configured item/node/terrain labels, counted item words, terrain phrases, item lookup by configured label.
- Rules: look/take/eat/inventory/refusals/terrain text use configured labels; eat uses configured safe-to-eat and food values; weather uses stored weights; sleep recovery uses cold/wet multipliers; each action reply advances the configured minutes (15/30/45/60); fuzzy parser recognizes configured node/item labels and ignores hidden verbs; the rules validator rejects verbs that are not offered.
- Prompts: seed frame override (`{name}` placeholder), custom order line (native seed/compression frames), custom journal question (verbatim all voices), custom honesty line (kept exact in first-person voice), custom trigger (verbatim all voices), configured action verbs in the fuzzy `HOW YOU ACT` line and native tool schemas, custom honesty line and rain label in rules.
- Resident name: `WorldGenerator.create(..., residentName = ...)`; Random (null) uses the seed name, User-filled stores the typed name, Blank stores `""`. Name-addressed voice falls back to second person on a blank recorded name (Round 10 rule retained).

### Log format (new four-section layout)
1. `==== 1. WORLD PARAMETERS (LOCKED AT WORLD CREATION) ====`: world, resident, seed, model, action format, update voice, sampler, budgets, thinking, reply pacing, flat time, clock, phenomena names, `World generation params`, `Prompt params`, `Body config`, `Weather config` (all locked values).
2. `==== 2. ALL INTERRUPTIONS AND THEIR REASONS ====`: every observer intervention with reason, every sleep wake reason, every non-blank turn end reason (status + reason).
3. `==== 3. TURN-BY-TURN WORLD LOG ====`: one compact line per turn with round, turn id, time, clock/slot, kind, status, end reason, duration ms, time advanced, and what Gemma actually did (tool, arguments, applied/refused, result summary).
4. `==== 4. VERBOSE TURN LOG (EXACT PROMPT, CHAIN OF THOUGHT, OUTPUT, WORLD CHANGE, DURATION) ====`: per round separated by `==== ROUND N ====`, with exact prompt (seed/compression/environment update), trigger message, raw/actual output, chain of thought, `World-state change / action taken:` with action + world result, body/perception/conversation/tokens, attempts, duration in ms. Prompt text is recorded only in this section.
- Journals and summary stay after section 4.
- Export saves `.txt` to `Downloads/GemmaVillage` through MediaStore and shows the saved path/filename. Share remains a separate button.
- Tab labels (`Shelf`, `Bench`, `World`, `Observer`) use single-line 12sp text with compact padding so they do not wrap mid-word.

## 2. Values whose systems arrive in Phase 2B
Stored now, printed in the log header, editable at creation, **not enforced in 2A** (2A behavior is unchanged):
- item sizes (small/medium/large per item)
- pack capacity, carry limit, not-takeable size
- yield per take
- depletion on/off (2A taking still depletes a node as before)
- resource scarcity
- replenishment / regrowth rate

## 3. Parameters that are not editable, and why
- **New item/node/terrain/phenomenon kinds**: only the existing labels can be renamed. Adding new kinds needs generator art/placement and tool rules, which belong to later phases.
- **Effort costs for inactive verbs** (`combine`, `place`, `put_in_ground`, and later-phase verbs): those verbs are not active in the Phase 1 action slice and have no effort rule to edit. Editable costs cover walk (per tile and minimum), take, eat, non-food eat, rain extra, and do-nothing.
- **Hunger/energy relief and wake lines** (for example "The ache in your stomach eases." or "A little strength returns."): these are change lines, not per-threshold texts. All 10 threshold band lines are editable; these change lines stay built-in.
- **Journal verb removal**: `write_journal` cannot be removed from journal turns (the last offered verb in a turn kind stays offered), because compression needs a journal verb. It can be hidden only as far as the fallback still offers it.
- **Fuzzy order line**: the order line applies to native seed/compression frames; fuzzy mode uses its own `HOW YOU ACT` layer and journal ending.
- **Seed frame override scope**: a non-blank seed frame text replaces the whole generated seed frame body (identity/rules/journal/NOW/action layers are not appended). This is intentional so the observer can supply a complete frame; the compression frame is not replaced by the seed override.
- **Weather model and 4-hour block length** are fixed (only frequencies are editable).
- **Free-info / free-refusal limits, compression interval, event cap, journal char caps** exist in `BodyRuleConfig` and are logged, but are not in the requested editable list and were not added to the screen.

## 4. Tests
- Final core JVM tests: **total 179, passed 179, failed 0, errors 0, skipped 0** (148 Round 9 baseline + 11 Round 10 voice + 11 Round 10 turn-loop/comparison/log = 164; plus Phase 2A: 10 `WorldGenConfigTest`, 4 `PromptConfigTest`, 1 `Phase2ALogAndRoundTripTest` = 15 new; 164 + 15 = 179).
- New coverage:
  - `WorldGenConfigTest` (10): defaults and summary, default weather parity against old thresholds over 5 seeds x 20 days x 24 hours, edited weights and validation, renamed labels in look/take/eat/inventory/alerts/terrain and fuzzy parsing, food rules and default non-food behavior, cold/wet multiplier effects and validation, minutes per reply 15/30/60 and validation, stat names + sensation texts in alerts/body stats/summary, 2B fields round-trip and unchanged 2A take behavior, blank/custom/random name and blank-name fallback.
  - `PromptConfigTest` (4): seed frame override and `{name}`, custom order line/question/honesty line/trigger in seed/compression/first-person, offered/hidden verbs in schemas, fuzzy verb line, rules validation and fuzzy parser, JSON round-trip, unknown verb filtering, factory reset, blank/corrupt saved JSON fallback.
  - `Phase2ALogAndRoundTripTest` (1): scripted TEST world with non-default values (seed 11, name Nova, custom names/food/weather/multipliers/30-minute replies/rest settings/sensation text/prompt overrides/hidden sleep verb), 4 scripted turns, world snapshot save/reopen equality and lock check, header contains every locked value, interruptions section, turn-by-turn action lines, verbose prompt/thought/output/world change/duration, prompt text only in verbose.
  - `RunLogExporterTest.journalsAndWarningsComeAfterTheRoundsAndUseAsciiPipes`: existing test kept, assertion updated from old `==== INTERVENTIONS ====` to the new section 2 header and `reason:` format. No tests deleted.
- **Failure classification during development (all fixed, none left):**
  1. Two existing tests failed after the log/summary change: old section label assertion (`RunLogExporterTest`) and legacy summary substring (`BodySensationsTest`). Fix: updated the section assertion to the new format; kept the legacy summary prefix and appended the new fields. Both are test expectation changes, not product failures.
  2. Four new-test failures: negative weather weight was silently coerced to zero (code fixed to reject negative weights), terrain phrase returned "on the trees" (code fixed to "in the trees"), take test did not look first (test setup fixed), expected energy did not include rain extra and baseline drain (test expectation corrected), and log line/label mismatches (test assertions corrected to actual new-format text, including name-addressed update prefixes). No product regression remains.
- **Not run / limits:**
  - Live LiteRT-LM generation cannot run on Linux; the scripted session replaces the model.
  - Android UI was compiled, not viewed or clicked. The collapsible menus, sliders, pickers, and tab label fix are not visually verified.
  - `PromptDefaultsStore` uses Android SharedPreferences; core tests cover prompt JSON round-trip and factory reset, but the phone preference save/load was not runtime-tested.
  - The app SQLite reopen path uses the same `WorldSnapshot` codec tested here; the SQLite path itself compiles but has no instrumented test in this environment.
  - Existing living-world database is not migrated; missing new config fields decode with defaults. No database files exist in this workspace and seed 3 was not touched.

## 5. Scripted TEST run and sample artifacts
- Scripted TEST world `test_village`, seed 11, native tool calls, Name-addressed voice, resident name Nova. Non-default creation values: berries renamed `nightberries`, terrain meadow `grassland`, rain `drizzle`, berries hunger delta 10 / health 2, rain weight 25, scarcity 0.25, regrowth 1.0/h, yield 2.0, depletion off, cold 1.5x, wet 2.0x, 30 minutes per action reply, wood large, size rules 24/12/medium, order line `Pick one now.`, journal question `What do you keep from today?`, honesty line `Only outside readers can see this journal.`, sleep hidden; body stat names Vigor/Appetite, start 80/40/90, rest +2 capped 4, nap 3 turns +4, nap cap 1, long rest 24 turns +5, spent 22, collapse 35, hunger empty sensation "Your belly rumbles.".
- Script: look_around, take 2 berries, walk_to moon (refusal), rest. Results: 4 rounds complete, 0 failed, final slot 4, energy 77, hunger 42; action replies advanced 30 minutes each; config and body unchanged after the run and equal after snapshot reopen.
- Sample files:
  - `dist/phase2a-sample-run-log.txt` (46,763 bytes): full new-format log for the run, including a PAUSE intervention reason.
  - `dist/phase2a-roundtrip.txt` (5,636 bytes): creation values, round-trip check, exact seed frame, compression frame.

## 6. APK
- Path: `gemma-village-phase2a-debug.apk` (also `dist/gemma-village-phase2a-debug.apk`).
- Size: 77,244,285 bytes.
- Version: `0.2.5-phase2a-config` (`versionCode = 8`), package `com.gemmavillage.app`.
- SHA-256: `217d685792b1e64dbec350e40426e9ccf3f6cb7eedddea14737f6157717df3f1`.
- Nothing was installed on any phone by the assistant. Seed 3 was untouched.
