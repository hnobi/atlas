"""Offline two-close reference implementation. Monetary inputs are decimal strings."""
import json, sys
from datetime import date
from decimal import Decimal as D, getcontext
from pathlib import Path
getcontext().prec = 42
Z = D(0)

def check(ok, reason):
    if not ok:
        raise ValueError(reason)

def number(x):
    check(isinstance(x, str) and x.strip() == x and len(x) <= 35, "Expected decimal string")
    d = D(x)
    check(d.is_finite() and abs(d) < D("1e18") and d.as_tuple().exponent >= -12, "Invalid magnitude or scale")
    return d

def positive(x):
    d = number(x)
    check(d > 0, "Missing or nonpositive quote")
    return d

def money(x):
    return format(x, ".2f")

def run(b):
    check(date.fromisoformat(b["start"]) < date.fromisoformat(b["end"]), "Invalid interval")
    for key in ("book","market_source","ledger_source","control_source"):
        check(isinstance(b[key], str) and b[key].strip(), "Missing provenance")
    u,v = map(positive,b["usd_per_eur"])
    g,h = map(positive,b["gbp_per_eur"])
    x,y = g/u,h/v
    limit,eq,fx = map(number,(b["max_weight"],b["equity_shock"],b["usd_shock"]))
    check(0 < limit <= 1 and eq >= -1 and fx > -1,"Invalid policy")
    cash = start = number(b["opening_cash"])
    check(cash >= 0,"Negative opening cash")
    q, closes, reported, details = {}, {}, {}, {}
    move = trading = income = fees = flow = Z
    issues, seen = [], set()
    for a in b["assets"]:
        k = a["id"]
        check(isinstance(k,str) and k.strip() and k not in q,"Invalid or duplicate instrument")
        p,closes[k] = map(positive,a["prices"])
        q[k],reported[k] = number(a["opening_units"]),number(a["reported_units"])
        check(q[k] >= 0 and reported[k] >= 0,"Negative position")
        start += q[k]*p
        delta = q[k]*(closes[k]-p)
        move += delta
        details[k] = delta
    for e in b["events"]:
        i,t = e["id"],e["type"]
        check(isinstance(i,str) and i.strip() and i not in seen,"Duplicate or invalid event")
        seen.add(i)
        if t == "FLOW":
            amount = number(e["amount"])
            flow += amount
            cash += amount
        elif t == "TRADE":
            k = e["asset"]
            n,p,f = number(e["units"]),positive(e["price"]),number(e["fee"])
            check(k in q and n != 0 and f >= 0,"Invalid trade")
            q[k] += n
            check(q[k]>=0,"Short position")
            cash -= n*p+f
            fees += f
            trading += n*(closes[k]-p)
            details[k] += n*(closes[k]-p)-f
        elif t == "INCOME":
            k = e["asset"]
            a = positive(e["amount"])
            details[k] += a
            cash += a
            income += a
        else:
            raise ValueError("Unsupported event: "+str(t))
        check(cash>=0,"Unfunded event")
    if cash != number(b["reported_cash"]):
        issues.append({"kind":"CASH","expected":str(cash),"reported":b["reported_cash"]})
    for k in q:
        if q[k]!=reported[k]:
            issues.append({"kind":"UNITS","id":k,"expected":str(q[k]),"reported":str(reported[k])})
    assets = sum((q[k]*closes[k] for k in q),Z)
    end = cash+assets
    check(end > 0 and start > 0,"Positive NAV required")
    pnl = end*y-start*x-flow*y
    parts = dict(market=move*y,execution=trading*y,income=income*y,fees=-fees*y,currency=start*(y-x))
    residual = pnl-sum(parts.values())
    check(abs(residual)<D("0.000001"),"Unexplained P&L")
    holdings = {}
    for k in q:
        weight = q[k]*closes[k]/end
        holdings[k] = dict(units=str(q[k]),weight_pct=money(100*weight),local_drivers_gbp=money(details[k]*y))
        if weight>limit:
            issues.append(dict(kind="WEIGHT",id=k,limit_pct=money(100*limit),actual_pct=money(100*weight)))
    stressed = (cash+assets*(1+eq))*y*(1+fx)
    return dict(book=b["book"],end=b["end"],status="BLOCKED" if any(i["kind"]!="WEIGHT" for i in issues) else "READY_FOR_REVIEW",
        risk_status="PROVISIONAL" if any(i["kind"]!="WEIGHT" for i in issues) else ("BREACH" if issues else "CLEAR"),
        exceptions=issues,opening_gbp=money(start*x),closing_gbp=money(end*y),flow_gbp=money(flow*y),
        pnl_gbp=money(pnl),drivers_gbp={k:money(a) for k,a in parts.items()},
        residual_gbp=money(abs(residual)),holdings=holdings,stressed_gbp=money(stressed),
        scenario_change_gbp=money(stressed-end*y))

if __name__ == "__main__":
    try:
        result = run(json.loads(Path(sys.argv[1]).read_text(encoding="utf-8")))
    except (LookupError, ValueError, ArithmeticError, TypeError, OSError) as err:
        print(json.dumps({"status":"INVALID","reason":str(err)}))
        sys.exit(2)
    print(json.dumps(result,indent=2))
    sys.exit(int(result["status"]=="BLOCKED"))
