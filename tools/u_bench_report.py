#!/usr/bin/env python3
"""u_bench_report.py - SB3 UTAGE:INDO benchmark report and A/B comparison (stdlib only).

    python -I tools/u_bench_report.py RUN [RUN ...] [--md OUT.md] [--busy-draws 8000]
                                      [--cold 60] [--warm 240] [--timeline 30]

RUN is a folder written by tools/u_bench_record.sh (console.log, samples.tsv, meta.txt) or a bare
console.log. For every run: battle windows ("[vi] fps" lines with >= --busy-draws draws) against light
ones, fps and frame times, game / GX / GPU ms, the game thread's CPU ms a frame (10 s summaries), clocks,
temperatures and thermal status, cold (first --cold s of battle) against warm (battle after --warm s of
battle), and the cost per GX draw by draws-a-frame bucket. With two or more runs: a side-by-side table
with the deltas against the first run, and runs sharing a tag (A/B/A/B) pooled per tag as well.

Facts about the log this relies on (runtime/src/hle/vi.cpp):
  * "[vi] fps" lines need BASARA_LOG_FPS=1 (env.txt) and cover a 2 s window each (not 1 s).
  * Their "N draws" is GX draws a FRAME (draws / frames); the 8000 battle threshold is on that value.
  * "jitter" is the standard deviation of the window's frame times, "worst frame" its longest frame.
  * "[vi] summary 10 s" is always on; its "thread cpu" is the game thread's CPU ms a frame.
Frame-time percentiles are ESTIMATES: each window is rebuilt as worst frame + frames over 20 ms + the
rest, matching its mean, standard deviation and count over 20 ms. "% over 20 ms" and worst are exact.
"""
import argparse
import math
import os
import re
import statistics as st
import sys

WINDOW_S = 2.0          # a "[vi] fps" line every 2 s of play (vi.cpp: window >= 2000 ms)
BUCKETS = [(8000, 12000), (12000, 16000), (16000, 20000), (20000, 24000), (24000, 10 ** 9)]

RE_FPS = re.compile(r'\[vi\] fps ([\d.]+): game ([\d.]+) ms \(gx ([\d.]+) ms, lock wait ([\d.]+) ms, (\d+) draws'
                    r'.*?worst frame ([\d.]+) ms, jitter ([\d.]+) ms, (\d+) over 20 ms')
RE_SUM = re.compile(r'\[vi\] summary (\d+) s: ([\d.]+) fps shown, frame ([\d.]+) ms, thread cpu ([\d.]+) ms, '
                    r'(\d+) frames over 20 ms(?: \((\d+) s paused left out\))?')
RE_SYS = re.compile(r'\[vi\] system: game thread on cpu (-?\d+), process cpu ([\d.]+)% of (\d+) cores, clusters '
                    r'([\d/]+) MHz, cpu (-?[\d.]+) C, gpu (-?\d+)% (-?\d+) MHz (-?[\d.]+) C, ram free ([\d.]+) GB, '
                    r'battery (-?[\d.]+) C, thermal headroom (\S+) status (-?\d+)')
RE_SYS_MAX = re.compile(r', max ([\d/?]+) MHz')
RE_SYS_NICE = re.compile(r', nice (-?\d+|\?)')
RE_SYS_UCLAMP = re.compile(r', uclamp (\d+/\d+|\?)')
RE_GPU = re.compile(r'\[vkgpu\] gpu: ([\d.]+) ms a frame \(worst ([\d.]+)\), passes ([\d.]+) ms in ([\d.]+) with '
                    r'(\d+) draws.*?heaviest pass ([\d.]+) ms (\d+)x(\d+)')
RE_GXT = re.compile(r'\[vi\] gx thread: busy ([\d.]+) ms, game waited ([\d.]+) ms')
RE_RENDER = re.compile(r'\[vi\] render: worker ([\d.]+) ms a cycle')
RE_RESUMED = re.compile(r'\[runtime\] suspend: resumed after ([\d.]+) s')
RE_CORES = re.compile(r'cpu boost: game thread frames on fastest/middle/slowest cores (\d+)/(\d+)/(\d+)%')
RE_DEVMAX = re.compile(r'cpu max MHz ((?:\d+:\d+ ?)+)')


def pct(xs, p):
    """Linear-interpolated percentile (p in 0..1) of a list."""
    xs = sorted(xs)
    if not xs:
        return None
    k = (len(xs) - 1) * p
    lo = int(math.floor(k))
    hi = min(lo + 1, len(xs) - 1)
    return xs[lo] + (xs[hi] - xs[lo]) * (k - lo)


def wpct(pairs, p):
    """Percentile of (value, weight) pairs."""
    pairs = sorted((v, w) for v, w in pairs if w > 0)
    tot = sum(w for _, w in pairs)
    if not tot:
        return None
    acc = 0.0
    for v, w in pairs:
        acc += w
        if acc >= p * tot:
            return v
    return pairs[-1][0]


def mean(xs):
    xs = [x for x in xs if x is not None]
    return sum(xs) / len(xs) if xs else None


def fnum(v):
    try:
        return float(v)
    except (TypeError, ValueError):
        return None


def synth_frames(w):
    """Rebuilds a 2 s window's frames as (ms, count) pairs: the worst frame, the other frames over 20 ms
    at one value and the rest at another, solved so the count, mean and standard deviation match."""
    n = max(1, int(round(w['fps'] * WINDOW_S)))
    m = 1000.0 / w['fps']
    s, worst, k = w['jitter'], max(w['worst'], m), min(w['over'], n)
    if n == 1:
        return [(m, 1)]
    s1 = n * m - worst
    s2 = n * (s * s + m * m) - worst * worst
    if k <= 1:
        b = s1 / (n - 1)
        if k == 0:
            b = min(b, 20.0)
        return [(worst, 1), (max(b, 1.0), n - 1)]
    p, q = k - 1, n - k
    if q == 0:
        return [(worst, 1), (s1 / p, p)]
    disc = p * p * s1 * s1 - p * (p + q) * (s1 * s1 - q * s2)
    a = (p * s1 + math.sqrt(max(0.0, disc))) / (p * (p + q))
    a = min(max(a, 20.01), max(worst, 20.01))
    b = min(max((s1 - p * a) / q, 1.0), 20.0)
    return [(worst, 1), (a, p), (b, q)]


# --------------------------------------------------------------------------------------------------
# loading
# --------------------------------------------------------------------------------------------------
def read_meta(path):
    meta = {}
    if os.path.isfile(path):
        for line in open(path, encoding='utf-8', errors='replace'):
            if '=' in line:
                k, v = line.rstrip('\r\n').split('=', 1)
                meta[k.strip()] = v.strip()
    return meta


def parse_log(path):
    info = {'device': '', 'settings': '', 'env': [], 'boost': [], 'thermal': [], 'game_mode': '',
            'suspends': 0, 'paused_s': 0.0, 'fast_core_pct': [], 'pid': ''}
    wins, sums = [], []
    cur = None
    pending_gpu = None
    pause_flag = False
    pause_s = 0.0
    seen_boost = set()
    for raw in open(path, encoding='utf-8', errors='replace'):
        line = raw.rstrip('\r\n')
        if not line:
            continue
        m = RE_GPU.search(line)
        if m:
            pending_gpu = {'ms': float(m.group(1)), 'worst': float(m.group(2)), 'draws': int(m.group(5)),
                           'heavy_ms': float(m.group(6)), 'res': m.group(7) + 'x' + m.group(8)}
            continue
        m = RE_FPS.search(line)
        if m:
            fps = float(m.group(1))
            cur = {'fps': fps, 'game': float(m.group(2)), 'gx': float(m.group(3)), 'lock': float(m.group(4)),
                   'draws': int(m.group(5)), 'worst': float(m.group(6)), 'jitter': float(m.group(7)),
                   'over': int(m.group(8)), 'gpu': pending_gpu, 'sys': None, 'gxt': None, 'render': None,
                   'paused': pause_flag, 'pause_s': pause_s}
            wins.append(cur)
            pending_gpu, pause_flag, pause_s = None, False, 0.0
            continue
        m = RE_SYS.search(line)
        if m:
            if cur is not None and cur['sys'] is None:
                g = m.groups()
                sysd = {'core': int(g[0]), 'proc': float(g[1]), 'cores': int(g[2]),
                        'clusters': [int(x) for x in g[3].split('/') if x],
                        'cpu_c': float(g[4]), 'gpu_c': float(g[7]), 'ram': float(g[8]), 'batt_c': float(g[9]),
                        'headroom': fnum(g[10]), 'status': int(g[11]), 'max': None, 'nice': None, 'uclamp': None}
                mm = RE_SYS_MAX.search(line)
                if mm and '?' not in mm.group(1):
                    sysd['max'] = [int(x) for x in mm.group(1).split('/') if x]
                mm = RE_SYS_NICE.search(line)
                if mm and mm.group(1) != '?':
                    sysd['nice'] = int(mm.group(1))
                mm = RE_SYS_UCLAMP.search(line)
                if mm and mm.group(1) != '?':
                    sysd['uclamp'] = mm.group(1)
                cur['sys'] = sysd
            continue
        m = RE_GXT.search(line)
        if m:
            if cur is not None:
                cur['gxt'] = float(m.group(1))
            continue
        m = RE_RENDER.search(line)
        if m:
            if cur is not None:
                cur['render'] = float(m.group(1))
            continue
        m = RE_SUM.search(line)
        if m:
            sums.append({'span': int(m.group(1)), 'fps': float(m.group(2)), 'frame': float(m.group(3)),
                         'cpu': float(m.group(4)), 'over': int(m.group(5)), 'paused': int(m.group(6) or 0),
                         'end': len(wins)})
            continue
        if '[runtime]' not in line:
            continue
        if '] suspend: game paused' in line:
            info['suspends'] += 1
            pause_flag = True
        m = RE_RESUMED.search(line)
        if m:
            pause_s += float(m.group(1))
            info['paused_s'] += float(m.group(1))
            pause_flag = True
        if '] device: ' in line and not info['device']:
            info['device'] = line.split('] device: ', 1)[1]
            mm = re.search(r'game mode (\S+)', line)
            info['game_mode'] = mm.group(1) if mm else ''
            mm = RE_DEVMAX.search(line)
            if mm:
                info['core_max'] = {int(a): int(b) for a, b in (x.split(':') for x in mm.group(1).split())}
        elif '] settings: ' in line and not info['settings']:
            info['settings'] = line.split('] settings: ', 1)[1]
        elif '] env.txt: ' in line:
            info['env'].append(line.split('] env.txt: ', 1)[1])
        elif line.startswith('[runtime] pid=') and not info['pid']:
            info['pid'] = line.split('=', 1)[1]
        elif '] cpu boost: ' in line:
            mm = RE_CORES.search(line)
            if mm:
                info['fast_core_pct'].append(int(mm.group(1)))
            else:
                text = line.split('] cpu boost: ', 1)[1]
                key = re.sub(r'\d+', 'N', text)
                if key not in seen_boost and len(info['boost']) < 8:
                    seen_boost.add(key)
                    info['boost'].append(text)
        elif '] thermal' in line and len(info['thermal']) < 4:
            info['thermal'].append(line.split('] ', 1)[1].replace('thermal: ', '', 1))
    # timeline: elapsed seconds and cumulative battle seconds at each window's end
    t = busy_t = 0.0
    for w in wins:
        t += WINDOW_S + w['pause_s']
        w['t'] = t
        w['valid'] = (not w['paused']) and w['fps'] >= 1.0
        w['busy'] = w['valid'] and w['draws'] >= ARGS.busy_draws
        if w['busy']:
            busy_t += WINDOW_S
        w['busy_t'] = busy_t
    # "resumed after N s" is missing when the game was closed while paused: the summaries know
    info['paused_s'] = max(info['paused_s'], float(sum(s['paused'] for s in sums)))
    # each summary covers the windows since the one before it
    prev = 0
    for s in sums:
        cov = [w for w in wins[prev:s['end']] if w['valid']]
        s['busy_frac'] = (sum(1 for w in cov if w['busy']) / len(cov)) if cov else 0.0
        s['busy_t'] = wins[s['end'] - 1]['busy_t'] if s['end'] else 0.0
        s['t'] = wins[s['end'] - 1]['t'] if s['end'] else 0.0
        prev = s['end']
    return info, wins, sums


def read_tsv(path):
    rows = []
    if not os.path.isfile(path):
        return rows
    with open(path, encoding='utf-8', errors='replace') as f:
        head = f.readline().rstrip('\r\n').split('\t')
        for line in f:
            parts = line.rstrip('\r\n').split('\t')
            if len(parts) < len(head):
                parts += [''] * (len(head) - len(parts))
            rows.append(dict(zip(head, parts)))
    # cumulative battle seconds per row (busy: newest fps line >= busy draws while the game runs)
    busy_t, prev_el = 0.0, None
    for r in rows:
        el = fnum(r.get('el_s')) or 0.0
        dt = min(3.0, el - prev_el) if prev_el is not None else 0.0
        prev_el = el
        d = fnum(r.get('vi_draws'))
        r['_busy'] = bool(r.get('pid')) and d is not None and d >= ARGS.busy_draws
        if r['_busy']:
            busy_t += dt
        r['_busy_t'] = busy_t
        r['_el'] = el
    return rows


def load_run(path):
    path = os.path.normpath(path)
    if os.path.isdir(path):
        log = os.path.join(path, 'console.log')
        if not os.path.isfile(log):
            cands = [f for f in os.listdir(path) if f.endswith('.log')]
            log = os.path.join(path, cands[0]) if cands else None
        meta = read_meta(os.path.join(path, 'meta.txt'))
        rows = read_tsv(os.path.join(path, 'samples.tsv'))
        tag = meta.get('tag') or os.path.basename(path)
        label = os.path.basename(path)
        outdir = path
    else:
        log, meta, rows = path, {}, []
        tag = label = os.path.splitext(os.path.basename(path))[0]
        outdir = os.path.dirname(path) or '.'
    run = {'path': path, 'label': label, 'tag': tag, 'meta': meta, 'rows': rows, 'outdir': outdir,
           'log': log, 'info': {}, 'wins': [], 'sums': []}
    if log and os.path.isfile(log):
        run['info'], run['wins'], run['sums'] = parse_log(log)
    env = os.path.join(outdir, 'env.txt') if os.path.isdir(path) else ''
    if not run['info'].get('env') and env and os.path.isfile(env):   # no log: the env.txt pulled with it
        run['info'].setdefault('env', [])
        run['info']['env'] = [l.strip() for l in open(env, encoding='utf-8', errors='replace')
                              if l.strip() and not l.lstrip().startswith('#')]
    return run


# --------------------------------------------------------------------------------------------------
# segments and metrics
# --------------------------------------------------------------------------------------------------
SEGS = ('battle', 'cold', 'warm', 'light')


def segment(run):
    w = run['wins']
    segw = {'battle': [x for x in w if x['busy']],
            'cold': [x for x in w if x['busy'] and x['busy_t'] <= ARGS.cold],
            'warm': [x for x in w if x['busy'] and x['busy_t'] > ARGS.warm],
            'light': [x for x in w if x['valid'] and not x['busy']]}
    s = run['sums']
    segs = {'battle': [x for x in s if x['busy_frac'] >= 0.6],
            'cold': [x for x in s if x['busy_frac'] >= 0.6 and x['busy_t'] <= ARGS.cold],
            'warm': [x for x in s if x['busy_frac'] >= 0.6 and x['busy_t'] > ARGS.warm],
            'light': [x for x in s if x['busy_frac'] <= 0.4]}
    r = [x for x in run['rows'] if x.get('pid')]
    segr = {'battle': [x for x in r if x['_busy']],
            'cold': [x for x in r if x['_busy'] and x['_busy_t'] <= ARGS.cold],
            'warm': [x for x in r if x['_busy'] and x['_busy_t'] > ARGS.warm],
            'light': [x for x in r if not x['_busy']]}
    return segw, segs, segr


def fast_cores(info):
    cm = info.get('core_max')
    if cm:
        top = max(cm.values())
        return {c for c, v in cm.items() if v == top}
    return None


def policies_of(rows):
    if not rows:
        return []
    pols = sorted(int(k[1:-4]) for k in rows[0] if re.fullmatch(r'f\d+_cur', k))
    return pols


def metrics(ws, ss, rs, info):
    """One segment's numbers: ws = windows, ss = summaries, rs = sampler rows."""
    out = {}
    if ws:
        frames = [x['fps'] * WINDOW_S for x in ws]
        nf = sum(frames)
        out['seconds'] = len(ws) * WINDOW_S
        out['fps'] = nf / (len(ws) * WINDOW_S)
        out['fps_med'] = pct([x['fps'] for x in ws], 0.5)
        out['fps_p10'] = pct([x['fps'] for x in ws], 0.1)
        out['fps_min'] = min(x['fps'] for x in ws)
        out['ft_mean'] = 1000.0 / out['fps']
        pairs = [pv for x in ws for pv in synth_frames(x)]
        out['ft_p50'] = wpct(pairs, 0.50)
        out['ft_p90'] = wpct(pairs, 0.90)
        out['ft_p99'] = wpct(pairs, 0.99)
        out['over20'] = 100.0 * sum(x['over'] for x in ws) / nf
        out['worst_med'] = pct([x['worst'] for x in ws], 0.5)
        out['worst_max'] = max(x['worst'] for x in ws)
        out['game'] = sum(x['game'] * f for x, f in zip(ws, frames)) / nf
        out['game_med'] = pct([x['game'] for x in ws], 0.5)
        out['gx'] = sum(x['gx'] * f for x, f in zip(ws, frames)) / nf
        dr = sum(x['draws'] * f for x, f in zip(ws, frames))
        out['draws'] = pct([x['draws'] for x in ws], 0.5)
        out['us_draw'] = 1000.0 * out['game'] * nf / dr if dr else None
        g = [x['gpu']['ms'] for x in ws if x['gpu']]
        out['gpu'] = mean(g)
        out['gpu_p90'] = pct(g, 0.9)
        out['gxt'] = mean([x['gxt'] for x in ws if x['gxt'] is not None])
        out['render'] = mean([x['render'] for x in ws if x['render'] is not None])
        sy = [x['sys'] for x in ws if x['sys']]
        if sy:
            ncl = max(len(s['clusters']) for s in sy)
            out['clusters'] = [mean([s['clusters'][i] for s in sy if len(s['clusters']) > i]) for i in range(ncl)]
            mx = [s['max'] for s in sy if s['max']]
            if mx:
                out['cl_max'] = [mean([m[i] for m in mx if len(m) > i]) for i in range(max(len(m) for m in mx))]
            out['cpu_c'] = mean([s['cpu_c'] for s in sy if s['cpu_c'] > 0])
            out['cpu_c_max'] = max(s['cpu_c'] for s in sy)
            out['gpu_c'] = mean([s['gpu_c'] for s in sy if s['gpu_c'] > 0])
            out['batt_c_start'] = sy[0]['batt_c']
            out['batt_c_end'] = sy[-1]['batt_c']
            out['batt_c_max'] = max(s['batt_c'] for s in sy)
            out['tstatus'] = max(s['status'] for s in sy)
            hr = [s['headroom'] for s in sy if s['headroom'] is not None and s['headroom'] >= 0]
            out['headroom_max'] = max(hr) if hr else None
            out['proc'] = mean([s['proc'] for s in sy])
            fc = fast_cores(info)
            if fc:
                out['on_fast'] = 100.0 * sum(1 for s in sy if s['core'] in fc) / len(sy)
            ni = [s['nice'] for s in sy if s['nice'] is not None]
            out['nice'] = st.mode(ni) if ni else None
            uc = [s['uclamp'] for s in sy if s['uclamp']]
            out['uclamp'] = st.mode(uc) if uc else None
    if ss:
        out['tcpu'] = mean([x['cpu'] for x in ss])
        out['tcpu_med'] = pct([x['cpu'] for x in ss], 0.5)
        out['sum_fps'] = mean([x['fps'] for x in ss])
        out['sum_n'] = len(ss)
    if rs:
        pols = policies_of(rs)
        if pols:
            hw = {p: max((fnum(r.get('f%d_hw' % p)) or 0) for r in rs) for p in pols}
            big = max(pols, key=lambda p: (hw[p], p))
            little = min(pols, key=lambda p: (hw[p], p))
            cur = [fnum(r.get('f%d_cur' % big)) for r in rs]
            mxv = [fnum(r.get('f%d_max' % big)) for r in rs]
            out['s_big'] = mean(cur)
            out['s_big_p90'] = pct([c for c in cur if c is not None], 0.9)
            out['s_big_max'] = mean(mxv)
            out['s_big_hw'] = hw[big]
            capped = [m for m in mxv if m is not None]
            out['s_capped'] = 100.0 * sum(1 for m in capped if m < hw[big]) / len(capped) if capped else None
            if little != big:
                out['s_little'] = mean([fnum(r.get('f%d_cur' % little)) for r in rs])
                out['s_little_max'] = mean([fnum(r.get('f%d_max' % little)) for r in rs])
            big_cpus = set(range(big, (min([p for p in pols if p > big], default=big + 64))))
            gc = [int(r['game_core']) for r in rs if r.get('game_core', '').lstrip('-').isdigit()]
            if gc:
                out['s_game_on_big'] = 100.0 * sum(1 for c in gc if c in big_cpus) / len(gc)
        for k in ('game', 'gx', 'fw', 'proc'):
            out['s_%s_pct' % k] = mean([fnum(r.get('%s_pct' % k)) for r in rs])
        for k in ('cpu_c', 'gpu_c', 'skin_c', 'batt_zone_c', 'batt_c'):
            v = [fnum(r.get(k)) for r in rs]
            v = [x for x in v if x is not None]
            if v:
                out['s_' + k] = mean(v)
                out['s_%s_max' % k] = max(v)
                out['s_%s_start' % k] = v[0]
                out['s_%s_end' % k] = v[-1]
        ts = [int(r['thermal_status']) for r in rs if r.get('thermal_status', '').lstrip('-').isdigit()]
        out['s_tstatus'] = max(ts) if ts else None
        cc = [fnum(r.get('cool_cpu')) for r in rs]
        cc = [x for x in cc if x is not None]
        out['s_cool_cpu'] = max(cc) if cc else None
        pl = [r.get('plugged') for r in rs if r.get('plugged')]
        out['s_plugged'] = '%s->%s' % (pl[0], pl[-1]) if pl else None
    return out


def run_extras(run):
    """Run-wide facts for the header and the comparability check."""
    info, rows, wins = run['info'], run['rows'], run['wins']
    ex = {}
    sy = [w['sys'] for w in wins if w['sys']]
    ex['batt_start'] = sy[0]['batt_c'] if sy else None
    if rows:
        bt = [fnum(r.get('batt_c')) for r in rows if fnum(r.get('batt_c')) is not None]
        if bt:
            ex['batt_start'] = bt[0]
        pl = [r.get('plugged') for r in rows if r.get('plugged')]
        ex['plugged'] = pl[0] if pl else None
        bs = [r.get('batt_status') for r in rows if r.get('batt_status')]
        ex['batt_status'] = bs[0] if bs else None
    return ex


# --------------------------------------------------------------------------------------------------
# rendering: blocks of headings, text and tables, written as plain text and as Markdown
# --------------------------------------------------------------------------------------------------
class Table:
    def __init__(self, head, rows, title=None):
        self.head, self.rows, self.title = head, rows, title

    def text(self):
        cols = list(zip(*([self.head] + self.rows))) if self.rows else [[h] for h in self.head]
        wid = [max(len(str(c)) for c in col) for col in cols]
        fmt = lambda r: '  '.join((str(c).ljust(wid[0]) if i == 0 else str(c).rjust(wid[i])) for i, c in enumerate(r))
        lines = ([self.title] if self.title else []) + [fmt(self.head), '  '.join('-' * x for x in wid)]
        return '\n'.join(lines + [fmt(r) for r in self.rows])

    def md(self):
        esc = lambda c: str(c).replace('|', '\\|')
        lines = (['**%s**' % self.title, ''] if self.title else [])
        lines.append('| ' + ' | '.join(esc(h) for h in self.head) + ' |')
        lines.append('|' + '|'.join(':---' if i == 0 else '---:' for i in range(len(self.head))) + '|')
        lines += ['| ' + ' | '.join(esc(c) for c in r) + ' |' for r in self.rows]
        return '\n'.join(lines)


def fmt(v, spec):
    if v is None or v == '':
        return '-'
    if isinstance(v, list):
        return '/'.join(fmt(x, spec) for x in v)
    if isinstance(v, str):
        return v
    return format(v, spec)


# metric key, label, format, better ('hi' / 'lo' / None)
SEG_ROWS = [
    ('seconds', 'seconds', '.0f', None),
    ('fps', 'fps (frames / time)', '.1f', 'hi'),
    ('fps_med', 'fps median of 2 s windows', '.1f', 'hi'),
    ('fps_p10', 'fps p10 of 2 s windows', '.1f', 'hi'),
    ('ft_mean', 'frame ms mean', '.2f', 'lo'),
    ('ft_p50', 'frame ms p50 (est.)', '.1f', 'lo'),
    ('ft_p90', 'frame ms p90 (est.)', '.1f', 'lo'),
    ('ft_p99', 'frame ms p99 (est.)', '.1f', 'lo'),
    ('over20', '% frames over 20 ms', '.1f', 'lo'),
    ('worst_med', 'worst frame ms, median', '.1f', 'lo'),
    ('worst_max', 'worst frame ms, max', '.1f', 'lo'),
    ('game', 'game ms a frame', '.2f', 'lo'),
    ('gx', 'gx ms a frame (game thread)', '.2f', 'lo'),
    ('tcpu', 'game thread cpu ms a frame', '.1f', 'lo'),
    ('draws', 'GX draws a frame, median', '.0f', None),
    ('us_draw', 'game us per GX draw', '.3f', 'lo'),
    ('gpu', 'gpu ms a frame', '.2f', 'lo'),
    ('gpu_p90', 'gpu ms p90', '.2f', 'lo'),
    ('gxt', 'GxThread busy ms a frame', '.2f', 'lo'),
    ('render', 'FrameWorker ms a cycle', '.2f', 'lo'),
    ('clusters', 'clusters MHz (log, mean)', '.0f', 'hi'),
    ('cl_max', 'clusters max MHz (log)', '.0f', 'hi'),
    ('on_fast', '% windows game thread on fastest cores', '.0f', 'hi'),
    ('nice', 'game thread nice (log)', 'd', None),
    ('uclamp', 'game thread uclamp (log)', 's', None),
    ('proc', 'process cpu % of all cores', '.0f', None),
    ('cpu_c', 'cpu C mean (log)', '.1f', 'lo'),
    ('cpu_c_max', 'cpu C max (log)', '.0f', 'lo'),
    ('gpu_c', 'gpu C mean (log)', '.1f', 'lo'),
    ('batt_c_start', 'battery C first (log)', '.0f', None),
    ('batt_c_end', 'battery C last (log)', '.0f', None),
    ('tstatus', 'thermal status max (log)', 'd', 'lo'),
    ('headroom_max', 'thermal headroom max (log)', '.2f', 'lo'),
    ('s_big', 'big cluster cur MHz (sampler)', '.0f', 'hi'),
    ('s_big_p90', 'big cluster cur MHz p90 (sampler)', '.0f', 'hi'),
    ('s_big_max', 'big cluster scaling_max MHz', '.0f', 'hi'),
    ('s_big_hw', 'big cluster cpuinfo_max MHz', '.0f', None),
    ('s_capped', '% samples big max below hw max', '.0f', 'lo'),
    ('s_little', 'little cluster cur MHz', '.0f', None),
    ('s_game_pct', 'game thread cpu % (sampler)', '.0f', None),
    ('s_game_on_big', '% samples game thread on big', '.0f', 'hi'),
    ('s_gx_pct', 'GxThread cpu %', '.0f', None),
    ('s_fw_pct', 'FrameWorker cpu %', '.0f', None),
    ('s_proc_pct', 'process cpu % (of one core)', '.0f', None),
    ('s_cpu_c', 'cpu zone C mean (sampler)', '.1f', 'lo'),
    ('s_cpu_c_max', 'cpu zone C max (sampler)', '.1f', 'lo'),
    ('s_skin_c', 'skin zone C mean', '.1f', 'lo'),
    ('s_batt_c_start', 'battery C start (dumpsys)', '.1f', None),
    ('s_batt_c_end', 'battery C end (dumpsys)', '.1f', None),
    ('s_tstatus', 'thermal status max (dumpsys)', 'd', 'lo'),
    ('s_cool_cpu', 'cpu cooling device max', 'g', 'lo'),
    ('s_plugged', 'power source start->end', 's', None),
]
# rows of the comparison table: (segment, metric key)
CMP_ROWS = [('battle', k) for k in ('seconds', 'fps', 'fps_med', 'fps_p10', 'ft_p50', 'ft_p90', 'ft_p99', 'over20',
                                     'worst_med', 'game', 'gx', 'tcpu', 'draws', 'us_draw', 'gpu', 'gxt',
                                     'clusters', 'cl_max', 'on_fast', 'nice', 'cpu_c', 'cpu_c_max', 'batt_c_end',
                                     'tstatus', 's_big', 's_big_max', 's_capped', 's_game_pct', 's_game_on_big',
                                     's_gx_pct', 's_fw_pct', 's_cpu_c_max', 's_skin_c', 's_batt_c_end',
                                     's_tstatus', 's_plugged')] + \
           [('cold', k) for k in ('seconds', 'fps', 'ft_p99', 'game', 'tcpu', 'us_draw', 'clusters', 's_big', 'cpu_c')] + \
           [('warm', k) for k in ('seconds', 'fps', 'ft_p99', 'game', 'tcpu', 'us_draw', 'clusters', 's_big', 'cpu_c')] + \
           [('light', k) for k in ('seconds', 'fps', 'game', 'tcpu')]
ROWDEF = {k: (lab, f, b) for k, lab, f, b in SEG_ROWS}


def scalar(v):
    if isinstance(v, list):
        return v[-1] if v else None       # the last cluster: the big one in SampleSystemStats' order
    return v


def delta_text(a, b, spec, better):
    a, b = scalar(a), scalar(b)
    if not isinstance(a, (int, float)) or not isinstance(b, (int, float)):
        return '-'
    d = b - a
    s = format(d, '+' + (spec if spec not in ('d', 's', 'g') else '.0f'))
    if a:
        s += ' (%+.1f%%)' % (100.0 * d / abs(a))
    if better and a and abs(d / a) >= 0.02:
        s += ' better' if (d > 0) == (better == 'hi') else ' worse'
    return s


def run_section(run, blocks):
    info, meta = run['info'], run['meta']
    blocks.append(('h2', run['label']))
    lines = ['log: %s' % (run['log'] or '(none)')]
    if run['rows']:
        lines.append('samples: %d rows, %s' % (len(run['rows']), meta.get('stop', '')))
    if meta:
        lines.append('recorded: %s .. %s, %s, %s' % (meta.get('start', '?'), meta.get('end', '?'),
                                                  meta.get('model', ''), meta.get('transport', '')))
    if info.get('device'):
        lines.append('device: ' + info['device'])
    if info.get('settings'):
        lines.append('settings: ' + info['settings'])
    lines.append('env.txt: ' + (', '.join(info.get('env', [])) or '(nothing)'))
    if info.get('boost'):
        lines.append('cpu boost: ' + ' | '.join(info['boost']))
    if info.get('fast_core_pct'):
        lines.append('cpu boost: game thread frames on fastest cores %.0f%% (mean of %d reports)' % (
            mean(info['fast_core_pct']), len(info['fast_core_pct'])))
    if info.get('thermal'):
        lines.append('thermal: ' + ' | '.join(info['thermal']))
    w = run['wins']
    if w:
        nb = sum(1 for x in w if x['busy'])
        lines.append('log windows: %d x %.0f s (%.0f s), battle %d (%.0f s), light %d, left out %d '
                     '(%d pauses, %.0f s paused)' % (len(w), WINDOW_S, w[-1]['t'], nb, nb * WINDOW_S,
                                                     sum(1 for x in w if x['valid'] and not x['busy']),
                                                     sum(1 for x in w if not x['valid']), info['suspends'],
                                                     info['paused_s']))
    elif not run['log'] or not os.path.isfile(run['log']):
        lines.append('no console.log (the recorder saw no game): sampler data only')
    else:
        lines.append('no "[vi] fps" lines: was BASARA_LOG_FPS=1 set in env.txt?')
    blocks.append(('p', '\n'.join(lines)))
    segw, segs, segr = segment(run)
    ms = {s: metrics(segw[s], segs[s], segr[s], info) for s in SEGS}
    run['metrics'] = ms
    rows = []
    for k, lab, f, _ in SEG_ROWS:
        vals = [ms[s].get(k) for s in SEGS]
        if all(v is None for v in vals):
            continue
        rows.append([lab] + [fmt(v, f) for v in vals])
    head = ['', 'battle', 'cold <=%ds' % ARGS.cold, 'warm >%ds' % ARGS.warm, 'light']
    if rows:
        blocks.append(('table', Table(head, rows, 'segments (battle = >= %d GX draws a frame; cold/warm by seconds of '
                                              'battle so far)' % ARGS.busy_draws)))
    # cost by draws-a-frame bucket (battle windows)
    brow = []
    for lo, hi in BUCKETS:
        b = [x for x in segw['battle'] if lo <= x['draws'] < hi]
        if not b:
            continue
        m = metrics(b, [], [], info)
        brow.append(['%dk-%s' % (lo // 1000, '%dk' % (hi // 1000) if hi < 10 ** 9 else 'up'),
                     fmt(m['seconds'], '.0f'), fmt(m['fps'], '.1f'), fmt(m['game'], '.2f'),
                     fmt(m['us_draw'], '.3f'), fmt(m.get('gpu'), '.2f'), fmt(m['ft_p99'], '.1f'),
                     fmt(m.get('clusters'), '.0f')])
    if brow:
        blocks.append(('table', Table(['GX draws a frame', 's', 'fps', 'game ms', 'us/draw', 'gpu ms', 'p99 ms',
                                       'clusters MHz'], brow, 'battle cost by draws a frame')))
    # timeline from the log
    step = max(1, int(round(ARGS.timeline / WINDOW_S)))
    trow = []
    valid = [x for x in w if x['valid']]
    for i in range(0, len(valid), step):
        c = valid[i:i + step]
        sy = [x['sys'] for x in c if x['sys']]
        g = [x['gpu']['ms'] for x in c if x['gpu']]
        trow.append(['%.0f' % c[-1]['t'], '%.0f' % c[-1]['busy_t'],
                     '%.1f' % (sum(x['fps'] for x in c) / len(c)), '%.0f' % pct([x['draws'] for x in c], 0.5),
                     '%.1f' % mean([x['game'] for x in c]), fmt(mean(g), '.1f'),
                     '%.0f' % (100.0 * sum(x['over'] for x in c) / max(1.0, sum(x['fps'] * WINDOW_S for x in c))),
                     fmt([mean([s['clusters'][j] for s in sy if len(s['clusters']) > j])
                          for j in range(max((len(s['clusters']) for s in sy), default=0))], '.0f'),
                     fmt(mean([s['cpu_c'] for s in sy]), '.0f'), fmt(sy[-1]['batt_c'] if sy else None, '.0f'),
                     fmt(max((s['status'] for s in sy), default=None), 'd')])
    if trow:
        blocks.append(('table', Table(['t s', 'battle s', 'fps', 'draws', 'game ms', 'gpu ms', '%>20ms',
                                       'clusters MHz', 'cpu C', 'batt C', 'thermal'], trow,
                                      'log timeline (every %d s of play)' % (step * WINDOW_S))))
    # timeline from the sampler
    rs = [r for r in run['rows']]
    if rs:
        pols = policies_of(rs)
        hw = {p: max((fnum(r.get('f%d_hw' % p)) or 0) for r in rs) for p in pols}
        order = sorted(pols, key=lambda p: (-hw[p], -p))
        srow, t0 = [], rs[0]['_el']
        bucket, nxt = [], t0 + ARGS.timeline
        for r in rs + [None]:
            if r is not None and r['_el'] < nxt:
                bucket.append(r)
                continue
            if bucket:
                cl = ' '.join('%s/%s' % (fmt(mean([fnum(x.get('f%d_cur' % p)) for x in bucket]), '.0f'),
                                         fmt(mean([fnum(x.get('f%d_max' % p)) for x in bucket]), '.0f'))
                              for p in order)
                cores = [x.get('game_core') for x in bucket if x.get('game_core')]
                srow.append(['%.0f' % bucket[-1]['_el'], '%.0f' % bucket[-1]['_busy_t'], cl,
                             fmt(mean([fnum(x.get('cpu_c')) for x in bucket]), '.0f'),
                             fmt(mean([fnum(x.get('skin_c')) for x in bucket]), '.1f'),
                             fmt(fnum(bucket[-1].get('batt_c')), '.1f'), bucket[-1].get('thermal_status') or '-',
                             fmt(mean([fnum(x.get('game_pct')) for x in bucket]), '.0f'),
                             max(set(cores), key=cores.count) if cores else '-',
                             fmt(mean([fnum(x.get('gx_pct')) for x in bucket]), '.0f'),
                             fmt(mean([fnum(x.get('vi_fps')) for x in bucket]), '.1f'),
                             fmt(mean([fnum(x.get('vi_draws')) for x in bucket]), '.0f')])
            if r is None:
                break
            bucket = [r]
            while r['_el'] >= nxt:
                nxt += ARGS.timeline
        names = '/'.join('p%d' % p for p in order)
        blocks.append(('table', Table(['el s', 'battle s', names + ' cur/max MHz', 'cpu C', 'skin C', 'batt C',
                                       'thermal', 'game %', 'game core', 'gx %', 'fps', 'draws'], srow,
                                      'sampler timeline (every %d s)' % ARGS.timeline)))


def compare(entries, blocks, title):
    """entries: [(label, metrics-by-segment)]"""
    head = ['', ''] + [lab for lab, _ in entries]
    base_lab = entries[0][0]
    head += ['delta %s vs %s' % (lab, base_lab) for lab, _ in entries[1:]]
    rows = []
    for seg, k in CMP_ROWS:
        lab, f, better = ROWDEF[k]
        vals = [m[seg].get(k) for _, m in entries]
        if all(v is None for v in vals):
            continue
        rows.append([seg, lab] + [fmt(v, f) for v in vals] +
                    [delta_text(vals[0], v, f, better) for v in vals[1:]])
    blocks.append(('table', Table(head, rows, title)))


def comparability(runs, blocks):
    notes = []
    def differ(name, vals):
        if len(set(vals)) > 1:
            notes.append('%s differs: %s' % (name, '; '.join('%s=%s' % (r['label'], v or '-') for r, v in zip(runs, vals))))
    differ('settings', [r['info'].get('settings', '') for r in runs])
    differ('game mode', [r['info'].get('game_mode', '') for r in runs])
    differ('env.txt', [', '.join(r['info'].get('env', [])) for r in runs])
    differ('device', [r['info'].get('device', '').split(', cpu max')[0] for r in runs])
    ex = [run_extras(r) for r in runs]
    differ('power source', [e.get('plugged') for e in ex])
    bs = [e.get('batt_start') for e in ex if e.get('batt_start') is not None]
    if len(bs) > 1 and max(bs) - min(bs) > 1.0:
        notes.append('battery temperature at the start differs by %.1f C (%s): let the phone cool to within '
                     '1 C of the baseline' % (max(bs) - min(bs), ', '.join(
                         '%s=%.1f' % (r['label'], e['batt_start']) for r, e in zip(runs, ex)
                         if e.get('batt_start') is not None)))
    for r in runs:
        b = r.get('metrics', {}).get('battle', {}).get('seconds') or 0
        if b < 180:
            notes.append('%s has only %.0f s of battle (protocol: 3+ minutes)' % (r['label'], b))
    blocks.append(('p', 'comparability:\n' + ('\n'.join('  * ' + n for n in notes) if notes else
                                              '  same settings, game mode, env.txt, power source and start temperature')))


def render(blocks, md=False):
    out = []
    for kind, val in blocks:
        if kind == 'h1':
            out.append(('# ' + val) if md else ('=' * 100 + '\n' + val + '\n' + '=' * 100))
        elif kind == 'h2':
            out.append(('## ' + val) if md else ('== ' + val + ' ' + '=' * max(3, 96 - len(val))))
        elif kind == 'p':
            out.append(('```\n' + val + '\n```') if md else val)
        elif kind == 'table':
            out.append(val.md() if md else val.text())
    return '\n\n'.join(out) + '\n'


def main():
    global ARGS
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('runs', nargs='+', help='recorder run folders or bare console.log files')
    ap.add_argument('--md', help='Markdown output (default: report.md in the run folder, or compare_*.md)')
    ap.add_argument('--busy-draws', type=int, default=8000, help='GX draws a frame that make a window battle')
    ap.add_argument('--cold', type=float, default=60.0, help='cold = the first N s of battle')
    ap.add_argument('--warm', type=float, default=240.0, help='warm = battle after N s of battle')
    ap.add_argument('--timeline', type=float, default=30.0, help='timeline step in seconds')
    ARGS = ap.parse_args()
    try:
        sys.stdout.reconfigure(encoding='utf-8')
    except AttributeError:
        pass
    runs = []
    for p in ARGS.runs:
        if not os.path.exists(p):
            sys.exit('not found: ' + p)
        runs.append(load_run(p))
    labels = [r['label'] for r in runs]
    for i, r in enumerate(runs):          # unique labels
        if labels.count(r['label']) > 1:
            r['label'] = '%s#%d' % (r['label'], i + 1)
    blocks = [('h1', 'UTAGE:INDO bench: ' + ', '.join(r['label'] for r in runs))]
    for r in runs:
        run_section(r, blocks)
    if len(runs) > 1:
        blocks.append(('h2', 'comparison'))
        comparability(runs, blocks)
        compare([(r['label'], r['metrics']) for r in runs], blocks, 'per run (deltas against the first run)')
        tags = []
        for r in runs:
            if r['tag'] not in tags:
                tags.append(r['tag'])
        if len(tags) < len(runs) and len(tags) > 1:
            pooled = []
            spread = []
            for t in tags:
                group = [r for r in runs if r['tag'] == t]
                segs = [segment(r) for r in group]
                ms = {s: metrics([w for g in segs for w in g[0][s]], [x for g in segs for x in g[1][s]],
                                 [x for g in segs for x in g[2][s]], group[0]['info']) for s in SEGS}
                pooled.append(('%s (%d runs)' % (t, len(group)), ms))
                fl = [r['metrics']['battle'].get('fps') for r in group if r['metrics']['battle'].get('fps')]
                if fl:
                    spread.append('%s: battle fps %s (spread %.1f)' % (t, ', '.join('%.1f' % x for x in fl),
                                                                       max(fl) - min(fl)))
            blocks.append(('p', 'run-to-run spread (a delta smaller than this is noise):\n' +
                           '\n'.join('  ' + s for s in spread)))
            compare(pooled, blocks, 'pooled by tag (deltas against the first tag)')
    text = render(blocks)
    print(text, end='')
    if ARGS.md:
        md_path = ARGS.md
    elif len(runs) == 1:
        r = runs[0]
        md_path = os.path.join(r['path'], 'report.md') if os.path.isdir(r['path']) else \
            os.path.splitext(r['path'])[0] + '.report.md'
    else:
        base = os.path.dirname(runs[0]['path']) if not os.path.isdir(runs[0]['path']) else \
            os.path.dirname(runs[0]['path'].rstrip('/\\'))
        name = 'compare_' + '_vs_'.join(re.sub(r'[^A-Za-z0-9._-]', '', r['label'])[:24] for r in runs[:4]) + '.md'
        md_path = os.path.join(base or '.', name)
    with open(md_path, 'w', encoding='utf-8', newline='\n') as f:
        f.write(render(blocks, md=True))
    print('wrote ' + md_path)


ARGS = None
if __name__ == '__main__':
    main()
