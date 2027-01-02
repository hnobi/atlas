"""Second implementation of the rules of an FX policy: which day's rates a session uses, and which times are accepted
(X1 to X3 and X7 in docs/spec/18-fx-policy.md). It shares no code with Atlas.

Run it to print the cases that the Java tests read from backend/src/test/resources/fx-policy.csv.
"""
import sys
from datetime import date, datetime, time, timedelta, timezone
from zoneinfo import ZoneInfo

ZONE = ZoneInfo("Europe/Berlin")
FIXED_AT = time(14, 15)
CALENDAR = date(2024, 12, 31), date(2025, 12, 31)
# 1 January, Good Friday, Easter Monday, Labour Day, and both days of Christmas.
CLOSURES = {date.fromisoformat(f"2025-{d}") for d in ("01-01", "04-18", "04-21", "05-01", "12-25", "12-26")}
# An ordinary pair, both sides of a weekend, and every way in which a session can meet a day without a fixing.
SESSIONS = [("2025-01-02", "2025-01-03"), ("2025-03-28", "2025-03-31"), ("2025-10-24", "2025-10-27"),
            ("2025-04-17", "2025-04-21"), ("2025-04-21", "2025-04-22"), ("2025-04-30", "2025-05-01"),
            ("2025-05-01", "2025-05-02"), ("2025-12-24", "2025-12-26"), ("2025-12-26", "2025-12-29"),
            ("2025-12-31", "2026-01-02")]
POLICIES = [("REFUSE", None), ("CARRY_PREVIOUS", 4), ("CARRY_PREVIOUS", 2)]


def fixing_day(session, max_days):
    """None if the policy gives the session no rates."""
    if not CALENDAR[0] <= session <= CALENDAR[1]:
        return None
    for age in range((session - CALENDAR[0]).days + 1):
        day = session - timedelta(days=age)
        if day.weekday() < 5 and day not in CLOSURES:
            return day if age == 0 or max_days is not None and age <= max_days else None
    return None


def problems(session, rates, max_days, window=5):
    """Two rates (source, observed, available), dollars first. Returns row, column and code of each problem."""
    day = fixing_day(session, max_days)
    if day is None:
        return [("", "", "NO_FX_FIXING")]
    found, usable = [], []
    for row, rate in enumerate(rates, 1):
        seen = rate[1].astimezone(ZONE).date()
        if seen != day:
            found.append((row, "observed_at", "STALE_OBSERVATION" if seen < day else "FUTURE_OBSERVATION"))
        else:
            usable.append((row, rate))
    if len(usable) == 2:
        differ = [c for c, a, b in zip(("source_id", "observed_at", "available_at"), rates[0], rates[1]) if a != b]
        if differ:
            found.append((2, differ[0], "FX_FIXING_MISMATCH"))
        if "observed_at" in differ:
            return found
    if usable:
        fixing = datetime.combine(day, FIXED_AT, ZONE).astimezone(timezone.utc)
        if abs(usable[0][1][1].astimezone(timezone.utc) - fixing) > timedelta(minutes=window):
            found.append((usable[0][0], "observed_at", "FX_FIXING_MISMATCH"))
    return found


def rate(day, at="14:15", published="16:00", source="fx"):
    return (source, *(datetime.fromisoformat(f"{day}T{t}").replace(tzinfo=ZONE) for t in (at, published)))


def variants(session):
    """What a file could say about a session, including the truth if there is one."""
    last = fixing_day(session, 99) or session
    before = last - timedelta(days=1)
    good = rate(last)
    yield good, good
    yield rate(session), rate(session)  # On a closed day this is a rate that nobody fixed.
    yield rate(before), rate(before)  # Too old, whatever the policy says.
    yield rate(before), good
    yield rate(last, "14:20"), rate(last, "14:20")  # The last second that counts.
    yield rate(last, "14:20:01"), rate(last, "14:20:01")
    yield rate(last, "14:10"), rate(last, "14:10")
    yield rate(last, "14:09:59"), rate(last, "14:09:59")
    yield rate(last, "08:00"), good
    yield rate(last, "08:00"), rate(last, "08:00")
    yield rate(last, "13:15"), rate(last, "13:15")  # One hour: a forgotten clock change.
    yield good, rate(last, "14:15:01")
    yield good, rate(last, source="other")
    yield good, rate(last, published="16:01")
    yield rate(before), rate(last, "08:00")


def cases():
    for opening, closing in SESSIONS:
        opening, closing = date.fromisoformat(opening), date.fromisoformat(closing)
        truth = next(variants(opening))
        for no_fixing, max_days in POLICIES:
            for rates in variants(closing):
                yield opening, closing, no_fixing, max_days, truth, rates
        for rates in variants(opening):
            yield opening, closing, "CARRY_PREVIOUS", 4, rates, next(variants(closing))


def table():
    lines = ["opening,closing,no_fixing,max_days,opening_usd,opening_gbp,closing_usd,closing_gbp,problems"]
    zones = [ZONE, timezone.utc, ZoneInfo("Asia/Tokyo")]
    for n, (opening, closing, no_fixing, max_days, first, last) in enumerate(cases()):
        cells = ["|".join([r[0], *(t.astimezone(zones[(n + i) % 3]).isoformat() for t in r[1:])])
                 for i, r in enumerate([*first, *last])]
        found = [f"{file}:{':'.join(map(str, p))}" for file, session, rates in
                 (("fx-opening.csv", opening, first), ("fx-closing.csv", closing, last))
                 for p in problems(session, rates, max_days)]
        lines.append(",".join([str(opening), str(closing), no_fixing, str(max_days or ""), *cells, ";".join(sorted(found))]))
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    sys.stdout.write(table())
