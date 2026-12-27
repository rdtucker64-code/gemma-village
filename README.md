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

The living world (seed 3) is kept separate from test worlds and is not touched by tests.

## Build and test

Requires JDK 17 and Android SDK 36.

```sh
JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/android-sdk ./gradlew :core:test :app:assembleDebug
```

148 core JVM tests pass. Round 9 adds parser tests for synonyms, targets, counts, multi-action first-verb, no-verb/low-confidence refusal timing, and fuzzy journal text, plus fuzzy frame/header/diagnostics tests and the scripted two-mode comparison run. The Phase 1 exit test is a core JVM simulation on a TEST world (seed 7) with a scripted resident and text-form tool calls. The adapter diagnostics and retry-rebuild tests run on TEST worlds and scripted sessions; a scripted run forces two mid-window failures and proves each rebuilt conversation carries her prior tool calls and the run continues. The real LiteRT-LM empty-reply failure was not reproduced on Linux because the runtime and model file need the phone. One live test-world run with this build should capture the full callback sequence, roles, tokens, and sampler values for diagnosis.

## Documentation and artifacts

- `GEMMA_VILLAGE_PLAN.md`: full plan, phase gates, risks, and Phase 1 fix notes.
- `dist/gemma-village-phase1-sim-run-log.txt`: simulated two-day run log.
- `dist/gemma-village-phase1-prompt-action.txt`: exact Day 1 06:00 action prompt.
- `dist/gemma-village-phase1-prompt-journal.txt`: exact Day 1 21:00 journal prompt.
- `dist/gemma-village-phase1-prompt-action-day2.txt`: Day 2 action prompt with journal memory.
- `dist/round9-fuzzy-comparison.txt`: round 9 scripted TEST-world comparison, synonym table, and native vs fuzzy seed frame samples.

APK builds are not committed to this repository (about 77 MB each). Build with `:app:assembleDebug`.
