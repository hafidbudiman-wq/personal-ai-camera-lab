"""Summarise logs/metrics.csv + logs/events.jsonl for one test window.

Examples:
  python -m camlab.report --last 10m
  python -m camlab.report --from "2026-12-21 19:00" --to "2026-12-21 19:10"
"""

import argparse
import csv
import json
import re
import sys
import time
from datetime import datetime

from .config import ROOT


def parse_when(text):
    dt = datetime.strptime(text, "%Y-%m-%d %H:%M")
    return int(dt.timestamp() * 1000)


def parse_last(text):
    m = re.fullmatch(r"(\d+)([smh])", text)
    if not m:
        raise argparse.ArgumentTypeError("format: 30s / 10m / 2h")
    return int(m.group(1)) * {"s": 1, "m": 60, "h": 3600}[m.group(2)]


def fnum(v):
    try:
        return float(v)
    except (TypeError, ValueError):
        return None


def main(argv=None):
    p = argparse.ArgumentParser(prog="camlab.report")
    p.add_argument("--last", type=parse_last, help="jendela terakhir, mis. 10m")
    p.add_argument("--from", dest="start", help="YYYY-MM-DD HH:MM (waktu HP)")
    p.add_argument("--to", dest="end", help="YYYY-MM-DD HH:MM (waktu HP)")
    p.add_argument("--logs", default=str(ROOT / "logs"))
    a = p.parse_args(argv)

    now_ms = int(time.time() * 1000)
    if a.last:
        start, end = now_ms - a.last * 1000, now_ms
    else:
        start = parse_when(a.start) if a.start else 0
        end = parse_when(a.end) if a.end else now_ms

    rows = []
    try:
        with open(f"{a.logs}/metrics.csv", encoding="utf-8") as f:
            rows = [r for r in csv.DictReader(f) if start <= int(r["ts_ms"]) <= end]
    except FileNotFoundError:
        pass
    events = []
    try:
        with open(f"{a.logs}/events.jsonl", encoding="utf-8") as f:
            for line in f:
                try:
                    e = json.loads(line)
                except ValueError:
                    continue
                if start <= e.get("ts_ms", 0) <= end:
                    events.append(e)
    except FileNotFoundError:
        pass

    print(f"Jendela : {datetime.fromtimestamp(start / 1000):%Y-%m-%d %H:%M:%S} s/d "
          f"{datetime.fromtimestamp(end / 1000):%Y-%m-%d %H:%M:%S}")
    print(f"Sampel metrics: {len(rows)}   Event: {len(events)}")
    if rows:
        # frames_total restarts at 0 when the server restarts: sum the increments instead
        totals = [int(r["frames_total"]) for r in rows]
        frames = sum((b - a) if b >= a else b for a, b in zip(totals, totals[1:]))
        dur = (int(rows[-1]["ts_ms"]) - int(rows[0]["ts_ms"])) / 1000 or 1
        fps = [x for x in (fnum(r["fps_in_5s"]) for r in rows) if x is not None]
        age = [x for x in (fnum(r["last_frame_age_s"]) for r in rows) if x is not None]
        bat = [x for x in (fnum(r["battery_percent"]) for r in rows) if x is not None]
        btemp = [x for x in (fnum(r["battery_temp_c"]) for r in rows) if x is not None]
        therm = [x for x in (fnum(r["thermal_max_c"]) for r in rows) if x is not None]
        mem = [x for x in (fnum(r["mem_available_mb"]) for r in rows) if x is not None]
        cpu = [x for x in (fnum(r["server_cpu_percent"]) for r in rows) if x is not None]
        print(f"Frame masuk     : {frames} dalam {dur:.0f} dtk  (rata2 {frames / dur:.2f} FPS)")
        if fps:
            print(f"FPS 5 dtk       : min {min(fps):.1f} / maks {max(fps):.1f}")
        if age:
            print(f"Umur frame maks : {max(age):.1f} dtk")
        print(f"Sampel 'gap'    : {sum(r['in_gap'] == '1' for r in rows)}   "
              f"'stalled': {sum(r['stalled'] == '1' for r in rows)}")
        if bat:
            print(f"Baterai         : {bat[0]:.0f}% -> {bat[-1]:.0f}% (selisih {bat[-1] - bat[0]:+.0f})")
        if btemp:
            print(f"Suhu baterai    : awal {btemp[0]:.1f} / maks {max(btemp):.1f} C")
        if therm:
            print(f"Thermal maks    : {max(therm):.1f} C")
        if mem:
            print(f"RAM tersedia    : min {min(mem):.0f} MB")
        if cpu:
            print(f"CPU server      : rata2 {sum(cpu) / len(cpu):.1f}% / maks {max(cpu):.1f}%")
    starts = [e for e in events if e["kind"] == "gap_start"]
    ends = [e for e in events if e["kind"] == "gap_end"]
    if starts or ends:
        longest = max([e.get("gap_seconds", 0) for e in ends] or [0])
        still = " (masih putus di akhir jendela)" if len(starts) > len(ends) else ""
        print(f"Putus (gap)     : {max(len(starts), len(ends))} kali, terlama yang pulih {longest:.1f} dtk{still}")
    restarts = sum(1 for e in events if e["kind"] == "start")
    if restarts:
        print(f"Server start    : {restarts} kali di jendela ini")
    rejected = [e for e in events if e["kind"] == "auth_rejected"]
    print(f"Akses ditolak   : {len(rejected)}")
    sets = [e for e in events if e["kind"] == "client_train_set"]
    if sets:
        print("\nLatihan (set tersimpan dari halaman Analisa):")
        for e in sets:
            print(f"  {e['time'][11:19]}  {e['message']}")
    if events:
        print("\nEvent:")
        for e in events[-40:]:
            extra = f" ({e.get('path')}, {e.get('reason')})" if e["kind"] == "auth_rejected" else ""
            print(f"  {e['time'][11:19]}  {e['kind']:<18} {e['message']}{extra}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
