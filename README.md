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

The living world (seed 3) is kept separate from test worlds and is not touched by tests.

## Build and test

Requires JDK 17 and Android SDK 36.

```sh
JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/android-sdk ./gradlew :core:test :app:assembleDebug
```

130 core JVM tests pass. The Phase 1 exit test is a core JVM simulation on a TEST world (seed 7) with a scripted resident and text-form tool calls. It was not run on a phone with a real LiteRT-LM model in this repository snapshot.

## Documentation and artifacts

- `GEMMA_VILLAGE_PLAN.md`: full plan, phase gates, risks, and Phase 1 fix notes.
- `dist/gemma-village-phase1-sim-run-log.txt`: simulated two-day run log.
- `dist/gemma-village-phase1-prompt-action.txt`: exact Day 1 06:00 action prompt.
- `dist/gemma-village-phase1-prompt-journal.txt`: exact Day 1 21:00 journal prompt.
- `dist/gemma-village-phase1-prompt-action-day2.txt`: Day 2 action prompt with journal memory.

APK builds are not committed to this repository (about 77 MB each). Build with `:app:assembleDebug`.
