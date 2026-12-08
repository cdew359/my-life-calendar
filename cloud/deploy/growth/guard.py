#!/usr/bin/env python3
"""Withdraw the optional growth service before the original whole-stack guard."""

import json
from pathlib import Path
import subprocess

CONTAINER = "calendar-cloud-trial-growth-service-1"
STATE = Path("/var/lib/miji-growth-guard/state.json")
PARENT = Path("/opt/my-life/calendar-cloud-trial/deploy/state/nginx-cutover-20261124.json")


def decide(previous, available_kb, swap_free_kb, pressure, oom, restarts, parent_active):
    """Keep original resource thresholds; check sooner and withdraw only the new JVM."""
    low = available_kb < 100 * 1024 or swap_free_kb < 384 * 1024 or pressure > 20
    count = int(previous.get("pressure_count", 0)) + 1 if low else 0
    return count, count >= 2 or oom or restarts >= 3 or not parent_active


def main():
    """Read host/container state and stop growth without deleting any business data."""
    STATE.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    previous = json.loads(STATE.read_text()) if STATE.exists() else {}
    if previous.get("phase") == "stopped":
        return
    result = subprocess.run(
        ["docker", "inspect", CONTAINER], capture_output=True, text=True, timeout=10
    )
    if result.returncode:
        return
    item = json.loads(result.stdout)[0]
    if item["State"]["Status"] != "running" and not item["State"].get("OOMKilled"):
        return
    memory = {
        k: int(v.split()[0])
        for k, v in (line.split(":", 1) for line in Path("/proc/meminfo").read_text().splitlines())
    }
    pressure = float(
        next(
            part.split("=")[1]
            for part in Path("/proc/pressure/memory").read_text().splitlines()[0].split()
            if part.startswith("avg10=")
        )
    )
    active = not PARENT.exists() or json.loads(PARENT.read_text()).get("phase") == "active"
    count, stop = decide(
        previous,
        memory["MemAvailable"],
        memory["SwapFree"],
        pressure,
        item["State"].get("OOMKilled", False),
        item["RestartCount"],
        active,
    )
    state = {
        "phase": "active",
        "pressure_count": count,
        "available_mb": memory["MemAvailable"] // 1024,
        "swap_free_mb": memory["SwapFree"] // 1024,
        "memory_pressure": pressure,
    }
    if stop:
        subprocess.run(
            ["docker", "update", "--restart=no", CONTAINER],
            check=True,
            stdout=subprocess.DEVNULL,
            timeout=15,
        )
        subprocess.run(
            ["docker", "stop", "-t", "20", CONTAINER],
            check=True,
            stdout=subprocess.DEVNULL,
            timeout=30,
        )
        state["phase"] = "stopped"
        print("Growth withdrawn; existing services, balances, orders and ownership retained")
    temporary = STATE.with_suffix(".tmp")
    temporary.write_text(json.dumps(state))
    temporary.chmod(0o600)
    temporary.replace(STATE)


if __name__ == "__main__":
    main()
