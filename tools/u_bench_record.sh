#!/usr/bin/env bash
# u_bench_record.sh - per-second device sampler for SB3 UTAGE:INDO A/B benchmarks (Git Bash on Windows).
#
#   bash tools/u_bench_record.sh [--profile] SERIAL TAG OUTDIR [SECONDS]
#
# Samples the phone once a second with one cheap `adb shell` call: every cpufreq policy's
# scaling_cur_freq / scaling_max_freq / cpuinfo_max_freq, CPU/GPU/skin/battery thermal zones, and the
# game process's SDLThread (the busiest one = game thread), GxThread and FrameWorker threads (last cpu,
# CPU %, nice), plus the newest "[vi] fps" line of the run's console.log. Every 10 s it also reads
# `dumpsys thermalservice` (Thermal Status, HAL temperatures, cooling devices) and `dumpsys battery`
# (temperature, level, charging). Rows go to OUTDIR/<TAG>_<date-time>/samples.tsv (raw text in
# samples.raw.txt). It stops at SECONDS (0 or none = no limit), on Ctrl-C / kill, or when the game
# process exits or restarts, then pulls that run's console.log and env.txt next to the TSV and writes
# meta.txt. Without a running game it keeps sampling the system and waits for one.
#
# --profile: once per recording, after 3 busy samples in a row (newest [vi] fps line >= BUSY_DRAWS
# draws), also records a ${PROFILE_SECS:-20} s flat cpu-cycles:u simpleperf profile of the app
# (needs a debuggable/profileable build; costs a few % of CPU while it runs) into profile_flat.data.
#
# Environment: ADB (adb binary), APP (package), BUSY_DRAWS (8000), HEAVY_EVERY (10 samples),
# PROFILE_SECS (20), PROFILE_CALLGRAPH (1: the profile also records call graphs from frame pointers, for
# "who calls this"; the file grows ~5x). Read-only on the phone except --profile's temporary file in /data/local/tmp.
# Analyse with: python -I tools/u_bench_report.py OUTDIR/<TAG>_<date-time> [more runs ...]
set -u
export MSYS_NO_PATHCONV=1   # every adb argument below is a device path; host paths go through cygpath -w

ADB=${ADB:-/e/Installers/andr_1/platform-tools/adb.exe}
APP=${APP:-io.github.dezer04.sb3utage}
PROC="$APP:game"
# The app's folder on shared storage (SB3UtageINDO before the 1.0 rename).
LOGROOT=${LOGROOT:-/sdcard/SB3Utage/Logs}
ENVFILE=${ENVFILE:-/sdcard/SB3Utage/env.txt}
BUSY_DRAWS=${BUSY_DRAWS:-8000}
HEAVY_EVERY=${HEAVY_EVERY:-10}
PROFILE_SECS=${PROFILE_SECS:-20}
PROFILE_CG=""; [ "${PROFILE_CALLGRAPH:-0}" = 1 ] && PROFILE_CG="--call-graph fp"

PROFILE=0
POS=()
for a in "$@"; do
  case "$a" in
    --profile) PROFILE=1 ;;
    -h|--help) sed -n '2,25p' "$0"; exit 0 ;;
    *) POS+=("$a") ;;
  esac
done
if [ ${#POS[@]} -lt 3 ]; then
  echo "usage: bash $0 [--profile] SERIAL TAG OUTDIR [SECONDS]" >&2
  exit 2
fi
SERIAL=${POS[0]}; TAG=${POS[1]}; OUTDIR=${POS[2]}; LIMIT=${POS[3]:-0}
case "$LIMIT" in ''|*[!0-9]*) echo "SECONDS must be a whole number" >&2; exit 2 ;; esac
case "$TAG" in *[!A-Za-z0-9._-]*) echo "TAG may only use letters, digits, . _ -" >&2; exit 2 ;; esac
[ -x "$ADB" ] || { echo "adb not found: $ADB (set ADB=...)" >&2; exit 2; }

# C:/x/y form: Windows Python can open it, and awk -v sees no backslashes to read as escapes
OUTDIR=$(cygpath -m "$OUTDIR")
RUNDIR="$OUTDIR/${TAG}_$(date +%Y%m%d-%H%M%S)"
TSV="$RUNDIR/samples.tsv"; RAW="$RUNDIR/samples.raw.txt"; META="$RUNDIR/meta.txt"
win() { cygpath -w "$1"; }
adbs() { "$ADB" -s "$SERIAL" "$@"; }

# --- discovery: cpufreq policies, thermal zones, device -----------------------------------------
disc=$(adbs shell '
for p in /sys/devices/system/cpu/cpufreq/policy*; do echo "POL ${p##*policy} $(cat $p/related_cpus 2>/dev/null)"; done
for z in /sys/class/thermal/thermal_zone*; do t=; v=; read -r t < $z/type; read -r v < $z/temp; echo "ZONE ${z##*zone} $t $v"; done 2>/dev/null
echo "MODEL $(getprop ro.product.manufacturer) $(getprop ro.product.model)"
echo "SOC $(getprop ro.soc.model)"
echo "ANDROID $(getprop ro.build.version.release) SDK $(getprop ro.build.version.sdk)"
echo "TCK $(getconf CLK_TCK 2>/dev/null)"' 2>&1)
disc=${disc//$'\r'/}
if ! grep -q '^POL ' <<<"$disc"; then
  echo "cannot read the phone ($SERIAL):" >&2; echo "$disc" | head -5 >&2; exit 1
fi
POLS=""; POLCPUS=""
CPUZ=(); GPUZ=(); SKINZ=""; SKINPRI=99; BATTZ=""; BATTPRI=99
zone_ok() {  # a temperature that reads as -40..150 C (millidegrees, decidegrees or degrees)
  local v=$1
  case "$v" in ''|*[!0-9-]*) return 1 ;; esac
  [ "${v#-}" -gt 1000 ] && v=$((v / 1000)) || { [ "${v#-}" -gt 200 ] && v=$((v / 10)); }
  [ "$v" -gt -40 ] && [ "$v" -lt 150 ] && [ "$v" -ne 0 ]
}
while read -r kind a b c; do
  case "$kind" in
    POL) POLS+="$a "; POLCPUS+="$a:${b// /,}${c:+,${c// /,}};" ;;
    ZONE)
      zone_ok "$c" || continue
      case "$b" in
        cpu*) [ ${#CPUZ[@]} -lt 16 ] && CPUZ+=("$a") ;;
        *gpu*) [ ${#GPUZ[@]} -lt 4 ] && GPUZ+=("$a") ;;
      esac
      n=99
      case "$b" in skin*|*skin_therm*) n=1 ;; quiet_therm) n=2 ;; xo-therm|xo_therm) n=3 ;; sys-therm*|sys_therm*) n=4 ;; back_therm|case_therm) n=5 ;; esac
      [ $n -lt $SKINPRI ] && { SKINZ=$a; SKINPRI=$n; }
      n=99
      case "$b" in battery) n=1 ;; batt_therm) n=2 ;; *batt*) n=3 ;; esac
      [ $n -lt $BATTPRI ] && { BATTZ=$a; BATTPRI=$n; }
      ;;
  esac
done <<<"$disc"
POLS=${POLS% }
mkdir -p "$RUNDIR" || exit 1
MODEL=$(sed -n 's/^MODEL //p' <<<"$disc"); SOC=$(sed -n 's/^SOC //p' <<<"$disc")
ANDROID=$(sed -n 's/^ANDROID //p' <<<"$disc"); TCK=$(sed -n 's/^TCK //p' <<<"$disc"); TCK=${TCK:-100}

zpaths() { local z out=""; for z in "$@"; do out+=" /sys/class/thermal/thermal_zone$z/temp"; done; echo "$out"; }
# --- the per-second command (one adb shell call; \$ = expanded on the phone; the unquoted $(cat ...)
# puts several files' values on one line) ------------------------------------------------------------
CMD="P=\$(pidof $PROC); echo \"P \$P\"
"
for p in $POLS; do
  d=/sys/devices/system/cpu/cpufreq/policy$p
  CMD+="echo F $p \$(cat $d/scaling_cur_freq $d/scaling_max_freq $d/cpuinfo_max_freq 2>/dev/null)
"
done
[ ${#CPUZ[@]} -gt 0 ] && CMD+="echo Z cpu \$(cat$(zpaths "${CPUZ[@]}") 2>/dev/null)
"
[ ${#GPUZ[@]} -gt 0 ] && CMD+="echo Z gpu \$(cat$(zpaths "${GPUZ[@]}") 2>/dev/null)
"
[ -n "$SKINZ" ] && CMD+="echo Z skin \$(cat$(zpaths "$SKINZ") 2>/dev/null)
"
[ -n "$BATTZ" ] && CMD+="echo Z batt \$(cat$(zpaths "$BATTZ") 2>/dev/null)
"
CMD+="if [ -n \"\$P\" ]; then
 l=; read -r l < /proc/\$P/stat; echo \"S \$l\"
 for t in /proc/\$P/task/*; do l=; read -r l 2>/dev/null < \$t/stat; case \"\$l\" in *'(SDLThread) '*|*'(GxThread) '*|*'(FrameWorker) '*) echo \"T \$l\";; esac; done
 D=\$(ls -t $LOGROOT 2>/dev/null | head -n 1); echo \"D \$D\"
 tail -c 8000 $LOGROOT/\$D/log/console.log 2>/dev/null | grep -F '[vi] fps ' | tail -n 1 | sed 's/^/V /'
fi
"
HEAVY="echo @TH; dumpsys thermalservice 2>/dev/null | sed -n '/^Thermal Status/p;/^Current temperatures from HAL/,/^Temperature static/p'
echo @BA; dumpsys battery 2>/dev/null | grep -E 'powered: |^  (status|level|temperature): '
"

# --- the parser: one long-running awk turns each sample block into a TSV row --------------------
read -r -d '' PARSER <<'AWK'
function zc(v) { v += 0; if (v > 1000 || v < -1000) return v / 1000; if (v > 200 || v < -200) return v / 10; return v }
function f1(v) { return v == "" ? "" : sprintf("%.1f", v) }
function rparen(s,   i) { for (i = length(s); i > 0; i--) if (substr(s, i, 1) == ")") return i; return 0 }
BEGIN {
  OFS = "\t"; np = split(pols, PL, " ")
  hdr = "t_unix\tel_s\tpid\tlog_dir"
  for (i = 1; i <= np; i++) hdr = hdr "\tf" PL[i] "_cur\tf" PL[i] "_max\tf" PL[i] "_hw"
  hdr = hdr "\tcpu_c\tgpu_c\tskin_c\tbatt_zone_c\tthermal_status\thal_cpu_c\thal_gpu_c\thal_skin_c\thal_batt_c"
  hdr = hdr "\tcool_cpu\tcool_gpu\tcool_batt\tcooling\tbatt_c\tbatt_level\tbatt_status\tplugged\tproc_pct"
  hdr = hdr "\tgame_tid\tgame_core\tgame_pct\tgame_nice\tgx_tid\tgx_core\tgx_pct\tgx_nice"
  hdr = hdr "\tfw_tid\tfw_core\tfw_pct\tfw_nice\tvi_fps\tvi_draws\tvi_game_ms\theavy"
  print hdr > tsv; fflush(tsv)
  KEY["SDLThread"] = "game"; KEY["GxThread"] = "gx"; KEY["FrameWorker"] = "fw"
  BS[1] = "unknown"; BS[2] = "charging"; BS[3] = "discharging"; BS[4] = "not_charging"; BS[5] = "full"
  tstat = ""; hc = hg = hs = hb = ""; ccpu = cgpu = cbat = ""; cool = ""; bt = bl = bst = plug = ""
}
{ print > raw }
/^@S / { t = $2; el = $3; heavy = $4; pid = ""; ld = ""; delete cur; delete mx; delete hw; delete Z
         delete best; delete btick; delete bcore; delete bnice; ptick = ""; vf = vd = vg = ""; sec = ""; next }
/^P( |$)/ { pid = $2; next }
/^F /  { cur[$2] = $3 / 1000; mx[$2] = $4 / 1000; hw[$2] = $5 / 1000; next }
/^Z /  { m = ""; for (i = 3; i <= NF; i++) { v = zc($i); if ($i ~ /^-?[0-9]+$/ && v > -40 && v < 150 && v != 0 && (m == "" || v > m)) m = v }
         Z[$2] = m; next }
/^S /  { s = substr($0, 3); c = rparen(s); n = split(substr(s, c + 2), R, " "); ptick = R[12] + R[13]; next }
/^T /  { s = substr($0, 3); o = index(s, "("); c = rparen(s); comm = substr(s, o + 1, c - o - 1); tid = substr(s, 1, o - 2) + 0
         n = split(substr(s, c + 2), R, " "); tk = R[12] + R[13]; k = KEY[comm]; if (k == "") next
         if (!(k in best) || tk > btick[k]) { best[k] = tid; btick[k] = tk; bcore[k] = R[37]; bnice[k] = R[17] }
         seen[tid] = tk; next }
/^D /  { ld = $2; next }
/^V /  { if (match($0, /fps [0-9.]+:/)) vf = substr($0, RSTART + 4, RLENGTH - 5)
         if (match($0, /game [0-9.]+ ms/)) vg = substr($0, RSTART + 5, RLENGTH - 8)
         if (match($0, /[0-9]+ draws/)) vd = substr($0, RSTART, RLENGTH - 6); next }
/^@TH/ { sec = "th"; tstat = ""; hc = hg = hs = hb = ""; ccpu = cgpu = cbat = ""; cool = ""; next }
/^@BA/ { sec = "ba"; bt = bl = bst = ""; plug = "none"; next }
sec == "th" && /^Thermal Status:/ { tstat = $3; next }
sec == "th" && /Temperature\{/ {
  v = $0; sub(/.*mValue=/, "", v); sub(/,.*/, "", v); ty = $0; sub(/.*mType=/, "", ty); sub(/,.*/, "", ty); v += 0
  if (ty == 0 && (hc == "" || v > hc)) hc = v; if (ty == 1 && (hg == "" || v > hg)) hg = v
  if (ty == 2 && (hb == "" || v > hb)) hb = v; if (ty == 3 && (hs == "" || v > hs)) hs = v; next }
sec == "th" && /CoolingDevice\{/ {
  v = $0; sub(/.*mValue=/, "", v); sub(/,.*/, "", v); ty = $0; sub(/.*mType=/, "", ty); sub(/,.*/, "", ty)
  nm = $0; sub(/.*mName=/, "", nm); sub(/\}.*/, "", nm); v += 0
  cool = cool (cool == "" ? "" : ";") nm "=" v
  if (ty == 2 && (ccpu == "" || v > ccpu)) ccpu = v; if (ty == 3 && (cgpu == "" || v > cgpu)) cgpu = v
  if (ty == 1 && (cbat == "" || v > cbat)) cbat = v; next }
sec == "ba" && /powered: true/ { p = $1; plug = (plug == "none" ? "" : plug "+") tolower(p); next }
sec == "ba" && /^  status:/ { bst = ($2 in BS) ? BS[$2] : $2; next }
sec == "ba" && /^  level:/ { bl = $2; next }
sec == "ba" && /^  temperature:/ { bt = $2 / 10; next }
/^@E/ {
  dt = (pt != "" ? (t - pt) / 1e6 : 0)
  row = sprintf("%.3f\t%.1f\t%s\t%s", t / 1e6, el / 1e6, pid, ld)
  for (i = 1; i <= np; i++) { q = PL[i]; row = row "\t" ((q in cur) ? int(cur[q]) : "") "\t" ((q in mx) ? int(mx[q]) : "") "\t" ((q in hw) ? int(hw[q]) : "") }
  row = row "\t" f1(Z["cpu"]) "\t" f1(Z["gpu"]) "\t" f1(Z["skin"]) "\t" f1(Z["batt"]) "\t" tstat "\t" hc "\t" hg "\t" hs "\t" hb
  row = row "\t" ccpu "\t" cgpu "\t" cbat "\t" cool "\t" bt "\t" bl "\t" bst "\t" plug
  pp = (ptick != "" && pprev != "" && dt > 0 && pid == ppid) ? (ptick - pprev) * 100 / tck / dt : ""
  row = row "\t" (pp == "" ? "" : sprintf("%.0f", pp))
  split("game gx fw", KS, " ")
  for (j = 1; j <= 3; j++) {
    k = KS[j]; tid = (k in best) ? best[k] : ""; pc = ""
    if (tid != "" && (tid in prevtick) && dt > 0) pc = sprintf("%.0f", (btick[k] - prevtick[tid]) * 100 / tck / dt)
    row = row "\t" tid "\t" (tid != "" ? bcore[k] : "") "\t" pc "\t" (tid != "" ? bnice[k] : "")
    STAT[k] = (tid == "" ? "-" : (pc == "" ? "?" : pc) "%@cpu" bcore[k])
  }
  row = row "\t" vf "\t" vd "\t" vg "\t" heavy
  print row > tsv; fflush(tsv)
  delete prevtick; for (x in seen) prevtick[x] = seen[x]; delete seen
  pprev = ptick; ppid = pid; pt = t; nrow++
  if (nrow % 10 == 1) {
    fr = ""; for (i = np; i >= 1; i--) { q = PL[i]; fr = fr (fr == "" ? "" : " ") "p" q " " int(cur[q]) "/" int(mx[q]) (hw[q] > mx[q] ? "(hw " int(hw[q]) ")" : "") }
    printf("[%4ds] %s | %s MHz | cpu %sC batt %sC thermal %s %s | game %s gx %s fw %s | %s fps %s draws\n",
           el / 1e6, (pid == "" ? "no game" : "pid " pid), fr, f1(Z["cpu"]), (bt != "" ? bt : f1(Z["batt"])),
           (tstat == "" ? "?" : tstat), plug, STAT["game"], STAT["gx"], STAT["fw"],
           (vf == "" ? "-" : vf), (vd == "" ? "-" : vd)) > "/dev/stderr"
    fflush("/dev/stderr")
  }
}
AWK

coproc PARSE { trap '' INT; exec awk -v tsv="$TSV" -v raw="$RAW" -v pols="$POLS" -v tck="$TCK" "$PARSER"; }
PARSE_IN=${PARSE[1]}

{
  echo "tag=$TAG"; echo "serial=$SERIAL"; echo "model=$MODEL"; echo "soc=$SOC"; echo "android=$ANDROID"
  case "$SERIAL" in *:*) echo "transport=wifi" ;; *) echo "transport=usb (charges and heats the phone)" ;; esac
  echo "policies=$POLCPUS"; echo "cpu_zones=${CPUZ[*]:-}"; echo "gpu_zones=${GPUZ[*]:-}"
  echo "skin_zone=$SKINZ"; echo "batt_zone=$BATTZ"; echo "busy_draws=$BUSY_DRAWS"; echo "profile=$PROFILE"
  echo "start=$(date '+%Y-%m-%d %H:%M:%S')"; echo "limit_s=$LIMIT"
} > "$META"
echo "recording $TAG on $MODEL ($SERIAL) into $RUNDIR, policies $POLS, limit ${LIMIT}s (Ctrl-C stops)"

STOP=0; REASON=""
on_signal() { if [ $STOP -eq 1 ]; then echo "second interrupt: exiting without pulling the log" >&2; exit 130; fi; STOP=1; REASON=${REASON:-interrupted}; }
trap on_signal INT TERM HUP

t0=${EPOCHREALTIME/./}; n=0; seen_pid=""; last_dir=""; miss=0; fails=0; busy_run=0; profiles=0; prof_job=""
while [ $STOP -eq 0 ]; do
  ts=${EPOCHREALTIME/./}
  heavy=0; [ $((n % HEAVY_EVERY)) -eq 0 ] && heavy=1
  cmd=$CMD; [ $heavy -eq 1 ] && cmd+=$HEAVY
  out=$(adbs shell "$cmd" 2>/dev/null)
  out=${out//$'\r'/}
  [ $STOP -eq 1 ] && break
  if [[ $out != *$'\nF '* ]]; then
    fails=$((fails + 1))
    echo "adb sample failed ($fails)" >&2
    if [ $fails -ge 5 ]; then REASON="adb lost the phone"; break; fi
    sleep 1; continue
  fi
  fails=0
  pid=""; [[ $out =~ (^|$'\n')P\ ([0-9]+) ]] && pid=${BASH_REMATCH[2]}
  [[ $out =~ (^|$'\n')D\ ([0-9_-]+) ]] && last_dir=${BASH_REMATCH[2]}
  printf '@S %s %s %d\n%s\n@E\n' "$ts" "$((ts - t0))" "$heavy" "$out" >&"$PARSE_IN"
  n=$((n + 1))
  if [ -n "$pid" ]; then
    miss=0
    if [ -z "$seen_pid" ]; then
      seen_pid=$pid; echo "game running: pid $pid, log $last_dir" >&2
    elif [ "$pid" != "$seen_pid" ]; then
      REASON="game restarted (pid $seen_pid -> $pid)"; break
    fi
  elif [ -n "$seen_pid" ]; then
    miss=$((miss + 1)); [ $miss -ge 3 ] && { REASON="game exited"; break; }
  elif [ $((n % 10)) -eq 1 ]; then
    echo "waiting for the game ($PROC not running)" >&2
  fi
  if [ $PROFILE -eq 1 ] && [ $profiles -eq 0 ] && [ -n "$pid" ]; then
    dr=0; [[ $out =~ (^|$'\n')V\ .*\ ([0-9]+)\ draws ]] && dr=${BASH_REMATCH[2]}
    if [ "$dr" -ge "$BUSY_DRAWS" ]; then busy_run=$((busy_run + 1)); else busy_run=0; fi
    if [ $busy_run -ge 3 ]; then
      profiles=1; dev=/data/local/tmp/ubench_${TAG}.data
      echo "busy battle ($dr draws): recording a ${PROFILE_SECS} s simpleperf profile" >&2
      ( adbs shell "simpleperf record --app $APP -e cpu-cycles:u -f 2000 $PROFILE_CG --duration $PROFILE_SECS -o $dev 2>&1 | tail -n 3" \
          > "$RUNDIR/profile_rec.txt" 2>&1
        adbs pull "$dev" "$(win "$RUNDIR/profile_flat.data")" > /dev/null 2>&1
        adbs shell rm -f "$dev" > /dev/null 2>&1
        echo "profile_el_s=$(( (${EPOCHREALTIME/./} - t0) / 1000000 - PROFILE_SECS ))" >> "$META" ) &
      prof_job=$!
    fi
  fi
  now=${EPOCHREALTIME/./}
  [ "$LIMIT" -gt 0 ] && [ $((now - t0)) -ge $((LIMIT * 1000000)) ] && { REASON="time limit"; break; }
  rem=$((1000000 - (now - ts)))
  if [ $rem -gt 20000 ]; then printf -v frac '%06d' "$rem"; sleep "0.$frac"; fi
done
REASON=${REASON:-interrupted}

# --- finish: wait for a profile, close the parser, pull the run's console.log --------------------
# (a second Ctrl-C from here on exits at once, see on_signal)
[ -n "$prof_job" ] && { echo "waiting for the profile to finish" >&2; wait "$prof_job"; }
eval "exec ${PARSE_IN}>&-"
wait "$PARSE_PID" 2>/dev/null
el_s=$(( (${EPOCHREALTIME/./} - t0) / 1000000 ))
logdir=""
if [ -n "$seen_pid" ]; then
  logdir=$(adbs shell "for d in \$(ls -t $LOGROOT 2>/dev/null | head -n 12); do grep -q '^\[runtime\] pid=$seen_pid\$' $LOGROOT/\$d/log/console.log 2>/dev/null && { echo \$d; break; }; done" 2>/dev/null)
  logdir=${logdir//$'\r'/}; logdir=${logdir%%$'\n'*}
  [ -z "$logdir" ] && logdir=$last_dir
  if [ -n "$logdir" ] && adbs pull "$LOGROOT/$logdir/log/console.log" "$(win "$RUNDIR/console.log")" > /dev/null 2>&1; then
    echo "pulled $LOGROOT/$logdir/log/console.log" >&2
  else
    echo "could not pull the console.log of $logdir" >&2
  fi
  adbs pull "$LOGROOT/$logdir/env.txt" "$(win "$RUNDIR/env_run.txt")" > /dev/null 2>&1
else
  echo "no game process seen: no console.log pulled" >&2
fi
adbs pull "$ENVFILE" "$(win "$RUNDIR/env.txt")" > /dev/null 2>&1 || : > "$RUNDIR/env.txt"
rows=$(( $(wc -l < "$TSV") - 1 ))
{
  echo "end=$(date '+%Y-%m-%d %H:%M:%S')"; echo "duration_s=$el_s"; echo "samples=$rows"
  echo "stop=$REASON"; echo "game_pid=$seen_pid"; echo "game_log_dir=$logdir"
} >> "$META"
echo "stopped ($REASON) after ${el_s}s, $rows samples: $RUNDIR" >&2
echo "report: python -I tools/u_bench_report.py \"$RUNDIR\"" >&2
