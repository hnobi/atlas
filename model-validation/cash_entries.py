"""Worked cases for fees, taxes and interest in method 2. Run it to print the cases that the Java tests read from
backend/src/test/resources/cash-entries.csv. The figures come from close.py.

Each case is the fabricated example with other entries after its deposit and its fill. An entry is
id:type:instrument:amount, and the amount is what the entry does to cash.
"""
import copy, json, random, sys
from decimal import Decimal as D
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "model-validation"))
from close import run

EXAMPLE = json.loads((ROOT / "example/book.json").read_text(encoding="utf-8"))
AAPL = EXAMPLE["assets"][0]["id"]
FIGURES = ("pnl_gbp", "flow_gbp", "closing_gbp")
DRIVERS = ("market", "execution", "income", "fees", "currency", "interest", "taxes")
BY_HAND = (
    "", "e1:FLOW::-5.00", "e1:FEE::-5.00", "e1:FEE::5.00", f"e1:FEE:{AAPL}:-5.00", "e1:TAX::-5.00",
    f"e1:TAX:{AAPL}:-5.00", "e1:TAX::5.00", "e1:INTEREST::-5.00", "e1:INTEREST::5.00",
    "e1:FEE::-5.00 e2:FEE::5.00", "e1:FEE::-8579.00", "e1:FEE::-8579.01", "e1:FEE::0", "e1:TAX::0.00",
    "e1:INTEREST::0", f"e1:INTEREST:{AAPL}:5.00", "e1:FEE:UNKNOWN:-5.00", "e1:LEVY::-5.00", "e1:FEE::-5.00 e1:TAX::-1.00",
    "e1:FLOW::3438.50", "e1:FLOW::3438.51", "e1:FLOW::-3438.51", "e1:FLOW::3000 e2:FLOW::3000",
)


def book(entries):
    b = copy.deepcopy(EXAMPLE)
    for e in entries.split():
        i, kind, asset, amount = e.split(":")
        b["events"].append(dict(id=i, type=kind, amount=amount, **({"asset": asset} if asset else {})))
    b["reported_cash"] = str(D(b["reported_cash"]) + sum(D(e.split(":")[3]) for e in entries.split()))
    return b


def generated(count=60):
    rng = random.Random(20250105)
    for _ in range(count):
        entries = []
        for n in range(rng.randint(1, 6)):
            kind = rng.choice(["FLOW", "FEE", "TAX", "INTEREST"])
            asset = AAPL if kind in ("FEE", "TAX") and rng.random() < 0.5 else ""
            amount = D(rng.randint(-250000, 400000 if kind == "FLOW" else 100000) or 1).scaleb(-2)
            entries.append(f"g{n}:{kind}:{asset}:{amount}")
        yield " ".join(entries)


def table():
    lines = [",".join(("entries", *FIGURES, *DRIVERS, "holding", "large"))]
    for entries in (*BY_HAND, *generated()):
        try:
            r = run(book(entries), 2)
        except ValueError:
            lines.append(entries + "," * (len(FIGURES) + len(DRIVERS) + 2))
            continue
        assert r["status"] == "READY_FOR_REVIEW", entries
        large = " ".join(f"{f['event_id']}:{f['opening_pct']}" for f in r["large_flows"])
        lines.append(",".join([entries, *(r[f] for f in FIGURES), *(r["drivers_gbp"][d] for d in DRIVERS),
                               r["holdings"][AAPL]["local_drivers_gbp"], large]))
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    sys.stdout.write(table())
