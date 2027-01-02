"""Second implementation of the calculation for several currencies (docs/spec/03-methodology.md, rules X6 and X9 in
docs/spec/18-fx-policy.md). It shares no code with Atlas.

A book is a dictionary from currency to its cash, holdings and events. A conversion is an EXCHANGE in each of its two
currencies, with what it did to that cash and the fee. Rates are units for one unit of the quote base.
Run it to print the cases that the Java tests read from backend/src/test/resources/several-currencies.json.
"""
import json
import random
import sys
from decimal import Context, Decimal as D, localcontext

CROSS = Context(prec=42)  # The one division. Everything else is exact.
EXACT = Context(prec=400)
DRIVERS = ("market", "execution", "income", "fees", "interest", "taxes", "conversion")


class Refused(ValueError):
    """Names the currency and the close, "opening" or "closing"."""


def worth(rates, base, quote_base, currency, close):
    """One unit of the currency in the base currency."""
    if currency == base:
        return D(1)
    quoted = {**rates, quote_base: D(1)}
    for c in (base, currency):
        if c not in quoted:
            raise Refused(f"{c} {close}")
    return CROSS.divide(quoted[base], quoted[currency])


def calculate(book, base, quote_base, opening_rates, closing_rates):
    with localcontext(EXACT):
        before, after, flow, local = {}, {}, {}, {}
        drivers = {name: {} for name in DRIVERS}
        for c, part in book.items():
            held = {i: D(units) for i, units, _, _ in part["holdings"]}
            first = {i: D(p) for i, _, p, _ in part["holdings"]}
            last = {i: D(p) for i, _, _, p in part["holdings"]}
            cash = D(part["cash"])
            before[c] = cash + sum(held[i] * first[i] for i in held)
            drivers["market"][c] = sum(held[i] * (last[i] - first[i]) for i in held)
            own = {i: held[i] * (last[i] - first[i]) for i in held}
            total = {name: D(0) for name in (*DRIVERS[1:], "flow")}
            for kind, *values in part["events"]:
                if kind == "TRADE":
                    i, units, price, fee = values[0], *map(D, values[1:])
                    held[i] += units
                    cash -= units * price + fee
                    total["fees"] -= fee
                    total["execution"] += units * (last[i] - price)
                    own[i] += units * (last[i] - price) - fee
                elif kind == "EXCHANGE":
                    amount, fee = map(D, values)
                    cash += amount - fee
                    total["conversion"] += amount
                    total["fees"] -= fee
                else:
                    name = {"FLOW": "flow", "INCOME": "income", "FEE": "fees", "TAX": "taxes", "INTEREST": "interest"}[kind]
                    amount = D(values[-1])
                    cash += amount
                    total[name] += amount
                    if len(values) > 1 and values[0] is not None:
                        own[values[0]] += amount
                assert cash >= -D(part.get("overdraft", "0")) and all(u >= 0 for u in held.values()), "a generated book is never short"
            local.update({i: (c, held[i] * last[i], own[i], held[i]) for i in held})
            after[c] = cash + sum(held[i] * last[i] for i in held)
            flow[c] = total.pop("flow")
            for name, amount in total.items():
                drivers[name][c] = amount

        def at(amounts, rates, close):
            return sum((a * worth(rates, base, quote_base, c, close) for c, a in amounts.items() if a), D(0))

        opening, closing = at(before, opening_rates, "opening"), at(after, closing_rates, "closing")
        flows = at(flow, closing_rates, "closing")
        result = {name: at(amounts, closing_rates, "closing") for name, amounts in drivers.items()}
        effects = {c: a * worth(closing_rates, base, quote_base, c, "closing")
                   - a * worth(opening_rates, base, quote_base, c, "opening")
                   for c, a in before.items() if a and c != base}
        result.update(currency=sum(effects.values(), D(0)), opening=opening, closing=closing, flow=flows,
                      pnl=closing - opening - flows)
        residual = result["pnl"] - sum(result[name] for name in (*DRIVERS, "currency"))
        assert residual == 0, residual
        rate = {c: worth(closing_rates, base, quote_base, c, "closing") for c, *_ in local.values()
                if any(a for d, *a in local.values() if d == c)}
        holdings = {i: (value * rate.get(c, D(0)), own * rate.get(c, D(0)), units) for i, (c, value, own, units) in local.items()}
        return result, effects, holdings


def decimal(rng, low, high, places):
    return format(D(rng.randint(low * 10**places, high * 10**places)).scaleb(-places), "f")


def generate(rng):
    """Never overdrawn and never short, because those rules are checked elsewhere."""
    currencies = ("EUR", "GBP", "USD")
    base, quote_base = rng.choice(currencies), rng.choice(currencies)
    book = {}
    for c in currencies:
        if rng.random() < 0.25:
            continue
        empty = rng.random() < 0.2  # Nothing at the opening: the currency arrives during the session.
        holdings = [] if empty else [[f"{c}{n}", decimal(rng, 0, 300, 3), decimal(rng, 1, 500, 2), decimal(rng, 1, 500, 2)]
                                     for n in range(rng.randint(0, 3))]
        events = [["FLOW", decimal(rng, 100000, 200000, 2)]] if empty or rng.random() < 0.3 else []
        cash = "0" if empty else decimal(rng, 100000, 200000, 2)
        for h in holdings:
            if rng.random() < 0.7:
                units = decimal(rng, 1, 60, 3)
                size = units if rng.random() < 0.6 or D(units) > D(h[1]) else "-" + units
                events.append(["TRADE", h[0], size, decimal(rng, 1, 500, 2), decimal(rng, 0, 5, 2)])
            if rng.random() < 0.3:
                events.append(["INCOME", h[0], decimal(rng, 1, 90, 2)])
        for kind in ("FEE", "TAX", "INTEREST", "FLOW"):
            if rng.random() < 0.3:
                events.append([kind, decimal(rng, -90, -1, 2) if rng.random() < 0.7 else decimal(rng, 1, 90, 2)])
        book[c] = dict(cash=cash, holdings=holdings, events=events)
    rates = [{c: decimal(rng, 1, 2, 5) for c in currencies if c != quote_base} for _ in range(2)]
    for r in rates:
        if rng.random() < 0.3:
            r.pop(rng.choice(sorted(r)))
    return dict(base=base, quote_base=quote_base, book=book, rates=rates)


def convert(rng, case):
    """Conversions between two of its currencies. Their own source of chance leaves everything else as it was."""
    book = case["book"]
    for _ in range(rng.randint(0, 2) if len(book) > 1 else 0):
        paid, received = rng.sample(sorted(book), 2)
        book[paid]["events"].append(["EXCHANGE", "-" + decimal(rng, 1, 900, 2), decimal(rng, 0, 3, 2)])
        book[received]["events"].append(["EXCHANGE", decimal(rng, 1, 900, 2), "0"])


def cases(count=250):
    rng = random.Random(20250421)
    conversions = random.Random(8504)
    found = []
    while len(found) < count:
        case = generate(rng)
        convert(conversions, case)
        parsed = [{c: D(v) for c, v in r.items()} for r in case["rates"]]
        try:
            result, effects, holdings = calculate(case["book"], case["base"], case["quote_base"], *parsed)
        except Refused as e:
            case["refused"] = str(e)
        else:
            if result["opening"] <= 0 or result["closing"] <= 0:
                continue
            case["result"] = {k: format(v, "f") for k, v in result.items()}
            case["holdings"] = {i: [format(v, "f"), format(own, "f")] for i, (v, own, _) in holdings.items()}
            case["effects"] = {k: format(v, "f") for k, v in effects.items()}
        found.append(case)
    return found


if __name__ == "__main__":
    sys.stdout.write("[\n" + ",\n".join(json.dumps(c) for c in cases()) + "\n]\n")
