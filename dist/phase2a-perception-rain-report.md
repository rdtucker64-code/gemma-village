# Perception distance bands and rain exposure

Date: 2026-12-27. Version: `0.2.9-perception-rain` (`versionCode = 12`). Verified on TEST worlds only.

## 1. Distance bands

Sight radius default is **15 tiles** (was 4), editable in `Body parameters` (1..16). Look results use four distance bands and no tile counts:

| Grid distance | Look wording |
|---|---|
| 0-1 (reach) | `at your feet` |
| 2-4 | `a few steps away` |
| 5-9 | `a short distance away` |
| 10-15 | `further away` |

- A thing at distance 5 east reads: `A berry bush east, a short distance away, with 5 berries. Its name is band_5.`
- A thing at distance 1 reads: `A berry bush is at your feet, with 5 berries. Its name is band_1.`
- Landmarks inside sight use the same bands: `Woods begin to the west, a few steps away.`, `The shore lies to the east, further away.`, and `Woods begin at your feet.` when adjacent.
- Sight radius 15 hides a thing at distance 16. Setting sight radius to 2 hides distance 4.
- Known and remembered places beyond sight are unchanged: `PlaceText.relativeTo` still says `a walk east` at 12 tiles, and `shelterRelation` still says `a walk east of the shelter`.
- Both voices and both action formats: first person reads `I see a berry bush east, a short distance away, with 5 berries...`; name-addressed keeps the band text after the name header; fuzzy `look around` and native `look_around` return the same look text. Landmark lines keep their bands in every voice. The take out-of-reach refusal now uses a band (`The berry bush is south-east, a few steps away. It is out of reach.`) instead of a tile count.

## 2. Rain exposure

`WeatherExposure` classifies the resident's tile as `SHELTER` (home roof), `WOODS` (tree cover), or `OPEN` (everything else). Rain extra effort for walk and take, the sleep wet recovery penalty, and the wet health loss apply only on open ground.

### Test arithmetic

| Action in rain | Shelter roof | Woods (tree cover) | Open meadow |
|---|---|---|---|
| Walk (energy start 100) | Home to target 2 tiles away: 100 - 2 = **98** | Woods to adjacent meadow, 1 tile: 100 - 1 = **99** | Open to shelter, 2 tiles + rain extra: 100 - 2 - 1 = **97** |
| Take (energy start 100) | Base cost 2: 100 - 2 = **98** | Base cost 2: 100 - 2 = **98** | Base 2 + rain extra 1: 100 - 2 - 1 = **97** |
| One sleep quarter, energy 30 | +4 recovery: **34**, health **90** | +4 - 1 outdoor exposed: **33**, health **90** | +4 - 1 outdoor exposed - 2 wet: **31**, health **89** (hour-start wet loss) |

Sleep uses a stable rain hour start so the weather does not interrupt the turn. The wet penalty is removed under tree cover; the general outdoor exposed penalty (`-1`) still applies in the woods because she is not in the shelter. Wet health loss is zero in the woods.

### Perception and weather-alert text

| Cover | Rain look line | Snow look line | Rain-start alert | Snow-start alert |
|---|---|---|---|---|
| Shelter roof | `Rain falls outside the dry shelter.` | `Snow falls outside the dry shelter.` | `Rain begins outside the shelter.` | `Snow begins to fall outside the shelter.` |
| Woods | `Rain falls through the branches.` | `Snow falls through the branches.` | `Rain begins to fall through the branches.` | `Snow begins to fall through the branches.` |
| Open meadow | `You feel rain on your skin.` | `You feel snow on your skin.` | `Rain begins to fall on your skin.` | `Snow begins to settle on your skin.` |

`BodySensations.weatherLines` uses the same cover wording. A sleeping resident is woken by new rain or snow only when open to the sky; thunder still wakes a sheltered or woods sleeper.

## 3. Cover transitions

Cover is a threshold alert queued by the move result only when cover changes during rain or snow:

- Entering woods from the open meadow in rain: `The rain no longer falls on your skin.`
- Leaving woods for the open meadow in rain: `Rain falls on your skin.`
- Entering the shelter from the open meadow in rain: `The rain no longer falls on your skin.`
- Leaving the shelter into the open meadow in rain: `Rain falls on your skin.`
- Same for snow: `The snow no longer falls on your skin.` / `Snow falls on your skin.`
- Moving inside the same cover (open to open, woods to woods, or woods to shelter while already covered) produces no cover alert.
- Both native tool calls and fuzzy text calls queue the same alerts. Both voices deliver them through `buildEnvironmentUpdate`: second person keeps the canonical line, first person gives `The rain no longer falls on my skin.` / `Rain falls on my skin.` (and snow), and name-addressed prefixes the resident name.

## 4. Sample look result in rain: cover vs open

Full sample: `dist/phase2a-perception-rain-sample.txt` (84 lines, 5,288 bytes). It also includes the band boundary lines, cover alerts, and sleep table.

### Under the shelter roof

```
Where you are
You are in a dry shelter in a meadow.
Woods begin to the west, a few steps away.
Grey daylight shows under the rain.
Rain falls outside the dry shelter.
What you see
- A berry bush is at your feet, with 5 berries. Its name is berry_bush_1.
- A fiber plant south-east, a few steps away, with 3 handfuls of fiber. Its name is fiber_plant_4.
- A berry bush south-east, a few steps away, with 3 berries. Its name is berry_bush_3.
- A wood pile north-west, a short distance away, with 3 pieces of wood. Its name is wood_pile_10.
```

### In the woods (tree cover)

```
Where you are
You are in the woods, a walk north-west of the shelter.
The shore lies to the north, a few steps away.
Water lies to the north-west, a few steps away.
Grey daylight shows under the rain.
Rain falls through the branches.
What you see
- A fiber plant is at your feet, with 6 handfuls of fiber. Its name is fiber_plant_8.
- A berry bush east, a few steps away, with 6 berries. Its name is berry_bush_7.
- A berry bush south-east, a short distance away, with 3 berries. Its name is berry_bush_4.
- A berry bush south-west, further away, with 6 berries. Its name is berry_bush_6.
```

### Open meadow

```
Where you are
You are in a meadow, just east of the shelter.
Woods begin at your feet.
The shore lies to the east, further away.
Grey daylight shows under the rain.
You feel rain on your skin.
What you see
- A berry bush is at your feet, with 5 berries. Its name is berry_bush_1.
- A fiber plant south-west, a few steps away, with 5 handfuls of fiber. Its name is fiber_plant_1.
- A berry bush south-east, a few steps away, with 3 berries. Its name is berry_bush_3.
- A wood pile north-west, a short distance away, with 3 pieces of wood. Its name is wood_pile_10.
```

## 5. Tests and arithmetic

Core suite final run (`:core:test`, JVM, offline): **total 194, passed 194, failed 0, errors 0, skipped 0**.

- Previous suite: 188 tests.
- New `PerceptionRainCoverTest`: 6 tests (distance band boundaries and sight radius; landmarks/voices/remembered places; rain walk/take/sleep arithmetic; rain and snow cover transitions plus voice delivery; rain/snow perception text; sample writer).
- Updated existing tests for the new behavior: `BodySensationsTest` (rain at the shelter now reads outside), `WorldWeatherTest` (rename test evaluates the open-sky line away from the shelter), and `Phase2ALogAndRoundTripTest` (energy after take at the dry shelter in rain is 78 instead of 77 because the rain effort extra no longer applies under the roof). No test methods were deleted.

Failure classification: final run has 0 failures. Development failures fixed before the final run were the old shelter-rain expectation in the two body-weather tests, the old shelter-take energy expectation in the log/round-trip test, and one new-test assertion typo for the first-person `I see a berry bush...` sentence.

## 6. APK

- Path: `dist/gemma-village-perception-rain-debug.apk` (copy in `app/build/outputs/apk/debug/app-debug.apk` and root `gemma-village-perception-rain-debug.apk`).
- Size: **77,277,053 bytes**.
- Package: `com.gemmavillage.app`; versionCode **12**, versionName **`0.2.9-perception-rain`** (checked with `aapt2 dump badging`).
- SHA-256: `356cf6a9b29f09891c19ead0236ee210a0e2b7f4257106798a33d5a044ec0bb4`.

## 7. Confirmations

- All tests and samples use TEST worlds only (seed 7).
- Nothing was installed on any phone.
- Seed 3 / the living world was not touched; no `*.db` files exist in the workspace.
- APKs are not committed to Git.
- GitHub push includes the local log cleanup changes that were not pushed in the previous turn, plus this perception/rain round; see the chat report for the new `main` commit hash.
