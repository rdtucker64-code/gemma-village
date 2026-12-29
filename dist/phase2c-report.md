# Phase 2C Report — Seasons, Animals, Hunting/Fishing Tech & Body-Schema Payoffs

- **Version**: `0.4.0-phase2c` (`versionCode = 26`)
- **Base commit**: `b0f8362` (ambient perception, prompt builder sections, plain-text journal turns)
- **Schema**: `WorldState.schemaVersion = 5` (schema 4 → 5 migration auto-runs on `TEST` snapshots only; `LIVING` snapshots `< 5` throw `WorldMigrationRequiredException`; Seed 3 untouched)

## Implemented Decisions (D1–D12)

- **D1 (Verb surface)**: No new verbs added; `look_around` stays removed (ambient perception). Hunting, shooting, fishing, netting, trapping, and carcass processing route through `take`, `combine`, and `place`.
- **D2 (Bow + arrow)**: Accepts `combine(bow, arrow)` (auto-targets nearest visible rabbit/bird) and `combine(bow/arrow, animal)` (carrying the other piece). Shot result always names the animal shot at, computes hit chance by distance band + stone-tipped arrow bonus, and rolls arrow recovery.
- **D3 (Carcass processing)**: Mechanical language (`kill`, `cut`, `skin`, `pluck`). Sharp edge (`sharp_stone` / stone-head stick) yields meat + hide + bone/feathers cleanly; bare hands (`take raw meat` or `combine hands, dead rabbit`) yield raw meat only.
- **D4 (`fiber_net`)**: `woven sheet of twisted fiber with holes` is a `MEDIUM` hand item with no carry or rest bonus (fishing and bird catching only).
- **D5 (`hide_wrap`)**: `hide wrapped and tied` is a `SMALL` passive pack item reducing cold sleep recovery penalties (50% default) and cold-only health loss.
- **D6 (Mature planted seeds)**: Reaching max `growthStage` makes the grown plant visible in ambient perception; `take` harvests `2 berries` + `1 seed` and resets the plant to stage 1 (sustainable farming loop, slowed/paused in winter).
- **D7 (Shelter improvement)**: `l3_shelter_improvement` removed from `TechTree` and `CombineResolver`.
- **D8 (Fire warmth)**: `FireRules.warmthRadius` wired into `WeatherExposure.hasFireWarmth`, `SkyText` (*"Warmth from the fire reaches your skin."*), and sleep cold-penalty cancellation.
- **D9 (Seasons)**: `SPRING -> SUMMER -> FALL -> WINTER`, default `30` days/season starting in `SPRING`, editable in World Parameters, locked at creation, logged in run-log header. Weather gated by season (`SNOW` winter only, `COLD_NIGHT` fall/winter, `WARM_DAY` summer). Ambient perception shows light/temperature/plant-state prose without naming the season; `examine("season")` / `examine("sky")` reveals the seasonal cue.
- **D10 (Meat/egg food values)**: `raw_meat` (+14 hunger, flat -5 health), `cooked_meat` (+32 hunger, +3 health, best food), `egg` (+6 hunger, 0 health), `cooked_egg` (+12 hunger, +1 health).
- **D11 (Insects)**: Spawn near berry bushes, dormant in winter/wet weather, default `10%` sting chance (`-1` health, editable).
- **D12 (Schema & naming)**: Schema 5 (`TEST` migrates, `LIVING` blocked), `versionCode = 26`, `0.4.0-phase2c`. Resident-facing snare label is `"loop of long twisted fiber held by sticks"` (never `"snare"`).

## Test Arithmetic

- Baseline on `b0f8362`: `255` core tests + `6` app unit tests = `261` total.
- Added in `Phase2CTest`: `6` new tests (seasons/weather/no-leak perception, winter regrowth + mature planted seed harvest, animal spawning/fleeing/snare naming & catch/reset, Phase 2C tech/bow/fishing/carcass/warmth payoffs, schema-5 living-world block vs TEST migration, scripted multi-season/hunting TEST run).
- **Result**:
  - `:core:test`: **261/261 passed** (`0` failed, `0` errors, `0` skipped)
  - `:app:testDebugUnitTest`: **6/6 passed** (`0` failed, `0` errors, `0` skipped)
  - **Total**: **267/267 passed**
- Sample log: `dist/phase2c-sample.txt`
