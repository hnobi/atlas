"""Second implementation of the export time rules of method 2 (T2, T6, T7 in docs/spec/02-business-rules.md).

It decides, without Atlas, which exports of the example set could not have known their contents.
Run it to print the cases that the Java tests read from backend/src/test/resources/export-times.csv.
"""
import csv
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

EXAMPLE = Path(__file__).resolve().parents[1] / "example" / "batches"
NEW_YORK = ZoneInfo("America/New_York")
OPENING, CLOSING = "2025-01-02", "2025-01-03"
# A statement about a session cannot be written before that session has closed.
STATES_A_SESSION = {
    "opening-positions.csv": OPENING, "opening-cash.csv": OPENING, "activity.csv": CLOSING,
    "control-positions.csv": CLOSING, "control-cash.csv": CLOSING, "actions.csv": CLOSING}
# A quote cannot be in a file that was written before the quote was available.
HOLDS_QUOTES = ("prices-opening.csv", "prices-closing.csv", "fx-opening.csv", "fx-closing.csv")
# Reference data has effective dates only.
ANY_TIME = ("instruments.csv",)


def quotes(name):
    with open(EXAMPLE / name, encoding="utf-8", newline="") as f:
        return [datetime.fromisoformat(row["available_at"]) for row in csv.DictReader(f)]


def closes(session, hour):
    return datetime.fromisoformat(f"{session}T{hour}").replace(tzinfo=NEW_YORK)


def errors(name, exported, hour):
    """How many problems the export time causes: one for a statement, one per quote."""
    if name in STATES_A_SESSION:
        return int(exported < closes(STATES_A_SESSION[name], hour))
    return sum(exported < available for available in quotes(name)) if name in HOLDS_QUOTES else 0


def cases():
    for hour in ("16:00", "13:00"):  # A normal and an early close.
        for name in (*STATES_A_SESSION, *HOLDS_QUOTES, *ANY_TIME):
            edge = (closes(STATES_A_SESSION[name], hour) if name in STATES_A_SESSION
                    else max(quotes(name)) if name in HOLDS_QUOTES else closes(CLOSING, hour))
            for step in (timedelta(days=-210), timedelta(seconds=-1), timedelta(0), timedelta(seconds=1)):
                # The same instant as written in London, New York and Tokyo, where the date may differ.
                for zone in (timezone.utc, NEW_YORK, ZoneInfo("Asia/Tokyo")):
                    exported = (edge.astimezone(timezone.utc) + step).astimezone(zone)
                    yield name, hour, exported.isoformat(), errors(name, exported, hour)


def table():
    return "file,close,exported_at,errors\n" + "".join(",".join(map(str, c)) + "\n" for c in cases())


if __name__ == "__main__":
    sys.stdout.write(table())
