# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A single-module Java project that analyzes Korean Lotto (로또 6/45) draw history with an ensemble of statistical pattern detectors and prints a ranked recommendation plus 5 filtered game combinations. All console output is in Korean.

## Build & run

There is no Maven/Gradle/build script — this is an IntelliJ IDEA Java module (`mskim.iml`) using the inherited project JDK and a flat `src/` source root in the default (unnamed) package.

The intended run flow is **IntelliJ → run `LottoPatternAnalyzer.main`**. `Main.java` is just the IDE-generated "Hello and welcome!" template; ignore it.

CLI equivalent (must be invoked from the **project root** — see CSV path note below):

```bash
# compile
javac -d out/production/mskim src/*.java
# run (no args)
java -cp out/production/mskim LottoPatternAnalyzer
```

There are no tests, no linter config, and no CI.

`pick3_backtest.py` (stdlib only, `python3 pick3_backtest.py`) walk-forward backtests 24 simple ways of choosing 3 numbers against the 35.6% random baseline (train 301–900, test 901–). Finding: no method beats random out of sample, and the Java ensemble's top-3 also lands ~34–35%. Use it to vet any new "must-pick" idea before wiring it in.

## Critical data-path constraint

`LottoPatternAnalyzer.loadDrawData` hard-codes the relative path `src/resources/lotto.csv`. The program **must be launched with the project root as the working directory** or it will print "데이터를 로드할 수 없습니다." and exit. If you change the launch CWD or move the CSV, update that path literal (grep `src/resources/lotto.csv`).

`lotto.csv` format: header row `회차,번호1..6,번호7`, then one row per draw with columns `[drawNo, n1..n6, bonus]`. The bonus column (`번호7`) is **not** a winning number, and every statistic treats only `번호1..6` as winning numbers. The bonus may only be used as a condition or as formula input (`LottoDraw.bonus`, used only by `ShiftFormulaMiner`) — "does draw t's bonus appear among draw t+1's winning numbers" (see `load_bonus` / bonus slides in `make_lotto_ppt.py`). The loader silently skips any row with fewer than 7 columns or non-integer fields, then sorts by `drawNo` ascending.

## Architecture

### Plug-in pattern model

Every analysis technique implements `PatternAnalyzer` (`src/PatternAnalyzer.java`):

- `analyze(drawHistory)` — one-shot precomputation over the full history.
- `getScore(number, latestDraw, drawHistory)` — score 1..45 individually; positive = boost, `0` = abstain, **negative = veto** (e.g. `ExclusionPattern` returns `-10000` to suppress 3-in-a-row repeats — this dwarfs other contributions and effectively eliminates the number).
- `getName()` — Korean tag shown in output.

Per-number final score = sum across all analyzers, then a small multiplicative adjustment (±10–20%) based on which rank-group the number fell into during the recent-15-week distribution sweep.

### Registration is manual and load-bearing

`LottoPatternAnalyzer.getAllAnalyzers()` is the single source of truth. To add a new pattern you must (1) implement `PatternAnalyzer`, (2) add it to this list, and (3) ensure it has a **no-arg constructor** — `createNewAnalyzerInstance` uses reflection (`getDeclaredConstructor().newInstance()`) to build fresh instances per backtest week so prior `analyze()` state doesn't leak. `GroupPattern` is the only special case: it's instantiated with `(name, Set<Integer>)`, and its branch in `createNewAnalyzerInstance` reads the `numberGroup` field directly (which is why `GroupPattern.numberGroup` is `public`).

See `getAllAnalyzers()` for the registered list; of the v7.3 additions, 궁합수 (`CompanionPattern`) is the strongest signal.

### Pipeline (single `main`)

1. Load CSV → list of `LottoDraw`.
2. **Backtest** each analyzer independently over the most recent 15 weeks (`analyzePatternAccuracy`) and print per-pattern hit-rate. Each week rebuilds analyzers from scratch via reflection.
3. **Rank-group distribution** (`analyzeRankDistribution`) — for each of the last 15 weeks, score all 45 numbers using the full ensemble, bucket actual winning numbers into rank groups (`1-5위`, `6-10위`, … `41-45위`), and emit per-group hit percentages.
4. **Final scoring pass** on the full history, applying the rank-group factor: numbers in the best-performing group are boosted by `(1 + p × 0.2)`, worst-performing group penalized by `(1 - p × 0.1)`.
5. Print numbers 1..45 ranked with contributing-pattern tags.
6. **필출 후보 cover** — `COVER_SIZE` (5) candidates come from `ShiftFormulaMiner` (user's method: for each of the latest draw's 15 pairs, take every past draw containing the pair, find `number in that draw or the 2 before it (bonus included) ±0–10 = a next-draw winner` formulas, bundle them until ≥90% of those draws hit, then vote across the 15 groups). Walk-forward from draw 301: bundles fit ~97% in-sample but hit ~37% next draw, same as random; the 5 picks hit ~51% vs 52.9% random. The comparison-only "공식 1개" variant (`voteSingle`: only each group's first formula) scored 56.4% (539/955), but it was the best of six variants tried, so it is not used for the games; its out-of-sample record is counted separately from draw `SINGLE_FROM` (1256, do not change) and printed on the `공식한개 |` line, which `make_lotto_ppt.py` parses. `FollowPatternMiner` (pair → next-draw number counts) is reference output only. Diagnostic modes: `shift`, `follow`. 간격5회/top-ranked numbers are only a fallback. `generateSpreadGames` puts exactly one in each game, so the 5 games jointly contain all 5 → P(≥1 appears) = 1−C(40,6)/C(45,6) = 52.9%. (User wants ≤5 candidates for readability.) Output lines `※ 필출 후보 …` / `※ 필출 커버 …` are parsed by `make_lotto_ppt.py`.

`make_lotto_ppt.py` defaults to a **6-slide** deck (필출 요약 + ± 공식 + 공식 사례 (every past case of the one formula with the most hits pooled over the 15 pairs, from the `공식합산 |` / `공식사례 |` lines; display only) + 동반 패턴 + 5개 후보군 종류별 + 5게임 용지); the 종류별 slide imports `pick3_backtest.candidate_sets(5)` (7 strategies in `SET_KINDS`, each re-picked walk-forward from draw 301); the summary's 실측 column comes from an extra `rankhits` run over the last `MEASURE_WINDOW` (300) draws (split into `MEASURE_JOBS` parallel ranges). Per-draw results are cached in `out/rankhits_cache.json` (gitignored, safe to delete), keyed by a hash of the compiled classes + all draws up to that one, so a new week computes only the new draw while any recompiled analyzer change or corrected past draw recomputes what it affects. `--full` appends the old 26-slide statistics deck.
7. **Game generation** (`generateSpreadGames`) — the 5 games use **30 distinct numbers (zero overlap)**: the 5 candidates + every non-vetoed number ≥32 + top-ranked fill. Seeded by the latest draw number, so the same CSV gives the same games. Each game must pass `GameFilter` (sum p10–p90; odd and low(≤22) counts p5–p95; consecutive pairs, AC and last-digit bounds — all derived from history, currently sum 98–177, odd/low 1–5), have ≤2 numbers per slip column, ≥2 numbers ≥32, and no consecutive pair carried over from the latest draw. Falls back to the older overlapping `generateDistributionGames` only if no partition is found.
   - **Why zero overlap:** number choice never beats random (27 past reports: 0.78 hits/game vs 0.80 expected), but overlap between games does lower P(any game hits). `portfolioOdds` enumerates all 8,145,060 draws: ≥3 hits in some game is 11.87% spread vs 9.19% average for the 1227–1255 reports; ≥2 hits 70.95% vs 47.5%. Jackpot odds are unchanged. The ≥32 rule only targets prize sharing (an assumption, not validated here).
   - The `※ 전수 계산: …` line is parsed by `make_lotto_ppt.py`; its `PREV_ODDS` holds the old-method averages.

### Conventions

- Code comments and all printed strings are Korean. Keep them Korean when editing — the output banner versioning is also Korean-facing.
- The 15-week window is repeated as a magic number in three places (`main`, `analyzePatternAccuracy` default arg, `analyzeRankDistribution` call). Change them together.
- The `PRIMES` / `MULTIPLES_OF_3` / `MULTIPLES_OF_5` sets live in `LottoPatternAnalyzer` and are reused both by `GroupPattern` instances and by the game-validity filter.
