"""Best-effort device stats. Every field may be None when Android/Termux does not allow it."""

import glob
import json
import os
import shutil
import subprocess
import threading
import time

_battery_cache = {"t": 0.0, "data": None}
_battery_lock = threading.Lock()
BATTERY_CACHE_SECONDS = 30


def battery():
    """termux-battery-status (needs `pkg install termux-api` + Termux:API app from F-Droid)."""
    with _battery_lock:
        now = time.monotonic()
        if _battery_cache["t"] and now - _battery_cache["t"] < BATTERY_CACHE_SECONDS:
            return _battery_cache["data"]
        data = None
        exe = shutil.which("termux-battery-status")
        if exe:
            try:
                out = subprocess.run([exe], capture_output=True, text=True, timeout=8)
                raw = json.loads(out.stdout)
                data = {
                    "percent": raw.get("percentage"),
                    "status": raw.get("status"),
                    "plugged": raw.get("plugged"),
                    "temperature_c": raw.get("temperature"),
                    "health": raw.get("health"),
                }
            except (subprocess.SubprocessError, ValueError, OSError):
                data = None
        _battery_cache.update(t=now, data=data)
        return data


def memory():
    try:
        info = {}
        with open("/proc/meminfo") as f:
            for line in f:
                key, _, rest = line.partition(":")
                info[key] = int(rest.split()[0])  # kB
        total = info.get("MemTotal")
        avail = info.get("MemAvailable")
        return {
            "total_mb": round(total / 1024) if total else None,
            "available_mb": round(avail / 1024) if avail else None,
        }
    except (OSError, ValueError, IndexError):
        return None


def process_rss_mb():
    try:
        with open("/proc/self/status") as f:
            for line in f:
                if line.startswith("VmRSS:"):
                    return round(int(line.split()[1]) / 1024, 1)
    except (OSError, ValueError):
        pass
    return None


def loadavg():
    try:
        with open("/proc/loadavg") as f:
            return float(f.read().split()[0])
    except (OSError, ValueError, IndexError):
        return None


def max_thermal_c():
    """Highest readable thermal zone in deg C (often blocked on newer Android)."""
    best = None
    for path in glob.glob("/sys/class/thermal/thermal_zone*/temp"):
        try:
            with open(path) as f:
                v = int(f.read().strip())
        except (OSError, ValueError):
            continue
        c = v / 1000 if v > 1000 else float(v)
        if 0 < c < 150 and (best is None or c > best):
            best = c
    return round(best, 1) if best is not None else None


class CpuMeter:
    """CPU% used by this server process since the previous call."""

    def __init__(self):
        self._lock = threading.Lock()
        self._last = (time.monotonic(), self._cpu())

    @staticmethod
    def _cpu():
        t = os.times()
        return t.user + t.system

    def percent(self):
        with self._lock:
            now, cpu = time.monotonic(), self._cpu()
            then, cpu_then = self._last
            self._last = (now, cpu)
        dt = now - then
        if dt <= 0.2:
            return None
        return round(100.0 * (cpu - cpu_then) / dt, 1)


def snapshot(cpu_meter=None):
    return {
        "battery": battery(),
        "memory": memory(),
        "server_rss_mb": process_rss_mb(),
        "server_cpu_percent": cpu_meter.percent() if cpu_meter else None,
        "loadavg_1m": loadavg(),
        "thermal_max_c": max_thermal_c(),
        "cpu_count": os.cpu_count(),
    }
