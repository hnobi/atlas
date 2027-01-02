import sys
import unittest
from datetime import date
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fx_policy import fixing_day, problems, rate, table

CASES = Path(__file__).resolve().parents[2] / "backend/src/test/resources/fx-policy.csv"
THURSDAY, EASTER_MONDAY, TUESDAY = date(2025, 4, 17), date(2025, 4, 21), date(2025, 4, 22)


class FxPolicy(unittest.TestCase):
    def test_easter_monday_uses_thursday(self):
        self.assertEqual(fixing_day(EASTER_MONDAY, 4), THURSDAY)
        self.assertIsNone(fixing_day(EASTER_MONDAY, 3))
        self.assertIsNone(fixing_day(EASTER_MONDAY, None))
        self.assertEqual(fixing_day(TUESDAY, None), TUESDAY)

    def test_a_missing_rate_is_never_carried(self):
        """Tuesday has a fixing. A file with the rates of Thursday instead is refused, although they are young enough."""
        old = rate(THURSDAY), rate(THURSDAY)
        self.assertEqual(problems(EASTER_MONDAY, old, 7), [])
        self.assertEqual([p[2] for p in problems(TUESDAY, old, 7)], ["STALE_OBSERVATION"] * 2)

    def test_nobody_can_hide_that_a_rate_is_old(self):
        new = rate(EASTER_MONDAY), rate(EASTER_MONDAY)
        self.assertEqual([p[2] for p in problems(EASTER_MONDAY, new, 4)], ["FUTURE_OBSERVATION"] * 2)

    def test_two_wrong_rates_that_agree_are_still_wrong(self):
        early = rate(TUESDAY, "08:00")
        self.assertEqual(problems(TUESDAY, (early, early), 4), [(1, "observed_at", "FX_FIXING_MISMATCH")])

    def test_the_java_tests_read_these_cases(self):
        self.assertEqual(CASES.read_text(encoding="utf-8"), table())


if __name__ == "__main__":
    unittest.main()
