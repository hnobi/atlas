"""Compare the packaged Java CLI with the Python reference on generated books.

Run from the atlas folder after building the jar. The seed is fixed, so a failure repeats.
    python3 tests/crosscheck_java.py [cases]
"""
import copy, json, os, random, subprocess, sys, tempfile
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal as D
from hashlib import sha256
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from close import run as reference

JAR = ROOT / "backend/target/atlas.jar"
JAVA = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if "JAVA_HOME" in os.environ else "java"
EXAMPLE = json.loads((ROOT / "example/book.json").read_text(encoding="utf-8"))
NUMERIC = {"expected", "reported", "units"}


def dec(rng, low, high, places):
    return str(D(rng.randint(low * 10**places, high * 10**places)).scaleb(-places))


def plain(x):
    return format(x, "f")


def generate(rng):
    """A book whose control agrees, unless a fault is then introduced."""
    cash = opening = D(dec(rng, 1000, 200000, 2))
    assets, units = [], {}
    for n in range(rng.randint(0, 5)):
        first = D(dec(rng, 1, 500, 2))
        last = max(D("0.01"), first + D(dec(rng, -20, 20, 4)))
        held = D(dec(rng, 0, 300, rng.choice([0, 3])))
        units[f"I{n}"] = held
        assets.append({"id": f"I{n}", "opening_units": plain(held), "prices": [plain(first), plain(last)]})
    events = []
    for n in range(rng.randint(0, 8)):
        kind = rng.choice(["FLOW", "TRADE", "TRADE", "INCOME"]) if assets else "FLOW"
        event = {"id": f"e{n}", "type": kind}
        if kind == "FLOW":
            amount = D(dec(rng, -500, 5000, 2))
            event["amount"] = plain(amount)
            change = amount
        else:
            event["asset"] = rng.choice(assets)["id"]
            if kind == "INCOME":
                change = D(dec(rng, 1, 90, 2))
                event["amount"] = plain(change)
            else:
                size = D(dec(rng, -30, 30, rng.choice([0, 3]))) or D(1)
                price, fee = D(dec(rng, 1, 500, 2)), D(dec(rng, 0, 5, 2))
                if units[event["asset"]] + size < 0:
                    size = -size
                event.update(units=plain(size), price=plain(price), fee=plain(fee))
                change = -(size * price + fee)
        if cash + change < 0:
            continue
        cash += change
        if kind == "TRADE":
            units[event["asset"]] += size
        events.append(event)
    for a in assets:
        a["reported_units"] = plain(units[a["id"]])
    b = dict(book="Generated", start="2025-01-02", end="2025-01-03", market_source="generated",
             ledger_source="generated", control_source="generated",
             usd_per_eur=[dec(rng, 1, 2, 4), dec(rng, 1, 2, 4)],
             gbp_per_eur=[plain(D(dec(rng, 7, 9, 4)) / 10), plain(D(dec(rng, 7, 9, 4)) / 10)],
             opening_cash=plain(opening), reported_cash=plain(cash), assets=assets, events=events,
             max_weight=rng.choice(["0.05", "0.25", "0.5", "1"]),
             equity_shock=dec(rng, -1, 1, 2), usd_shock=rng.choice(["-0.5", "-0.05", "0", "0.1"]))
    fault = rng.choice(["none", "none", "none", "cash", "units", "price", "duplicate", "short", "overdraw"])
    if fault == "cash":
        b["reported_cash"] = plain(cash + D("0.01"))
    elif fault == "units" and assets:
        a = rng.choice(assets)
        a["reported_units"] = plain(D(a["reported_units"]) + D("0.001"))
    elif fault == "price" and assets:
        rng.choice(assets)["prices"][rng.randint(0, 1)] = rng.choice(["0", "-1", ""])
    elif fault == "duplicate" and events:
        events.append(dict(rng.choice(events)))
    elif fault == "short" and assets:
        events.append(dict(id="short", type="TRADE", asset="I0", units="-1000000", price="1", fee="0"))
    elif fault == "overdraw":
        events.append(dict(id="overdraw", type="FLOW", amount="-1000000000"))
    return b


def python(book):
    try:
        r = reference(copy.deepcopy(book))
        return int(r["status"] == "BLOCKED"), r
    except (LookupError, ValueError, ArithmeticError, TypeError):
        return 2, None


def java(book, folder, name):
    path = Path(folder) / f"{name}.json"
    path.write_text(json.dumps(book), encoding="utf-8")
    p = subprocess.run([JAVA, "-jar", str(JAR), str(path)], capture_output=True, text=True, encoding="utf-8")
    return p.returncode, json.loads(p.stdout)


def normal(x, key=""):
    """Compare amounts as numbers: 110 equals 110.0 and -0.00 equals 0.00."""
    if isinstance(x, dict):
        return {k: normal(v, k) for k, v in x.items()}
    if isinstance(x, list):
        return [normal(v) for v in x]
    return D(x) if key in NUMERIC or key.endswith(("_gbp", "_pct")) or key in {
        "market", "execution", "income", "fees", "currency"} else x


def compare(book, folder, name):
    want_exit, want = python(book)
    got_exit, got = java(book, folder, name)
    assert got_exit == want_exit, f"{name}: Java exit {got_exit}, Python exit {want_exit}: {got}"
    if want is None:
        assert got["status"] == "INVALID", name
        return "INVALID"
    assert got.pop("external_valuation") == "UNVERIFIED", name
    assert got.pop("start") == book["start"], name
    assert D(got.pop("max_weight")) == D(book["max_weight"]), name
    shocks = {k: D(v) for k, v in got.pop("shocks").items()}
    assert shocks == {"equity": D(book["equity_shock"]), "usd": D(book["usd_shock"])}, name
    assert got.pop("input_sha256") == sha256((Path(folder) / f"{name}.json").read_bytes()).hexdigest(), name
    assert got.pop("build_version"), name
    assert normal(got) == normal(want), f"{name}:\nJava   {got}\nPython {want}"
    return got["status"] + "/" + got["risk_status"]


def stricter():
    """Books the reference accepts and the written contract does not. Java follows the contract."""
    def changed(edit):
        b = copy.deepcopy(EXAMPLE)
        edit(b)
        return b
    empty = {"opening_units": "0", "reported_units": "0", "prices": ["1", "1"]}
    return {
        "scientific notation": changed(lambda b: b.update(opening_cash="1e4")),
        "thousands separator": changed(lambda b: b.update(opening_cash="10_000.00")),
        "field on the wrong event": changed(lambda b: b["events"][0].update(fee="1")),
        "unexpected field": changed(lambda b: b.update(override="approved")),
        "date not YYYY-MM-DD": changed(lambda b: b.update(start="20250102")),
        "space after an id": changed(lambda b: b["assets"].append(dict(empty, id="US0378331005 ", symbol="X"))),
        "unpaired surrogate in an id": changed(lambda b: b["assets"].append(dict(empty, id="\ud800", symbol="X"))),
        "one symbol under two ids": changed(lambda b: b["assets"].append(dict(empty, id="OTHER", symbol="AAPL"))),
    }


def main():
    cases = int(sys.argv[1]) if len(sys.argv) > 1 else 300
    rng = random.Random(20250103)
    books = [generate(rng) for _ in range(cases)]
    with tempfile.TemporaryDirectory() as folder, ThreadPoolExecutor() as pool:
        compare(EXAMPLE, folder, "example")
        outcomes = Counter(pool.map(lambda nb: compare(nb[1], folder, f"case{nb[0]}"), enumerate(books)))
        for why, book in stricter().items():
            py, jv = python(book)[0], java(book, folder, "strict")[0]
            assert (py, jv) == (0, 2), f"{why}: Python {py}, Java {jv}"
            print(f"contract is stricter: {why}: Python exit {py}, Java exit {jv}")
    print(f"{cases} generated books agree: {dict(sorted(outcomes.items()))}")


if __name__ == "__main__":
    main()
