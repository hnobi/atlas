"""Compare the packaged Java CLI with the Python reference on generated books, as JSON and as CSV batch sets.

Run from the atlas folder after building the jar. The seed is fixed, so a failure repeats.
    python3 model-validation/tests/crosscheck_java.py [cases] [method]
JSON books always use method 1. For method 3 half of the books also hold London shares, quoted in pounds or pence. Cash
and units are checked as in method 2, and every amount is worked out a second time by currencies.py.
"""
import copy, csv, io, json, os, random, subprocess, sys, tempfile
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal as D
from hashlib import sha256
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "model-validation"))
from close import run as reference
from currencies import calculate as by_currency

JAR = ROOT / "backend/target/atlas.jar"
JAVA = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if "JAVA_HOME" in os.environ else "java"
EXAMPLE = json.loads((ROOT / "example/book.json").read_text(encoding="utf-8"))
NUMERIC = {"expected", "reported", "units", "amount_usd", "large_flow", "opening", "effect", "closing_price", "quoted_price"}
METHOD = int(sys.argv[2]) if len(sys.argv) > 2 else 1
CHOSEN = [] if METHOD == 1 else ["--method", str(METHOD)]


def dec(rng, low, high, places):
    return str(D(rng.randint(low * 10**places, high * 10**places)).scaleb(-places))


def plain(x):
    return format(x, "f")


def generate(rng, previous=None, end="2025-01-03"):
    """A book whose control agrees, unless a fault is then introduced.

    Given a previous book, this one opens where that one closed and has no fault.
    """
    cash = opening = D(previous["reported_cash"]) if previous else D(dec(rng, 1000, 200000, 2))
    assets, units = [], {}
    for a in previous["assets"] if previous else []:
        units[a["id"]] = D(a["reported_units"])
        last = max(D("0.01"), D(a["prices"][1]) + D(dec(rng, -20, 20, 4)))
        assets.append({"id": a["id"], "opening_units": a["reported_units"], "prices": [a["prices"][1], plain(last)]})
    for n in range(0 if previous else rng.randint(0, 5)):
        first = D(dec(rng, 1, 500, 2))
        last = max(D("0.01"), first + D(dec(rng, -20, 20, 4)))
        held = D(dec(rng, 0, 300, rng.choice([0, 3])))
        units[f"I{n}"] = held
        assets.append({"id": f"I{n}", "opening_units": plain(held), "prices": [plain(first), plain(last)]})
    events = []
    for n in range(rng.randint(0, 8)):
        entries = ["FEE", "TAX", "INTEREST"] if METHOD >= 2 else []
        kinds = ["FLOW", "TRADE", "TRADE", "INCOME", *entries] if assets else ["FLOW", *entries]
        kind = rng.choice(kinds) if len(kinds) > 1 else kinds[0]  # No draw without a choice, so the books stay the same.
        event = {"id": f"e{n}", "type": kind}
        if kind == "FLOW":
            amount = D(dec(rng, -500, 5000, 2))
            event["amount"] = plain(amount)
            change = amount
        elif kind in entries:
            change = D(dec(rng, -90, 30, 2)) or D(1)
            event["amount"] = plain(change)
            if assets and kind != "INTEREST" and rng.random() < 0.5:
                event["asset"] = rng.choice(assets)["id"]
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
    if METHOD >= 2 and rng.random() < 0.5:
        b["large_flow"] = rng.choice(["0.001", "0.05", "1"])
    if previous:
        b.update(start=previous["end"], end=end)
        for rate in ("usd_per_eur", "gbp_per_eur"):
            b[rate][0] = previous[rate][1]
        return b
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


def add_pounds(b, seed, previous=None):
    """London shares without events, because cash is in dollars. Its own seed leaves the books of other methods alone."""
    rng = random.Random(f"pounds{seed}")
    shares = []
    for a in previous["assets"] if previous else []:
        if "quoted" in a:
            b["assets"].remove(next(x for x in b["assets"] if x["id"] == a["id"]))
            b["events"] = [e for e in b["events"] if e.get("asset") != a["id"]]
            shares.append((a["id"], D(a["opening_units"]), D(a["pounds"][1])))
    if not previous and rng.random() < 0.5:
        shares = [(f"L{n}", D(dec(rng, 0, 9000, 1)), D(dec(rng, 1, 90, 3))) for n in range(rng.randint(1, 3))]
    for name, units, first in shares:
        last = max(D("0.01"), first + D(dec(rng, -2, 2, 4)))
        if not previous and rng.random() < 0.06:
            last = first * rng.choice([50, D("50.01"), D("0.02"), D("0.0199")])
        marks = [rng.choice(["GBP", "GBX"]) for _ in range(2)]
        wrong = 100 if not previous and rng.random() < 0.06 else 1  # Pence marked as pounds on the second day.
        quoted = [first * (100 if marks[0] == "GBX" else 1), last * (100 if marks[1] == "GBX" else 1) * wrong]
        b["assets"].append(dict(id=name, opening_units=plain(units), reported_units=plain(units), currency="GBP", marks=marks,
                                quoted=[plain(q) for q in quoted], pounds=[plain(first), plain(last * wrong)],
                                prices=[plain(first), plain(last * wrong)], unit=rng.choice(["GBP", "GBX"])))
    return b


def python(book, method=1):
    try:
        r = reference(copy.deepcopy(book), min(method, 2))
        if method == 3:
            for a in book["assets"]:
                before, now = map(D, a["prices"])
                if now > 50 * before or before > 50 * now:
                    return 2, None  # Probably the wrong unit.
            r = several(book, r)
        return int(r["status"] == "BLOCKED"), r
    except (LookupError, ValueError, ArithmeticError, TypeError):
        return 2, None


def several(b, two):
    """The report of method 3. Cash and units are judged by the reference of method 2, and amounts by currencies.py."""
    pounds = [a for a in b["assets"] if "quoted" in a]
    part = lambda assets: [[a["id"], a["opening_units"], *a["prices"]] for a in assets]
    events = [["TRADE", e["asset"], e["units"], e["price"], e["fee"]] if e["type"] == "TRADE"
              else [e["type"], e["asset"], e["amount"]] if "asset" in e else [e["type"], e["amount"]] for e in b["events"]]
    rates = [{"USD": D(b["usd_per_eur"][n]), "GBP": D(b["gbp_per_eur"][n])} for n in (0, 1)]
    dollars = [a for a in b["assets"] if "quoted" not in a]
    books = {"USD": dict(cash=b["opening_cash"], holdings=part(dollars), events=events)}
    if pounds:
        books["GBP"] = dict(cash="0", holdings=part(pounds), events=[])
    result, effects, holdings = by_currency(books, "GBP", "EUR", *rates)
    shown = lambda x: format(x, ".2f")
    limit, equity, usd = D(b["max_weight"]), 1 + D(b["equity_shock"]), 1 + D(b["usd_shock"])
    r = copy.deepcopy(two)
    r.update({f"{k}_gbp": shown(result[k]) for k in ("opening", "closing", "flow", "pnl")})
    r["drivers_gbp"] = {k: shown(result[k]) for k in two["drivers_gbp"]}
    local = {a["id"]: a for a in b["assets"]}
    r["exceptions"] = [e for e in two["exceptions"] if e["kind"] != "WEIGHT"]
    for name, (value, own, units) in holdings.items():
        a, weight = local[name], value / result["closing"]
        r["holdings"][name] = dict(units=plain(units), weight_pct=shown(100 * weight), local_drivers_gbp=shown(own),
            currency=a.get("currency", "USD"), closing_price=a["prices"][1],
            quoted_price=a.get("quoted", a["prices"])[1], price_unit=a.get("marks", ["USD"] * 2)[1])
        if value > limit * result["closing"]:
            r["exceptions"].append(dict(kind="WEIGHT", id=name, limit_pct=shown(100 * limit), actual_pct=shown(100 * weight)))
    blocked = any(e["kind"] != "WEIGHT" for e in r["exceptions"])
    r["risk_status"] = "PROVISIONAL" if blocked else "BREACH" if r["exceptions"] else "CLEAR"
    shares = lambda assets: sum((holdings[a["id"]][0] for a in assets), D(0))
    cash = result["closing"] - shares(b["assets"])
    stressed = (cash + shares(dollars) * equity) * usd + shares(pounds) * equity
    r.update(stressed_gbp=shown(stressed), scenario_change_gbp=shown(stressed - result["closing"]))
    x0 = rates[0]["GBP"] / rates[0]["USD"]
    large = D(two["large_flow"])
    r["large_flows"] = [dict(event_id=e["id"], amount_usd=e["amount"], opening_pct=shown(100 * D(e["amount"]) * x0 / result["opening"]))
                        for e in b["events"] if e["type"] == "FLOW" and abs(D(e["amount"])) * x0 > large * result["opening"]]
    opening = D(b["opening_cash"]) + sum(D(a["opening_units"]) * D(a["prices"][0]) for a in dollars)
    r.update(currency_effects=[dict(currency="USD", opening=plain(opening), effect=shown(effects["USD"]), base_currency="GBP")]
             if opening else [], carried_rates=[], late_rates=[], fx_policy_changes=[])
    if not pounds:
        for k in two:  # A book in dollars has the figures of method 2, which share no code with these.
            if k != "holdings":
                assert normal(r[k], k) == normal(two[k], k), (k, r[k], two[k])
    return r


def java(book, folder, name):
    path = Path(folder) / f"{name}.json"
    path.write_text(json.dumps(book), encoding="utf-8")
    return cli(path)


def cli(*args):
    # These flags only shorten start-up.
    p = subprocess.run([JAVA, "-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC", "-jar", str(JAR), *map(str, args)],
                       capture_output=True, text=True, encoding="utf-8")
    return p.returncode, json.loads(p.stdout)


def csv_text(header, rows):
    out = io.StringIO()
    writer = csv.writer(out)
    writer.writerow(header.split(","))
    writer.writerows(rows)
    return out.getvalue()


def write_batches(b, folder, rng):
    """The same book as a CSV batch set. Row order is shuffled wherever it should not matter."""
    folder.mkdir()
    start, end = b["start"], b["end"]
    shuffled = lambda rows: rng.sample(rows, len(rows))
    # Pairs of events share an instant, so only the sequence orders them. Offsets vary for the same reason.
    events = []
    for n, e in enumerate(b["events"]):
        at = datetime.fromisoformat(f"{end}T15:{n // 2:02}:00+00:00").astimezone(timezone(timedelta(hours=rng.randint(-9, 9))))
        events.append([e["id"], at.isoformat(), n, e["type"], e.get("asset", ""), e.get("units", ""),
                       e.get("price", ""), e.get("fee", ""), e.get("amount", "")])
    price = lambda day, n: [[a["id"], day, f"{day}T21:00:00Z", f"{day}T22:00:00Z", a.get("marks", ["USD"] * 2)[n],
                             a.get("quoted", a["prices"])[n], "px"]
                            for a in b["assets"]]
    fx = lambda day, n: [[day, f"{day}T13:15:00Z", f"{day}T15:00:00Z", "EUR", quote, b[key][n], "fx"]
                         for quote, key in (("USD", "usd_per_eur"), ("GBP", "gbp_per_eur"))]
    dividends = [[end, e["asset"], "CASH_DIVIDEND", "ca"] for e in b["events"] if e["type"] == "INCOME"]
    positions, cash = "as_of,instrument_id,units", "as_of,currency,amount,basis"
    prices = "instrument_id,session_date,observed_at,available_at,currency,raw_close,source_id"
    rates = "session_date,observed_at,available_at,base_ccy,quote_ccy,rate,source_id"
    batches = [
        ("INSTRUMENTS", end, "ref", "instrument_id,symbol,venue,currency,price_unit,valid_from,valid_to",
         [[a["id"], a["id"], "XLON" if "unit" in a else "XNAS", a.get("currency", "USD"), a.get("unit", "USD"), "2020-01-01", ""]
          for a in shuffled(b["assets"])]),
        ("OPENING_POSITIONS", start, "ledger", positions, [[start, a["id"], a["opening_units"]] for a in b["assets"]]),
        ("OPENING_CASH", start, "ledger", cash, [[start, "USD", b["opening_cash"], "TRADE_DATE"]]),
        ("ACTIVITY", end, "ledger", "event_id,occurred_at,sequence,type,instrument_id,units,price,fee,amount",
         shuffled(events)),
        ("CONTROL_POSITIONS", end, "custodian", positions,
         shuffled([[end, a["id"], a["reported_units"]] for a in b["assets"]])),
        ("CONTROL_CASH", end, "custodian", cash, [[end, "USD", b["reported_cash"], "TRADE_DATE"]]),
        ("PRICES", start, "market", prices, shuffled(price(start, 0))),
        ("PRICES", end, "market", prices, shuffled(price(end, 1))),
        ("FX", start, "market", rates, shuffled(fx(start, 0))),
        ("FX", end, "market", rates, shuffled(fx(end, 1))),
        ("ACTIONS", end, "notices", "session_date,instrument_id,action_type,source_id", dividends),
    ]

    def pin(name, text):
        (folder / name).write_bytes(text.encode())
        return dict(file=name, sha256=sha256(text.encode()).hexdigest())

    owner = dict(organisation="Generated", book=b["book"])
    morning_after = date.fromisoformat(end) + timedelta(days=1)
    calendar = pin("calendar.json", (ROOT / "example/batches/calendar.json").read_text(encoding="utf-8"))
    policy = pin("policy.json", json.dumps(dict(
        owner, policy_id="p", version="1", source="generated", effective_from="2025-01-01",
        recorded_at="2025-01-01T00:00:00Z", profile="POSITIONS_ONLY", max_weight=b["max_weight"],
        equity_shock=b["equity_shock"], usd_shock=b["usd_shock"], **{k: b[k] for k in b if k == "large_flow"})))
    fx_policies = {}
    if METHOD == 3:
        both = json.loads((ROOT / "example/fx-policy.json").read_text(encoding="utf-8"))
        both = pin("fx-policy.json", json.dumps(dict(both, **owner, producing_system="market")))
        fx_policies = dict(fx_policy=dict(opening=both, closing=both))
    listed = [dict(owner, **pin(f"b{n}.csv", csv_text(header, rows)), role=role, session=day, producing_system=system,
                   export_id=str(n), exported_at=f"{morning_after}T01:00:00Z", received_at=f"{morning_after}T02:00:00Z",
                   row_count=len(rows), mapping_version="canonical-1", coverage="COMPLETE")
              for n, (role, day, system, header, rows) in enumerate(batches)]
    manifest = folder / "manifest.json"
    manifest.write_text(json.dumps(dict(owner, opening_session=start, closing_session=end,
        knowledge_cutoff=f"{morning_after}T08:00:00Z", calendar=calendar, policy=policy, batches=listed, **fx_policies)), encoding="utf-8")
    return manifest


def normal(x, key=""):
    """Compare amounts as numbers: 110 equals 110.0 and -0.00 equals 0.00."""
    if isinstance(x, dict):
        return {k: normal(v, k) for k, v in x.items()}
    if isinstance(x, list):
        return [normal(v) for v in x]
    if key == "currency" and str(x).isalpha():  # The name of one, and not the effect of all.
        return x
    return D(x) if key in NUMERIC or key.endswith(("_gbp", "_pct")) or key in {
        "market", "execution", "income", "fees", "currency", "interest", "taxes"} else x


def compare(book, folder, name):
    exit_code, got = java(book, folder, name)
    return agree(book, name, exit_code, got, Path(folder) / f"{name}.json")


def compare_batches(book, folder, name):
    manifest = write_batches(book, Path(folder) / name, random.Random(name))
    exit_code, got = cli("close", *CHOSEN, manifest)
    if exit_code != 2:
        inputs = got.pop("inputs")
        assert len(inputs["batches"]) == 11 and not inputs["excluded_events"], name
    return agree(book, name, exit_code, got, manifest, METHOD)


def compare_chain(seed, folder):
    """Five linked sessions across a weekend and a holiday. Each must match the reference and open correctly."""
    rng = random.Random(f"chain{seed}")
    books = []
    for end in ("2025-01-03", "2025-01-06", "2025-01-07", "2025-01-08", "2025-01-10"):
        while True:
            book = generate(rng, books[-1] if books else None, end)
            if METHOD == 3:
                add_pounds(book, f"{seed}-{end}-{rng.random()}", books[-1] if books else None)
            if one_dividend_each(book) and python(book, METHOD)[0] == 0:
                break
        books.append(book)
    manifests = [write_batches(b, Path(folder) / f"chain{seed}-{n}", rng) for n, b in enumerate(books)]
    exit_code, got = cli("replay", *CHOSEN, *manifests)
    assert exit_code == 0 and got["sessions_ready"] == 5, f"chain {seed}: {got}"
    for n, session in enumerate(got["sessions"]):
        report = session["report"]
        assert report.pop("inputs")["opening_book"] == ("VERIFIED" if n else "UNVERIFIED"), f"chain {seed}-{n}"
        agree(books[n], f"chain {seed}-{n}", 0, report, manifests[n], METHOD)


def agree(book, name, got_exit, got, source, method=1):
    """Java must match the reference on everything the reference reports."""
    want_exit, want = python(book, method)
    assert got_exit == want_exit, f"{name}: Java exit {got_exit}, Python exit {want_exit}: {got}"
    if want is None:
        assert got["status"] == "INVALID", name
        return "INVALID"
    assert got.pop("external_valuation") == "UNVERIFIED", name
    if method >= 2:
        # Rates at 13:15 UTC and a close at 16:00 in New York, which is 21:00 UTC on every generated date.
        assert got.pop("fx_fixing_to_close") == {"opening": "PT7H45M", "closing": "PT7H45M"}, name
        assert got.pop("evidence") == {"units": "DECLARED", "cash": "DECLARED", "external_valuation": "MISSING"}, name
    assert got.pop("start") == book["start"], name
    assert D(got.pop("max_weight")) == D(book["max_weight"]), name
    shocks = {k: D(v) for k, v in got.pop("shocks").items()}
    assert shocks == {"equity": D(book["equity_shock"]), "usd": D(book["usd_shock"])}, name
    assert got.pop("input_sha256") == sha256(source.read_bytes()).hexdigest(), name
    assert got.pop("build_version"), name
    assert normal(got) == normal(want), f"{name}:\nJava   {got}\nPython {want}"
    return got["status"] + "/" + got["risk_status"]


def one_dividend_each(book):
    """A batch set allows one dividend notice per instrument and day. The JSON format has no such rule."""
    paid = [e["asset"] for e in book["events"] if e["type"] == "INCOME"]
    return len(paid) == len(set(paid))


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
        as_json = [b for b in books if METHOD == 1 or "large_flow" not in b]  # Method 1, so without London shares.
        outcomes = Counter(pool.map(lambda nb: compare(nb[1], folder, f"case{nb[0]}"), enumerate(as_json)))
        for why, book in stricter().items():
            py, jv = python(book)[0], java(book, folder, "strict")[0]
            assert (py, jv) == (0, 2), f"{why}: Python {py}, Java {jv}"
            print(f"contract is stricter: {why}: Python exit {py}, Java exit {jv}")
        eligible = [b for b in books if one_dividend_each(b)]
        if METHOD == 3:
            eligible = [add_pounds(copy.deepcopy(b), n) for n, b in enumerate(eligible)]
            print(f"{sum(any('quoted' in a for a in b['assets']) for b in eligible)} of the sets hold London shares")
        batch_outcomes = Counter(pool.map(
            lambda nb: compare_batches(nb[1], folder, f"batch{nb[0]}"), enumerate(eligible)))
        chains = len(list(pool.map(lambda seed: compare_chain(seed, folder), range(40))))
    print(f"{len(as_json)} generated books agree: {dict(sorted(outcomes.items()))}")
    print(f"{len(eligible)} of them as CSV batch sets agree: {dict(sorted(batch_outcomes.items()))}")
    print(f"{chains} chains of five linked sessions agree on every session")


if __name__ == "__main__":
    main()
