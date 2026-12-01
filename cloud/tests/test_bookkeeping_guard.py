"""Exercise only pure bookkeeping guard decisions; never call Docker or alter the host."""

import importlib.util
from pathlib import Path
import unittest

path = Path(__file__).resolve().parents[1] / "deploy/bookkeeping/guard.py"
spec = importlib.util.spec_from_file_location("bookkeeping_guard", path)
guard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(guard)


class BookkeepingGuardTest(unittest.TestCase):
    """Keep transient pressure distinct from a sustained failure and a restart loop."""

    def test_available_and_swap_thresholds(self):
        """Low available memory, low swap or sustained PSI use the existing thresholds."""
        self.assertFalse(guard.pressured({"MemAvailable": 200 * 1024, "SwapFree": 500 * 1024}, 1))
        self.assertTrue(guard.pressured({"MemAvailable": 90 * 1024, "SwapFree": 500 * 1024}, 0))
        self.assertTrue(guard.pressured({"MemAvailable": 200 * 1024, "SwapFree": 300 * 1024}, 0))
        self.assertTrue(guard.pressured({"MemAvailable": 200 * 1024, "SwapFree": 500 * 1024}, 21))

    def test_consecutive_pressure_and_recovery(self):
        """One pressure sample is tolerated; recovery clears the counter."""
        self.assertEqual(guard.decide({}, True, False, 0), (1, False))
        self.assertEqual(guard.decide({"pressure_count": 1}, True, False, 0), (2, True))
        self.assertEqual(guard.decide({"pressure_count": 1}, False, False, 0), (0, False))

    def test_oom_and_restart_loop_stop_only_optional_service(self):
        """Hard failures withdraw the new service without stopping other containers."""
        self.assertTrue(guard.decide({}, False, True, 0)[1])
        self.assertTrue(guard.decide({}, False, False, 3)[1])
        self.assertEqual(guard.CONTAINER, "calendar-cloud-trial-bookkeeping-service-1")

    def test_parent_fallback_withdraws_the_optional_jvm(self):
        """Do not leave the fourth JVM running after the existing guard restores Node."""
        self.assertEqual(guard.decide({}, False, False, 0, parent_active=False), (0, True))
        self.assertEqual(guard.decide({}, False, False, 0, parent_active=True), (0, False))


if __name__ == "__main__":
    unittest.main()
