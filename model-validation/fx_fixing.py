"""Second implementation of the rule of method 2 that rates come from one fixing (X1, X2 and X8 in
docs/spec/02-business-rules.md).

Both rates of a session need the same source, observation and publication. Opening and closing rates need the same
local time in the zone of the fixing. Run it to print the cases that the Java tests read from
backend/src/test/resources/fx-fixing.csv.
"""
import sys
from datetime import datetime, timezone
from zoneinfo import ZoneInfo

FIXING_ZONE = ZoneInfo("Europe/Berlin")  # fx_fixing_zone in example/batches/calendar.json
COLUMNS = ("source_id", "observed_at", "available_at")
# The clocks change in neither place, in Europe, in New York, and in Europe going back.
SESSIONS = (("2025-01-02", "2025-01-03"), ("2025-03-28", "2025-03-31"), ("2025-03-07", "2025-03-10"),
            ("2025-10-24", "2025-10-27"))


def rate(day, source="fx", at="14:15", published="16:00"):
    """One rate as (source, observed, available), with times as a clock at the fixing shows them."""
    return (source, *(datetime.fromisoformat(f"{day}T{t}").replace(tzinfo=FIXING_ZONE) for t in (at, published)))


def problems(opening, closing):
    """Each session is a pair (dollar rate, sterling rate). At most one problem per pair and one between sessions."""
    found = []
    for name, (usd, gbp) in (("fx-opening.csv", opening), ("fx-closing.csv", closing)):
        differ = [c for c, a, b in zip(COLUMNS, usd, gbp) if a != b]
        if differ:
            found.append(f"{name}:2:{differ[0]}")
    if opening[0][1] == opening[1][1] and closing[0][1] == closing[1][1]:
        if len({pair[0][1].astimezone(FIXING_ZONE).time() for pair in (opening, closing)}) > 1:
            found.append("fx-closing.csv:1:observed_at")
    return found


def cases():
    for a, b in SESSIONS:
        good = rate(a), rate(a)
        yield good, (rate(b), rate(b))
        yield good, (rate(b, "other"), rate(b, "other"))  # Allowed: an identifier may name one export.
        yield good, (rate(b), rate(b, "other"))
        yield good, (rate(b), rate(b, at="14:16"))
        yield good, (rate(b), rate(b, at="14:15:01"))
        yield good, (rate(b), rate(b, published="16:01"))
        yield good, (rate(b, "other", "08:00"), rate(b))  # Case 1 of the assessment.
        yield good, (rate(b, at="08:00"), rate(b, at="08:00"))
        yield good, (rate(b, at="13:15"), rate(b, at="13:15"))  # One hour: a forgotten clock change.
        yield good, (rate(b, at="15:15"), rate(b, at="15:15"))
        yield (rate(a), rate(a, "other")), (rate(b), rate(b))
        yield (rate(a), rate(a, "other")), (rate(b), rate(b, "other"))
        yield (rate(a), rate(a, "other")), (rate(b, at="08:00"), rate(b, at="08:00"))
        yield (rate(a, at="08:00"), rate(a)), (rate(b), rate(b))


def table():
    lines = ["opening,closing,opening_usd,opening_gbp,closing_usd,closing_gbp,problems"]
    # The same instants in three notations: at the fixing, in UTC and in Tokyo.
    for n, (opening, closing) in enumerate(cases()):
        zones = [FIXING_ZONE, timezone.utc, ZoneInfo("Asia/Tokyo")]
        rates = [*opening, *closing]
        cells = ["|".join([r[0], *(t.astimezone(zones[(n + i) % 3]).isoformat() for t in r[1:])])
                 for i, r in enumerate(rates)]
        days = [r[1].date().isoformat() for r in (opening[0], closing[0])]
        lines.append(",".join([*days, *cells, ";".join(problems(opening, closing))]))
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    sys.stdout.write(table())
