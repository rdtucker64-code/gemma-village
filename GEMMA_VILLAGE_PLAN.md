# Gemma Village — Build Plan

**Status:** updated 2026-12-26 after the Phase 0 bench results and the hourly clock ruling. Phase 0 code is aligned with the v1 tool surface and its bench results are recorded below. Phase 1 code is built: 100 desktop tests pass and the debug APK compiles. Samsung Galaxy S24 device checks for Phase 1 (install, live run, UI views, 12-minute real day) are still pending (see “Phase 1 progress”).

**Scope:** a new, separate Android app. It shares no code, database, package name, or prompts with The Council/campfire. That project is not touched.

**Choices fixed for v1:** the target phone is a Samsung Galaxy S24 with 8 GB RAM. The Phase 0 bench on the S24 chose LiteRT native tool calls as the action format (text lines as fallback only); Gemma 4 E2B abliterated (`gemma4-e2b-abliterated`) as the baseline live model (90.5% valid first actions, about 1 s turns, thermal light; official E2B scored 92.9% but the ruling is abliterated); and E4B as a stretch experiment only (thermal severe). Qwen 0.6B is too small for the tool format; cross-family comparison waits for 1.7B-class results. The app downloads models from Hugging Face through a built-in Model Shelf so different model sizes can be tested; two residents; no skill progression; a 256×256 tile world; the world is observer-only: Ryan has no avatar and no presence in the world, always sees the map and full public log, and can read all resident journals and chain of thought in a read-only observer window; journals are private from other residents only, and no prompt says they are private from everyone; his only interventions are pause world, stop one resident turn, stop the simulation, and resume, each logged with a reason; observer access never feeds back to residents; an explicit `share_journal` verb for resident-to-resident or public sharing. Abliterated Gemma variants are first-class pinned shelf entries, not an import side door. The shelf and engine use one LiteRT-LM loading path for Gemma and non-Gemma models, so models such as Qwen3 1.7B and Llama 3.2 1B can be compared in new worlds with the same seed. Phenomenon names and body-rule toggles are stored configuration, never hardcoded constants. Residents can name themselves with an explicit tool call. Every awake action prompt ends with the fixed line “Call exactly one tool now.”, and only the tools that act in that turn are offered (prompt fix 2026-12-26). The journal question is exactly “What happened today, and what do you want to remember?” and stays neutral: no “what did you learn” or goals wording now or later without a new ruling. The clock is hourly: one sandbox hour is 30 real seconds, one action per hour while awake, 16–18 actions on a usual day. There is no forced sleep: at zero energy effort verbs fail with descriptive physics, while rest, sleep, talk_to, and write_journal always work. Debug fast clocks run only on separate test worlds and databases. The tool surface is generic: verbs describe what a body does, not why (`take`, `combine`, `place`, `put_in_ground`); `place` covers building and repair, and surface changes go through `combine`. No goal, help, teach, drink, build, repair, or decorate verb exists, there is no thirst stat, and perception and self replies only describe.

**Runtime checked on 2026-12-24:** Google now recommends LiteRT-LM for on-device Android models. The older MediaPipe LLM Inference API is in maintenance mode. LiteRT-LM supports Gemma 4 E2B (about 2.48 GB generic bundle, about 3.21 GB Tensor G5 bundle) and E4B (about 3.49 GB), and Gemma 4 has native tool calling. The shelf also carries abliterated Gemma 4 E2B and E4B builds and Qwen3 entries, with Llama 3.2 1B through a licence-gated import. The Google sample for Gemma 4 E2B uses one fresh conversation per request and turns off automatic tool execution so the app can validate each call. See “Runtime notes” at the end.

### Phase 0 progress (2026-12-24)

**Built**
- A standalone Gradle project with `:core` (plain Kotlin) and `:app` (Android, Compose, LiteRT-LM 0.21.0). Package `com.gemmavillage.app`. Gradle wrapper is included.
- The pinned shelf catalog with 8 entries: official Gemma 4 E2B (Tensor G5 and generic), official E4B, abliterated E2B and E4B, Qwen3 1.7B, Qwen3 0.6B, and gated Llama 3.2 1B. Public URLs resolve at the pinned commits to the exact pinned byte sizes; the Llama URL returns 401 and uses the licence plus import path.
- One resumable downloader (pause, resume with HTTP Range, cancel, redirects), byte-size and SHA-256 verification, 1 GB storage headroom, the import path for gated files, and the same checks for every family and variant.
- Model Shelf screen and Bench screen. The bench runs 42 fixed cases in native tool-call format or `verb key=value` text format against the fake model (debug demo) or a real installed model. The LiteRT-LM adapter builds a fresh conversation per case, sets `automaticToolCalling = false`, disables thinking, and records load time, turn time, peak memory, battery temperature, thermal status, and decode tokens per second when the runtime reports it.
- `WorldConfig` with phenomenon-name overrides and energy/hunger toggles, plus the prompt skeleton with the allowlist and the exact morning question “What do you do?”.

**Checked here**
- `./gradlew :core:test` passes: 30 tests, covering catalog pins, hashes, imports, resumable download (local HTTP server), config and prompt rules, and bench scoring.
- `./gradlew :app:assembleDebug` passes and produces `app/build/outputs/apk/debug/app-debug.apk`.

**Bench results reported from the Galaxy S24 (2026-12-26)**
- Native LiteRT tool calls beat text lines in every pairing. Action format: native tool calls; text lines are a fallback only.
- Gemma 4 E2B abliterated (`gemma4-e2b-abliterated`): 90.5% valid first actions, about 1 s turns, thermal status light. This is the baseline for live worlds.
- Official Gemma 4 E2B (`gemma4-e2b`): 92.9% valid first actions. The ruling chose abliterated as the baseline; official E2B stays as a fallback entry.
- E4B (official and abliterated): thermal status severe on the S24. Stretch experiment only.
- Qwen 0.6B: too small for the tool format; shelf entry only. Cross-family comparison waits for 1.7B-class results (Qwen3 1.7B is on the shelf for that).
- Raw per-model numbers (memory, battery temperature, RAM headroom, CPU runs) are still to be written into this file.

**Still needs the Samsung Galaxy S24 (8 GB RAM)**
- Shelf checks that remain: view the shelf screens, pause and resume a download mid-file, confirm the final SHA-256, test a wrong file through import, and check free-space blocking.
- Phase 1 checks: install the Phase 1 APK and run the real 12-minute day (see “Phase 1 progress”).

**Known Phase 0 limits**
- Downloads run while the app process is alive. A foreground download notification/service is not in this first cut; a partial file is kept and resumes after relaunch.
- Phase 0 code aligned on 2026-12-26: the bench tool list now uses the v1 verbs (`take` replaces `gather` and `collect_water`; names, parameters, and descriptions come from one v1 catalog); journal wording says only that other residents cannot read it; the old Pixel 10 note is gone; the default live model is `gemma4-e2b-abliterated`.
- No world, resident, or journal code existed in Phase 0; that is Phase 1.

---

## 1. Fixed rules and how the app enforces them

The rulings in section 2 of the design doc are the foundation. They are not options.

| Ruling | How the app enforces it |
|---|---|
| No seeded goals or personalities | The prompt builder accepts only these sections: world rules, body rules, tool list, current perception, and the resident's own journal. It has no persona or goal fields. No goal verb exists: `set_goal`, `review_goals`, and `plan_tomorrow` are not in the first worlds or in v1. The engine never creates, stores, or prompts for goals. Goals are read by the observer from what residents do and write in journals. A resident starts with a neutral placeholder name and can change it only with its own `choose_name` tool call. The engine never assigns a name, pronoun set, or trait. |
| Generic tool surface | Every verb names what a body does, not why (for example `take`, `combine`, `place`, `put_in_ground`). No verb seeds a goal, cooperation, or a genre of life. Failure replies give physics facts only. Perception and self replies describe what is there; they never advise, rate, or suggest. The full v1 verb list is in section 2. |
| Journals private from other residents | Journals live in a separate store, private from other residents only. The owner, the journal writer, and the read-only observer window can read them. The observer can also read every resident's chain of thought. Journal and thought text never appear in another resident's prompt, the public log, shared copies without `share_journal`, crash reports, or Android logs. Observer access never feeds back to residents and changes no state. No prompt or tool description tells a resident its journal is private from everyone or unread; it says only that other residents cannot read it. `share_journal` creates a snapshot copy for a named resident or for the public. The original stays private from other residents, and later entries never enter the copy. |
| Consent (resident to resident) | A request to another resident (`invite`, `give`) changes nothing until the other resident accepts. `decline` blocks it. Silence or timeout is not consent. Residents can start contact with each other. The world is observer-only; Ryan does not enter the world. |
| Gentle stakes, no death or injury | No code path can kill, injure, or starve a resident. Energy at zero means tired. Rest and sleep still work at zero and restore energy. Health has a hard floor and never blocks an action. Bad weather, failed crops, and storm damage give facts and a way to recover. Trying to eat anything has a mild result: a bad item costs a little time or energy and gives a fact, never injury. There is no thirst stat and no `drink` verb. |
| Ryan is an observer with welfare stop only | Ryan has no avatar, no position, and no talk, gift, invite, or advice. He cannot edit, spawn, teleport, or force a resident action. His only interventions are pause world, stop one resident turn, stop the whole simulation, and resume. Each pause, stop, or resume requires a reason and is logged with time, action, turn ID, and reason. Pause and stop change no world state beyond halting work. The observer window is read-only for the world. It shows the map, the public log, all journals, and chain of thought, and what it shows never enters a prompt or public log. |
| Finite resources | Every resource node has a stored amount and, where allowed, a regrow time. A tool can remove only what is there. Nearby stock is generous; far-side stock is richer. A ledger test proves stock never goes below zero. |
| App owns truth; model proposes | The app's database is the only source of truth. A resident response that only describes an action changes nothing. A state change happens only after a tool call passes validation, inside one database transaction, and adds a public event. |
| Bounded reflection | Fixed caps apply to every model call. Journal writing is one bounded turn in the evening. Weekly self-summary is one bounded turn every seven world days. Summary and dream prompts have no tools. Chain of thought (the model's reasoning text) is saved for the observer window only, within a stored per-turn cap, and never enters a prompt, the public log, or resident memory. There is no self-review loop. |
| Model neutrality and comparison | Each shelf entry stores a family (Gemma, Qwen, Llama, or other) and a variant (official, abliterated, or other). Abliterated Gemma variants are first-class pinned entries. Official and abliterated entries, Gemma and non-Gemma, all pass through the same byte-size check, SHA-256 check, storage check, and LiteRT-LM loading path. Both residents in one world use the same model, backend, and action format. Model comparison uses the bench and new worlds with the same seed. |
| Experimental controls are configuration | Resident-facing phenomenon names (for example, the word used for rain) and body-rule toggles (energy on or off, hunger on or off) live in a stored, versioned world config. Defaults reproduce the baseline rules. No prompt, rule, or UI hardcodes these names or switches. |

The section 10 exclusion list also stays out: death, aging, injury or illness, reproduction, model-upgrade identity handling, diffusion art, currency, combat, secret thought logs (thoughts are visible only to the observer and never feed back to residents), seeded goals or personalities, and god-mode tools.

---

## 2. Technical shape

- **New standalone Android project.** Kotlin, Jetpack Compose for screens, and a custom 2D Canvas tile view for the map. No game engine. The map needs state and drawing, not physics.
- **Two modules.**
  - `:core` is plain Kotlin. It holds the clock, world state, rules, tool checks, prompt builder, memory, and journal access rules. It has no Android imports, so most tests run on a desktop.
  - `:app` is the Android shell. It holds Compose UI, the map view, SQLite storage (built-in Android SQLiteOpenHelper, no Room), the LiteRT-LM adapter, the foreground service, and backup files.
- **Database is the world.** SQLite with write-ahead logging and short transactions. Each turn and tool call has an ID so a retry after a crash cannot apply the same action twice. Autosave runs after every applied tool and at every slot end. Export makes one consistent snapshot. The living world lives in `village_living.db`; debug test worlds live in a separate `village_test.db` that cannot touch it.
- **One model engine, no shared chat memory.** One model instance serves all turns in a queue. Each turn gets a new conversation built only for that resident. Tool calls are returned to the app for manual execution and validation; the runtime does not run them. Chain-of-thought tokens, where the model produces them, are stored only in the observer-only record and shown in the observer window; they never enter a prompt, the public log, resident memory, or another resident's turn. GPU is the first backend, with CPU as a measured fallback. Both residents in one world use the same model bundle, backend, and action format.
- **Model files stay out of git.** The `.litertlm` files are downloaded on the phone through the Model Shelf. The app checks the pinned SHA-256 hash before loading.
- **Durable shared clock (hourly).** One world day has 24 hourly slots from 06:00 to 06:00. One sandbox hour is 30 real seconds, so one world day is still 12 real minutes. While awake, a resident gets one action turn per sandbox hour: the prompt ends with the fixed line “Call exactly one tool now.” in every slot. With two residents, both act in a fixed order in each hourly slot; the later resident sees the earlier action from that slot, and the earlier resident sees it in the next slot. A slow turn delays the next slot; slots never overlap. A pending turn always finishes before time moves on. See “Hourly clock and daily rhythm” below.
- **Catch-up is a named rule.** Phase 1 has no catch-up: pause stops the clock and the slot timer (resume schedules the next slot a full 30 real seconds later), and a gap after the process was dead runs the due slot once without replaying missed slots. A gap in a living run is logged as an intervention (`CLOCK_RESUMED_AFTER_GAP`) with a reason. Later phases add short-gap replay and deterministic long-gap catch-up with capped resident decision points. Catch-up never writes journal text and never invents goals. Exact limits are set in Phase 2 after timing measurements.
- **Background heartbeat.** A foreground service with a visible notification and a partial wake lock keeps the slot queue alive with the screen off. The notification shows only the world day and hour and has a Pause button while the world runs. The wake lock is released on pause and stop. If Android still stops it, the saved queue resumes on launch.

### Hourly clock and daily rhythm

Agreed on 2026-12-26 (replaces the four-round clock).

- **One sandbox hour = 30 real seconds at normal speed.** Slot 0 is day 1, 06:00. A world day is 24 hourly slots = 12 real minutes. The day number starts at 06:00; 00:00–05:59 is the night of the day that just ended.
- **One action per sandbox hour while awake.** Wake is 06:00. Action slots are 06:00 through 23:00, so a usual day has 16–18 action turns: sleep at 21:00 gives 16 turns, at 22:00 gives 17, at 23:00 gives 18. Every action prompt ends with “Call exactly one tool now.”.
- **No forced sleep.** There is no automatic bedtime. A sleep call from 21:00 on (or during 00:00–05:59) starts night sleep through to 06:00 and skips night turns while the clock keeps running at 30 real seconds per hour. A sleep call in 06:00–20:59 is a one-hour nap. If a resident stays awake past midnight, hourly turns continue and are logged; at zero energy, talking, journaling, and checking are still allowed.
- **Zero-energy body physics.** Effort verbs (`take`, `combine`, `place`, `put_in_ground`, `walk_to`, `eat`) fail at zero energy with descriptive physics (“Your arms will not lift.”, “Your legs will not carry you.”) and change nothing. Rest, sleep, talk_to, write_journal, and the check verbs always work. Rest restores energy, so there is no deadlock.
- **Zero-energy health cap.** After 3 consecutive awake hours at zero energy, each further awake hour at zero energy lowers health by 1, never below the floor of 25. Rest or sleep resets the streak.
- **Continue or switch.** The resident has one current activity (resting, walking, napping). The prompt states the fact and how mechanics work: call the same verb again to continue (`rest` again, `walk_to` again); any other verb ends the activity at the current position.
- **Walking** moves 8 tiles per sandbox hour along a 4-neighbour path and costs 1 energy per 2 tiles moved (minimum 1; rain adds 1). Longer walks span several slots as an activity.
- **Journal timing.** The journal turn fires when night sleep actually starts, not at a fixed hour. It asks exactly “What happened today, and what do you want to remember?” (neutral wording fixed; no “what did you learn” or goals wording without a new ruling). `write_journal` acts only in that turn, once per day, non-blank, max 1,200 characters.
- **Weather by hour.** Clear 06:00–17:59, rain 18:00–21:59, cold night 22:00–05:59.
- **Pause and gaps.** Pause stops the clock and slot timer; resume schedules the next slot a full 30 real seconds later with no banked slots. A living-world gap after a dead process is logged with a reason and runs the due slot once. Pauses, stops, resumes, and gaps are intervention records with reasons.
- **Fast clock is test-world only.** A debug test world uses 20 seconds per slot (8-minute day) in its own database (`village_test.db`) with a 1-second tick. The living world (`village_living.db`) refuses the fast clock in core clock code and in the repository. Tests, bench prompts, and markers never touch the living database.

**Hourly body numbers (`BodyRuleConfig`, stored and versioned):** start energy 80, hunger 30, health 90; hunger +2 per waking hour; night sleep +10 energy per hour (halved at hunger ≥ 90); rain −2 energy per sleep hour; cold night −2 energy per sleep hour; cold night sleeping outside home −1 health per hour (floor 25); nap +20 energy; rest +6 energy per hour (halved at hunger ≥ 90); walk 8 tiles per hour at 1 energy per 2 tiles (minimum 1); rain adds 1 energy to walk and take; take costs 1; a non-food eat costs 2 energy and the item stays; berries lower hunger by 15 and add 1 health; health floor 25; after 3 zero-energy awake hours, health −1 per further hour.

### Model Shelf and experiments

The app does not ship with a model. It has a Model Shelf that downloads public LiteRT-LM files from Hugging Face into app storage and lets Ryan test different model sizes.

| ID | Model | Family / variant | Hugging Face repo @ commit | File | Bytes | Role |
|---|---|---|---|---|---|---|
| `gemma4-e2b-g5` | Gemma 4 E2B IT, Tensor G5 | Gemma / official | `litert-community/gemma-4-E2B-it-litert-lm` @ `c6a1202` | `gemma-4-E2B-it_Google_Tensor_G5.litertlm` | 3,206,299,658 | Kept in the catalog for Google Tensor G5 phones; not a candidate on the Galaxy S24 (no Google Tensor G5 chip) |
| `gemma4-e2b` | Gemma 4 E2B IT | Gemma / official | same repo @ `c6a1202` | `gemma-4-E2B-it.litertlm` | 2,481,831,936 | Baseline model on the Galaxy S24; GPU first, CPU fallback |
| `gemma4-e4b` | Gemma 4 E4B IT | Gemma / official | `litert-community/gemma-4-E4B-it-litert-lm` @ `b36a480` | `gemma-4-E4B-it.litertlm` | 3,486,040,064 | Stretch experiment on the Galaxy S24 (8 GB RAM); check memory headroom before live worlds |
| `gemma4-e2b-abliterated` | Gemma 4 E2B IT abliterated | Gemma / abliterated | `csabag76/gemma-4-E2B-it-abliterated-litert-lm` @ `6e6d6e6` | `gemma-4-E2B-it-abliterated.litertlm` | 2,588,147,712 | Abliterated E2B; first-class entry |
| `gemma4-e4b-abliterated` | Gemma 4 E4B IT abliterated | Gemma / abliterated | `olekk/gemma-4-E4B-it-abliterated-litert-lm` @ `a4eeccc` | `gemma-4-E4B-it-abliterated.litertlm` | 3,659,530,240 | Abliterated E4B; first-class entry |
| `qwen3-1.7b` | Qwen3 1.7B, INT4 | Qwen / other | `litert-community/Qwen3-1.7B` @ `3e71fdc` | `Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm` | 977,184,032 | Cross-family comparison |
| `qwen3-0.6b` | Qwen3 0.6B, INT4 | Qwen / other | `litert-community/Qwen3-0.6B` @ `8d42ab5` | `Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm` | 343,490,560 | Smallest cross-family comparison |
| `llama3.2-1b` | Llama 3.2 1B, INT4 | Llama / other | `litert-community/Llama-3.2-1B` @ `fd0e16d` | `llama3_2_1b_mixed_int4_gpu.litertlm` | 963,903,488 | Gated: accept the Meta license, download from Hugging Face, then import into the shelf; same checks |

Full 40-character commits, SHA-256 hashes, and license links live in the catalog code and in “Runtime notes”. This table is pinned to the repository state on 2026-12-24.

- **Pinned files.** Each shelf entry stores the Hugging Face repo, a pinned commit, file name, byte size, license, and SHA-256. The app downloads from that commit, not from “latest main”.
- **First-class abliterated entries.** The abliterated Gemma 4 E2B and E4B builds are pinned shelf entries with the same byte-size check, SHA-256 check, storage check, load check, licence record, and download UI as the official entries. They are not an unverified import side door. I picked the csabag76 E2B and olekk E4B builds for the first catalog; more abliterated builds join as pinned catalog entries after the same checks.
- **Non-Gemma entries and comparison.** The Qwen3 entries are public and download directly. Llama 3.2 1B from `litert-community` is gated by Meta's licence: the app opens the licence page, explains the download, and accepts a user-downloaded file through import with the same size and SHA-256 check. No Hugging Face token is stored. Gemma, abliterated Gemma, Qwen, and Llama all use one catalog record and one LiteRT-LM loading path.
- **Per-model capabilities.** Each entry records native tool-call support (yes, no, or unknown), the backends it may use, context size, and whether thinking is enabled. Runtime thinking is disabled for every bench turn. In live worlds, thinking is on where the model supports it, with LiteRT-LM `ThinkingConfig(enableThinking=true, thinkingTokenBudget=512)`. Thinking tokens count toward the output cap, so the cap leaves room for the reply: 1024 tokens in an action round (512 thinking + 512 reply/call) and 1280 in the journal round (512 thinking + 768 reply). Chain of thought is stored observer-only and shown only in the observer window; the 512-token budget is the terminator for looping thought. The bench picks the action format for each model; a model that fails the bench stays out of live worlds.
- **Licences.** Official Gemma 4, both abliterated builds, and Qwen3 are Apache-2.0. Llama 3.2 1B uses the Llama 3.2 Community Licence. The older Gemma 2 2B LiteRT repo is gated and holds `.task` files for the maintenance-only MediaPipe runtime; it is not a shelf entry. A model without native tool calling uses the text action format.
- **Download flow.** HTTPS download with resume, pause, cancel, a progress notification, and a free-space check of file size plus 1 GB headroom. Wi-Fi is the default; mobile data is a switch. A hash mismatch deletes the bad file and shows a clear error.
- **Storage.** Models live in app-private storage, outside the world database. Delete removes the file. A world backup stores the model name, file hash, backend, and action format, but not the weights. On restore, the app asks for the matching model and offers its shelf entry.
- **One model in memory.** Close the old engine before loading a new one. Downloads run while the world is paused or between experiments, so network heat does not mix with a thermal test.
- **Fairness rule.** Both residents in one world use the same model bundle, backend, and action format. Changing the model for a living world is out of v1, because model-upgrade identity handling is out of v1.
- **Cross-model comparison.** Comparison is a core feature, not a side experiment. Compare models on the bench and in new worlds that share one seed and differ only in model entry, backend, or action format. A comparison world records its model ID, family, variant, file hash, seed, backend, and action format. The observer UI in Phase 2 shows bench results and world run records side by side so models can be compared. A world never switches model while it lives.
- **Bench.** A fixed prompt set, separate from resident prompts. It records model ID, family, variant, backend, action format, load time, tokens per second, turn time, peak memory, battery temperature, thermal status, valid-tool rate, and wrong-argument rate. Results stay on the phone.
- **Local import.** A user-downloaded `.litertlm` file from a known pinned catalog entry (for example the gated Llama 3.2 1B file) can be imported after the same byte-size, SHA-256, and load checks. A custom file enters only as a local experiment entry with its own recorded hash, family, variant “other”, and default text-format action handling. No Hugging Face token is stored.

### Initial body numbers (to tune in the slice)

- **Configuration first.** These numbers and switches live in a stored, versioned `BodyRuleConfig`, not in constants. `energyEnabled` and `hungerEnabled` can each be false. With energy off, actions cost no energy, energy never changes, and effort verbs never fail for tiredness. With hunger off, hunger stays fixed and has no effect. The health floor of 25 always applies. The UI toggles ship after v1; the rules read the config from Phase 0.
- **Energy, 0–100.** Effort verbs (`take`, `combine`, `place`, `put_in_ground`, `walk_to`, `eat`) cost energy. At 0 they fail with descriptive physics (“your arms won't lift”); rest, sleep, talk_to, write_journal, and check verbs still work, and rest restores energy. There is no forced sleep. After 3 consecutive awake hours at zero energy, further zero-energy awake hours lower health by 1 to the floor of 25; rest or sleep resets the streak.
- **Hunger, 0–100.** It rises by 2 each waking hour. Eating an item with the edible property lowers it; cooked food lowers it more than raw food. Trying to eat anything else is allowed: it gives a mild fact and costs a little time or energy, with no health loss, no injury, and no block on later actions. At the top, hunger weakens rest and sleep recovery, but it never causes starvation or death. Rest always gives a little energy, even with no food.
- **Thirst:** none in v1. There is no thirst stat and no `drink` verb. Water is taken and combined like any other thing.
- **Health, 0–100 with a hard floor of 25.** It is a comfort meter, not a damage meter. Food, rest, sleep, and warm dry shelter restore it. Cold, rain, and long hunger can lower it only to the floor. It never blocks a verb and never reaches zero.
- **Tired, hungry, or cold** are facts in perception. They are not traits or moods assigned to the resident. Perception and self replies state these facts only; they never say what to do about them.
- **Skills:** none in v1. There are no skill stats, no practice bonuses, and no skill text in prompts. Practice may still appear in public events and journals, but it changes no rule.

### Tool surface for v1

These rules govern every resident verb in every phase:

- **A verb names what a body does, not why.** Purposes belong to the residents. The generic core is `take`, `combine`, `place`, and `put_in_ground`. There are no separate `gather`, `collect_water`, `chop`, `mine`, `fish`, `craft`, `cook`, `till`, `plant`, `water`, `harvest`, or `save_seeds` verbs.
- **No goal verbs.** `set_goal`, `review_goals`, and `plan_tomorrow` are left out. Goals are read by the observer from public actions and journals. No goal field exists in world state or prompts.
- **No cooperation verbs.** `ask_for_help` and `teach` are left out. `talk_to` covers asking, answering, offering help, and showing. Teaching has no mechanical effect because v1 has no skills.
- **No thirst or drink.** No `drink` verb and no thirst stat. Water is taken with `take` and used with `combine` like any other thing.
- **`eat` tries any item.** The item's properties decide the result: edible items lower hunger, and anything else gives a mild fact and a small time or energy cost. Bad results never injure.
- **Perception and self replies only describe.** `look_around`, `examine`, `check_self`, `check_inventory`, and `read` report facts and properties. They never say what to do, what an item is for, or how to feel. “Your stomach is empty.” is allowed; “You should eat.” is not. Failure replies also give physics facts only.
- **Journals are private from other residents only.** The observer can read all journals and chain of thought. Prompt and tool wording says only that other residents cannot read a journal, never that it is private from everyone or unread.
- **`place` covers building, repair, and placement.** There are no `build`, `repair`, or `decorate` verbs. `place` puts a carried item on a tile, on a surface, into a container, or into a structure it assembles or repairs. Surface changes such as carving or pigment go through `combine`.
- **`decline` and `share_journal` stay.** They protect the residents' choice.

| Verb | Phase | What it does (one line) |
|---|---|---|
| `look_around` | 1 | Report visible tiles, things, weather, and nearby public events; describes only. |
| `check_self` | 1 | Report own energy, hunger, health, and body facts; describes only. |
| `check_inventory` | 1 | List carried items and their properties; describes only. |
| `walk_to` | 1 | Walk to a tile by grid pathfinding; costs time and energy. |
| `take` | 1 | Take a thing from a node, water, the ground, or a container; the thing and the tool held decide what comes free. |
| `eat` | 1 | Try to eat any carried item; the item's properties decide the mild result. |
| `rest` | 1 | Rest for a while and restore a little energy; always available. |
| `sleep` | 1 | Sleep at home or at camp; restores energy, more when warm and dry. |
| `write_journal` | 1 | Write one journal entry that other residents cannot read (one bounded evening turn). |
| `examine` | 4 | Report the properties of one visible thing by id; describes only. |
| `read` | 4 | Read own journal, a visible note, the notice board, or a book; described content only. |
| `make_camp` | 4 | Set up a simple camp at the current tile for a trip. |
| `mark_place` | 4 | Give a personal name to a tile on the resident's own map. |
| `choose_name` | 4 | Set the resident's own name. |
| `place` | 5 | Put a carried item on a tile, on a surface, or into a container; also assembles a structure from carried materials and repairs a damaged structure or the bridge. |
| `put_in_ground` | 5 | Put a carried thing into soil or earth (a seed, a post, a stone). |
| `combine` | 5 | Combine carried things with each other or with a reachable thing or tile; properties decide the result, including surface changes such as carving or pigment, and failure gives a physics fact. |
| `talk_to` | 6 | Speak to a resident or animal; public in the village log; covers asking, answering, offering help, and showing. |
| `leave_note` | 6 | Leave a physical note at a board, a door, or a sign. |
| `give` | 6 | Offer a carried item to a resident; a request until accepted, blocked by `decline` or silence. |
| `invite` | 6 | Ask a resident to come or join; a request until accepted, blocked by `decline` or silence. |
| `decline` | 6 | Refuse a pending request from another resident; blocks it. |
| `share_journal` | 6 | Copy one own journal entry as a fixed snapshot to a named resident or the public board; the original stays private from other residents. |
| `write_book` | 7 | Publish a book from the resident's own knowledge; journal text enters only through a public `share_journal` copy. |
| `name_animal` | 8 | Name the dog or another animal; the name persists. |
| `compose` | 8 | Make a short melody that can play in the observer window. |

Excluded from v1: `set_goal`, `review_goals`, `plan_tomorrow`, `ask_for_help`, `teach`, `drink`, `build`, `repair`, `decorate`, and the purpose-specific `gather`, `collect_water`, `chop`, `mine`, `fish`, `craft`, `cook`, `till`, `plant`, `water`, `harvest`, and `save_seeds` verbs. Adding any of them back needs a new ruling.

### Initial prompt and reflection limits

- Action prompt (live Phase 1, prompt fix 2026-12-26): only the tools that act this turn are offered, the prompt has no tool list, perception has no raw coordinates (coordinates appear only on walk targets for `walk_to`), and the prompt ends with “Call exactly one tool now.”. It does not suggest a goal.
- Every offered tool comes from the same v1 verb list in section 2, and only active tools for the turn are offered. There is no goal, help, teach, drink, build, repair, decorate, or farming tool, and no tool description suggests a purpose or a goal.
- Journal wording in every prompt and tool description says only that other residents cannot read the journal. It never says the journal is private from everyone or unread by anyone. The observer can read all journals and chain of thought, and that access never feeds back.
- Journal prompt: facts plus exactly “What happened today, and what do you want to remember?”. It offers `write_journal` once and fires when night sleep starts. The question stays neutral: no “what did you learn” or goals wording now or later without a new ruling.
- Phenomenon names come from world config. If the config renames rain (for example to “falling water”), every resident-facing prompt and result uses that name. Public events store the canonical phenomenon key and the label shown.
- A resident starts with a neutral placeholder name. Only its own successful `choose_name` tool call changes its chosen name. The engine never suggests or assigns a name.
- Journal call: one call, one turn, about 200 output tokens. Early numbers, tuned on the phone.
- Next-day journal memory: the resident's own last three entries, capped by tokens. No other resident's private journal can enter. A shared snapshot can enter only after an explicit `share_journal` action, and it is treated as a shared note.
- Weekly summary (from Phase 3): one turn every seven world days, grounded in the resident's own journal and public events, no tools, about 300 output tokens.
- No resident call can call another model call as a tool. This blocks reflection loops at the source.

---

## 3. Build order at a glance

This follows section 11, with a thin playable slice first. The slice cuts across steps 1–3. Later phases fill out those same steps before moving on.

| Phase | Section 11 step | Playable result |
|---|---|---|
| 0 | Setup | Model Shelf works; model and action format are measured on the Samsung Galaxy S24 |
| 1 | Thin cut through 1–3 | One resident lives one world day and keeps a private journal; the observer window reads it and can pause or stop the world |
| 2 | Finish 1 | Full 256×256 world, seasons, weather, save, backup, catch-up |
| 3 | Finish 2 | Two-resident shared day with strict context isolation |
| 4 | Finish 3 | Full core verbs on real terrain and limited resources |
| 5 | 4 | Inventory, containers, combine-by-properties, placing and repairing structures |
| 6 | 5 | Talk, notes, board, decline, `share_journal`, and observer welfare controls |
| 7 | 6 | Library, seed books, resident books |
| 8 | 7 | Animals and dog, fire, farming, dreams, art and music |
| 9 | 8 | Observer UI polish |

**Confirmed for v1:** the full world is 256×256 tiles; the slice is 64×64. Both residents use the same downloaded model in a world, from any shelf family. Skills are excluded in v1. Phase 0 tests native tool calls against a text line format across official Gemma, abliterated Gemma, Qwen, and Llama entries, and starts with native tool calls where the bench supports them. The world is observer-only: Ryan has no avatar or presence in the world. He sees the map, the full public log, all resident journals, and chain of thought in a read-only observer window. Journals are private from other residents only, and no prompt says they are private from everyone. His only interventions are pause world, stop one turn, and stop the simulation, each logged with a reason. Observer access never feeds back to residents, and journal text never appears in another resident's prompt or the public log; `share_journal` stays an explicit resident verb. Abliterated Gemma models are first-class shelf entries. Non-Gemma models use the same loading path. Phenomenon names and body-rule toggles are stored configuration. Residents can name themselves. The tool surface is generic: verbs describe what bodies do, not purposes (`take`, `combine`, `place`, `put_in_ground`); `place` covers building, repair, and placement, and surface changes go through `combine`. No goal, help, teach, drink, build, repair, or decorate verb exists, there is no thirst stat, and perception and self replies only describe. Action turns end with the fixed line “Call exactly one tool now.” (prompt fix 2026-12-26; supersedes the earlier “What do you do?” line for live turns).

---

## 4. Phase details

### Phase 0 — Prove the runtime and action format

**Builds**
- A new standalone Android project with empty `:core` and `:app` modules and a fake model for tests.
- **Model Shelf, first version:** list every entry in the section 2 table: official Gemma 4 E2B (Tensor G5 and generic), Gemma 4 E4B, abliterated Gemma 4 E2B and E4B, Qwen3 1.7B, Qwen3 0.6B, and the gated Llama 3.2 1B entry. Download public files from Hugging Face with pause and resume, check byte size and SHA-256, record the license, delete a model, and show storage use. Use the pinned commit and the direct resolve URL. Abliterated entries get the same checks and UI as official entries. Test a cut-off download, a wrong hash, and low storage. Every family uses the same catalog record, family field, variant field, and loading path. For the gated Llama entry, explain the licence step, accept a user-downloaded file through import, and check its size and SHA-256 against the pinned values.
- **Spike A, model and backend:** run the generic Gemma 4 E2B build, the baseline, through LiteRT-LM on the Samsung Galaxy S24. Test the `GPU` and `CPU` backends. Measure cold and warm load, tokens per second, time per turn, peak memory, battery temperature, thermal status, and RAM headroom over 30 minutes. Run official E4B as a stretch experiment, then abliterated E2B and E4B, Qwen3 1.7B, Qwen3 0.6B, and imported Llama 3.2 1B as second passes. The Tensor G5 build is not a candidate on the S24 because it has no Google Tensor G5 chip. Turn runtime thinking off for every bench model.
- **Spike B, action format:** run the same 40 fixed situations (move, take, eat, rest, journal, invalid request, low energy) through LiteRT-LM native tool calls, with manual execution, and through a simple `verb key=value` text line. Record first-try valid action rate, wrong-target rate, and parse failures for each model and backend. Repeat for official Gemma 4 E2B and E4B, abliterated Gemma 4 E2B and E4B, Qwen3 1.7B, Qwen3 0.6B, and imported Llama 3.2 1B. A model that cannot produce a valid action in either format is marked for the bench only.
- A small on-device bench screen. It is not the game UI. It shows results by model ID, family, variant, backend, and action format.
- **Experiment config skeleton:** a stored `WorldConfig` holds phenomenon-name overrides (default: rain is “rain”) and body-rule toggles (energy on, hunger on). The prompt builder reads names and body facts from this config. The morning prompt is exactly “What do you do?”. Unit tests prove that no hardcoded phenomenon name or toggle bypasses the config.

**Could break**
- The Galaxy S24 GPU path may not match public speed claims. The 8 GB of RAM may not hold E4B with enough headroom.
- GPU number corruption in tool arguments has been reported for Gemma 4 E2B on some Android GPUs. Validation must catch bad numbers.
- Hugging Face redirects, large-file resume, storage limits, or a bad catalog entry may break a download.
- Model size, license files, or native libraries may cause install or load problems.
- Native tool calling may give good tool names but wrong arguments, especially with several string parameters. Smaller or older models may not support native tool calling at all.
- Abliterated or third-party bundles may differ from their model cards in tool behaviour, context limit, or content. A moved repository or license gate can break a download.
- Non-Gemma models (Qwen, Llama) may call tools in other ways, emit thinking text, or have weaker tool support on the phone. Bench turns keep thinking off; live turns use a 512-token thinking budget with 512–768 tokens left for the reply and tool call. Llama 3.2 1B needs a licence sign-in and may fail native tool calls.
- A stored config value for a phenomenon name or body toggle may fail to reach every prompt path, or a default may hide a hardcoded constant.

**Verify on the Galaxy S24**
- Install the debug build over USB. Run a 30-minute scripted loop for Gemma 4 E2B abliterated (baseline, 90.5% valid first actions, about 1 s turns, thermal light) and, as a stretch, E4B (thermal severe).
- Record load time, tokens per second, turn time, memory, battery temperature, thermal status, and RAM headroom.
- Compare GPU and CPU results. Check that invalid calls are rejected.
- Download test: pause and resume in the middle, then check the final SHA-256. Try a truncated file and a wrong hash; both must fail cleanly. Check that a failed download does not fill phone storage.
- Shelf integrity test: each public entry downloads, resumes, checks SHA-256, and deletes. A wrong hash or short file is rejected for official and abliterated entries alike. The Llama entry explains the licence step and accepts only the exact pinned file through import.
- Config tests: a renamed rain appears under that name in prompts and results; energy-off and hunger-off runs keep the other rules; the morning prompt is exactly “What do you do?”.
- **Gate:** the shelf downloads and verifies official E2B and E4B, abliterated E2B and E4B, and Qwen3 through one catalog and loading path; the Llama entry passes the licence and import check; one model runs for 30 minutes without a crash; a baseline exists for speed, memory, heat, and RAM headroom for each tested entry and backend, with Gemma 4 E2B abliterated as the baseline and E4B as a stretch result; LiteRT native tool calls are the chosen action format (text lines as fallback only); config controls exist with tests.

### Phase 1 — Smallest playable slice

This is the first real game. One resident lives one world day on the Samsung Galaxy S24, using a real Gemma model.

**Builds (implemented 2026-12-26)**
- **Model and format:** Gemma 4 E2B abliterated (`gemma4-e2b-abliterated`), downloaded through the Model Shelf, is the default living model. Action format: LiteRT native tool calls; text lines only as a fallback. The world records model id, file SHA-256, backend (GPU first), and action format.
- **World:** deterministic 64×64 seeded island: main island, shore, water, far side, and a broken bridge row at y=32 from x=49 to x=54 (visible, not passable). Home is a meadow clearing at (28, 32) with a bed and shelter. 4 starter nodes within reach; 34 finite nodes in total (8 berry bushes, 10 dead branch piles, 8 fiber plants, 8 loose stones); no regrowth. Known tiles are a sight radius of 4 around the resident.
- **Clock and weather:** hourly sandbox clock. Slot 0 = day 1, 06:00. One sandbox hour = 30 real seconds; a world day = 12 real minutes. 06:00 wake; action turns each hour while awake; sleep at 21:00/22:00/23:00 gives 16/17/18 turns; staying awake past midnight is allowed and keeps giving hourly turns (no forced sleep). Sleep from 21:00 (or 00:00–05:59) is night sleep to 06:00; sleep in 06:00–20:59 is a one-hour nap. Weather: clear 06:00–17:59, rain 18:00–21:59, cold night 22:00–05:59.
- **One resident:** neutral placeholder name “Resident 1”, body stats (energy, hunger, health), inventory, home tile, known tiles, current activity (resting or walking), and zero-energy awake streak.
- **Core verbs (9 live in rules; 6 offered to the model in Phase 1):** WorldRules accepts `look_around`, `check_self`, `check_inventory`, `walk_to`, `take`, `eat`, `rest`, `sleep`, `write_journal`; other v1 verbs are refused with no state change. Since the 2026-12-26 prompt fix, the prompt and native tool schema offer only verbs that act: action turns get `walk_to`, `take`, `eat`, `rest`, `sleep`; the journal turn gets `write_journal`. `look_around`, `check_self`, and `check_inventory` repeat facts already in the prompt, so they are not offered. Strict argument validation. `take` replaces the old `gather` and `collect_water`. Continue = call the same verb again (`rest` again, `walk_to` again); any other verb clears the activity. `eat` accepts any carried item: berries lower hunger by 15 and add 1 health; non-food costs 2 energy and gives a mild fact with the item kept.
- **Zero-energy physics (no forced sleep):** at zero energy, effort verbs (`take`, `combine`, `place`, `put_in_ground`, `walk_to`, `eat`) fail with descriptive physics (“Your arms will not lift.”, “Your legs will not carry you.”) and change nothing. Rest, sleep, talk_to, write_journal, and check verbs always work. Rest gives +6 energy (halved at hunger ≥ 90), so there is no deadlock. After 3 consecutive awake hours at zero energy, each further zero-energy awake hour lowers health by 1 to floor 25; rest or sleep resets the streak. Staying up past midnight at zero energy is allowed and logged.
- **Hourly body numbers (`BodyRuleConfig`):** start energy 80, hunger 30, health 90; hunger +2 per waking hour; night sleep +10 energy per hour (halved at hunger ≥ 90); rain −2 per sleep hour and cold night −2 per sleep hour; cold night outside home −1 health per hour; nap +20; rest +6 per hour; walk 8 tiles per hour at 1 energy per 2 tiles (min 1); rain adds 1 energy to walk and take; take costs 1; health floor 25.
- **Turns and prompt (after the 2026-12-26 Phase 1 turn-engine fix):** one persistent conversation per resident and turn kind (action with 5 tools, journal with `write_journal` alone), kept open across rounds and restarted only on context compaction. Each round rebuilds the prompt from world state and own journal; the world result returns in the next round's prompt as LAST RESULT. One tool call per hourly round; extra calls in the same reply are ignored with a warning; there is no chaining. The prompt has five base parts — trimmed WORLD RULES, BODY, PERCEPTION, WALK TARGETS (action turns only), and OWN JOURNAL — plus LAST RESULT and EARLIER ROUNDS when present, then one fixed line: “Call exactly one tool now.”. The prompt has no TOOLS list; only the offered tools for the turn go into the native tool schema (5 action tools, or `write_journal` alone in the journal turn). World rules keep only what affects the turn: zero-energy effort failure, rest/sleep restore, hunger rise/eating (with toggles), rain/cold effects, journal privacy from other residents, and the 21:00 sleep-through line (action turns). PERCEPTION shows Time, Weather, Place (“at home, meadow” or the terrain), the activity line, Visible things (thing id, plain name, distance in tiles, amount), and Recent public events; it has no raw coordinates. Coordinates appear only under WALK TARGETS: home, each visible thing id, and the current walk destination. The walking activity line gives tiles remaining and how to continue, with no coordinates. The journal turn fires when night sleep starts; its rules keep only journal privacy, and it ends with “What happened today, and what do you want to remember?” followed by “Call exactly one tool now.”. Caps: 1 tool call per round, 5-minute wall cap per round; thinking budget 512 tokens; output cap 1024 tokens per action round (512 thinking + 512 reply) and 1280 per journal round (512 thinking + 768 reply). LiteRT-LM counts thinking tokens and the reply against the same output cap. A LiteRT finish reason that reports the output cap ends the round as `budget_exhausted` with no action; malformed, unknown, or inactive calls end as `invalid_call`; a refused call shows the call and world result with no world change. A successful `write_journal` ends the turn. Journals are written only in the journal turn, once per day, non-blank, max 1,200 chars. The prompt carries own last 3 entries capped at 1,200 chars under “OWN JOURNAL (other residents cannot read this)”; no prompt or tool description says a journal is private from everyone or unread. Chain of thought is stored observer-only (separate table, capped at 2,000 chars per turn); it never enters a prompt, public event, or Android log. Live turns ask for thinking with the 512-token budget. Compaction trigger: before a round, when the estimated tokens of retained rounds plus the next prompt exceed 4096 (chars/4 + 8 per message), all but the newest 2 rounds fold into a rolling summary capped at 1200 chars (oldest lines dropped, 240-char line cap, actions and world results only, never thoughts) and the native conversation restarts. The journal is long-term memory: OWN JOURNAL is rebuilt from the journal table in every prompt, so compaction never drops it. The text fallback (not used live) names only the offered verbs in its system instruction.
- **World setup model and generation settings (2026-12-26):** the World tab (living and debug test world alike) lets you pick any installed shelf model and its backend instead of preselecting Gemma 4 E2B abliterated. Sliders set temperature, top P, top K, context window, thinking budget, action output budget, and journal output budget. Values are clamped to the model, stored in `world_meta` (DB schema v3), and passed to LiteRT-LM: `SamplerConfig(topK, topP, temperature)`, `EngineConfig.maxNumTokens`, `ThinkingConfig(enableThinking, thinkingTokenBudget)`, and `ConversationConfig.maxOutputToken`. The run log records them. The watch and observer summary also shows a live countdown to the next round.
- **Persistence:** built-in Android SQLite (SQLiteOpenHelper, WAL), no Room. Living world: `village_living.db`; debug test world: separate `village_test.db`. Tables: `world_meta` (control flags, model, speed, next due time, last processed slot, model settings), `world_state` (JSON snapshot and state hash), `journals`, `turns`, `chain_of_thought`, `tool_calls`, `interventions`. One transaction per validated call; turn and call IDs prevent duplicate application; a crash mid-turn closes the turn as STOPPED with reason `crash_mid_turn` at the last saved action, and that slot is not replayed. The state hash covers world content and journals only, not turns, chain of thought, interventions, or control state.
- **Watch screen and observer window:** World tab shows map, clock, weather, body stats, inventory, public log, and start/setup controls. Observer tab shows the map, summary, public log, journals, turn records (model text and chain of thought), and the intervention log. The only controls are Pause, Stop turn, Stop simulation, and Resume; each requires a non-blank reason and stores time, turn id, slot, and reason. Observer reads change nothing and never feed a prompt or public log.
- **Foreground service:** `specialUse` service with a partial wake lock and a low-importance notification that shows the world clock (“Day N · HH:00”) and a Pause button while running. The wake lock is released on pause and stop. Starting the app or restarting the service resumes an active queue; a gap logs `CLOCK_RESUMED_AFTER_GAP` with a reason.
- **Test worlds (debug builds only):** a separate test world in `village_test.db` with the fast clock (20 seconds per slot, 8-minute day) and a 1-second tick; one prompt fires at each slot start and one tool call per round. The fast clock is refused for living worlds in both `WorldClock` and `WorldRepository`. Tests, bench prompts, and markers never touch the living database.

**Could break**
- The 2B model may narrate an action without calling the tool, call an unknown verb, loop, or target a depleted node.
- Perception or self replies may drift into advice (“You should eat”) or hint at a goal; fixed descriptive templates and a prescriptive-language test must block that.
- Trying to eat a non-food item must stay mild and give a clear fact, not a penalty.
- The model may not understand energy or distance costs.
- Energy or hunger may trap the resident. Rest must always remain useful. At zero energy a resident may loop on failed effort verbs or refuse to rest.
- Walking may pass through water or out of bounds. Pathfinding must share the same rules as the map.
- A crash mid-turn may apply an action twice or lose the slot.
- Journal text may leak into the public log or Android logs, or into another resident's prompt in later phases.
- The service may stop when the screen goes off; Doze or OEM battery limits may delay slots.
- A pause or stop may leave a half-applied turn. A stop must end at the last validated tool and corrupt no state.
- Observer journal access may feed back into a prompt, knowledge store, or public event.
- A prompt or tool description may tell the resident its journal is private from everyone; wording tests must block that.
- Chain of thought may leak into a prompt, public log, or Android logs.
- Native tool results sent through `Message.tool(...)` may be handled differently by the runtime; if a follow-up fails, the turn ends at the last valid action.

**Verify on the Galaxy S24**
- Desktop tests (done on the VM, 2026-12-26, last run after the Phase 1 turn-engine fix; 96 tests): each verb accepts and rejects the right cases; stock never goes below zero; zero energy still allows rest, sleep, check verbs, and journal writing; effort verbs fail at zero energy with physics facts and unchanged state; health never goes below its floor and ticks only after the 3-hour zero-energy cap; `eat` works on any item and a bad item gives a mild result; perception and self replies contain no prescriptive language; prompt and native tool schema offer only the active tools for the turn (5 action verbs, `write_journal` alone in the journal turn) and no inactive or excluded verb; every live prompt ends with exactly “Call exactly one tool now.”; PERCEPTION has no raw coordinates and coordinates appear only under WALK TARGETS; journal privacy wording says other residents cannot read the journal and never claims total privacy; the journal question is exact and neutral; save then load gives the same state hash; a retried turn applies once; day 1 turn counts are exactly 16/17/18 for bedtime 21:00/22:00/23:00; no forced sleep keeps turns going past midnight; fast clock is refused for living worlds; thinking budget 512 and output caps 1024/1280 leave 512/768 tokens for the reply and tool call; one call per round with extra calls ignored and no chaining; a persistent session is never closed by the loop and the world result returns in the next prompt; compaction triggers over 4096 estimated tokens, keeps 2 recent rounds, drops thoughts from the summary, and keeps the journal in every prompt; the 1-second tick fires prompts at slot starts and overruns skip missed starts without replay; the observer card shows thought and action together or a plain no-action reason; the txt export contains metadata and per-round timestamp, body, perception, thought, tool call, result, journal entries, and warnings.
- Privacy test: put a unique marker in a test journal and another in a test chain of thought. Both must appear in the observer window; the journal marker also appears in the owner's own prompt. Search the public log and Android logs; neither marker may appear there. Check that prompt text does not say the journal is private from everyone.
- Welfare stop tests: pause blocks the next slot and stops the clock; stop turn ends at the last validated tool with no partial state and discards the in-flight model reply; stop simulation halts the clock, queue, and service; resume works after pause or stop and schedules the next slot 30 real seconds later; every pause, stop, resume, and gap stores a reason and a turn ID where one exists; a control with no reason is refused.
- **Real-day test:** run one full 12-minute world day with the real model, plugged in, screen off, in airplane mode. Check that 16–18 action turns, night sleep, wake at 06:00, and the journal turn run; that state survives a force-stop and relaunch without replaying a slot; and that no turn overlaps its slot.
- Check memory, battery temperature, and thermal status. Check that no severe thermal state or missed slot occurs.
- **Gate:** one real day completes unattended; every state change came from a valid tool; journal and chain-of-thought text stayed out of the public log and Android logs; the observer window could read all journals and chain of thought and pause or stop work, with every intervention stored with a reason; there was no crash; every turn finished inside its 30-second slot; perception and self replies stayed descriptive.

**Phase 1 progress (2026-12-26)**

Files changed:
- Plan: this file.
- `:core` new: `config/BodyRuleConfig.kt`; `tools/V1Tools.kt` (26 verbs, 9 live, effort/always-work sets, excluded list, offered-tool sets and native schema JSON); `world/WorldModels.kt`, `WorldClock.kt`, `WorldGenerator.kt`, `Pathfinder.kt`, `WorldRules.kt`, `WorldSnapshot.kt`; `prompt/ResidentPrompts.kt`; `turn/TurnLoop.kt`.
- `:core` updated: `prompt/PromptComposer.kt` (journal header says other residents cannot read it); `model/ModelCatalog.kt` (default `gemma4-e2b-abliterated`, S24 bench notes, `liveThinking`); `bench/BenchModels.kt` (bench tools from the v1 catalog, `take` replaces old verbs, 42 cases), `bench/ActionParsing.kt` (known verbs parameter), `bench/BenchRunner.kt` (optional arguments); tests `BenchTest.kt`, `ModelCatalogTest.kt`, `WorldConfigTest.kt`.
- `:core` new tests: `world/WorldRulesTest.kt` (31 tests), `world/ResidentPromptsTest.kt` (12), `turn/TurnLoopTest.kt` (8).
- `:app` new: `world/WorldStore.kt`, `WorldRepository.kt`, `LiveResidentModel.kt`, `WorldCoordinator.kt`, `WorldService.kt`; `ui/WorldUi.kt`.
- `:app` updated: `GemmaVillageApp.kt` (living and debug test worlds, service state), `MainActivity.kt` (notification permission, foreground hook), `ui/GemmaVillageRoot.kt` (Shelf/Bench/World/Observer tabs), `bench/LitertBenchModel.kt` (required flags in tool schema), `AndroidManifest.xml` (foreground service, notifications, wake lock), `app/build.gradle.kts` (versionName `0.2.0-phase1`).

Prompt fix (2026-12-26, prompt and schema only; no world data touched): active tools alone are offered (action turn: `walk_to`, `take`, `eat`, `rest`, `sleep`; journal turn: `write_journal`), the prompt has no tool list, trimmed rules, no coordinates in PERCEPTION, coordinates only under WALK TARGETS, and every prompt ends with “Call exactly one tool now.”. Chosen `walk_to` option: keep coordinates only on walk targets; the `walk_to x y` signature is unchanged. Check verbs stay accepted by WorldRules but are not offered. `ResidentPromptsTest` replaced the all-verbs test with `onlyOfferedToolsAreListedAndInactiveVerbsAreAbsentFromPromptAndSchema` and added `perceptionHasNoRawCoordinates`; `TurnLoopTest` now checks the new ending.

Checked on the VM:
- `./gradlew :core:test :app:assembleDebug` passes. 81 tests, 0 failed, 0 skipped: `BenchTest` 7, `WorldConfigTest` 7, `ModelDownloaderTest` 9, `ModelCatalogTest` 4, `ModelFilesTest` 3, `TurnLoopTest` 8, `ResidentPromptsTest` 12, `WorldRulesTest` 31.
- Exact day 1 turn counts per bedtime: sleep at 21:00 → 16 turns; 22:00 → 17; 23:00 → 18. Night sleep skips turns and wakes at 06:00; staying awake gives 24 turns across 24 hours with no forced sleep.
- Zero-energy tests: `take`, `eat`, `walk_to` each fail with a descriptive physics fact and unchanged state; `rest`, `sleep`, `write_journal`, and check verbs still work; rest restores 6 energy so there is no deadlock; with energy off every effort verb works at 0 energy; health stays flat for 3 zero-energy awake hours then drops 1 per hour to floor 25; rest resets the streak.
- APK built: `dist/gemma-village-phase1-debug.apk` (77,327,431 bytes, sha256 `2a502ef728fcdb216df8980153f45d7290a70e1cd4d82c1bb0fdba3dab3b2dc5`, rebuilt 2026-12-26 after the 30-second normal slot, per-world model picker, and model settings sliders; a copy is also at the workspace root `gemma-village-phase1-debug.apk`; package `com.gemmavillage.app`; versionName `0.2.0-phase1`; targetSdk 36; permissions INTERNET, ACCESS_NETWORK_STATE, FOREGROUND_SERVICE, FOREGROUND_SERVICE_SPECIAL_USE, POST_NOTIFICATIONS, WAKE_LOCK; adds a FileProvider for the run-log share sheet). Not installed on any phone; Turnk reviews it before Ryan's phone.

Not checked (needs the Galaxy S24):
- No phone or adb is attached to the VM. Nothing was installed or run on the S24, and the new World and Observer screens were not viewed.
- Real model load, tool calls with the 512-token thinking budget, persistent native conversation continuity after a tool call (the next round sends a user prompt with LAST RESULT; no tool-role message is sent), LiteRT finish-reason strings for budget detection, compaction restarts on device, the SQLite v3 migration and model settings columns on the phone, the observer turn card and export/share sheet, foreground service with screen off, wake lock release, pause/stop/resume controls, force-stop recovery, and battery/thermal numbers are unverified.
- The new prompt, persistent conversations, thinking budget, and 5-tool/1-tool schema were not run on the phone. Whether the resident now calls one tool per round and stops restating or mangling numbers is unverified; this needs a live test-world run. Turnk reviews the APK before it goes to Ryan's phone.
- S24 numbers from a real Phase 1 run are not available yet. To collect: install the APK, keep Gemma 4 E2B abliterated installed, create the living world, press Start, and run one full 12-minute day (plugged in, screen off, airplane mode). Report valid tool calls per turn, turns per day, turn wall time, peak memory (PSS), battery temperature, thermal status, late or missed slots, journal/turn/thought records, and whether stop/force-stop then relaunch resumes without replaying a slot. Also run the debug test world once (8-minute day) to see the full day quickly.

### Phase 2 — Finish section 11 step 1: full world, seasons, save, backup, catch-up

**Builds**
- Full 256×256 tile world, in 16×16 chunks (256 chunks). Deterministic generation from a stored seed: island, moat, home sites, far side, and the broken bridge.
- All terrain and resource types: meadows, woods, hills, river and shore, groves, stone outcrops, clay, fiber, and far-side iron. Resource stock is finite; renewable nodes regrow slowly on a stored schedule.
- Full seasons and weather: spring, summer, fall, winter; rain, storms, snow, cold nights. Effects on energy and recovery. Storms can damage unsecured builds later; the rule exists now and is tested when builds arrive.
- Calendar and clock across seasons. Day length and season effects follow stored rules.
- Chunk loading for map rendering. The simulation does not depend on which chunks are on screen.
- Full catch-up rule: deterministic simulation for elapsed time, then capped resident decision points. A visible catch-up report shows only public facts (days passed, weather, slots processed).
- Foreground service, boot restart, queue recovery, and idempotent turn IDs.
- Autosave, rotating local snapshots, and passphrase-encrypted export and import of full world state. The backup includes the journal store and the observer-only chain-of-thought record, so restore keeps them; the file must not expose either in plain text. The backup also stores the model name, file hash, backend, and action format, but not the model weights.
- World state hash shown in the app for restore checks.
- **Model Shelf, full version:** add verified smaller entries, show bench results for each model, and let a new world pick any shelf entry (official Gemma, abliterated Gemma, Qwen, imported Llama, or another family), backend, and action format. Show free storage before a download and block a download that would leave too little space.
- **Cross-model comparison:** two or more new worlds share one seed and differ only in model entry, backend, or action format. A comparison view shows bench results and world run records side by side: model ID, family, variant, file hash, seed, day, and public summary. A living world never changes model.

**Could break**
- Chunk seams or seed drift can make the world differ after reload.
- Regrowth during catch-up can create or destroy stock incorrectly.
- A long gap can produce a huge turn queue, or jump the world ahead in a strange way.
- Backup can be corrupt, incomplete, or from an older schema.
- Restore to a new phone can fail if the backup key is handled badly.
- On restore, the model file can be missing, deleted, or replaced with a different hash.
- Android can kill the service or defer work in Doze.
- A crash during a write can leave a half-applied turn.

**Verify on the Galaxy S24**
- Desktop tests: same seed gives the same map and state hash; 30, 90, and 365 simulated days keep season, weather, and regrowth rules correct; stock never goes below zero.
- Backup test: export, copy the file to a computer, search for a journal marker and a chain-of-thought marker, wipe app data, import, and compare the world hash. Repeat with a wrong passphrase and a truncated file.
- Model test: restore a backup after deleting the model. The app must name the missing file, show its hash, and offer the matching shelf entry. Restore with the wrong model file must be refused.
- Shelf test: download E4B (the stretch model) over Wi-Fi, pause and resume, check its SHA-256, run the bench, delete it, and confirm the free space returns. Check that a new world can use E4B while a living world keeps its original model.
- Comparison test: create two new worlds with the same seed on different models (for example official E2B and abliterated E2B, or Gemma 4 E2B and Qwen3 1.7B). Check the maps and state hashes match before any resident turn, and that each world records its model ID, family, variant, hash, backend, and action format.
- Device tests: force-stop during a turn; reboot the phone; turn airplane mode on; unplug the charger briefly; force Doze. The queue resumes with no duplicate action.
- Run 8-hour and 24-hour real-time soaks with the screen off. Check memory, battery temperature, thermal status, and slot lateness.
- **Gate:** shelf downloads and verifies E2B, E4B, abliterated E2B and E4B, and Qwen3; Llama imports after licence acceptance; comparison worlds start from the same seed and record their model; export and restore work, including the model check; 24 hours pass with no lost turn and no privacy leak; catch-up is bounded and reported.

### Phase 3 — Finish section 11 step 2: two residents, isolation, memory, bounded reflection

**Builds**
- Two residents with the same model bundle (official Gemma, abliterated Gemma, or a non-Gemma entry), different neutral placeholder names, homes, inventories, journals, and knowledge.
- Sequential turn queue. Two residents take turns in a fixed order in each hourly slot. Within a slot, resident B sees resident A's earlier public action; resident A sees it next slot. The model's response to one resident never becomes chat history for the other.
- Per-resident knowledge store: tiles seen, things examined, speech heard, notes and books read. Perception is built from this store, not from the full world database.
- Per-resident journal memory. Fresh conversation for every turn. No chat history is reused across residents or turns.
- Observer access is read-only: reading a journal, a turn, or chain of thought in the observer window writes no knowledge, no public event, and no prompt text.
- Bounded weekly self-summary, following the limits in section 2.
- Event prompts that fit the queue: a public event can add a scheduled turn or a note to the next prompt, with a cap so events cannot flood the queue.
- Isolation test markers in the test build only.

**Could break**
- Identity bleed through a reused conversation, shared prompt buffer, shared cache, or careless query.
- Memory or summary text becoming a hidden personality or goal seed.
- One resident reading another's journal through a generic “read” tool.
- Token overflow as journals grow.
- Turns taking longer than a slot, causing overlap or endless lateness.
- Duplicate turns after a restart.
- Weekly summary drifting into recursive self-review.

**Verify on the Galaxy S24**
- Isolation tests: put a unique marker in resident A's journal. Check B's prompt, output, memory, and the public log; the marker must not appear. The observer window is the only place outside A's own prompt where it may appear. `read` for B's own journal can return only B's own entry. Repeat with the marker in B's journal and check A. `share_journal` does not exist yet, so no path may copy private text.
- Prompt snapshots for each scheduled prompt. No goals, no persona adjectives, no other resident's private text, and no claim that a journal is private from everyone.
- Run one real 8-hour day with two residents. Check turn order, perception inside the slot, and that every turn finishes inside its 20-minute slot window.
- Run a 72-hour soak, then a 14-day soak for the two-resident decision. Track thermal status, battery temperature, and slot lateness.
- Kill and restart in the middle of a turn. Check that no turn repeats and no action is lost.
- **Gate:** zero isolation failures; two residents finish a shared day on schedule; the 14-day soak passes. If heat or lateness fails, fall back to one resident and record the reason. Do not add a third.

### Phase 4 — Finish section 11 step 3: full core verbs on real terrain

**Builds**
- Full check and perceive verbs: `look_around`, `examine`, `check_inventory`, `check_self`, plus own journal reading with `read`. All of them describe only: facts and properties, never advice, a purpose, or a goal.
- `walk_to` with grid pathfinding, terrain costs, blocked tiles, partial progress, and clear failure facts. Walking uses time and energy.
- `take` from finite nodes, fresh water, and the ground, with a structured result such as “2 berries taken; bush has 1 left.” What comes free depends on the thing and the tool held; failures give physics facts only (“the trunk does not give way without an edge”). Tools that change what `take` yields arrive with `combine` in Phase 5. Until then, loose wood and surface stone are available. Water is taken with `take`; there is no `drink` verb and no thirst stat, and there are no separate `gather`, `collect_water`, `chop`, `mine`, or `fish` verbs.
- `eat`, `rest`, `sleep`, and `make_camp` for trips. Rest and sleep restore energy; warm dry sleep restores most. `eat` tries any carried item: the edible property lowers hunger, and anything else gives a mild fact and a small time or energy cost, never health loss or injury.
- `mark_place(name)` creates a personal place name on that resident's map. Names persist and are visible only to that resident unless shared.
- `choose_name(name)` lets a resident set its own name with an explicit tool call. The engine starts from a neutral placeholder and never suggests or assigns a name. A chosen name persists and appears in later public events.
- Core rules read phenomenon names and body-rule toggles (energy, hunger) from the stored world config. Tests run the core verbs with each toggle on and off.
- Weather and season effects: cold and rain raise energy costs and lower sleep recovery; warm dry shelter restores most. Energy floor, hunger cap, and health floor as in section 2.
- Far side exists but stays gated by the broken bridge until it is repaired with `place` in Phase 5.

**Could break**
- A cold, wet, hungry resident may get stuck in a low-energy loop.
- Residents may try to eat anything they find; bad results must stay mild and give a fact.
- Health may be pushed below its floor by a new weather rule.
- A walk may cross water, cliffs, or map edges, or take so many turns that the resident never arrives.
- The model may ask for a far target and lose track of the trip.
- Stock and inventory may disagree after a partial action.
- Bad weather may make the far side unreachable at 8 tiles per sandbox hour.

**Verify on the Galaxy S24**
- Rule tests: energy at zero; no food; long cold rain; repeated storm days. Every case must leave rest, sleep, and at least one cheap action available. No death or injury path exists.
- Reply tests: `look_around`, `examine`, `check_self`, `check_inventory`, and `read` replies contain no prescriptive language and name no use or goal for an object. Feed sample bad replies (“You should eat.”, “A good food source.”) to the checker and confirm it rejects them.
- Eat tests: eat berries, cooked food, raw food, a stone, wood, and a combined item. Food lowers hunger; everything else gives a mild fact and a small cost, with no health change below the floor and no block on the next action.
- Navigation tests: water, boundaries, occupied tiles, unreachable targets, target depleted mid-walk.
- Travel-time test with the real clock math on the 256×256 world: measure a walk across the home island and a two-way trip to the far side from the shore. Tune movement costs so a far trip fits the intended day without taking a whole day.
- Run a 24-hour real-time test. Check that residents eat, rest, and sleep when low; that no stat traps them; that stock is non-negative; and that the thermal result still passes.
- **Gate:** no trap state; every core verb has a clear success and failure path; the descriptive-reply and eat-any-item tests pass; 24-hour run passes the section 2 checks.

### Phase 5 — Section 11 step 4: inventory, containers, combining, placing, and repairing

**Builds**
- Inventory with weight and bulk limits. `take` picks up a thing or takes from a container; `place` puts a carried item on a tile, on a surface, or into a container, and also assembles a structure from carried materials and repairs a damaged structure or the bridge; `put_in_ground` puts a carried thing into soil or earth. Containers are chests and shelves placed in the world; no locks. Taking from another resident's chest is allowed and appears in the public log.
- Items are records: name, materials, properties, condition, and location. Properties come from a fixed coded list (for example sharp, sturdy, flammable, container, edible, floats, trap). Each property has coded effects.
- `combine` combines carried things with each other or with a reachable thing or tile. The properties of the inputs decide the result; the resident's purpose is not an argument. Success creates a new item definition and a physical item. Failure costs a little time or energy and gives a physics fact, such as “the vines snapped; they need a stronger cord,” with no advice on what to try next. There is no `craft` verb.
- `place` assembles a structure at a location from carried materials and repairs a damaged structure or the bridge; there are no `build`, `repair`, or `decorate` verbs. Structures occupy tiles, carry condition, cost materials and energy, and persist. Repair restores condition. Surface changes such as carving or pigment go through `combine`. Failure replies give physics facts only. Storms can damage unsecured builds; the result is a recoverable mess, never an injury.
- Bridge repair uses materials taken with `take` and several `place` turns. On success, the far side opens.
- A carried tool with the right properties changes what `take` yields (for example, wood from a standing tree with an edge). There are no separate `chop`, `mine`, or `fish` verbs.

**Could break**
- Property rules can be too strict (nothing can be made) or too loose (wood plus berries makes a boat).
- Invented items can pile up in the database or have effects nobody coded.
- Materials can be consumed without an item appearing, or an item can appear for free.
- Inventory limits can strand a resident far from home.
- A build can block a path or a doorway.
- Storm damage can become punishment instead of information.
- Bridge repair can be too expensive or impossible for a 2B model to finish across turns.

**Verify on the Galaxy S24**
- Property table tests and generated `combine` combinations. Check material conservation, allowed properties, and clear physics-only failure text.
- Save and reload invented items and containers; check they still exist and still hold their contents.
- Structure and repair tests: blocked tiles, overlapping builds, storm damage, and recoverable repair through `place`. Surface changes through `combine` persist. No code path changes health or causes injury.
- A real bridge repair run on the phone, then a far-side `take` trip. Check stock is richer there and stays finite.
- Run a 24-hour test with combining and building. Check that the model gets useful failure facts and does not loop on an impossible combination.
- **Gate:** no free items and no lost materials; bridge is recoverable and crossable; storm damage is recoverable; all tests pass on the phone.

### Phase 6 — Section 11 step 5: social, notes, board, decline, `share_journal`, observer welfare controls

**Builds**
- Social verbs: `talk_to`, `leave_note`, `give`, `invite`, `decline`, `share_journal`, plus `read` for notes and the board. `talk_to` covers asking for help, offering help, answering, and showing how to do something. There are no `ask_for_help` or `teach` verbs, and teaching has no mechanical effect because v1 has no skills.
- Speech is public and goes to the village log. Notes are physical items: notice board, letters at doors, carved signs. Notes persist where they are left.
- Notice board at the village center. Reading and writing cost a little time.
- **`share_journal(entry, to)`:** the resident chooses one of its own journal entries and a named resident or the public board. The engine copies that one entry into a shared note. A share to a person adds the note only to that person's knowledge. A public share puts the copy on the notice board or in a library book. The original stays private from other residents, and the copy has no live link to later entries. No share happens without this tool call. The observer window can read the original like any other journal; the shared copy is the only way journal text enters the public log or another resident's knowledge.
- **Consent between residents:** a request from one resident to another (`invite`, `give`) is only a request. The other resident accepts or uses `decline`. Silence or timeout is not acceptance. The world is observer-only; Ryan has no presence in the world.
- **Observer window:** read-only for the world. Ryan sees the map, the full public log, all resident journals, recorded turn text, and each resident's chain of thought. Chain of thought is stored for the observer only, within a per-turn cap; it is never in a prompt, the public log, or resident memory. Reading the observer window changes no world state and never enters a prompt, knowledge store, or public event.
- **Welfare controls:** Ryan can pause the world, stop one resident turn at the last validated tool call, or stop the whole simulation. Stop turn ends that turn cleanly; no partial action applies. Stop simulation halts the clock, the turn queue, and the foreground service. Resume is available after a pause or stop.
- **Intervention log:** every pause, stop turn, stop simulation, and resume requires a reason and stores time, action, turn ID, and reason. The observer window shows this log. Pause and stop are the only interventions; there is no edit, spawn, teleport, talk, gift, or force-action control.
- Experiment controls: before a world starts, Ryan can rename phenomena (for example the resident-facing word for rain) and switch energy or hunger rules on or off. A living world keeps the config it started with. Config is stored with a version, ships in the world record, and the public record shows the stored values. Defaults stay the baseline. These controls are world setup, not an in-world intervention.
- Knowledge from conversation is recorded per resident.

**Could break**
- A welfare control may change world state instead of only halting work.
- Silence may be treated as consent, or a decline may be ignored by a later queued request.
- Two residents may talk in a loop and burn the turn budget.
- A help, teach, goal, or drink verb may slip back in and seed cooperation or purpose; the fixed v1 verb list and its test block that.
- A gift may be duplicated, or a note may vanish on restart.
- Private journal text may leak through talk, notes, books, or a careless `share_journal` copy. A shared note may stay linked to the private original and expose later entries.
- A recipient of a private share may pass it on.
- The observer window may become a hidden participant: journal or turn text from it enters a prompt, knowledge store, or public event.
- Chain of thought may leak into a prompt, knowledge store, public log, or Android logs.
- A prompt or tool description may call a journal private from everyone.
- A stop may leave a half-applied turn, or an intervention may be missing its reason or time.

**Verify on the Galaxy S24**
- Consent tests: an `invite` or `give` with no response; a request with `decline`; decline then a queued request; resident-initiated contact. No blocked interaction may change inventory, knowledge, or stats.
- Tool list test: the Phase 6 tool list contains no `ask_for_help` or `teach`; an offer of help or a how-to is expressed only through `talk_to`.
- Welfare tests: pause blocks the next turn and slot; stop turn ends at the last validated tool with no partial state; stop simulation halts clock and queue; each intervention stores time, action, turn ID, and reason; a control with no reason is refused; resume works after pause.
- No-intervention search: a search of release UI and actions finds no avatar or presence for Ryan and no edit, spawn, teleport, talk, gift, or force-action control for Ryan.
- Read-only observer test: read a journal, a turn, and chain of thought in the observer window; compare the state hash before and after. No change. Check that no marker enters a prompt, public event, or knowledge store.
- Chain-of-thought test: a unique thought marker appears in the observer window and in no prompt, public log, shared copy, knowledge store, or Android log.
- Conversation loop test: turn caps stop long resident-to-resident talk; public log records it.
- Share tests: before `share_journal`, the other resident cannot see the entry and the public log does not contain it; the observer window can read the original. After a share to one resident, that resident can read the copy and the public log still does not contain it. After a public share, the copy appears on the board, and the original and later journal entries stay out of the public log and the other resident's prompt. Check that the copy does not change when the original journal grows.
- Restart tests: notes, shared copies, gifts, chosen name, and intervention records survive.
- Real phone test: pause, stop a turn, stop the simulation, read journals and chain of thought in the observer window, a decline, a gift, a note, a private share, and a public share. Check the intervention log and confirm no unshared journal text appears in the public log or Android logs.
- **Gate:** resident consent blocks requests; observer access is read-only; every pause, stop, and resume is logged with a reason; sharing is explicit and snapshot-only; no journal text outside the observer window and the owner's prompt; no chain of thought outside the observer window; 24-hour run stays stable.

### Phase 7 — Section 11 step 6: library and books

**Builds**
- A weatherproof book box at the village center. It can become a real library only if residents choose to build one.
- Seed books, limited to the doc's list: world rules, seasons and weather, what is edible, fire, shelter, simple tools, planting and harvest, food preservation, and a blank island map with shape only and no names.
- Physical books: copy, carry, place on a shelf, read, borrow, return. Books have condition and location.
- Reading a book costs time and adds its content to that reader's knowledge. Borrowing is by convention, with no lock.
- `write_book`: a resident can publish its own how-tos, history, stories, or fiction. Published books are readable by all residents and the observer. Journal text enters a book only through a public `share_journal` copy.
- The library browser in the observer UI shows only books placed in the library or book box.

**Could break**
- Seed books may smuggle in goals, personality advice, philosophy, or religion.
- A resident may “know” a book it never read.
- Generated books may be very long and overflow prompts.
- A book may copy a private journal entry without a `share_journal` action.
- Books may be lost on restart or duplicated by a borrow action.

**Verify on the Galaxy S24**
- Review every seed book against the allowed list before it ships. This is a human check plus a content test for banned topics.
- Knowledge tests: reading is the only way a book's content enters a resident's prompt. Borrow, return, and lose cases.
- Token tests: long books are read in bounded chunks; only the relevant bounded section enters a prompt.
- Privacy test: a private journal marker must not appear in any published book unless a share event created it.
- Real phone test: a resident reads a seed book, writes a book, and another resident reads it; restart and confirm all three things persist.
- **Gate:** seed list passes review; knowledge follows reading; journal privacy holds.

### Phase 8 — Section 11 step 7: animals, dog, fire, farming, dreams, art, music

This is the largest content step. Build it in small sub-steps, each with its own on-device run. Stop after any sub-step that breaks a section 2 rule.

**Builds**
- **8a. Animals and dog.** Code state machines only: deer, fish, bees, and birds. Birds sing at dawn and go quiet before storms, as a learnable signal. One dog bonds with one resident, follows at a distance, sleeps by that resident's hearth, and greets them after trips. Residents name the dog and other animals with `name_animal`; names persist.
- **8b. Fire and farming.** Fire gives warmth, cooking, light, and a social center. Careless fire is a slow, visible, recoverable problem: smoke, a scorched patch, or damage to an unsecured build. It never hurts a resident. Fire and farming use the generic verbs: `put_in_ground` puts a seed or cutting into soil that allows it; `combine` pours carried water on a planted tile; `take` harvests a ripe plant and takes seeds; `place` stores seeds. There are no `till`, `plant`, `water`, `harvest`, `save_seeds`, or `cook` verbs; cooking is `combine` with a lit fire or hearth. Weather and season affect growth. Crop failure gives facts and leaves a seed path back. Cooking restores more than raw food.
- **8c. Dreams.** One sleeping prompt per night, after the day's turn. Input fragments come only from the sleeper's own journal, its own conversations, public events, and weather. No other resident's private journal. No tools. One bounded output: a private dream journal entry or a short mood fact. No self-review loop.
- **8d. Art and music.** Carving patterns and pigment painting use `combine` on a carried or built thing. A simple generated melody uses `compose`. No diffusion image generation. A melody can play softly in the observer window. These are add-ons after the survival and social loops are stable.

**Could break**
- Animals can multiply without limit, vanish, or die in ways that create a hidden loss system.
- The dog can bond with two residents, get stuck, or block tiles.
- Fire can spread to the whole island or become an injury system by accident.
- Farming, fire, or art verbs can creep back in and seed a genre script; the generic verbs in section 2 must cover them.
- A failed crop can consume all seeds and create a dead end.
- Dream prompts can pull in another resident's private text, or create a recursive inner loop.
- Art and music can consume storage, battery, or too much build time.

**Verify on the Galaxy S24**
- Fast deterministic runs of 30–90 simulated days for animals, crops, and fire spread. No resident health or injury change. Fire always stops and leaves a repair path.
- Seed tests: a full crop failure still leaves at least one valid path to new seeds.
- Dream prompt audit: no tools, no other journal, input list is allowlisted, output capped. Check logs for no other resident's marker.
- Real phone runs: 72 hours with animals, fire, and farming; then a 14-day soak for thermal and slot-schedule stability. Play a composed melody on the phone and check volume and stability.
- **Gate:** no harm path; no dead end; no privacy leak; thermals still pass. If thermals fail, cut art/music or reduce animal count before reducing resident safeguards.

### Phase 9 — Section 11 step 8: observer UI polish

**Builds**
- Polished map: smooth pan and zoom, chunk drawing, terrain and weather display, resident markers, public buildings, and readable labels.
- Clock and calendar strip, public resident status, public log filters by day and resident, library browser, notice board, and observer welfare controls (pause world, stop turn, stop simulation, resume) with the intervention log.
- Clear onboarding: what the village is, what is public, that journals are private from other residents only, that the observer can read all journals and chain of thought but never feeds back to residents, how resident consent works, and why Ryan's only interventions are pause and stop.
- Backup and restore screens with passphrase entry and a plain warning that the backup includes private journals.
- App health screen: local-only timing, memory, thermal, and slot-lateness data. No upload.
- Accessibility: readable type, contrast, and content labels. Release builds contain no debug clock or test markers.

**Could break**
- The UI can expose a journal or chain of thought through a careless search, deep link, notification, or crash report.
- The map can stutter or overheat if it redraws the whole world every tick.
- A large public log can make the screen slow.
- A debug menu can ship in a release build.
- Backup files can be left in a shared folder.
- Polish can quietly add a feature from section 10.

**Verify on the Galaxy S24**
- Compose UI tests for every screen and the privacy states. Scan release logs and intents for journal and chain-of-thought text; both are allowed only in the observer window.
- Manual pass on the Galaxy S24 over USB: map pan and zoom, open each panel, rotate, background and return. Note any visual problem. Check 30 minutes of map use does not push thermal status over the limit.
- Release build check: no debug clock, no test markers, no admin actions, no avatar or presence for Ryan; journal and chain-of-thought text appear only in the observer window.
- Full backup and restore through the UI, including a wrong passphrase.
- **Gate:** all screens are usable on the phone; privacy checks pass; release build has no debug or admin path; thermal check passes.

---

## 5. Cross-phase acceptance tests for the section 2 rulings

These tests run throughout, not only at the end.

1. **No seeded goals or personalities.** Save prompt snapshots for every scheduled prompt. Assert the allowlist. Search for persona adjectives, suggested goals, and goal fields. Assert that no goal verb exists (`set_goal`, `review_goals`, `plan_tomorrow` are absent from every tool list), that no goal is stored in world state, and that no turn prompt asks for a goal. Goals appear only in the observer's reading of public actions and journals.
2. **Journals private from other residents, and observer access.** Repository tests prove journal reads happen only through the owner's prompt, the journal writer, and the observer read path. The observer can read all journals and every resident's chain of thought. Journal and chain-of-thought text never reach another resident's prompt, the public log, a shared copy without `share_journal`, crash reports, or Android logs. The observer read path changes no state and feeds no prompt. UI tests prove journal and chain-of-thought text appear only in the observer window. A log scan uses unique markers. Sharing works only through an explicit `share_journal` call. The app makes a fixed snapshot copy for the named recipient or the public board; the original stays private from other residents, and later entries never flow into the copy. Prompt snapshots must not say a journal is private from everyone or unread by anyone.
3. **Consent between residents.** A request to another resident (`invite`, `give`) changes nothing until accepted. `decline` blocks it for that request. Silence never counts as yes. A resident can start contact. The world is observer-only; Ryan is not in the world. `ask_for_help` and `teach` do not exist; requests to cooperate go through `talk_to`.
4. **Gentle stakes.** Property tests push energy, hunger, weather, sleep, fire, storms, and crop failure. No death or injury state exists. Health never goes below its floor. Rest works at zero energy. Every failure has a fact and a recovery path. Trying to eat any item is allowed: a non-food item gives a mild fact and a small cost only. No thirst stat exists.
5. **Observer only, welfare stop only.** Search release code and UI for any Ryan action on the world: there is no avatar or presence, talk, gift, invite, advice, edit, spawn, teleport, or force-action control. The only interventions are pause world, stop a turn, stop simulation, and resume. Each stores time, action, turn ID, and a reason. A welfare stop cannot change inventory, stats, stock, knowledge, or journal text; it only halts work. Test that observer views leave the state hash unchanged and no observer text enters a prompt.
6. **Finite resources.** Ledger tests prove stock never goes below zero, regrowth follows the schedule, far-side nodes are richer but finite, and the bridge gates them until repair.
7. **App owns truth.** Feed the model a reply that only narrates “I built a fence.” The state hash must not change. Apply the same action through a valid tool call; it changes once, in one transaction.
8. **Bounded reflection.** Per-turn call, token, and time caps. Journal once per day. Weekly summary once per seven days. No tools in summary or dream. Chain of thought is stored for the observer only, within a per-turn cap, and never enters a prompt or the public log. No self-call loop.
9. **Model neutrality, including abliterated models.** Every shelf entry, official or abliterated, Gemma or non-Gemma, has a pinned commit, byte size, SHA-256, licence, family, and variant. A bad hash or short file is rejected the same way for all entries. One world uses one model entry and hash for both residents. Comparison worlds use the same seed.
10. **Experimental controls are configuration.** Rename a phenomenon in config and check every resident-facing prompt and result uses the new name. Turn energy or hunger off and check the matching rule stops applying while rest, sleep, and the health floor still work. No test can pass by editing a hardcoded constant.
11. **Self-naming.** A resident has only a neutral placeholder until its own `choose_name` call. Prompt snapshots contain no seeded name, pronoun set, or trait.
12. **Observer access never feeds back.** Put a unique marker in a test journal, another in a test turn, and another in test chain of thought. All three appear in the observer window. None appears in another resident's prompt, the public log, a shared copy without `share_journal`, a knowledge store, an Android log, or a crash report. Reading the observer window leaves the state hash unchanged. Pause and stop with a reason halt the world; without a reason they are refused.
13. **Descriptive replies only.** Feed sample replies for `look_around`, `examine`, `check_self`, `check_inventory`, and `read` to the reply checker. Reject any reply with prescriptive language: advice (“You should eat.”), a suggestion (“Try resting.”), a rating (“A good food source.”), a purpose (“Use this to build a shelter.”), or a goal hint (“You need a plan for tomorrow.”). Accept descriptive replies such as “Your stomach is empty.” and “Energy 20/100.” Assert that every production template and every real reply stored in a test run passes. Failure replies are also checked and must give physics facts only.
14. **Generic tool surface.** The tool list in every prompt equals the v1 list in section 2. Assert that no goal, help, teach, drink, or purpose-specific verb is present (`set_goal`, `review_goals`, `plan_tomorrow`, `ask_for_help`, `teach`, `drink`, `build`, `repair`, `decorate`, `gather`, `collect_water`, `chop`, `mine`, `fish`, `craft`, `cook`, `till`, `plant`, `water`, `harvest`, `save_seeds`). Assert that no tool description names a purpose, a goal, cooperation, or a genre. Assert that `decline`, `share_journal`, `place`, and `combine` are present, and that `place` assembles and repairs structures while `combine` makes surface changes such as carving. Assert that world state has no goal field and no thirst stat.
15. **Journal wording and chain of thought.** Prompt snapshots and the `write_journal` tool description say only that other residents cannot read the journal. Assert that no prompt, tool description, or reply says the journal is private from everyone, unread, or hidden from the observer. Assert that the observer window can read all journals and every resident's chain of thought, and that chain of thought never enters a prompt, the public log, a shared copy, resident memory, or Android logs.

---

## 6. How we verify on the Samsung Galaxy S24

**Setup**
- Target phone: Samsung Galaxy S24 with 8 GB RAM. All Phase 0 benchmark and thermal gates run on this phone. Gemma 4 E2B abliterated is the baseline; E4B is a stretch experiment only (thermal severe on the S24).
- Enable Developer options and USB debugging on the Galaxy S24. Connect it over USB and authorize this computer.
- Use the phone's 80% charge limit. Keep it plugged in for long runs. Keep the screen off for real-time tests.
- Model files stay out of git. Download them on the phone through the Model Shelf. Before an airplane-mode run, download and verify the needed model.
- The Model Shelf screen shows the loaded model name, file hash, backend, action format, and free storage. A world refuses to start if its recorded model hash is missing or different.

**Commands (examples; exact paths get filled in at Phase 0)**

```bash
adb devices
./gradlew test
./gradlew :app:assembleDebug
./gradlew :app:installDebug
adb logcat -s GemmaVillage
adb shell dumpsys meminfo <package>
adb shell dumpsys thermalservice
adb shell dumpsys battery
adb shell dumpsys activity services <package>
```

- `adb` is the Android debug tool that talks to the phone over USB.
- `dumpsys` asks Android for its own records: memory, heat, battery, and running services.
- Desktop tests run the deterministic `:core` rules without waiting for a phone.
- Device tests run the real Android app, database, service, and model.

**Soak ladder**

| Run | When | What it proves |
|---|---|---|
| 30 minutes | Phase 0 and every phase | Model speed, memory, heat baseline |
| 8 hours (one world day) | Phase 1, 3, 4, 6 | Full hourly day schedule (16–18 action turns), journal, sleep |
| 24 hours | Phase 2, 4, 5, 6 | Restart, backup, catch-up, long-run stability |
| 72 hours | Phase 3, 8 | Sustained heat, slot schedule, wider system |
| 14 days | Phase 3 and final | Resident count, thermals over time, memory leaks |

**Pass targets for every real run**
- Zero crashes and zero lost world state.
- Zero privacy leaks: journal text appears only in the observer window and the owner's own prompt and journal memory; chain of thought appears only in the observer window; neither appears in another resident's prompt, the public log, shared copies without `share_journal`, or Android logs. No prompt says a journal is private from everyone.
- Every pause, stop turn, stop simulation, and resume has a stored reason and appears in the intervention log.
- No observer view changes the world state hash.
- Every state change comes from a valid tool and one transaction.
- Every prompt uses the v1 verb list, and perception and self replies contain no prescriptive language.
- Every slot finishes its turns inside its 20-real-minute window. Slots do not overlap; a slow turn delays the next slot.
- No sustained severe thermal status and no Android heat warning. Battery temperature target is under 40°C; record the real value even if it is lower.
- No low-memory kill of the app.
- The phone still holds the 80% charge limit and the app releases its wake lock when stopped.

**Debug fast clock**
- The fast clock (20 seconds per slot, 8-minute day) exists only in separate debug test worlds in their own database (`village_test.db`). The living world is never a test fixture: tests, bench prompts, markers, and the fast clock cannot touch `village_living.db`.
- Living-world pauses, stops, resumes, and gaps are logged interventions with reasons. The living world keeps the 30-real-second slot and the 12-minute day.
- Release builds have no test world, no fast clock, and no cheat buttons.

---

## 7. Main risks and controls

| Risk | Control |
|---|---|
| A small or large model calls wrong tools or wrong arguments | Model-specific bench; native tool calling or text format chosen by measured results; manual execution; schema limits; app-side validation; one action at a time; clear failure facts. |
| Tool surface nudges behavior | One fixed v1 verb list in section 2; no goal, help, teach, drink, or purpose-specific verbs; tool descriptions say only what a body does; replies are descriptive only; tests assert the list and reject prescriptive text. |
| Model download is corrupt, slow, or fills storage | Pinned commit and SHA-256; resume and pause; free-space check; verified shelf entries only; delete unused models. |
| A different model changes behavior or identity | Both residents share one model per world; no mid-world model switch in v1; compare models on the bench and in new worlds with the same seed; record the model hash. |
| Galaxy S24 GPU or CPU backend errors | Validate all numbers against state; compare GPU and CPU in Phase 0 on the S24; keep a CPU fallback; log the backend and model hash. |
| 8 GB RAM is too small for E4B or long runs | Gemma 4 E2B abliterated is the baseline; E4B is a stretch experiment only (thermal severe on the S24); measure peak memory and headroom; keep one model loaded at a time; stop a model that leaves too little memory. |
| Identity bleed between residents | Fresh conversation per turn; per-resident prompt allowlist; per-resident knowledge store; marker tests on every build. |
| Model narration treated as truth | Every mutation goes through the tool validator and one database transaction. State hash test. |
| Journal privacy leak or observer feedback | Separate journal store, private from other residents only; journal text readable only in the owner's prompt and the read-only observer window; chain of thought readable only in the observer window and stored only for the observer within a per-turn cap; neither in another resident's prompt, the public log, or Android logs; journal wording says private from other residents only; observer reads change no state; explicit share action; encrypted backup; marker scans. |
| Chain of thought leaks or nudges behavior | Thought text is stored only in the observer-only record, within a per-turn cap; never enters a prompt, the public log, a shared copy, resident memory, or Android logs; marker tests. |
| Welfare stop corrupts a turn or goes unlogged | A stop ends at the last validated tool in one transaction; a reason, time, and turn ID are required for every pause, stop, and resume; resume replays only the pending turn. |
| Android kills the heartbeat | Foreground service, partial wake lock, persistent slot queue, idempotent turns, catch-up on launch, boot receiver. |
| Catch-up too heavy after days off | Deterministic simulation for time, weather, and resources; capped resident decision points; no engine-written journal text. |
| Heat or slow turns with two residents | Serial turns; cap calls and output; start with one resident; 14-day soak before keeping two; fall back to one resident or a smaller model if needed. Do not add a third. |
| Runaway reflection or conversation loops | Per-turn caps; one journal turn per day; one weekly summary; no tools in summary or dream; no model-to-model tool calls. |
| Abliterated or third-party bundle is bad, mislabeled, or unsafe to load | Pinned commit, byte size, SHA-256, licence, and public card are stored per entry; the file must pass load and bench on the phone; failed checks delete the file. Abliterated entries use the same gate as official entries. |
| Non-Gemma model has weak or different tool calling | Bench both action formats per model; runtime thinking is off for bench turns; chain of thought is kept out of prompts and shown only to the observer; each entry records its own tool support and chosen format. A model that fails the bench stays out of live worlds. |
| Experimental controls leak or get hardcoded | Config is stored and versioned with the world; prompts and rules read only from config; tests rename phenomena and toggle body rules; changes are public. |
| Scope creep into section 10 | Each phase has one exit gate. New features wait for a conscious decision. |

---

## 8. Choices confirmed for v1

1. **Models.** The app ships with no model. The Model Shelf downloads pinned LiteRT-LM files from Hugging Face and lets Ryan test different model sizes, official Gemma, abliterated Gemma, and non-Gemma families. Both residents in a world use the same model, backend, and action format. Changing the model for a living world is out of v1. Compare models on the bench and in new worlds with the same seed.
2. **Starting model.** The baseline is the generic Gemma 4 E2B IT build on the Samsung Galaxy S24, GPU first, CPU fallback. E4B is a stretch experiment. The Tensor G5 build stays in the catalog for Google Tensor G5 phones but is not a candidate on the S24. Abliterated E2B and E4B, Qwen3, and Llama 3.2 1B (licence and import) are the next bench entries. Smaller models are added only after they pass load and action-format checks.
3. **Resident count.** Two residents for v1. The slice starts with one and adds the second in Phase 3. If the 14-day soak fails with two, fall back to one. Do not add a third.
4. **Skills.** No skill progression in v1. No skill stats, practice bonuses, or skill text in prompts.
5. **World size.** 256×256 tiles for v1, in 16×16 chunks. The slice uses 64×64. Tune walking costs so a far-side trip fits the hourly day at 8 tiles per sandbox hour.
6. **Action format.** Decided by the S24 bench on 2026-12-26: LiteRT native tool calls beat text lines in every pairing and are the action format; simple `verb key=value` text lines are a fallback only. Record which format each model entry uses. One world keeps one format for both residents.
7. **Ryan's view and role.** The world is observer-only. Ryan has no avatar or presence in the world. The map, full public log, all resident journals, and chain of thought are visible in a read-only observer window. There is no talk, gift, or advice. Observer access never feeds back to residents.
8. **Journal sharing.** An explicit `share_journal` verb. The resident chooses one entry and a named person or the public board. The app copies that entry as a shared note. The original stays private from other residents, and no later entry enters the copy.
9. **App and package name.** Display name “Gemma Village”. Package ID `com.gemmavillage.app`; it is not shared with The Council.
10. **Self-naming.** Residents start with a neutral placeholder and can name themselves through an explicit `choose_name` action. The engine never assigns a name, pronoun set, or trait.
11. **Action and journal prompts (prompt fix 2026-12-26).** The live prompt lists no tools; only the tools that act this turn go into the native tool schema (Phase 1 action: walk_to, take, eat, rest, sleep; journal: write_journal). It ends with exactly “Call exactly one tool now.”. Perception has no raw coordinates; coordinates appear only on walk targets for `walk_to`. World rules are trimmed to what affects the turn. The journal turn fires when night sleep starts and asks exactly “What happened today, and what do you want to remember?” followed by the call line. It stays neutral: no “what did you learn” or goals wording without a new ruling.
12. **Abliterated models.** Chosen abliterated Gemma variants are first-class pinned shelf entries with the same checks as official entries. The first pair is the csabag76 Gemma 4 E2B and olekk Gemma 4 E4B builds; more can be added as pinned catalog entries.
13. **Cross-model comparison.** The shelf and engine support non-Gemma families (Qwen3 1.7B, Qwen3 0.6B, and Llama 3.2 1B through licence-gated import) via the same loading path. Compare models across new worlds with the same seed. One world still uses one model.
14. **Experimental controls.** Phenomenon names and body-rule toggles (energy, hunger) are stored configuration from Phase 0. Controls ship after v1. Defaults keep the baseline rules.
15. **Observer welfare controls.** Ryan can pause the world, stop one resident turn, stop the whole simulation, and resume. Each pause, stop, and resume requires a reason and is logged with time, action, turn ID, and reason. These are his only interventions.
16. **Target phone.** Samsung Galaxy S24 with 8 GB RAM. All Phase 0 benchmarks and thermal gates run on the S24. Gemma 4 E2B abliterated is the baseline; E4B is a stretch experiment only (thermal severe on the S24); cross-family comparison waits for 1.7B-class models.
17. **Consent and sharing.** Consent applies between residents only. `share_journal` stays a resident-to-resident or public verb. The world is observer-only.
18. **Tool surface.** Verbs describe what a body does, not why. The generic core is `take`, `combine`, `place`, and `put_in_ground`; purpose-specific verbs (gather, chop, mine, fish, collect_water, craft, cook, till, plant, water, harvest, save_seeds, build, repair, decorate) are out. `build`, `repair`, and `decorate` fold into `place`; surface changes such as carving go through `combine`. `set_goal`, `review_goals`, `plan_tomorrow`, `ask_for_help`, `teach`, and `drink` are out; there is no thirst stat. Goals are read from actions and journals. `eat` tries any item and properties decide the mild result. `examine`, `check_self`, and other perception replies only describe. `decline` and `share_journal` stay.
19. **Journals and chain of thought.** Journals are private from other residents only. The observer can read all journals and every resident's chain of thought in the read-only observer window. No prompt or tool description tells a resident its journal is private from everyone. Observer access never feeds back to residents. The world is observer-only.

---

## Runtime notes (checked 2026-12-24; S24 hardware note added 2026-12-25)

- LiteRT-LM Android (Kotlin) guide, including manual tool calling: <https://developers.google.com/edge/litert-lm/android>
- Gemma 4 on LiteRT-LM, including E2B and E4B bundle sizes and tool use: <https://developers.google.com/edge/litert-lm/models/gemma-4>
- Gemma 4 E2B IT LiteRT-LM repo (Apache-2.0, public), commit `c6a1202a829ddd234650c1adaebfa7215c935c8b`: `gemma-4-E2B-it.litertlm` 2,481,831,936 bytes, SHA-256 `3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415`; `gemma-4-E2B-it_Google_Tensor_G5.litertlm` 3,206,299,658 bytes, SHA-256 `72d056066f34362adcecf6b76995de67ad899f6f33dfe9079593c1acd2984191`: <https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm>
- Gemma 4 E4B IT LiteRT-LM repo (Apache-2.0, public), commit `b36a48015f01c40eb6f973fc4dd3b7e67d1f734e`: `gemma-4-E4B-it.litertlm` 3,486,040,064 bytes, SHA-256 `5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d`: <https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm>
- Abliterated Gemma 4 E2B (Apache-2.0, public), `csabag76/gemma-4-E2B-it-abliterated-litert-lm`, commit `6e6d6e68ab2ff9873e01d69d6c3421658fb4c840`: `gemma-4-E2B-it-abliterated.litertlm` 2,588,147,712 bytes, SHA-256 `0ebc29dcd1533a46a84b0078656ffa7010eaa07282fd2b0b6586556373409fd9`.
- Abliterated Gemma 4 E4B (Apache-2.0, public), `olekk/gemma-4-E4B-it-abliterated-litert-lm`, commit `a4eecccd3b0ba1777660180cda60a396eedcb8aa`: `gemma-4-E4B-it-abliterated.litertlm` 3,659,530,240 bytes, SHA-256 `f5a6625e0368e853743c91b39fa6ac6a8add1fc4825b18f98f518966610f2a88`.
- Qwen3 1.7B (Apache-2.0, public), `litert-community/Qwen3-1.7B`, commit `3e71fdc616e563401dead2e0992fbf39c79390f6`: `Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm` 977,184,032 bytes, SHA-256 `2a72330b504a6596d53a2c00923c57173b10f1b83e6a541213ffec08d1fc5de8`. Needs LiteRT-LM 0.18.0 or newer. Thinking is on unless `enable_thinking` is false; the app turns it off for bench and live turns for now.
- Qwen3 0.6B (Apache-2.0, public), `litert-community/Qwen3-0.6B`, commit `8d42ab5f1db14cad987fac57aeb17d070f9e180d`: `Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm` 343,490,560 bytes, SHA-256 `bf1aba9ce8d963124407353c6aa4cbf72eba78db21ae133de983eac672ce83e0`.
- Llama 3.2 1B (Llama 3.2 Community Licence, gated), `litert-community/Llama-3.2-1B`, commit `fd0e16d32f23ffc87473750e294fef8d8bf081e1`: `llama3_2_1b_mixed_int4_gpu.litertlm` 963,903,488 bytes, SHA-256 `c6f21c5304c40f45b69e5bfb15bb45acbaad7938e941d25a0a391aef0ec6ac27`. Validated on CPU; other accelerators still under validation. The resolve URL returns 401 without a licence acceptance, so the shelf uses the import path and stores no token.
- LiteRT-LM Android library `com.google.ai.edge.litertlm:litertlm-android:0.21.0` (Google Maven) on 2026-12-24. `Backend` has `CPU()`, `GPU()`, `NPU(...)`, and `GOOGLE_TENSOR()`; `EngineConfig` takes `modelPath`, `backend`, `maxNumTokens`, and `cacheDir`; `ConversationConfig` takes `automaticToolCalling`, `tools`, `thinkingConfig`, and `maxOutputToken`. Manual tool calls arrive on `Message.toolCalls` and go back with `Message.tool`. The library brings kotlin-reflect 2.4.0, so the app compiles with Kotlin 2.4.
- Gemma 2 2B IT LiteRT repo (Gemma license, gated, `.task` files for MediaPipe, not LiteRT-LM): <https://huggingface.co/litert-community/Gemma2-2B-IT>
- MediaPipe LLM Inference is maintenance-only and points to LiteRT-LM: <https://developers.google.com/edge/mediapipe/solutions/genai/llm_inference/android>
- LiteRT sample using Gemma 4 E2B with one conversation per request and `automaticToolCalling = false`: <https://github.com/google-ai-edge/litert-samples/blob/main/samples/litert_lm/voice_assistant/README.md>
- Field report on Gemma 4 E2B tool arguments on a Pixel 10a GPU, a risk to test: <https://github.com/google-ai-edge/LiteRT-LM/issues/2202>

- Target phone: Samsung Galaxy S24, 8 GB RAM. Region models use a Snapdragon 8 Gen 3 or Exynos 2400 chip; neither is a Google Tensor G5. Generic Gemma 4 E2B is the baseline; E4B is a stretch experiment.

Public speed numbers are only estimates for this plan. The Samsung Galaxy S24 measurements in Phase 0 decide the backend and model. The Tensor G5 variant is listed in the Hugging Face repo, but it is not a candidate on the Galaxy S24, which has no Google Tensor G5 chip; its runtime path (`Backend.GOOGLE_TENSOR` is the first candidate on a Tensor phone) and speed stay unconfirmed. Sizes and hashes above come from the Hugging Face API at the pinned commits on 2026-12-24. The shelf pins files by commit, not by “main”.

---

## Phase 1 fix notes (2026-12-26)

All work was done on TEST worlds only. The existing living world (seed 3) was not opened, migrated, deleted, or resumed; DB schema stays at version 3 and new log tables (`round_logs`, `journal_places`) are created lazily inside the TEST database when a round ends.

- **Journal and retries.** `write_journal` and every other tool now parse the text-form fallback `<|tool_call>call:name{...}` when native tool calls are empty (also `key=value`, JSON-shaped arguments, several calls, missing closing tag, and an unclosed last brace). Each action or journal round has at most 3 attempts (`TurnPolicy.MAX_TURN_ATTEMPTS`): thinking budget 512 / 256 / 0. A round with no valid call is FAILED: it does not consume the slot or advance the clock; after the last attempt the world pauses at that slot with a `TURN_FAILED` intervention. A refused call is a valid call: it spends the hour and returns the physics fact. A pending night journal is finished at the held slot before the clock moves on.
- **Walk by target.** `walk_to` takes only `target` (home or a thing name such as `berry_bush_1`); the engine resolves the path. Perception uses plain words (`A berry bush is at your feet, with 5 berries. Its name is berry_bush_1.`). Ids appear only as tool arguments and in the observer log.
- **Sense of place.** Every prompt states the place type, relation to home, nearby landmarks, and things in sight with directions. Home is stated as a dry shelter in the rules; sleeping at home has no cold-night health loss, sleeping outside on a cold night costs 1 health per cold hour (floor 25).
- **Body as sensation.** The resident prompt uses descriptive lines only (for example “Your stomach feels empty.”, “Your limbs feel heavy.”). Numbers stay in world state, the observer card, and the run log. Thresholds live in `BodyRuleConfig` and are written into every run header. Pressures: hunger +2/hour, 5-berry bush = 5 × 12 = 60 hunger (about two days of hunger rise); walk 1 energy/tile, take 2, rest +8/hour, nap +15, night sleep +8/hour (rain −2, cold −2 per hour: a 9-hour night returns +54 at home, not a full refill); cold night outside home −1 health/hour, health floor 25.
- **Layered prompt with hard caps.** `HOW THINGS WORK` (560 tokens), `BODY` + `IN YOUR PACK` (520), `LAST FEW HOURS` (400), `EARLIER TODAY` (540), `OWN JOURNAL` (440). The newest 2 journal entries are always kept; older entries are ranked by place distance plus age in days (distance + ageDays × 6). No chain of thought, summaries, goal rankings, or loop flags enter a prompt. The newest journal entries, today’s weather changes, and body sensation changes are derived mechanically from the history and journal rows; a crash-recovered turn with a saved call stays in the day’s events without invented body numbers. Prompt version `phase1-layered-2026-12-26.1`.
- **Sampling and clock.** Defaults: temperature 0.8, top_p 0.95, top_k 40. Run headers log sampling, context size, thinking budget, model id/sha256, seed, prompt version, and body config. Test fast clock: the next slot starts 1000 ms after the previous round ends, so every in-world hour gets a turn; living-world clock unchanged (missed slot starts skipped and logged).
- **Framing and logs.** Action prompt ends with `What do you do?` then `Call exactly one tool now.`; journal prompt ends with `What happened today, and what do you want to remember?` then `Call exactly one tool now.` No game/simulation/user wording remains in resident text. Per-round log: prompt token counts by layer, raw model output, finish reason, thinking tokens, output tokens, attempt lines, chain of thought (observer only), call, result, journal entries, warnings. Run logs start with a UTF-8 BOM and use ASCII `|` separators.
- **Export.** `Export backup` writes a JSON backup of a paused world (snapshot, state hash, meta, journals with places) for off-device copy. Restore UI is later.
- **Phase 1 exit test (core JVM simulation).** `Phase1ExitSimulationTest` runs a scripted TEST world (seed 7) through two full days with text-form tool calls, forced no-tool-call and budget-exhausted retries, a 25.5 s slow round, and two force-stops with relaunch (mid-turn at Day 1 16:00 after the call was saved, and after the sleep action at 21:00 before the journal). Result: 2 journals saved (slots 15 and 39), 32 awake action turns with no hour skipped, 0 refused/invalid calls, 0 failed turns, 0 completed turns without a tool call, slot 10 not replayed and its applied action still in the Day 1 journal prompt, inventory intact, every round with layer token counts. Artifacts: `dist/gemma-village-phase1-sim-run-log.txt`, `dist/gemma-village-phase1-prompt-action.txt`, `dist/gemma-village-phase1-prompt-journal.txt`, `dist/gemma-village-phase1-prompt-action-day2.txt`. This is a core JVM simulation with a scripted model, not a phone run with a real LiteRT-LM model.
- **Build and tests.** 117 core tests pass; `:app:assembleDebug` builds. APK: `dist/gemma-village-phase1-debug.apk` and `gemma-village-phase1-debug.apk`, SHA-256 `e5b66860cbfd5fad660fa6f54d9cd0ad395165f101bae09e6ccb7013d715eb18`. Not verified on the S24 in this environment: real model run, native tool-call emission, on-device force-stop, and live UI screens. The living world was left untouched.
