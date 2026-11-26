# UTAGE:INDO benchmark and A/B protocol

Two tools, run from the repo root in Git Bash on Windows:

- `tools/u_bench_record.sh` samples the phone once a second while the game runs. It records clocks,
  temperatures, thermal and battery state, and which core the game threads run on and how busy they
  are. When it stops, it pulls that run's `console.log`.
- `tools/u_bench_report.py` turns one or more runs into a report. It splits battle from light play and
  cold from warm, and shows frame times, game, GX and GPU cost, clocks and temperatures. With two or
  more runs it adds a side-by-side table with deltas.

## Before you start

- **Use the same build** for A and B, except for the one thing under test. Many questions need no new
  build at all; an `env.txt` toggle is enough (see below).
- **Set `BASARA_LOG_FPS=1` in env.txt.** Without it the log has no `[vi] fps` / `[vi] system` /
  `[vkgpu] gpu` lines, and the report can only use the 10 s summaries.
- **Keep everything else the same**: the same save and battle (load the same Quick Save and fight the
  same stage), the same in-game settings (the `[runtime] settings:` line must match) and the same
  Android game mode (`game mode` in the `[runtime] device:` line; the Game Dashboard can change it).
  Use the same screen brightness, close other apps and keep the room temperature steady. The report
  lists any settings, game mode, env.txt or power-source differences under "comparability".
- **Keep the charging state the same.** USB charging heats the phone and changes the clocks it
  sustains. Use Wi-Fi adb when you can (`adb pair` / `adb connect IP:PORT`, then pass `IP:PORT` as
  the serial). If USB is the only option, keep it plugged in for every run, A and B alike. The
  recorder logs the power source every 10 s.

## The protocol

1. **Cool down before each run.** Wait until the battery is within 1 C of the baseline (the first
   run's start temperature) and the thermal status is 0:
   `adb -s SERIAL shell "dumpsys battery | grep temperature"` (tenths of a degree).
   The report warns when two runs start more than 1 C apart.
2. **Interleave the runs: A, B, A, B** (at least two of each). This spreads drift in room
   temperature, battery level and background work across both. Give runs of the same variant the
   same TAG; the report then pools them per tag and prints the run-to-run spread. A delta smaller than
   that spread is noise.
3. **Get 3+ minutes of continuous battle per run, 5 if you can.** The report treats the first 60 s of
   battle as cold and battle after 4 minutes of battle as warm. A run with less than 4 minutes of
   battle has no warm figures. Start recording before the battle, so the cold part is captured from
   the first frame.
4. **Play the same way each run** (same route, same enemy groups), because the load depends on the
   scene. The report also normalises cost per GX draw and per draws-a-frame bucket, which removes
   some of the scene differences.

## Recording

```sh
# start the game (or not yet: the recorder waits for it), then:
bash tools/u_bench_record.sh 6018c441 A out/bench 360        # A run, stops after 6 min
bash tools/u_bench_record.sh 6018c441 B out/bench 360        # after cooling down
bash tools/u_bench_record.sh --profile 6018c441 A out/bench   # no limit: Ctrl-C or quit the game
```

- **Output:** each run goes to `OUTDIR/<TAG>_<date-time>/`: `samples.tsv` (one row a second),
  `samples.raw.txt`, `meta.txt`, `console.log` and `env.txt`.
- **Stopping:** the recorder stops at SECONDS, on Ctrl-C, or when the game exits or restarts.
- **Live status:** it prints a status line every 10 s: clocks (cur/max and hardware max), CPU and
  battery temperature, thermal status, power source, each game thread's CPU % and core, and fps and
  draws.
- **`--profile`:** adds one 20 s simpleperf cpu-cycles:u profile once the battle is busy
  (`profile_flat.data`). It needs a debuggable or profileable build and costs some CPU, so do not
  compare a profiled run against an unprofiled one.
- **Environment variables:** `ADB` (default `/e/Installers/andr_1/platform-tools/adb.exe`), `APP`,
  `BUSY_DRAWS`, `HEAVY_EVERY` (`dumpsys` interval in samples), `PROFILE_SECS`.

## Reporting

```sh
python -I tools/u_bench_report.py out/bench/A_20261126-101500                 # one run
python -I tools/u_bench_report.py out/bench/A_* out/bench/B_*                 # A/B, pooled per tag
python -I tools/u_bench_report.py some/console.log other/console.log --md cmp.md   # bare logs work too
```

- **Output:** a plain-text report, also written as Markdown (`report.md` in the run folder, or
  `compare_*.md` next to the runs, or `--md PATH`).
- **Options:** `--busy-draws` (8000), `--cold` (60), `--warm` (240), `--timeline` (30 s).

How to read the report:

- **battle**: `[vi] fps` windows with at least 8000 GX draws a frame. **light**: menus, story and
  loading.
  - Each `[vi] fps` line covers 2 s, not 1 s.
  - Its "draws" figure is GX draws per frame (the runtime divides by frames). The old
    `norm_draws.py` divided it by fps, so its "draws/frame" numbers are not comparable.
- **Frame times**:
  - The fps figure, `% over 20 ms` and worst frame are exact.
  - The p50/p90/p99 frame times are estimates. Each 2 s window is rebuilt from its mean, standard
    deviation ("jitter"), worst frame and count over 20 ms.
- **game thread cpu ms a frame**: from the 10 s summaries.
  - A summary counts as battle when at least 60% of its windows are battle.
  - When game ms is well above this number, the game thread was waiting (pacing, locks), not
    computing.
- **game us per GX draw**: per-draw cost on the game thread. It compares builds fairly when scenes
  differ, and the draws-a-frame bucket table refines it.
- **clusters MHz**: from the game's own `[vi] system` line (current clock per cluster, little/big).
- **Sampler rows** (`samples.tsv`):
  - Big-cluster current vs `scaling_max_freq` vs `cpuinfo_max_freq`. "% samples big max below hw
    max" shows a cap from thermal limits or vendor policy.
  - The cpu, skin and battery zones and the thermal status come from `dumpsys thermalservice`. The
    Poco X6's HAL reports no temperatures, so the zones are read directly and the cooling-device
    levels are recorded.
  - Game thread (busiest SDLThread), GxThread and FrameWorker: CPU % of one core and the core each
    one ran on.

## env.txt toggles

`/sdcard/SB3UtageINDO/env.txt` holds one `NAME=value` per line. The game reads it at start. You can
edit it with `adb push` or in the app (Developer tools > Edit env.txt). Every applied line is echoed
in the log as `[runtime] env.txt: NAME=value`; the report prints them and flags runs whose env.txt
differs. For an A/B on a toggle, change only that line between A and B and restart the game.

Toggles for the CPU A/Bs. Another change is adding these right now, so check
`runtime/src/cpu_boost.cpp` for the final names and defaults:

| Toggle | Effect |
|---|---|
| `BASARA_GAME_NICE` | The game thread's nice value (default -10; `off`/`none` sets nothing). |
| `BASARA_GX_NICE` | The GxThread's nice value (being added). |
| `BASARA_CPU_PIN` | `0` places no thread on cores. The hint session stays, and the scheduler decides where the game thread and helpers run. |
| `BASARA_CPU_BOOST` | `0` turns off both the pinning and the ADPF performance-hint session. It does not cover the priority. |

The `[runtime] cpu boost:` lines and (newer builds) the `max .../... MHz, nice N, uclamp a/b` tail of
`[vi] system` show what actually took effect. The report shows the nice and uclamp values when they
are present.
