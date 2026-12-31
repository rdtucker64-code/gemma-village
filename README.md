# Gemma Village

Gemma Village is an observer-only Android village app. Residents act once per in-world hour through a small tool surface, keep a private journal, and are never given goals, traits, or advice. The observer can read state, journals, and chain of thought, but observer access never feeds back into a resident's prompt.

Package: `com.gemmavillage.app`. Modules: `:core` (plain Kotlin rules, prompts, turn loop, run log) and `:app` (Jetpack Compose UI, LiteRT-LM runtime, storage).

## Status

Phase 1 fixes are in:

- Text-form tool-call fallback for every tool, with bounded retries (thinking budget 512 / 256 / 0).
- A round with no valid call fails and does not consume the slot.
- `walk_to` takes a target name; the engine resolves the path.
- Plain-words place, direction, and perception text; body shown as sensations, not numbers.
- Layered prompts with hard token caps. Chain of thought never enters a prompt.
- Sampling defaults: temperature 0.80, top_p 0.95, top_k 40. Settings and prompt version are logged in every run header.
- Test fast clock never skips an in-world hour.
- Run logs use UTF-8 with BOM and ASCII `|` separators.
- Paused-world JSON backup export.

Round 7 framing and de-steering:

- A generated English-sounding name is stored in the world record and stated once in the seed frame. No role, job, or goal is given.
- The order line is "Choose a tool to use." at the end of native seed frames and native action retry prompts. Journal/compression frames stay plain text.
- The first environment trigger is `{"value":"You are awake."}` instead of a blank payload.
- Every round saves the complete reply verbatim: full thinking, tool call and arguments, plain text, finish reason, token counts, exact prompt/update text, and every attempt.
- A nap or rest called with energy below 20 becomes a long sleep; the wake message is sensation only.
- A round with no tool call retries after one pacing interval; 3 consecutive failed rounds pause the world with an observer notice.
- Removed steering facts and hints: dry shelter, sleep bonus in shelter, rest-again and walk_to repeat hints, nap rulebook line, and later-verb purpose hints.

Round 8 diagnostics and export fix:

- Live generations use LiteRT-LM `sendMessageStream`. Every raw `MessageCallback.onMessage` chunk (text, channels, tool calls, finish reason, stats) and every `onMessage` / `onDone` / `onError` call is logged with timestamps before parsing. A truly empty generation logs the callback sequence with zero chunks.
- Each attempt logs the conversation state before generation: role sequence (system, tool, model in order), saved model replies and tool calls replayed in the conversation, engine token count (`getTokenCount()`) before and after the send, shadow token estimate, message being sent, and the last ~50 tokens of context (estimated as the last 200 characters; the engine exposes no token ids or history getter).
- Each attempt logs the exact values passed to the engine: `SamplerConfig` (temperature, top_p, top_k, seed), `ThinkingConfig` (enable and budget) both on the conversation and per call, max output tokens, offered tools, and extra context.
- Retry rebuild: a failed attempt is never reused. Its tool message and any partial/empty model turn stay only in the closed conversation; the next attempt builds a new conversation from the clean saved transcript before that update and sends the same update once. Saved model turns keep the actual native tool calls (name + arguments) and omit empty text. The native tool-call replay path is used, not a text-turn fallback: LiteRT-LM 0.21.0 `Message.model(contents, toolCalls, channels)` serializes `tool_calls`, `Engine.createConversation` forwards every `initialMessages` entry in the native preface, and the Gemma 4 chat template renders saved `tool_calls` with the following tool response. Role checks flag two tool turns in a row, empty model turns, and duplicated triggers.
- Role-sequence problems also appear in the round warnings. All diagnostics and whole replies stay stored whole in the database attempt records; the exported run log omits adapter diagnostics and per-attempt plumbing (see Log cleanup below).
- Physics refusals advance 0 in-world minutes for the first refusal in a row and 15 minutes for the second consecutive refusal, with no effort energy cost. An applied action or information-only reply resets the refusal streak. The free refusal count is stored in `BodyRuleConfig.maxConsecutiveFreeRefusals` (default 1).
- Export now saves the run log (.txt) and world backup (.json) directly to `Downloads/GemmaVillage` through MediaStore (Android 10+; app-specific Downloads folder on Android 8-9, no storage permission). The observer UI shows the saved path and filename. Share stays a separate button.

Round 9 fuzzy-text action format:

- World creation has an action-format choice: `Native tool calls` (current) or `Fuzzy text`. The choice is locked at creation and stored in `world_meta.action_format`, in the world record, and in the run-log header. Existing worlds and unknown stored values default to native tool calls. Version `0.2.4-round9-fuzzy` (`versionCode = 6`).
- Fuzzy text mode sends no tool declarations. The seed frame adds a plain-words `HOW YOU ACT` layer: it says she acts by writing what she does, lists the verbs as ordinary words (`look, check body, check pack, walk, take, eat, rest, nap, sleep, do nothing`, and `write journal` on journal turns), and has no schemas, JSON, or function language. The compression frame ends with `Write your journal entry in plain words in your reply.` The rules line says `Writing the same verb again...` instead of `Calling the same verb again...`.
- Environment updates in fuzzy mode arrive as plain text in a user turn, not as tool responses. Roles are: system frame once, then user/model turns. Native mode stays system frame then tool/model turns with no user role. LiteRT-LM 0.21.0 has no plain-text non-user non-tool envelope, so the user role is the reported choice for plain environment text; fuzzy mode has no tool-response pairing to break.
- LiteRT-LM 0.21.0 exposes no API that returns the rendered chat template text actually sent to the model. The run-log header says so. Adapter diagnostics record the system instruction, replayed messages, roles, and engine token counts in the database attempt records; they are not exported to the reading log.
- `FuzzyActionParser` (core) reads the first recognized verb in the reply and maps synonyms (`grab`/`pick up` to `take`, `look around`/`see` to `look_around`, and so on; full table in `FuzzyActionParser.SYNONYMS`). It resolves named known things (`berry bush`, `fiber`, `wood`, `stone`, `shelter`) and carried item names for eating, and extracts counts from digits or number words (a numbered thing such as `berry bush 2` is not a count). Native mode uses the same parser as a no-tool-call fallback for plain action text, with strict targets that must directly follow the verb and exist in view or the pack. Internal ids are hidden input aliases only and never appear in perception output.
- Multi-action replies use the first recognized verb; the rest stays in the saved reply. On journal turns the whole reply text is the journal entry.
- No recognized verb, or a verb with no named known target (low confidence), makes the world answer `Nothing happens.` with no question. It counts like a refusal for time: first in a row is free, the second consecutive one advances 15 minutes, and there is no effort energy cost. Fuzzy replies do not fail or retry on missing verbs.
- The whole reply is still saved verbatim. Each attempt block logs a `Fuzzy parse:` line with the parsed action, verb, matched words, target, count, confidence, and reason.
- Scripted comparison run on a TEST world (seed 7, thinking ON budget 512 in both modes, same settings, 41 scripted replies): native completed 39 rounds with 2 failed narration-only rounds, 39 valid actions (95.1%), 3 refusals, 1 compression; fuzzy completed 41 rounds with 0 failed rounds, 38 valid actions (92.7%), 5 refusals, 1 compression. Report with sample seed frames and exact frame differences: `dist/round9-fuzzy-comparison.txt`.

Round 10 update voice:

- World creation has an update-voice choice: `Second person` (default), `Name-addressed`, or `First-person sensation`. The choice is locked at creation and stored in `world_meta.update_voice`, in the world record/backup, and in the run-log header. Existing worlds and unknown stored values default to second person. Version `0.2.5-round10-voice` (`versionCode = 7`).
- `Second person` keeps the current wording: `You take 1 stone. Your stomach feels hollow.` Trigger: `You are awake.`
- `Name-addressed` prefixes each resident-facing result or alert block with the recorded resident name: `Calla — you take 2 berries from the berry bush.` / `- Calla — your stomach feels empty.` The trigger becomes `Calla, you are awake.` Seed and compression frames stay unchanged. A blank recorded name falls back to second person (no prefix, trigger `You are awake.`).
- `First-person sensation` rewrites resident-facing text as her own experience: `I take 2 berries from the berry bush.` / `My stomach feels empty.` Look results use `WHERE I AM`, `I am in a dry shelter in a meadow.`, `WHAT I SEE`, and `I see a berry bush at my feet...`; empty look uses `I see nothing.` Trigger: `I am awake.` Compression question: `What happened, and what do I want to remember?` The journal honesty line (`Other residents cannot read your journal. Someone outside this place can.`) stays exact, and journal entry text is never transformed.
- The voice is applied in both native and fuzzy modes to every environment update, alert, look/check result, refusal, wake message, trigger, and the dynamic seed/compression layers (identity, rules, NOW, ALERTS, EVENTS, HOW YOU ACT / compression ending). No new instructions, goals, or role text are added; the voice changes wording only. The observer log keeps its own voice (world results, body stats, perception summary) and its header records the world voice.
- Scripted comparison run on a TEST world (seed 7, thinking ON budget 512, native tool calls, same settings, 11 replies, initial hunger 49 so an alert fires inside the first three updates): all three voices complete 11 rounds with 0 failures, 1 refusal, 1 information reply, 1 compression, and the same final state (slot 15, energy 100, hunger 40, 8 updates). No first-person line keeps a second-person pronoun except the protected honesty line. Report with seed frames and first three updates per voice: `dist/round10-update-voice-comparison.txt`.

Phase 2A world generation config, editable prompts, and log format:

- World creation has collapsible menus: `Model parameters` (sampler, context, thinking and output budgets, reply pacing, seed, resident name: random / user-filled / blank), `Prompt builder` (editable prompt text, tool visibility, offered verbs, save as new default, reset to factory defaults), `World parameters` (thing names, food, weather weights, multipliers, pacing, sizes and 2B fields), and `Body parameters` (stat names, starting values, rates, costs, thresholds, sensation text, recovery). Each section has a reset button. All values are locked when the world is created, saved in world state (and backed up in the world backup), and printed in the log header. Version `0.2.5-phase2a-config` (`versionCode = 8`).
- Prompt text fields (seed frame override, order line, journal question, journal honesty line, trigger text) and offered/hidden verbs are stored in `WorldConfig.prompts`. Blank text uses the built-in default. A saved prompt set applies to new worlds only; reset clears the saved default and restores factory values.
- `WorldGenConfig` stores renameable item, node, terrain, and phenomenon labels; what is safe to eat and food values; day/night weather weights; cold/wet sleep-recovery multipliers (1x/1.5x/2x); minutes per action reply (15/30/45/60); resource scarcity, regrowth rate, yield per take, depletion on/off, item sizes, pack capacity, carry limit, and not-takeable size. Scarcity, regrowth, yield, depletion, item sizes, and size conditions are stored now and enforced in Phase 2B; 2A behavior is unchanged.
- `BodyRuleConfig` adds renameable stat names and exact sensation text per threshold (10 bands). Threshold values, starting values, rates, effort costs, recovery values, nap cap, spent threshold, collapse wake threshold, and energy/hunger toggles are editable.
- Run log format: (1) World parameters header with all locked values; (2) all interruptions and their reasons (observer interventions, sleep wakes, turn end reasons); (3) turn-by-turn world log with what Gemma did and what changed; (4) verbose turn log with the full exact prompt at seed and compression reseeds, only the new environment update/alerts on later rounds, chain of thought, actual output, world-state change/action taken, and turn duration in milliseconds. Failed rounds are one plain line (what failed, attempts count). Prompt text appears only in section 4. Export saves `.txt` to `Downloads/GemmaVillage` and shows the saved path and filename; Share stays a separate button. Tab labels stay on one line.
- Scripted TEST-world sample log with non-default creation values: `dist/phase2a-sample-run-log.txt`. Creation-value save/reopen/lock check: `dist/phase2a-roundtrip.txt`.

Phase 2A UI fix round:

- Update voice picker: all three voices show as wrapping small buttons, so `First-person sensation` is always visible on a narrow phone screen. First-person updates, trigger, and compression question are covered by the scripted first-person TEST run.
- World and body parameters use compact label + small field items arranged in wrapping rows. Each food item shows its safe-to-eat toggle with hunger and health delta directly underneath; each weather weight sits directly under its label; sliders, choices, toggles, and sensation text follow the same compact pattern. No full-width text boxes.
- Prompt builder fields (seed frame text, order line, journal question, journal honesty line, trigger text) show the actual current text, or the actual built-in default text (including the full generated seed frame for the current seed and settings), in full with small text and an Edit button. Edit opens the text editor pre-filled with that exact text, so small changes can be made to the real default. Saving the unchanged default text stores blank, so the field keeps following the built-in default.
- The menu `Advanced model` is renamed to `Prompt builder`.
- Journal entries returned to her context in seed and compression frames are marked as past: each entry appears under `Earlier you wrote:` with a bullet. The journal layer never uses goal, task, or instruction wording. Observer log text is unchanged.
- Version `0.2.7-phase2a-ui-fix` (`versionCode = 10`, addendum r2). Sample first-person run with journal framing: `dist/phase2a-ui-fix-first-person-sample.txt`. Round notes: `dist/phase2a-ui-fix-report.md`.

Phase 2B material and fire rules:

- Fire effort is 2-3 rounds, not 5: sparks 2, smoking fiber 2, friction 3, burning stick 2, cooked berries 2. Striking tools (sharp stone, rock) and friction wood (stick, log) survive their steps; only ingredients are consumed. Fire is hard to discover, not hard to repeat.
- Woven hollow shapes (and the bigger shape) are passive pack items: +6 / +12 pack capacity, carried in the pack, never occupying the hand.
- Cooked berries give 20 hunger and raw berries give 12. This is recorded as a designed incentive, not neutral physics.
- Plain look lines carry no ids or counts; `examine` gives detail; walk resolves compass directions, landmarks, and plain thing names; free-first info timing and hidden ids remain internal aliases only.
- New verbs `examine`, `combine`, `place`, `put_in_ground`; declarative `TechTree` recipe table with fixed precedence (conditional exact pair, then most specific exact pair, then family/tag), no top ties, multi-round persisted progress, and seeded 20% loose-head slip.
- Small results go to the pack, medium to the free hand, overflow to the ground at her feet; overflow is never deleted. Take-all berries and fiber ignore the stated count. Depletion and hourly regrowth follow the stored yield/scarcity/regrowth settings.
- `examine` answers with physical traits only, such as `The sharp stone is grey, hard, with one thin edge.` It can also examine carried items. Descriptions never name a use, a recipe, or what an item can make.
- `check_body` above the first thresholds with no sensations says plainly `You feel rested. You aren't tired. You aren't hungry.` (`I feel rested. I am not tired. I am not hungry.` in first person); below thresholds the sensation lines are unchanged.
- Schema 3 to 4 migration never runs on a living world on load. `WorldSnapshot.decode` refuses schema-3 LIVING snapshots, TEST fixtures migrate on load, and explicit `WorldMigration.toV4(state, allowLiving = true)` is reserved for Ryan's explicit go. Seed 3 was not opened or migrated. Version `0.3.0-phase2b` (`versionCode = 13`). Sample and report: `dist/phase2b-sample.txt`, `dist/phase2b-report.md`.

Journal seed fix (2026-12-27, `0.3.1-phase2b-journal-seed`, `versionCode = 14`):

- A custom seed frame override always keeps the journal layer. `{journal}` is replaced in place by the journal layer; if the override has no `{journal}` placeholder, the journal layer is appended after the override. Prompt editing cannot remove her remembered entries. Selection is unchanged (newest 2 always, older by place relevance then recency, whole entries under `Earlier you wrote:`).
- Regression test `JournalSeedRegressionTest` writes an entry on the compression turn and checks the next seed frame for 3 override modes x 2 action formats x 3 voices (18 runs, 432 action turns + 18 journal turns + 18 post-compression seed checks = 468 TurnLoop rounds). Core suite 210/210 passed. Sample: `dist/phase2b-journal-seed-fix-sample.txt`; report: `dist/phase2b-journal-seed-fix-report.md`.

Prompt defaults and food defaults fix (2026-12-27, `0.3.2-phase2b-defaults`, `versionCode = 15`):

- Saved prompt defaults from before Phase 2B migrate when loaded: missing `verbSetVersion` (old JSON) adds `examine`, `combine`, `place`, `put_in_ground`, and `write_journal` to the offered action list unless the user explicitly hid that verb. New saved prompt sets carry `verbSetVersion = 2`, so custom offered lists are respected without re-migration. Legacy prompt blocks in stored world configs and old snapshots migrate on load too.
- Default food values now mark seeds and fiber strands as edible with small hunger relief (seeds 3, fiber strands 4) and health 0. Eating uses the same plain sensation text with no use-labels. Regression tests: `PromptConfigTest.legacySavedDefaultsAddPhase2BVerbsUnlessHidden` (old saved defaults -> new world offers the full 2B verb set, hidden verbs stay hidden, current custom sets are unchanged) and `WorldGenConfigTest.seedsAndFiberStrandsAreSmallPlainFoodsByDefault`. Core suite 212/212 passed. Report: `dist/phase2b-defaults-fix-report.md`.

Resolver and examine overhaul (2026-12-28, `0.3.3-resolver-examine`, `versionCode = 16`):

- Target phrases accept perception language for every target verb and both action formats: distance and direction suffixes such as `at your feet`, `a few steps away`, `a short distance away`, `further away`, and compass directions are stripped before matching. `ThingResolver.stripRelation` handles nodes, placed things, carried items, walk targets, and both combine inputs; fuzzy replies resolve the same names.
- `combine` inputs resolve from the pack, the hand, placed and ground items at reach, and reachable source nodes under the existing pair-plus-condition rules. A missing input or same-item shortage refuses with an honest line naming the missing thing and keeps all inputs (updated below for combine message clarity). A one-stick pair refuses; two sticks bundle in one round.
- `examine` range is at feet through a few steps (distance 4): short distance and further refuse with `The fallen stick is too far away. Get closer to examine it.` naming the recognized thing. Carried, held, and placed items resolve by name.
- Every catalog item, node, terrain, and phenomenon has a plain physical examine description with a built-in default, editable under World parameters (`item.<id>`, `node.<id>`, `terrain.<id>`, `phenomenon.<key>`, and placed kinds). Text answers texture, weight, shape, smell, or sound only; never a use, recipe, or hint.
- Tests: `ResolverExamineTest` adds 6 tests (suffix stripping across target verbs in native and fuzzy formats, examine range and get-closer refusal, carried/held/placed/terrain/phenomenon examine, combine reach and honest shortage with inputs kept, one-stick shortage and two-stick bundle, and full catalog/node/terrain/phenomenon editable defaults). Core suite 219/219 passed. TEST worlds only; seed 3 was not opened, migrated, or touched.

Combine outcome clarity (2026-12-28, `0.3.4-combine-messages`, `versionCode = 17`):

- Completed combines state consumed ingredients before the result line, in the resident's input order: `The twisted fiber and bundle of sticks are used up. You add 1 woven hollow shape to your pack.` Tools and world targets marked keep are not named as consumed.
- A missing combine input names the missing item and lists what is carried: `You do not have a twisted fiber. You carry: 9 fiber strands, 1 woven hollow shape.` All inputs stay in place. Same-item shortage still uses `You have only one fallen stick.`
- Progress ticks keep the action line and add the inputs that remain: `The bundle of sticks and twisted fiber are still in hand.`
- Regression coverage in `ResolverExamineTest.combineOutcomesStateConsumptionMissingCarryAndPersistingProgressInputs`. Core suite 220/220 passed. TEST worlds only; seed 3 was not opened or touched.

World builder thing cards (2026-12-28, `0.3.5-world-thing-cards`, `versionCode = 18`):

- World parameters shows one card per thing instead of separate thing-name, examine, food, and item-size lists. Dual entries appear once: bush, fiber plant, tree, boulder, rock, fallen log, broken bridge, stream, and shelter (plus phenomena and placed things as their own cards).
- Each item card has one compact header row: plain name, small/medium/large size chips, and an edible toggle. Hunger and health delta boxes sit under the header while edible is on. The examine description sits directly under with an Edit bubble beside it. Blank examine resets the built-in default.
- Saved parameters are unchanged and need no migration: card edits write the existing `names`, `examine`, `food`, `itemSizes`, and `phenomena` keys. Dual cards keep both saved keys in sync when edited.
- Tests: `WorldThingCardsTest` covers card count equals thing count, no duplicates with every saved key owned once, edible toggle reveals deltas, and examine edit saves/resets. Core suite 224/224 passed. TEST worlds only; seed 3 was not opened or touched.

World builder thing card rows (2026-12-28, `0.3.6-world-thing-rows`, `versionCode = 19`):

- Each thing card header is one row: plain inline name, small/medium/large size chips, and an edible toggle. Hunger and health delta boxes appear under the header only while edible is on. The examine description sits directly under with a small round Edit bubble beside it. No saved keys, engine rules, or tests changed. Version `0.3.6-world-thing-rows` (`versionCode = 19`). Core suite 224/224 passed. TEST worlds only; seed 3 was not opened or touched.

Thing card defaults (2026-12-28, `0.3.7-thing-defaults`, `versionCode = 20`):

- World parameters adds `Save as my defaults`, `Reset to my defaults`, and `Factory reset thing cards` for thing cards. The saved default catalog covers thing names, examine descriptions, item sizes, edible and delta values, and phenomenon labels.
- New worlds start from Ryan's saved thing catalog when one exists. Each world still stores its own copy, so saved default changes apply to new worlds only.
- `Reset to my defaults` restores the saved catalog over the current cards. `Factory reset thing cards` clears the saved catalog and restores the built-in catalog. Other world parameters reset separately and keep the current cards.
- Saved thing catalogs are JSON in app-private preferences (`ThingDefaultsStore`), with safe fallback to factory defaults for blank or bad JSON. Missing catalog entries in an older saved catalog pick up built-in defaults.
- Tests: `WorldThingDefaultsTest` adds 3 tests (catalog round-trip and apply, reset versus factory reset, blank/bad/partial saved catalog). Core suite 227/227 passed. TEST worlds only; seed 3 was not opened or touched.

Background world service (2026-12-28, `0.3.8-background-world`, `versionCode = 21`):

- The foreground service now keeps the active world selected correctly when a living world is paused and a TEST world is running. A running world beats a paused one for the shared notification, wake lock, and Pause action.
- The persistent notification has a `Pause` button while the world runs. Tapping it pauses the world shown in the notification and records the reason `Paused from the notification.` in the intervention log. A paused notification shows `Paused · Day N · HH:00` and has no Pause button.
- The partial wake lock stays held while the world runs, with no 12-hour timeout, and is released on pause, stop, or service destruction. The notification asks Android to show immediately when the service starts.
- The service returns `START_STICKY`, does not stop when the task is removed, and resumes an active world loop after a process restart. It still shows only the world clock, never journal, thought, or reason text.
- Tests: `ServiceStateSelectionTest` adds 4 app unit tests for running versus paused world selection and empty state. Core suite 227/227 passed; app unit tests 4/4 passed. TEST worlds only; seed 3 was not opened, migrated, or touched.

Refusal offers with fallback (2026-12-28, `0.3.9-refusal-offers`, `versionCode = 22`):

- Four fixable refusals now carry a one-turn offer: rest or sleep with too much energy offers `do_nothing` (`You have too much energy to rest. Would you like to do nothing instead?`); eating a thing in reach that is not in the pack offers taking it first (`Would you like to take some berries to eat?`); taking a thing out of reach offers walking to it; and examining a thing too far away offers getting closer. The offer is stored with the next reply count, so it is valid only on the next turn and expires otherwise.
- Accepting with `yes`, `yeah`, `ok`, or `sure`, with the matching `do_nothing`, `walk_to`, or `take` tool call, or with plain agreeing words runs the fallback. Any other tool call or a no declines the offer and runs the resident's own choice instead.
- Confirmation reports what actually happened: rest/sleep accepts confirm `You do nothing instead. You stay still. Nothing happens.`; the eat fallback takes the offered thing and confirms `Berries added to your pack. You can eat them now.` (the next `eat` then succeeds from the pack); walking offers move into reach or examine range and confirm arrival and reach; declined or expired offers change no inventory or position.
- Successful `place` and `put_in_ground` results now confirm that the item is no longer in the pack. Burning-stick placement names only items that were actually carried.
- Tests: `RefusalOfferTest` adds 6 tests covering accept, decline, expiry, yes-word parsing, tool-call and plain-text fallback, next-eat success, reachable walking, and pack confirmations. TEST worlds only; seed 3 was not opened or touched.

The living world (seed 3) is kept separate from test worlds and is not touched by tests.

## Build and test

Requires JDK 17 and Android SDK 36.

```sh
JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/android-sdk ./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
```

194 core JVM tests pass (the perception/rain round adds 6 tests in `PerceptionRainCoverTest` and updates existing body-weather and log expectations; see `dist/phase2a-perception-rain-report.md`). Before this round, 188 tests passed (log cleanup added 1 new test and updated 3 existing log-format test classes; see `dist/phase2a-log-cleanup-report.md`). The Phase 2A UI fix round adds 3 tests (voice label list, scripted first-person TEST run with `Earlier you wrote:` journal framing and observer-log check, and per-entry marker check in seed/compression frames) and updates 1 existing journal-layout assertion (`ResidentPromptsTest` compression frame) to the new past-tense journal marker. `ResidentVoiceTest` now lists the fixed `Earlier you wrote:` label as an allowed line in the first-person leftover audit. No tests were deleted. Phase 2A adds world generation config tests (defaults, weather parity, renames in text and fuzzy parsing, food rules, multipliers, pacing, body text, 2B storage), prompt config tests (overrides, ordered verbs, hidden verbs, save/reset JSON), and the scripted non-default TEST run with the new log format and save/reopen check. Round 10 adds voice transformation tests for update, alert, look, refusal, wake, trigger, and compression, native/fuzzy turn-loop voice delivery, metadata/backup voice persistence, run-log header voice and observer-voice checks, and the scripted three-voice comparison run. Round 9 adds parser tests for synonyms, targets, counts, multi-action first-verb, no-verb/low-confidence refusal timing, and fuzzy journal text, plus fuzzy frame/header/diagnostics tests and the scripted two-mode comparison run. The Phase 1 exit test is a core JVM simulation on a TEST world (seed 7) with a scripted resident and text-form tool calls. The adapter diagnostics and retry-rebuild tests run on TEST worlds and scripted sessions; a scripted run forces two mid-window failures and proves each rebuilt conversation carries her prior tool calls and the run continues. The real LiteRT-LM empty-reply failure was not reproduced on Linux because the runtime and model file need the phone. One live test-world run with this build should capture the full callback sequence, roles, tokens, and sampler values for diagnosis.

## Documentation and artifacts

- `GEMMA_VILLAGE_PLAN.md`: full plan, phase gates, risks, and Phase 1 fix notes.
- `dist/gemma-village-phase1-sim-run-log.txt`: simulated two-day run log.
- `dist/gemma-village-phase1-prompt-action.txt`: exact Day 1 06:00 action prompt.
- `dist/gemma-village-phase1-prompt-journal.txt`: exact Day 1 21:00 journal prompt.
- `dist/gemma-village-phase1-prompt-action-day2.txt`: Day 2 action prompt with journal memory.
- `dist/round9-fuzzy-comparison.txt`: round 9 scripted TEST-world comparison, synonym table, and native vs fuzzy seed frame samples.
- `dist/round10-update-voice-comparison.txt`: round 10 scripted TEST-world comparison, transformation rules, seed frames, and first three updates for all three update voices.
- `dist/phase2a-sample-run-log.txt`: Phase 2A scripted TEST-world sample log in the new four-section format.
- `dist/phase2a-roundtrip.txt`: Phase 2A creation values, save/reopen/lock check, seed frame, and compression frame.
- `dist/phase2a-ui-fix-first-person-sample.txt`: UI fix round scripted first-person TEST-world run, updates, and post-journal seed/compression frames with `Earlier you wrote:`.
- `dist/phase2a-ui-fix-report.md`: UI fix round notes, test arithmetic, and APK metadata.
- `dist/phase2a-round-sample.txt`: follow-up fix round scripted first-person TEST-world run showing rest refusal above energy 50, first-person updates, and `Earlier you wrote:` journal framing.
- `dist/phase2a-round-report.md`: follow-up fix round notes (crash cause, threshold table, test arithmetic and failure classification, APK metadata).
- `dist/phase2a-log-cleanup-sample.txt`: 60-round scripted TEST-world exported log after log cleanup (974 lines, 73,453 bytes).
- `dist/phase2a-log-cleanup-report.md`: log cleanup notes (removed diagnostics, section 4 format, sample line counts, test arithmetic).
- `dist/phase2a-perception-rain-sample.txt`: TEST-world sample with distance-band look lines, rain look text at the shelter roof, in woods, and in the open meadow, cover alerts, and sleep arithmetic.
- `dist/phase2a-perception-rain-report.md`: perception/rain round notes (distance bands, exposure table, cover alerts, sample look results, test arithmetic, APK metadata).

Phase 2A follow-up fix round (before 2B):

- Body parameter editing crash fixed: threshold edits now use safe clamped setters in `BodyRuleConfig`, and the UI builds edited copies inside `runCatching`. Changing threshold fields (for example backspacing `70` to `7`) no longer crashes.
- Energy thresholds recalibrated: tired `<= 50` (was 70), heavy `<= 28`, very heavy `<= 10`, spent `0`, rested `51..100`. All defaults stay editable, `configVersion = 4`.
- Rest and sleep are refused while energy is above the editable threshold (default 50) with the plain sensation `Your body will not settle.` (`My body will not settle.` in first person). The refusal has no effort cost and counts as a physics refusal for time: first refusal free, the next consecutive refusal advances 15 minutes.
- Nap verb removed from the stable action set, fuzzy synonyms and prompt verb list, rules, and body parameters; `rest` and `sleep` remain, a spent rest becomes a long rest, and `nap` is an excluded legacy verb.
- Resident-facing wording: `strength` becomes `energy`; ALL-CAPS headers become title case (`Right now`, `You wrote down`, `How things work`, `How you act`, `Result`, `Alerts`, `Since you last remembered`, `Where you are`, `What you see`, and first-person variants).
- Prompt builder previews, compact toggles/sliders, all three update voices, and the `Earlier you wrote:` journal framing are kept from the previous fix rounds.
- Version `0.2.8-phase2a-fix` (`versionCode = 11`).

Log cleanup:

- Exported run logs no longer contain adapter diagnostics: no raw stream chunks, callback timestamps, role sequences, engine token counts, context token tails, sampler dumps, or per-attempt plumbing. Whole replies and attempt records stay in the database.
- Section 4 prints the full exact prompt once at each seed and compression reseed, then only the new environment update/alerts text for that round. Per round it shows prompt text, chain of thought, actual output, world-state change/action taken, and duration in milliseconds. A failed round is one plain line: `Failed: <what failed> | attempts <n>`.
- Sections 1-3 keep their layout; section 1 drops the two header lines that advertised the removed diagnostics, and the summary lists conversation frame counts instead of runtime context token totals.
- Acceptance sample: `dist/phase2a-log-cleanup-sample.txt` is a 60-round scripted TEST-world run with **974 lines** (73,453 bytes; section 4 is 818 lines), with one forced failed round and no diagnostic text. Core tests: **188 total, 188 passed, 0 failed, 0 skipped**. See `dist/phase2a-log-cleanup-report.md`.

Perception and rain exposure:

- Sight radius defaults to 15 tiles and stays editable (1..16 in the creation UI). Look results use four distance bands with no tile counts: `at your feet` (reach), `a few steps away` (2-4 tiles), `a short distance away` (5-9 tiles), and `further away` (10-15 tiles). Things read with plain names and bands only, like `A berry bush south-east, a short distance away.`; woods, shore, water, and bridge landmarks use the same bands. Internal ids such as `loose_stone_4` never appear in prompts or the observer perception summary. Remembered and known places beyond sight keep the older walk words (`a short walk`, `a walk`, `a long walk`). Both voices and native/fuzzy formats keep the same bands.
- Rain extra effort, sleep recovery loss, and wet health loss apply only when she is actually exposed (open ground). Under the shelter roof or under tree cover in the woods there is no rain extra depletion. One rain sleep quarter: base +4, outdoor -1, wet -2 only in the open, and wet health -1 only in the open at an hour start. Perception and weather alerts match: `Rain falls outside the dry shelter.` / `Rain falls through the branches.` / `You feel rain on your skin.` and the same for snow.
- Cover is a threshold alert. Entering the shelter or woods during rain or snow queues `The rain no longer falls on your skin.` (or snow); leaving cover into rain or snow queues `Rain falls on your skin.` (or snow). Same-cover moves produce no alert. Both voices deliver the alert through the normal environment update.
- Tests: `PerceptionRainCoverTest` covers band boundaries (0/1, 2/4, 5/9, 10/15, out at 16), editable sight radius, landmark and voice/format output, rain walk/take/sleep arithmetic at the shelter, woods, and open meadow, enter/leave cover in rain and snow, and perception text. Core suite: **194 total, 194 passed, 0 failed, 0 errors, 0 skipped**. Sample: `dist/phase2a-perception-rain-sample.txt`. Report: `dist/phase2a-perception-rain-report.md`.
- Version `0.2.9-perception-rain` (`versionCode = 12`).

World generation cleanup, editable refusal text, and saved body defaults:

- Woods are seeded solid blob clusters (one primary blob plus overlapping radius-grown lobes), not per-tile noise. Each island keeps open meadow, solid contiguous woods, a shore ring, and water. Meadow clearings are carved inside the main woods. The forest island has one solid woods blob. The whole 11x11 shelter clearing is forced to meadow.
- Generated resources keep the 5-tile shelter clearance and 3-tile minimum spacing, spread across the reachable main island by farthest-point placement.
- `WorldSnapshotGeneratorTest` covers terrain zones, contiguous main woods (one 4-neighbor component), no tiny woods fragments, interior meadow clearings, and the clear shelter across seeds.
- Body parameters make the rest refusal text editable (`refusal.rest`); blank uses the default `You have too much energy to rest.`. Body parameters include **Save as my defaults**, **Reset to my defaults**, and **Reset body parameters to factory defaults**. Saved defaults persist app-private JSON and apply to new worlds only; all sensation/refusal texts round-trip with the rest of the body settings.
- World generation places fallen stick ground items with the same counts as the old wood nodes. Look shows `- A fallen stick at your feet.`; take, combine, and examine use the plain name directly. Old TEST worlds convert legacy wood nodes to fallen stick ground items on load.
- Observer map resource and resident dots are smaller; fallen stick ground items use the wood dot color.
- Version `0.3.11-world-gen-cleanup` (`versionCode = 24`). Core suite 240/240 passed; app suite 4/4 passed; total 244/244.

Prompt/perception and bug batch 1:

- Prompt builder now has six separate editable sections with include toggles: name (from Model parameters, shown at top), world rules, energy explanation, hunger explanation, journal prompt, and autonomy/no-user line (default OFF). Presets: Default, Autonomous, and No action journal. Presets set section values/toggles and body toggles; every field remains editable after applying. `write_journal` is a normal toggleable action verb, not locked on. Legacy prompt fields stay readable, and the prompt panel shows the assembled live seed preview.
- `look_around` is removed from tools, fuzzy parsing, prompts, and bench models. Every awake seed/update carries ambient perception under `Perception`: place, light/weather, and visible things in distance bands, with no internal IDs, counts, or tile numbers. Sleeping turns carry no perception, and compression turns carry no perception or tools.
- Compression/journal turns are plain text only. The final line is exactly `write something`; replies are saved verbatim (no trim or truncation, newlines kept), and tool calls never execute. Blank or tool-call-only replies retry a bounded number of times, then fail with no time advance, no slot consumption, and no conversation seed. Failed journal entries stay pending.
- Observer stop (`END_STOP_TURN`) consumes no slot, marks no events seen, advances no last slot/clock, and does not reset the failure tracker. `RefusalOffers.decide` matches offer tool plus target/arguments; a different target declines and lets her call run.
- `CarryRules.removeCarried` normalizes pack removal IDs and only decrements the hand when the normalized hand item matches; removing a missing pack item keeps the hand tool. Answering sleep/collapse: `completeSleep` never claims a wake while still asleep, and zero-recovery collapse still wakes. `check_body` settled text is exactly `You feel fine.`; threshold alerts fire only on crossing or worsening.
- World creation runs additive `reply_delay_ms` and `update_voice` column checks for both living and test databases before insert; read paths never migrate an existing living database. World sliders use `rememberUpdatedState` so one slider edit never reverts another. Test worlds only; living world seed 3 was not touched.
- Version `0.3.12-prompt-perception-fixes` (`versionCode = 25`). Core suite 255/255 passed; app suite 6/6 passed; total 261/261, 0 failures, 0 errors, 0 skipped.

Context trim batch (2026-12-30, `0.4.1-context-trim`, `versionCode = 27`):

- Perception delta: the seed frame carries full perception (place, light/weather, visible things). Later awake updates carry only changed perception lines (weather, animal movement, new things in sight) or no perception layer when nothing changed. After `walk_to`, `place`, or `put_in_ground` the next update sends the full scene again. Refusal and information rounds (`check_body`, `check_pack`, `examine`, physics refusals, fuzzy no-ops) send only the result, with no perception re-append. State fields `lastPerception`, `perceptionDirty`, and `resultOnlyNextUpdate` are defaulted; no migration.
- Replay trim: saved thoughts strip repeated identity/system echoes (`You are <name>`, `Your name is <name>`, section headers, and rule lines) before a conversation is rebuilt. Observer logs keep the full original thought. `ReplayTrim.trimThought` in `GenerationDiagnostics.kt`; `ConversationTranscript.commit` stores the trimmed thought channel.
- Context guard: the fixed every-24-replies compression is replaced by a token guard at 70% of the effective context budget (`WorldRules.contextGuardLimit`, capped so the output reserve fits). Each round estimates the next update, and `WorldRules.turnKindDue` starts a journal/compression round at the guard. Before-sleep journal (`pendingSleep`, after `compressionBeforeSleepTurns` awake replies) is kept; collapse wake and the periodic 24-reply rule no longer start a journal. `TurnLoop` refuses to send any prompt that would exceed the context budget and fails without consuming the slot, advancing time, or changing state.
- Regression tests in `ContextTrimTest`: 30-round refusal loop with the guard firing before overflow and a saved journal before reset; perception delta and walk/info/refusal behavior; replay trim; guard limit and no-send over budget. TEST worlds only; living-world seed 3 was not touched.
- Version `0.4.1-context-trim` (`versionCode = 27`). Core suite 266/266 passed; app suite 6/6 passed; total 272/272, 0 failures, 0 errors, 0 skipped.

Perception and fallback fix batch (2026-12-30, `0.4.2-perception-fallback`, `versionCode = 28`):

- Perception never shows internal ids: prompts, look results, and the observer perception summary use plain names and distance bands only (`loose stone east, a short distance away`, not `loose_stone_4`). Regression scans perception output for underscore ids.
- Native no-tool-call fallback: when a native reply has no tool call but has plain action text, `FuzzyActionParser` parses it with strict targets (the action must start the reply, the target must directly follow the verb with only short filler/count words, and the target must resolve in the current scene or pack). A successful fallback applies the action and saves the call; an unparseable reply retries with a rebuilt conversation whose update ends `Choose a tool to use.` Identical narrative action repeats therefore act on the first reply instead of looping three rounds to pause.
- Post-compression seed: the fresh seed after a journal entry ends with `Choose a tool to use.` (native), carries the new journal entry, and is not a journal frame.
- Regression tests in `PerceptionFallbackTest`; TEST worlds only.

APK builds are not committed to this repository (about 77 MB each). Build with `:app:assembleDebug`.

Island redesign and walk/burrow fix batch (2026-12-31, `0.4.3-island-walk-burrow`, `versionCode = 29`):

- TEST world island enlarged (64x64) from the sketch: sheer large rocks along the east with a dry start hole (`small hole in the rocks, dry`) and worn-ground clearing; a walkable path to the upper rocks vantage (`upper rocks`, larger sight radius 36); dense tree patches in the northwest with a small glade; a broken platform above an inlet hidden by trees until within 8 tiles; large open grassy area center/south; sandy shore west/south; worn ground paths; and a stream. Resource nodes keep 5-tile start clearance and 3-tile spacing.
- Resident-facing names are exact: `dense patch of trees`, `small hole in the rocks, dry`, `sheer large rocks`, `large open grassy area`, `sandy area near water edge`, `platform above the water, missing middle`, `worn ground`, with no resident-facing `shelter` text.
- Walk rework: `walk_to` completes any visible/known target in one turn, spends 0 minutes, clears walking activity, and costs `ceil(tiles / 5)` energy clamped to 1..3 with no rain extra. Compass direction walk moves up to the effective sight radius (36 at the vantage). The 11-tile regression arrives in one turn with time unchanged and at most 3 energy spent.
- Burrow fix: perception phrases like `small burrow in the earth south-west` strip `in the earth` and distance/direction suffixes; aliases `small burrow` and `burrow openings` resolve; direction picks that burrow; far `examine` offers `Would you like to walk to it?` and accepts as a one-turn walk.
- Regression tests in `IslandWalkBurrowTest` and updated existing suites. Core suite 279/279 passed; app suite 6/6 passed; total 285/285, 0 failures, 0 errors, 0 skipped.
