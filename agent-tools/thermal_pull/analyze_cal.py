import json
from collections import defaultdict

path = r"D:/BTC Android Miner/agent-tools/thermal_pull/log.jsonl"
ticks = []
with open(path, encoding="utf-8") as f:
    for line in f:
        line = line.strip()
        if not line:
            continue
        o = json.loads(line)
        if o.get("header"):
            continue
        ticks.append(o)

print("ticks", len(ticks))

def cpu_gpu_groups():
    pass

def top3_mean(tick):
    temps = [z["tempC"] for z in tick.get("zones", []) if z.get("group") in ("CPU", "CPUSS")]
    if not temps:
        return float("nan")
    temps.sort(reverse=True)
    k = min(3, len(temps))
    return sum(temps[:k]) / k

def avg_all(tick):
    temps = [z["tempC"] for z in tick.get("zones", []) if z.get("group") in ("CPU", "CPUSS")]
    return sum(temps) / len(temps) if temps else float("nan")

cpu_max = [(t["tMs"], t["cpuClk"].get("maxMhz"), t["cpuClk"].get("curMhz")) for t in ticks if "cpuClk" in t]
gpu_max = [(t["tMs"], t["gpuClk"].get("maxMhz"), t["gpuClk"].get("curMhz")) for t in ticks if "gpuClk" in t]
if cpu_max:
    peak_cpu = max(cpu_max, key=lambda x: (x[1] or 0))
    print("cpu clk peak (t, maxMhz, curMhz)", peak_cpu)
    base_vals = [m for t, m, c in cpu_max if t <= 30000 and m]
    base = max(base_vals) if base_vals else 0
    print("cpu baseline max mhz (0-30s)", base)
    drops = [(t, m) for t, m, c in cpu_max if t > 30000 and m and base and m <= base * 0.9]
    print("cpu max drops <=90% baseline after 30s: first5", drops[:5], "count", len(drops))

zmax = defaultdict(float)
for t in ticks:
    for z in t.get("zones", []):
        zmax[z["type"]] = max(zmax[z["type"]], z["tempC"])
print("hottest zones", sorted(zmax.items(), key=lambda x: -x[1])[:10])

stops = sum(1 for t in ticks if t.get("shadow", {}).get("wouldStopCpu"))
throttle = sum(1 for t in ticks if t.get("shadow", {}).get("wouldThrottleCpu"))
print("shadow wouldStopCpu", stops, "wouldThrottleCpu", throttle)

# per-tick control stats from shadow if present
if ticks and "shadow" in ticks[0]:
    keys = [k for k in ticks[0]["shadow"].keys()]
    print("shadow keys sample", keys)

worst_peak = -1
worst_tick = None
for t in ticks:
    for z in t.get("zones", []):
        if z.get("group") in ("CPU", "CPUSS") and z["tempC"] > worst_peak:
            worst_peak = z["tempC"]
            worst_tick = t
if worst_tick:
    print(
        "worst zone peak",
        worst_peak,
        "at tMs",
        worst_tick["tMs"],
        "top3",
        top3_mean(worst_tick),
        "avgAll",
        avg_all(worst_tick),
        "shadow",
        worst_tick.get("shadow"),
    )

# p95 of top3 over 30-180s window (approx 1s ticks)
window = [top3_mean(t) for t in ticks if 30000 <= t["tMs"] <= 180000 and top3_mean(t) == top3_mean(t)]
window.sort()
if window:
    p95_idx = int(0.95 * (len(window) - 1))
    print("top3 mean p95 (30-180s) approx", window[p95_idx], "n", len(window))

avg_window = [avg_all(t) for t in ticks if 30000 <= t["tMs"] <= 180000]
avg_window = [x for x in avg_window if x == x]
avg_window.sort()
if avg_window:
    p95_idx = int(0.95 * (len(avg_window) - 1))
    print("avgAll cpu p95 (30-180s)", avg_window[p95_idx], "max", max(avg_window))

# first/last shadow stop windows
stop_times = [t["tMs"] for t in ticks if t.get("shadow", {}).get("wouldStopCpu")]
if stop_times:
  print("first shadow stop tMs", stop_times[0], "last", stop_times[-1], "pct", len(stop_times) / len(ticks) * 100)

# cluster 1 vs 0 peaks
c1 = [z["tempC"] for t in ticks for z in t.get("zones", []) if z.get("type", "").startswith("cpu-1")]
c0 = [z["tempC"] for t in ticks for z in t.get("zones", []) if z.get("type", "").startswith("cpu-0")]
print("cluster1 zone max", max(c1) if c1 else None, "cluster0 zone max", max(c0) if c0 else None)