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
- The order line is "Choose a tool to use." in seed and compression frames.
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
- Role-sequence problems also appear in the round warnings, and all diagnostics are stored whole in each attempt block of the run log.
- Physics refusals advance 0 in-world minutes for the first refusal in a row and 15 minutes for the second consecutive refusal, with no effort energy cost. An applied action or information-only reply resets the refusal streak. The free refusal count is stored in `BodyRuleConfig.maxConsecutiveFreeRefusals` (default 1).
- Export now saves the run log (.txt) and world backup (.json) directly to `Downloads/GemmaVillage` through MediaStore (Android 10+; app-specific Downloads folder on Android 8-9, no storage permission). The observer UI shows the saved path and filename. Share stays a separate button.

Round 9 fuzzy-text action format:

- World creation has an action-format choice: `Native tool calls` (current) or `Fuzzy text`. The choice is locked at creation and stored in `world_meta.action_format`, in the world record, and in the run-log header. Existing worlds and unknown stored values default to native tool calls. Version `0.2.4-round9-fuzzy` (`versionCode = 6`).
- Fuzzy text mode sends no tool declarations. The seed frame adds a plain-words `HOW YOU ACT` layer: it says she acts by writing what she does, lists the verbs as ordinary words (`look, check body, check pack, walk, take, eat, rest, nap, sleep, do nothing`, and `write journal` on journal turns), and has no schemas, JSON, or function language. The compression frame ends with `Write your journal entry in plain words in your reply.` The rules line says `Writing the same verb again...` instead of `Calling the same verb again...`.
- Environment updates in fuzzy mode arrive as plain text in a user turn, not as tool responses. Roles are: system frame once, then user/model turns. Native mode stays system frame then tool/model turns with no user role. LiteRT-LM 0.21.0 has no plain-text non-user non-tool envelope, so the user role is the reported choice for plain environment text; fuzzy mode has no tool-response pairing to break.
- LiteRT-LM 0.21.0 exposes no API that returns the rendered chat template text actually sent to the model. Both diagnostics and the run-log header say so and log the exact system instruction, replayed initial messages, outgoing message role/type, role sequence, and engine token count instead.
- `FuzzyActionParser` (core) reads the first recognized verb in the reply and maps synonyms (`grab`/`pick up` to `take`, `look around`/`see` to `look_around`, and so on; full table in `FuzzyActionParser.SYNONYMS`). It resolves named known things and ids (`berry bush`, `berry_bush_2`, `fiber`, `wood`, `stone`, `shelter`) and carried item names for eating, and extracts counts from digits or number words (a numbered thing such as `berry bush 2` is a target index, not a count).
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
- Run log format: (1) World parameters header with all locked values; (2) all interruptions and their reasons (observer interventions, sleep wakes, turn end reasons); (3) turn-by-turn world log with what Gemma did and what changed; (4) verbose turn log with exact prompt, chain of thought, actual output, world-state change/action taken, and turn duration in milliseconds. Prompt text appears only in section 4. Export saves `.txt` to `Downloads/GemmaVillage` and shows the saved path and filename; Share stays a separate button. Tab labels stay on one line.
- Scripted TEST-world sample log with non-default creation values: `dist/phase2a-sample-run-log.txt`. Creation-value save/reopen/lock check: `dist/phase2a-roundtrip.txt`.

Phase 2A UI fix round:

- Update voice picker: all three voices show as wrapping small buttons, so `First-person sensation` is always visible on a narrow phone screen. First-person updates, trigger, and compression question are covered by the scripted first-person TEST run.
- World and body parameters use compact label + small field items arranged in wrapping rows. Each food item shows its safe-to-eat toggle with hunger and health delta directly underneath; each weather weight sits directly under its label; sliders, choices, toggles, and sensation text follow the same compact pattern. No full-width text boxes.
- Prompt builder fields (seed frame text, order line, journal question, journal honesty line, trigger text) show the actual current text, or the actual built-in default text (including the full generated seed frame for the current seed and settings), in full with small text and an Edit button. Edit opens the text editor pre-filled with that exact text, so small changes can be made to the real default. Saving the unchanged default text stores blank, so the field keeps following the built-in default.
- The menu `Advanced model` is renamed to `Prompt builder`.
- Journal entries returned to her context in seed and compression frames are marked as past: each entry appears under `Earlier you wrote:` with a bullet. The journal layer never uses goal, task, or instruction wording. Observer log text is unchanged.
- Version `0.2.7-phase2a-ui-fix` (`versionCode = 10`, addendum r2). Sample first-person run with journal framing: `dist/phase2a-ui-fix-first-person-sample.txt`. Round notes: `dist/phase2a-ui-fix-report.md`.

The living world (seed 3) is kept separate from test worlds and is not touched by tests.

## Build and test

Requires JDK 17 and Android SDK 36.

```sh
JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/android-sdk ./gradlew :core:test :app:assembleDebug
```

182 core JVM tests pass. The Phase 2A UI fix round adds 3 tests (voice label list, scripted first-person TEST run with `Earlier you wrote:` journal framing and observer-log check, and per-entry marker check in seed/compression frames) and updates 1 existing journal-layout assertion (`ResidentPromptsTest` compression frame) to the new past-tense journal marker. `ResidentVoiceTest` now lists the fixed `Earlier you wrote:` label as an allowed line in the first-person leftover audit. No tests were deleted. Phase 2A adds world generation config tests (defaults, weather parity, renames in text and fuzzy parsing, food rules, multipliers, pacing, body text, 2B storage), prompt config tests (overrides, ordered verbs, hidden verbs, save/reset JSON), and the scripted non-default TEST run with the new log format and save/reopen check. Round 10 adds voice transformation tests for update, alert, look, refusal, wake, trigger, and compression, native/fuzzy turn-loop voice delivery, metadata/backup voice persistence, run-log header voice and observer-voice checks, and the scripted three-voice comparison run. Round 9 adds parser tests for synonyms, targets, counts, multi-action first-verb, no-verb/low-confidence refusal timing, and fuzzy journal text, plus fuzzy frame/header/diagnostics tests and the scripted two-mode comparison run. The Phase 1 exit test is a core JVM simulation on a TEST world (seed 7) with a scripted resident and text-form tool calls. The adapter diagnostics and retry-rebuild tests run on TEST worlds and scripted sessions; a scripted run forces two mid-window failures and proves each rebuilt conversation carries her prior tool calls and the run continues. The real LiteRT-LM empty-reply failure was not reproduced on Linux because the runtime and model file need the phone. One live test-world run with this build should capture the full callback sequence, roles, tokens, and sampler values for diagnosis.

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

Phase 2A follow-up fix round (before 2B):

- Body parameter editing crash fixed: threshold edits now use safe clamped setters in `BodyRuleConfig`, and the UI builds edited copies inside `runCatching`. Changing threshold fields (for example backspacing `70` to `7`) no longer crashes.
- Energy thresholds recalibrated: tired `<= 50` (was 70), heavy `<= 28`, very heavy `<= 10`, spent `0`, rested `51..100`. All defaults stay editable, `configVersion = 4`.
- Rest and sleep are refused while energy is above the editable threshold (default 50) with the plain sensation `Your body will not settle.` (`My body will not settle.` in first person). The refusal has no effort cost and counts as a physics refusal for time: first refusal free, the next consecutive refusal advances 15 minutes.
- Nap verb removed from the stable action set, fuzzy synonyms and prompt verb list, rules, and body parameters; `rest` and `sleep` remain, a spent rest becomes a long rest, and `nap` is an excluded legacy verb.
- Resident-facing wording: `strength` becomes `energy`; ALL-CAPS headers become title case (`Right now`, `You wrote down`, `How things work`, `How you act`, `Result`, `Alerts`, `Since you last remembered`, `Where you are`, `What you see`, and first-person variants).
- Prompt builder previews, compact toggles/sliders, all three update voices, and the `Earlier you wrote:` journal framing are kept from the previous fix rounds.
- Version `0.2.8-phase2a-fix` (`versionCode = 11`).

APK builds are not committed to this repository (about 77 MB each). Build with `:app:assembleDebug`.
