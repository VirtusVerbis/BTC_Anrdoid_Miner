#!/usr/bin/env python3
"""Quick analysis of thermal calibration JSONL bundles."""
import json
import math
import sys
from pathlib import Path

PHONE_DIR = Path(__file__).resolve().parent / "phone"
SLIDER_C = 67  # current CPU max slider (applied from profile)
LEGACY_SLIDER_C = 91
BASELINE_MS = 30_000
OS_MAX_DROP = 0.10
OS_SUSTAIN_TICKS = 3
POLICY_CUR_FRAC = 0.75  # policy-6 cur below this vs baseline => OS cur throttle


def load_ticks(path: Path):
    ticks = []
    header = None
    with path.open(encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            o = json.loads(line)
            if o.get("header"):
                header = o
                continue
            ticks.append(o)
    return header, ticks


def top3_cpu(tick):
    temps = [
        z["tempC"]
        for z in tick.get("zones", [])
        if z.get("group") in ("CPU", "CPUSS")
    ]
    if not temps:
        return float("nan")
    temps.sort(reverse=True)
    k = min(3, len(temps))
    return sum(temps[:k]) / k


def avg_cpu(tick):
    temps = [
        z["tempC"]
        for z in tick.get("zones", [])
        if z.get("group") in ("CPU", "CPUSS")
    ]
    return sum(temps) / len(temps) if temps else float("nan")


def cliff_temp(tick):
    """Matches max(avg, top3) on domain stats — calibration top3 uses zone top3 only."""
    t3 = top3_cpu(tick)
    av = avg_cpu(tick)
    if math.isnan(t3):
        return float("nan")
    if math.isnan(av):
        return t3
    return max(av, t3)


def policy6_cur_max(tick):
    pols = tick.get("cpuPolicies") or []
    p6 = next((p for p in pols if p.get("policy") == 6), None)
    if p6:
        return p6.get("curMhz"), p6.get("maxMhz")
    clk = tick.get("cpuClk") or {}
    return clk.get("curMhz"), clk.get("maxMhz")


def detect_os_max_drop(ticks):
    base_peaks = []
    for t in ticks:
        if t["tMs"] > BASELINE_MS:
            break
        _, mx = policy6_cur_max(t)
        m = tick_max_mhz(t)
        if m and m > 0:
            base_peaks.append(m)
    if not base_peaks:
        return None
    baseline = max(base_peaks)
    threshold = baseline * (1.0 - OS_MAX_DROP)
    sustain = 0
    first = None
    for t in sorted(ticks, key=lambda x: x["tMs"]):
        if t["tMs"] < BASELINE_MS:
            continue
        m = tick_max_mhz(t)
        if m is None or m != m:
            continue
        if m <= threshold:
            sustain += 1
            if first is None:
                first = t["tMs"]
            if sustain >= OS_SUSTAIN_TICKS:
                return first, baseline, m
        else:
            sustain = 0
            first = None
    return None


def tick_max_mhz(tick):
    m = tick.get("cpuClk", {}).get("maxMhz")
    if m:
        return m
    pols = tick.get("cpuPolicies") or []
    vals = [p.get("maxMhz") for p in pols if p.get("maxMhz")]
    return max(vals) if vals else None


def detect_os_cur_drop(ticks):
    base_curs = []
    for t in ticks:
        if t["tMs"] > BASELINE_MS:
            break
        cur, _ = policy6_cur_max(t)
        if cur and cur > 0:
            base_curs.append(cur)
    if not base_curs:
        return None
    baseline = max(base_curs)
    threshold = baseline * POLICY_CUR_FRAC
    sustain = 0
    first = None
    after_cur = baseline
    for t in sorted(ticks, key=lambda x: x["tMs"]):
        if t["tMs"] < BASELINE_MS:
            continue
        cur, _ = policy6_cur_max(t)
        if cur is None or cur != cur:
            continue
        if cur <= threshold:
            sustain += 1
            if first is None:
                first = t["tMs"]
                after_cur = cur
            if sustain >= OS_SUSTAIN_TICKS:
                return first, baseline, after_cur, threshold
        else:
            sustain = 0
            first = None
    return None


def first_cliff_temp_ge(ticks, user_max: float):
    for t in sorted(ticks, key=lambda x: x["tMs"]):
        ct = cliff_temp(t)
        if ct == ct and ct >= user_max:
            return t["tMs"], ct, top3_cpu(t), avg_cpu(t)
    return None


def window_p95(ticks, lo=30_000, hi=180_000):
    vals = [
        top3_cpu(t)
        for t in ticks
        if lo <= t["tMs"] <= hi and top3_cpu(t) == top3_cpu(t)
    ]
    if not vals:
        return float("nan")
    vals.sort()
    idx = int(0.95 * (len(vals) - 1))
    return vals[idx]


def shadow_counts(ticks):
    keys = [
        "wouldCliffCpu",
        "wouldEarlyWarnCpu",
        "wouldThrottleCpu",
        "wouldStopCpu",
    ]
    counts = {k: 0 for k in keys}
    has_keys = False
    for t in ticks:
        sh = t.get("shadow") or {}
        for k in keys:
            if k in sh:
                has_keys = True
                if sh.get(k):
                    counts[k] += 1
    if not has_keys:
        return None
    return counts


def load_summary(bundle_stem: str):
    p = PHONE_DIR / f"{bundle_stem}_summary.json"
    if not p.is_file():
        return None
    with p.open(encoding="utf-8") as f:
        return json.load(f)


def analyze_bundle(jsonl_path: Path):
    header, ticks = load_ticks(jsonl_path)
    bid = jsonl_path.stem
    summary = load_summary(bid)
    n = len(ticks)
    p95 = window_p95(ticks)
    t_cliff_slider = first_cliff_temp_ge(ticks, SLIDER_C)
    t_cliff_91 = first_cliff_temp_ge(ticks, LEGACY_SLIDER_C)
    os_max = detect_os_max_drop(ticks)
    os_cur = detect_os_cur_drop(ticks)
    shadow = shadow_counts(ticks)
    peak_zone = -1.0
    peak_t = 0
    for t in ticks:
        for z in t.get("zones", []):
            if z.get("group") in ("CPU", "CPUSS") and z["tempC"] > peak_zone:
                peak_zone = z["tempC"]
                peak_t = t["tMs"]
    return {
        "bundle": bid,
        "ticks": n,
        "top3_p95_30_180": p95,
        "first_cliff_ge_slider": t_cliff_slider,
        "first_cliff_ge_91": t_cliff_91,
        "os_max_drop": os_max,
        "os_cur_drop_p6": os_cur,
        "peak_zone_c": peak_zone,
        "peak_zone_ms": peak_t,
        "shadow": shadow,
        "duration_ms": ticks[-1]["tMs"] if ticks else 0,
        "summary": summary,
    }


def fmt_cliff(label: str, pair):
    if pair:
        ms, ct, t3, av = pair
        return f"  first cliffTemp>={label}: {ms/1000:.1f}s (cliff={ct:.1f} top3={t3:.1f} avg={av:.1f})"
    return f"  first cliffTemp>={label}: never"


def main():
    paths = sorted(PHONE_DIR.glob("thermal_calibration_*.jsonl"))
    if not paths:
        print("No jsonl in", PHONE_DIR)
        sys.exit(1)
    results = [analyze_bundle(p) for p in paths]
    for r in results:
        print("=" * 60)
        print(r["bundle"])
        s = r.get("summary") or {}
        if s:
            print(
                f"  summary rec CPU={s.get('recommendedMaxCpuTempC')} "
                f"earlyPeak={s.get('recommendedEarlyFullThrottlePeakC')} "
                f"shadowCliff={s.get('shadowCliffTicks')}"
            )
            oc = s.get("osCapCpu") or s.get("domain", {})
            if isinstance(s.get("osCapCpu"), dict):
                oc = s["osCapCpu"]
                print(
                    f"  summary osCap max: {oc.get('firstOffsetMs', 0)/1000:.1f}s "
                    f"p95@event={oc.get('cpuP95AtEvent')} peak@event={oc.get('zonePeakAtEvent')}"
                )
        print(f"  ticks={r['ticks']} duration={r['duration_ms']/1000:.1f}s")
        print(f"  top3 p95 (30-180s): {r['top3_p95_30_180']:.2f}°C")
        print(f"  peak zone: {r['peak_zone_c']:.1f}°C @ {r['peak_zone_ms']/1000:.1f}s")
        print(fmt_cliff(f"{SLIDER_C}°C (current slider)", r["first_cliff_ge_slider"]))
        print(fmt_cliff(f"{LEGACY_SLIDER_C}°C (old slider)", r["first_cliff_ge_91"]))
        if r["os_max_drop"]:
            t, b, a = r["os_max_drop"]
            print(f"  OS maxMhz -10%: {t/1000:.1f}s (baseline={b:.0f} after={a:.0f})")
        else:
            print("  OS maxMhz -10%: not detected")
        if r["os_cur_drop_p6"]:
            t, b, a, th = r["os_cur_drop_p6"]
            print(
                f"  OS pol6 cur<={POLICY_CUR_FRAC*100:.0f}% baseline: {t/1000:.1f}s "
                f"(baseline={b:.0f} thr={th:.0f} cur={a:.0f})"
            )
        else:
            print(f"  OS pol6 cur<={POLICY_CUR_FRAC*100:.0f}% baseline: not detected")
        if r["shadow"]:
            print("  shadow ticks:", r["shadow"])
        else:
            print("  shadow: (no cliff/early keys in JSONL — older build)")

    print("=" * 60)
    print(f"AGGREGATE (n={len(results)}) — slider={SLIDER_C}°C")
    def median(vals):
        vals = sorted(v for v in vals if v is not None and v == v)
        if not vals:
            return float("nan")
        return vals[len(vals) // 2]

    p95s = [r["top3_p95_30_180"] for r in results]
    os_t = []
    for r in results:
        if r["os_max_drop"]:
            os_t.append(r["os_max_drop"][0] / 1000)
        elif r.get("summary") and r["summary"].get("osCapCpu"):
            os_t.append(r["summary"]["osCapCpu"]["firstOffsetMs"] / 1000)
    cliff67 = [r["first_cliff_ge_slider"][0] / 1000 if r["first_cliff_ge_slider"] else None for r in results]
    cliff91 = [r["first_cliff_ge_91"][0] / 1000 if r["first_cliff_ge_91"] else None for r in results]
    sc = [(r.get("summary") or {}).get("shadowCliffTicks") for r in results]
    print(f"  top3 p95 median: {median(p95s):.2f}°C (min={min(p95s):.2f} max={max(p95s):.2f})")
    print(f"  OS max drop median: {median(os_t):.1f}s" if os_t else "  OS max drop: n/a")
    print(f"  first cliff>={SLIDER_C}°C median: {median(cliff67):.1f}s (never={sum(1 for x in cliff67 if x is None)})")
    print(f"  first cliff>={LEGACY_SLIDER_C}°C median: {median(cliff91):.1f}s")
    print(f"  summary shadowCliff ticks: {sc}")
    new_runs = [r for r in results if r["bundle"].endswith(("235553", "235909"))]
    if new_runs:
        print("-" * 40)
        print("NEW runs only (post–67°C config era):")
        for r in new_runs:
            sh = (r.get("summary") or {}).get("shadowCliffTicks", "?")
            print(
                f"  {r['bundle'][-6:]}: p95={r['top3_p95_30_180']:.1f} "
                f"shadowCliff={sh}/{r['ticks']} "
                f"cliff@{SLIDER_C}="
                f"{(r['first_cliff_ge_slider'][0]/1000 if r['first_cliff_ge_slider'] else None)}s"
            )


if __name__ == "__main__":
    main()