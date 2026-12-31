import unittest
from datetime import datetime
from pathlib import Path

import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from export_times import errors, table

CASES = Path(__file__).resolve().parents[2] / "backend/src/test/resources/export-times.csv"


class ExportTimes(unittest.TestCase):
    def at(self, name, exported, hour="16:00"):
        return errors(name, datetime.fromisoformat(exported), hour)

    def test_worked_by_hand(self):
        # New York closes at 16:00, which is 21:00 UTC in January.
        self.assertEqual(self.at("control-cash.csv", "2025-01-03T20:59:59+00:00"), 1)
        self.assertEqual(self.at("control-cash.csv", "2025-01-03T21:00:00+00:00"), 0)
        self.assertEqual(self.at("control-cash.csv", "2025-01-03T18:00:00+00:00", "13:00"), 0)
        self.assertEqual(self.at("opening-cash.csv", "2025-01-02T21:00:00+00:00"), 0)
        # Prices were available at 18:00 in New York and both rates at 16:00 in Berlin.
        self.assertEqual(self.at("prices-closing.csv", "2025-01-03T19:00:00+00:00"), 1)
        self.assertEqual(self.at("fx-closing.csv", "2025-01-03T14:59:59+00:00"), 2)
        self.assertEqual(self.at("instruments.csv", "2024-06-01T00:00:00+00:00"), 0)

    def test_the_java_tests_read_these_cases(self):
        self.assertEqual(CASES.read_text(encoding="utf-8"), table())


if __name__ == "__main__":
    unittest.main()
