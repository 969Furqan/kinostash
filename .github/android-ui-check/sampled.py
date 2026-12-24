#!/usr/bin/env python3
"""What an Android app spends its start on: reads the samples of the check's part "traced" (am start -P … --sampling).

Usage: sampled.py file.trace [thread] [part of a name …]: the time in each method with all it calls, on that thread
(main), of the app's own methods and those whose name has one of the parts; and the threads with what they did.
"""
import collections, re, struct, sys

data = open(sys.argv[1], "rb").read()
end = data.index(b"*end\n") + 5
head, body = data[:end].decode(errors="replace"), data[end:]
threads = {int(l.split("\t")[0]): l.split("\t")[1] for l in head.split("*threads\n")[1].split("*methods")[0].splitlines() if "\t" in l}
methods = {}
for l in head.split("*methods\n")[1].split("*end")[0].splitlines():
    f = l.split("\t")
    if len(f) > 3: methods[int(f[0], 16)] = f"{f[1].removeprefix('app.kinostash.android.')}.{f[2]}"
magic, version, offset = struct.unpack_from("<IHH", body)
size = struct.unpack_from("<H", body, 16)[0] if version >= 3 else 9 + version
stacks, incl, own, busy = collections.defaultdict(list), collections.Counter(), collections.Counter(), collections.Counter()
want = next((t for t, n in threads.items() if n == (sys.argv[2] if len(sys.argv) > 2 else "main")), None)
first = {}
for at in range(offset, len(body) - size + 1, size):
    tid, what = struct.unpack_from("<HI", body, at)
    wall = struct.unpack_from("<I", body, at + size - 4)[0]  # microseconds since it began
    method, action = what & ~3, what & 3
    st = stacks[tid]
    if action == 0: st.append((method, wall))
    elif st:
        while st:
            m, since = st.pop()
            took = wall - since
            if tid == want:
                if m not in [x for x, _ in st]: incl[m] += took; first.setdefault(m, since)
                own[m] += took
                if st: own[st[-1][0]] -= took
            if not st: busy[tid] += took
            if m == method: break
print("threads:", ", ".join(f"{threads.get(t, t)} {v // 1000} ms" for t, v in busy.most_common(14)))
parts = sys.argv[3:] or ["kinostash", "ui.", "data.", "player.", "server.", "downloads.", "update.", "Core", "App."]
for name, c in (("with all it calls", incl), ("itself", own)):
    print(name + ":")
    shown = 0
    for m, v in c.most_common(4000):
        n = methods.get(m, hex(m))
        if name == "with all it calls" and not any(p in n for p in parts): continue
        print(f"  {v / 1000:7.1f} ms  from {first.get(m, 0) / 1000:7.1f}  {n}"); shown += 1
        if shown == 70: break
