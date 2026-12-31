import sys
import unittest
from decimal import Decimal as D
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fx_fixing import problems, rate, table

CASES = Path(__file__).resolve().parents[2] / "backend/src/test/resources/fx-fixing.csv"


class FxFixing(unittest.TestCase):
    def test_worked_by_hand(self):
        friday, monday = "2025-03-28", "2025-03-31"
        good = rate(friday), rate(friday)
        self.assertEqual(problems(good, (rate(monday), rate(monday))), [])
        # The clocks went forward on Sunday, so the same fixing is an hour earlier in UTC.
        self.assertEqual([r[1].utcoffset().seconds // 3600 for r in (rate(friday), rate(monday))], [1, 2])
        self.assertEqual(problems(good, (rate(monday), rate(monday, at="14:16"))), ["fx-closing.csv:2:observed_at"])
        self.assertEqual(problems(good, (rate(monday, at="15:15"),) * 2), ["fx-closing.csv:1:observed_at"])

    def test_why_it_matters(self):
        """USD 35,348.60 at two mixed fixings. Only the dollar rate moves, and sterling value moves with it."""
        value = D("35348.60")
        one_fixing, mixed = value * D("0.82993") / D("1.0299"), value * D("0.82993") / D("1.0270")
        self.assertEqual(round(one_fixing, 2), D("28485.16"))
        self.assertEqual(round(mixed - one_fixing, 2), D("80.44"))

    def test_the_java_tests_read_these_cases(self):
        self.assertEqual(CASES.read_text(encoding="utf-8"), table())


if __name__ == "__main__":
    unittest.main()
