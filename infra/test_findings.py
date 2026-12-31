import datetime
import unittest

from findings import problems

TODAY = datetime.date(2027, 1, 10)


def match(severity="High", fixes=(), finding="CVE-1", package="busybox"):
    return {"vulnerability": {"id": finding, "severity": severity, "fix": {"versions": list(fixes)}},
            "artifact": {"name": package, "version": "1.0"}}


def exception(expires="2027-01-10", **changes):
    return {"id": "CVE-1", "package": "busybox", "reason": "Not reachable", "expires": expires, **changes}


class FindingsTest(unittest.TestCase):
    def check(self, expected, matches, accepted=()):
        self.assertEqual(expected, problems(matches, accepted, TODAY))

    def test_a_serious_finding_with_a_fix_stops_the_build(self):
        self.check(["Critical CVE-1 in busybox 1.0: fixed in 1.1"], [match("Critical", ["1.1"])])

    def test_lesser_findings_do_not(self):
        self.check([], [match("Medium", ["1.1"]), match("Low"), match("Unknown")])

    def test_without_a_fix_it_needs_an_exception(self):
        self.assertIn("no fix yet", problems([match()], [], TODAY)[0])
        self.check([], [match()], [exception()])  # Valid on its last day.

    def test_an_exception_ends(self):
        self.check(["High CVE-1 in busybox 1.0: its exception ended on 2027-01-09"], [match()], [exception("2027-01-09")])

    def test_an_exception_does_not_cover_a_fix_or_something_else(self):
        self.check(["High CVE-1 in busybox 1.0: fixed in 1.1"], [match(fixes=["1.1"])], [exception()])
        self.assertEqual(1, len(problems([match(package="openssl")], [exception()], TODAY)))
        self.assertEqual(1, len(problems([match(finding="CVE-2")], [exception()], TODAY)))

    def test_an_exception_has_a_reason_and_a_near_end(self):
        self.check(["The exception for CVE-1 in busybox is longer than 90 days"], [match()], [exception("2027-04-11")])
        self.check([], [match()], [exception("2027-04-10")])
        for wrong in (exception(reason=" "), exception(note="x"), {"id": "CVE-1", "package": "busybox"}):
            self.assertIn("needs exactly", " ".join(problems([], [wrong], TODAY)))


if __name__ == "__main__":
    unittest.main()
