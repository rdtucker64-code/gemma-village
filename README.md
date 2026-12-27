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

The living world (seed 3) is kept separate from test worlds and is not touched by tests.

## Build and test

Requires JDK 17 and Android SDK 36.

```sh
JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/android-sdk ./gradlew :core:test :app:assembleDebug
```

136 core JVM tests pass. The Phase 1 exit test is a core JVM simulation on a TEST world (seed 7) with a scripted resident and text-form tool calls. The adapter diagnostics and retry-rebuild tests run on TEST worlds and scripted sessions; a scripted run forces two mid-window failures and proves each rebuilt conversation carries her prior tool calls and the run continues. The real LiteRT-LM empty-reply failure was not reproduced on Linux because the runtime and model file need the phone. One live test-world run with this build should capture the full callback sequence, roles, tokens, and sampler values for diagnosis.

## Documentation and artifacts

- `GEMMA_VILLAGE_PLAN.md`: full plan, phase gates, risks, and Phase 1 fix notes.
- `dist/gemma-village-phase1-sim-run-log.txt`: simulated two-day run log.
- `dist/gemma-village-phase1-prompt-action.txt`: exact Day 1 06:00 action prompt.
- `dist/gemma-village-phase1-prompt-journal.txt`: exact Day 1 21:00 journal prompt.
- `dist/gemma-village-phase1-prompt-action-day2.txt`: Day 2 action prompt with journal memory.

APK builds are not committed to this repository (about 77 MB each). Build with `:app:assembleDebug`.
