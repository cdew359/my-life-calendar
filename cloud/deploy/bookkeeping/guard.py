#!/usr/bin/env python3
"""Withdraw only the optional bookkeeping container on sustained host pressure."""

import json
from pathlib import Path
import subprocess

CONTAINER = "calendar-cloud-trial-bookkeeping-service-1"
STATE = Path("/var/lib/miji-bookkeeping-guard/state.json")
PARENT_STATE = Path(
    "/opt/my-life/calendar-cloud-trial/deploy/state/nginx-cutover-20261124.json"
)


def pressured(memory, average):
    """Use the existing host thresholds, counting available memory rather than free pages."""
    return memory["MemAvailable"] < 100 * 1024 or memory["SwapFree"] < 384 * 1024 or average > 20


def decide(previous, pressure, oom, restarts, parent_active=True):
    """Withdraw only this module for sustained pressure, hard failure or whole-stack fallback."""
    count = int(previous.get("pressure_count", 0)) + 1 if pressure else 0
    return count, count >= 2 or oom or restarts >= 3 or not parent_active


def main():
    """Observe the optional service and leave the existing Cloud guard and data untouched."""
    STATE.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    previous = json.loads(STATE.read_text()) if STATE.exists() else {}
    if previous.get("phase") == "stopped":
        return
    inspect = subprocess.run(
        ["docker", "inspect", CONTAINER], capture_output=True, text=True, timeout=10
    )
    if inspect.returncode:
        return
    item = json.loads(inspect.stdout)[0]
    if item["State"]["Status"] != "running" and not item["State"].get("OOMKilled"):
        return
    memory = {
        key: int(value.split()[0])
        for key, value in (
            line.split(":", 1) for line in Path("/proc/meminfo").read_text().splitlines()
        )
    }
    average = 0.0
    psi = Path("/proc/pressure/memory")
    if psi.exists():
        average = float(
            next(
                part.split("=")[1]
                for part in psi.read_text().splitlines()[0].split()
                if part.startswith("avg10=")
            )
        )
    count, stop = decide(
        previous,
        pressured(memory, average),
        item["State"].get("OOMKilled", False),
        item["RestartCount"],
        not PARENT_STATE.exists() or json.loads(PARENT_STATE.read_text()).get("phase") == "active",
    )
    state = {
        "phase": "active",
        "pressure_count": count,
        "available_mb": memory["MemAvailable"] // 1024,
        "swap_free_mb": memory["SwapFree"] // 1024,
        "memory_pressure": average,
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
        print(
            "Bookkeeping withdrawn after resource pressure/OOM/restarts or Cloud fallback; "
            "database and other services retained"
        )
    temporary = STATE.with_suffix(".tmp")
    temporary.write_text(json.dumps(state))
    temporary.chmod(0o600)
    temporary.replace(STATE)


if __name__ == "__main__":
    main()
