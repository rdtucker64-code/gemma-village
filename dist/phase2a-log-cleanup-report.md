# Gemma Village log cleanup

Verified on TEST worlds only (core JVM scripted runs). Nothing was installed on any phone. Seed 3 was not touched.

## 1. Adapter diagnostics removed from exported logs

`RunLogExporter` no longer writes adapter or per-attempt plumbing to the exported `.txt` log:

- no raw stream chunks or callback timestamps (`onMessage`, `onDone`, `onError` sequence, `+104 ms` lines);
- no role-sequence checks, conversation rebuild notes, engine token counts, context token tails, or sampler/thinking/max-output dumps;
- no per-attempt `Attempts:` blocks, raw output blocks, finish reason, token layer dumps, context token totals, or runtime token counts;
- no role labels on the seed trigger line; it now reads `Trigger sent: <text>`.

The full attempt records and whole replies are still saved in the database (`AttemptLogText`, round attempt columns, diagnostics and raw output). Only the export is cleaned. Readable loop flags (for example `possible loop: ...` and prompt budget warnings) stay; per-attempt retry and role/sampler warnings are filtered out of the export.

Sections 1-3 keep their format. Two header lines in section 1 that advertised the removed diagnostics (`each Attempt logs...` and `Adapter diagnostics: ...`) are removed or trimmed, because those diagnostics are no longer in the export. The summary now reports `Conversation frames` counts instead of runtime context token totals.

## 2. Section 4 format

Section 4 prints the full exact prompt at each seed and each compression reseed (plus the first trigger message). Later update rounds print only the new environment update/alerts text that was sent that round. No update round repeats the seed rules, order line, or journal layer.

Each normal round shows: prompt text, chain of thought, actual output, world-state change/action taken (with world result or refusal), duration in milliseconds, body and perception summary, clock/time advanced, and journal entries or readable warnings when present.

A failed round (`status = FAILED`) is one plain line under its round heading:

```
==== ROUND 10 ====
Failed: no_tool_call | model replied without a tool call | attempts 3
```

## Sample exported log

Attached sample: `dist/phase2a-log-cleanup-sample.txt`

- Scripted TEST-world run: `test_village`, kind TEST, seed 7, 60 rounds (3 seed frames, 2 compression frames, 54 update rounds, 1 forced failed round with 3 attempts, 2 journal entries).
- Total: **974 lines**, 73,453 bytes.
- Section 4: 818 lines; sections 1-3: 22 + 62 + 62 lines; journals 4; summary 5.
- Sample contains no `Adapter diagnostics`, `Generation diagnostics`, `Attempts:`, `Attempt 1:`, `Raw LiteRT-LM`, `Role sequence`, `onDone`, `thinking tokens`, `output tokens`, `context seed`, `context total`, `Message tokens`, `Finish reason`, `Tokens: thinking`, `Raw model output`, `Raw output`, `Model text`, or old role-labelled trigger lines.
- Sample shows 3 `Prompt sent (seed system frame):`, 2 `Prompt sent (compression system frame):`, and 54 `Prompt sent (environment update):` labels. Every seed/compression label carries one full prompt; every update label carries only the new environment text.
- Example update round:

```
==== ROUND 2 ====
Clock: Day 1, 06:15 (slot 1) | action | COMPLETED | action_applied | time advanced 15 min
Duration: 1 ms
Body: Energy 100/100 | Hunger 30/100 | Health 90/100 | Perception: Time: Day 1, 06:15 (morning) | Weather: clear sky | Place: You are in a dry shelter in a meadow. Woods begin to the west. | Visible: berry bush at your feet (berry_bush_1), fiber plant at your feet (fiber_plant_1), loose stone at your feet (loose_stone_1), wood pile at your feet (wood_pile_1), fiber plant south-east (fiber_plant_4)
Prompt sent (environment update):
Result
You stay still. Nothing happens.
Chain of thought: I keep still and listen.
Actual output: I stay still.
World-state change / action taken:
Action taken: do_nothing
World result: You stay still. Nothing happens.
```

A 60-round run is 974 lines (well under a thousand), not tens of thousands.

## Tests

Core suite final run (`:core:test`, JVM, offline): **total 188, passed 188, failed 0, errors 0, skipped 0**.
App: `:app:compileDebugKotlin` passes. No app unit test sources exist; UI was not viewed on a device.

Changes:
- New `LogCleanupSampleTest`: runs 60 scripted TEST rounds through `TurnLoop` (including one failed round), builds the exported log, writes `build/reports/phase2a-log-cleanup-sample.txt`, checks line count, prompt label counts, update-only text, one-line failed round, and absence of diagnostic text.
- Updated `RunLogExporterTest`, `Phase1ExitSimulationTest`, and `Phase2ALogAndRoundTripTest` for the cleaned export format. No test methods were deleted.
- Database-side diagnostic tests (`GenerationDiagnosticsTest`, `AttemptLogText` round-trip tests) stay unchanged and passing, proving whole-reply saving stays in the database.

Failure classification: final run has 0 failures. Development failures fixed before the final run were test expectations for the new format (role wording in section 1's action-format description, and changed body/perception line layout).

## Confirmations

- No APK was installed by me on any phone.
- Seed 3 / living world was not touched. No `*.db` files exist in this workspace; all runs and tests use TEST worlds only.
- No APK was rebuilt for this core export-only cleanup; the existing `0.2.8-phase2a-fix` debug APK is unchanged.
