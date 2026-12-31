import sys
import unittest
from decimal import Decimal as D
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from cash_entries import AAPL, book, table
from close import run

CASES = Path(__file__).resolve().parents[2] / "backend/src/test/resources/cash-entries.csv"


class CashEntries(unittest.TestCase):
    def test_worked_by_hand(self):
        """USD 5.00 x 0.82993 / 1.0299 = GBP 4.03. As a withdrawal it leaves the P&L alone, as a fee it does not."""
        self.assertEqual(round(D(5) * D("0.82993") / D("1.0299"), 2), D("4.03"))
        withdrawal, fee = run(book("e:FLOW::-5.00"), 2), run(book("e:FEE::-5.00"), 2)
        self.assertEqual((withdrawal["pnl_gbp"], fee["pnl_gbp"]), ("-11.91", "-15.94"))
        self.assertEqual(withdrawal["closing_gbp"], fee["closing_gbp"])
        self.assertEqual((withdrawal["drivers_gbp"]["fees"], fee["drivers_gbp"]["fees"]), ("-0.81", "-4.84"))  # USD 6.00 is GBP 4.835013.

    def test_each_has_its_own_line(self):
        r = run(book(f"a:TAX:{AAPL}:-2.00 b:INTEREST::3.00"), 2)
        self.assertEqual((r["drivers_gbp"]["taxes"], r["drivers_gbp"]["interest"]), ("-1.61", "2.42"))

    def test_large_means_above_a_tenth_of_the_opening_value(self):
        """The opening value is USD 34,385, so the limit is USD 3,438.50."""
        self.assertEqual(run(book("e:FLOW::3438.50"), 2)["large_flows"], [])
        self.assertEqual([f["event_id"] for f in run(book("e:FLOW::-3438.51"), 2)["large_flows"]], ["e"])

    def test_method_one_knows_none_of_this(self):
        for kind in ("FEE", "TAX", "INTEREST"):
            with self.assertRaises(ValueError):
                run(book(f"e:{kind}::-5.00"))
        self.assertNotIn("large_flows", run(book("")))
        self.assertNotIn("taxes", run(book(""))["drivers_gbp"])

    def test_the_java_tests_read_these_cases(self):
        self.assertEqual(CASES.read_text(encoding="utf-8"), table())


if __name__ == "__main__":
    unittest.main()
