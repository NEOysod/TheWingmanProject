#!/usr/bin/env python3
"""Lines up a host's and a joiner's battle timeline (setting "Record battle timeline").

Usage: timeline_compare.py <folder with wingman_tl_* files> [joiner file prefix]
For each second of the battle (host time): how far the joiner showed ships from where the host had them at the
same battle time (median and worst, units), how many were guessed on, updates in / passed over as old, the host's
frame, and the joiner's events (snaps, gaps, pace).
"""
import bisect, collections, glob, os, sys

def load(prefix):
    lines = []
    for f in sorted(glob.glob(prefix + "_[0-9][0-9][0-9]*")):
        with open(f, errors="replace") as h:
            lines += [l.split() for l in h if l and l[0] != '#']
    return lines

def main():
    d = sys.argv[1]
    names = sorted({os.path.basename(f).rsplit("_", 1)[0] for f in glob.glob(os.path.join(d, "wingman_tl_*"))})
    hosts = [n for n in names if "_host_" in n]; joiners = [n for n in names if "_joiner_" in n]
    if len(sys.argv) > 2: joiners = [n for n in joiners if n.startswith(sys.argv[2])]
    if not hosts or not joiners: sys.exit("need a host and a joiner timeline: found " + ", ".join(names))
    host = load(os.path.join(d, hosts[-1])); joiner = load(os.path.join(d, joiners[-1]))
    print("host", hosts[-1], len(host), "lines; joiner", joiners[-1], len(joiner), "lines")
    truth = collections.defaultdict(list)  # id -> [(ms, x, y)]
    frames = collections.defaultdict(list)
    for l in host:
        if l[0] == 'S': truth[l[2]].append((int(l[1]), float(l[3]), float(l[4])))
        elif l[0] == 'F': frames[int(l[1]) // 1000].append(float(l[3]))
    for v in truth.values(): v.sort()
    def at(i, ms):
        v = truth.get(i)
        if not v: return None
        k = bisect.bisect_left(v, (ms,))
        if k == 0 or k == len(v): return None
        (t0, x0, y0), (t1, x1, y1) = v[k - 1], v[k]
        if t1 - t0 > 500: return None
        f = (ms - t0) / max(1, t1 - t0)
        return x0 + (x1 - x0) * f, y0 + (y1 - y0) * f
    sec = collections.defaultdict(lambda: {"err": [], "st": collections.Counter(), "in": 0, "old": 0, "late": [], "ev": []})
    for l in joiner:
        k = l[0]
        if k == 'S':
            ms = int(l[1]); p = at(l[2], ms); s = sec[ms // 1000]; s["st"][l[7]] += 1
            if p: s["err"].append(((float(l[3]) - p[0]) ** 2 + (float(l[4]) - p[1]) ** 2) ** 0.5)
        elif k == 'A':
            s = sec[int(l[1]) // 1000]; s["in"] += 1; s["old"] += int(l[5]); s["late"].append(float(l[4]))
        elif k == 'E':
            sec[int(l[1]) // 1000]["ev"].append(" ".join(l[2:]))
    print(" sec | off median  worst | between guessed long carried | updates  old  late ms | host frame avg/worst | events")
    for t in sorted(sec):
        s = sec[t]; e = sorted(s["err"]); st = s["st"]; fr = frames.get(t, [])
        med = e[len(e) // 2] if e else 0; worst = e[-1] if e else 0
        late = sum(s["late"]) / len(s["late"]) if s["late"] else 0
        ev = collections.Counter(x.split()[0] for x in s["ev"])
        print("%4d | %10.0f %6.0f | %7d %7d %4d %7d | %7d %4d %8.0f | %6.0f %6.0f | %s" % (
            t, med, worst, st['i'], st['e'], st.get('r', 0), st['c'], s["in"], s["old"], late,
            sum(fr) / len(fr) if fr else 0, max(fr) if fr else 0, ", ".join("%s x%d" % kv for kv in ev.items())))

main()
