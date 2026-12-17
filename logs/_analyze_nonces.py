import re
from datetime import datetime
from pathlib import Path


def parse_stats_line(line: str):
    m_time = re.match(r"(\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})", line)
    if not m_time:
        return None
    t = datetime.strptime("2026-" + m_time.group(1), "%Y-%m-%d %H:%M:%S.%f")
    batt_m = re.search(r"battery=([\d.]+)", line)
    batt = float(batt_m.group(1)) if batt_m else None

    def toi(pat: str) -> int | None:
        m = re.search(pat, line)
        return int(m.group(1).replace("\u2009", "")) if m else None

    nc = toi(r"noncesCpu=([\d\u2009]+)")
    ng = toi(r"noncesGpu=([\d\u2009]+)")
    nt = toi(r"noncesTotal=([\d\u2009]+)")
    if nc is None or ng is None or nt is None:
        return None
    return {"t": t, "batt": batt, "nc": nc, "ng": ng, "nt": nt}


def analyze(path: str) -> dict:
    rows = []
    for line in Path(path).read_text(encoding="utf-8", errors="replace").splitlines():
        if "Mining  : Stats:" not in line or "noncesTotal=" not in line:
            continue
        r = parse_stats_line(line)
        if r:
            rows.append(r)
    if not rows:
        return {"file": Path(path).name, "error": "no stats"}

    a, b = rows[0], rows[-1]
    dt = (b["t"] - a["t"]).total_seconds()
    dnc, dng, dnt = b["nc"] - a["nc"], b["ng"] - a["ng"], b["nt"] - a["nt"]

    flat_tail = 0
    for i in range(len(rows) - 1, 0, -1):
        if rows[i]["nt"] != rows[i - 1]["nt"]:
            break
        flat_tail += 1

    # longest zero-delta streak
    max_stall_s = 0.0
    stall_start = rows[0]["t"]
    prev = rows[0]
    for r in rows[1:]:
        if r["nt"] == prev["nt"]:
            max_stall_s = max(max_stall_s, (r["t"] - stall_start).total_seconds())
        else:
            stall_start = r["t"]
        prev = r

    return {
        "file": Path(path).name,
        "n_samples": len(rows),
        "t0": a["t"].strftime("%H:%M:%S"),
        "t1": b["t"].strftime("%H:%M:%S"),
        "dur_min": dt / 60.0,
        "batt0": a["batt"],
        "batt1": b["batt"],
        "dnc": dnc,
        "dng": dng,
        "dnt": dnt,
        "gpu_share_pct": 100.0 * dng / dnt if dnt else 0,
        "rate_total_per_s": dnt / dt if dt > 0 else 0,
        "rate_cpu_per_s": dnc / dt if dt > 0 else 0,
        "rate_gpu_per_s": dng / dt if dt > 0 else 0,
        "flat_tail_samples": flat_tail,
        "max_stall_sec": max_stall_s,
    }


def main():
    files = [
        r"D:\BTC Android Miner\logs\thermal_phase2_1core_20261216_pull.log",
        r"D:\BTC Android Miner\logs\thermal_phase2_20261216_pull.log",
        r"D:\BTC Android Miner\logs\thermal_phase1_v2_capture_run2_20261216_213037.log",
        r"D:\BTC Android Miner\logs\thermal_phase1_v2_capture_run1_20261216_211014.log",
    ]
    print(f"{'file':<48} {'min':>6} {'Δtotal':>14} {'Δgpu':>14} {'Δcpu':>12} {'gpu%':>5} {'nonces/s':>12}")
    print("-" * 120)
    for f in files:
        if not Path(f).is_file():
            continue
        r = analyze(f)
        if "error" in r:
            print(r["file"], r["error"])
            continue
        print(
            f"{r['file']:<48} {r['dur_min']:6.1f} {r['dnt']:14,} {r['dng']:14,} {r['dnc']:12,} "
            f"{r['gpu_share_pct']:5.1f} {r['rate_total_per_s']:12,.0f}"
        )
    print()
    for f in files:
        if not Path(f).is_file():
            continue
        r = analyze(f)
        if "error" in r:
            continue
        print(f"=== {r['file']} ===")
        print(f"  window {r['t0']} → {r['t1']} ({r['dur_min']:.1f} min), battery {r['batt0']}°C → {r['batt1']}°C")
        print(f"  max nonce stall streak: {r['max_stall_sec']:.0f}s, flat tail: {r['flat_tail_samples']} samples")
        print()


if __name__ == "__main__":
    main()