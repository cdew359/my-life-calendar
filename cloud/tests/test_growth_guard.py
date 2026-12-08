"""Verify optional growth withdrawal without changing existing guard thresholds."""

import importlib.util
from pathlib import Path
import unittest

SPEC = importlib.util.spec_from_file_location(
    "growth_guard", Path(__file__).parents[1] / "deploy/growth/guard.py"
)
GUARD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(GUARD)


class GrowthGuardTest(unittest.TestCase):
    """Resource failures must withdraw growth before touching original services."""

    def test_healthy_resets_pressure_counter(self):
        """Normal headroom clears a prior transient pressure event."""
        self.assertEqual(
            (0, False),
            GUARD.decide({"pressure_count": 1}, 200 * 1024, 600 * 1024, 0, False, 0, True),
        )

    def test_two_low_samples_stop_growth(self):
        """Each original threshold independently triggers withdrawal after two samples."""
        for available, swap, pressure in [
            (99 * 1024, 600 * 1024, 0),
            (200 * 1024, 383 * 1024, 0),
            (200 * 1024, 600 * 1024, 21),
        ]:
            self.assertEqual(
                (1, False), GUARD.decide({}, available, swap, pressure, False, 0, True)
            )
            self.assertEqual(
                (2, True),
                GUARD.decide({"pressure_count": 1}, available, swap, pressure, False, 0, True),
            )

    def test_hard_failure_or_parent_fallback_stops_immediately(self):
        """OOM, repeated restarts and parent rollback do not wait for pressure counters."""
        for oom, restarts, parent in [(True, 0, True), (False, 3, True), (False, 0, False)]:
            self.assertTrue(GUARD.decide({}, 200 * 1024, 600 * 1024, 0, oom, restarts, parent)[1])


if __name__ == "__main__":
    unittest.main()
