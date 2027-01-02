import sys
import unittest
from decimal import Decimal as D
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from currencies import Refused, calculate, cases

CASES = Path(__file__).resolve().parents[2] / "backend/src/test/resources/several-currencies.json"
OPENING, CLOSING = {"USD": D("1.0321"), "GBP": D("0.83118")}, {"USD": D("1.0299"), "GBP": D("0.82993")}


def cash(**amounts):
    return {c: dict(cash=a, holdings=[], events=[]) for c, a in amounts.items()}


def rounded(amount):
    return format(round(amount, 4), "f")


class Currencies(unittest.TestCase):
    def test_the_worked_close_of_methods_one_and_two(self):
        """docs/01-product.md section 4: dollars only."""
        book = {"USD": dict(cash="10000", holdings=[["AAPL", "100", "243.85", "243.36"]],
                            events=[["FLOW", "1000"], ["TRADE", "AAPL", "10", "242", "1"]])}
        result, effects, _ = calculate(book, "GBP", "EUR", OPENING, CLOSING)
        self.assertEqual({k: rounded(v) for k, v in result.items() if v}, dict(
            opening="27691.2356", closing="28485.1574", flow="805.8355", market="-39.4859", execution="10.9594",
            fees="-0.8058", currency="17.4187", pnl="-11.9138"))
        self.assertEqual(effects["USD"], result["currency"])

    def test_a_london_share_has_no_currency_effect_in_pounds(self):
        """200 shares from 2.50 to 2.60 pounds add 500 at the opening, 520 at the close and 20 of market."""
        dollars = dict(cash="10000", holdings=[["AAPL", "100", "243.85", "243.36"]],
                       events=[["FLOW", "1000"], ["TRADE", "AAPL", "10", "242", "1"]])
        pounds = dict(cash="0", holdings=[["UKS", "200", "2.50", "2.60"]], events=[])
        result, effects, holdings = calculate({"USD": dollars, "GBP": pounds}, "GBP", "EUR", OPENING, CLOSING)
        self.assertEqual([rounded(result[k]) for k in ("opening", "closing", "market", "currency")],
                         ["28191.2356", "29005.1574", "-19.4859", "17.4187"])
        self.assertEqual(holdings["UKS"], (520, 20, 200))
        self.assertEqual(rounded(100 * holdings["AAPL"][0] / result["closing"]), "74.3726")
        self.assertEqual(list(effects), ["USD"])

    def test_the_worked_example_of_the_methodology(self):
        """Line by line as in docs/spec/03-methodology.md. The base is the quote base, so the rates are exact."""
        book = {"GBP": dict(cash="5000", holdings=[["UK", "1000", "2.50", "2.55"]],
                            events=[["FLOW", "500"], ["EXCHANGE", "-1610", "2"]]),
                "USD": dict(cash="2000", holdings=[["US", "10", "200", "198"]],
                            events=[["EXCHANGE", "2000", "0"], ["TRADE", "US", "5", "197", "1"]])}
        result, _, _ = calculate(book, "GBP", "USD", {"GBP": D("0.80")}, {"GBP": D("0.81")})
        self.assertEqual({k: format(v, ".2f") for k, v in result.items()},
                         dict(opening="10700.00", closing="11285.04", flow="500.00", pnl="85.04", market="33.80",
                              execution="4.05", fees="-2.81", currency="40.00", conversion="10.00", income="0.00",
                              interest="0.00", taxes="0.00"))

    def test_one_line_would_hide_that_one_rises_and_the_other_falls(self):
        """USD 10,000 x (0.82993 / 1.0299 - 0.83118 / 1.0321) = 5.07. EUR 1,000 x (0.82993 - 0.83118) = -1.25."""
        result, effects, _ = calculate(cash(GBP="5000", USD="10000", EUR="1000"), "GBP", "EUR", OPENING, CLOSING)
        self.assertEqual(rounded(result["currency"]), "3.8158")
        self.assertEqual({c: rounded(e) for c, e in effects.items()}, {"USD": "5.0658", "EUR": "-1.2500"})

    def test_a_rate_is_needed_only_for_an_amount(self):
        book = cash(GBP="1000", EUR="0")
        self.assertEqual(calculate(book, "GBP", "USD", {}, {})[0]["pnl"], 0)
        book["EUR"]["events"] = [["FLOW", "100"]]
        with self.assertRaisesRegex(Refused, "GBP closing"):
            calculate(book, "GBP", "USD", {}, {})
        self.assertEqual(calculate(book, "GBP", "EUR", {}, CLOSING)[0]["flow"], D("82.993"))

    def test_the_java_tests_read_these_cases(self):
        import json
        self.assertEqual(json.loads(CASES.read_text(encoding="utf-8")), cases())


if __name__ == "__main__":
    unittest.main()
