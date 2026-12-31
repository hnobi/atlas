"""Decides whether the findings of the scanner stop a build.

Usage: findings.py <accepted.json> <result folder>...

A folder holds what Grype wrote: matches.json, and contents.json with everything it recognised. High and critical
findings stop the build. One without a fix can be accepted for a while, with a reason. Once there is a fix, or the
time is over, it stops the build again.
"""
import datetime
import json
import pathlib
import sys

SERIOUS = {"High", "Critical"}
LONGEST = datetime.timedelta(days=90)


def problems(matches, accepted, today):
    """Returns why the build must stop, one line each, sorted."""
    found = []
    until = {}
    for entry in accepted:
        name = f"{entry.get('id')} in {entry.get('package')}"
        if set(entry) != {"id", "package", "reason", "expires"} or not str(entry["reason"]).strip():
            found.append(f"The exception for {name} needs exactly id, package, reason and expires")
            continue
        expires = datetime.date.fromisoformat(entry["expires"])
        if expires - today > LONGEST:
            found.append(f"The exception for {name} is longer than {LONGEST.days} days")
        until[entry["id"], entry["package"]] = expires
    for match in matches:
        finding, package = match["vulnerability"], match["artifact"]
        if finding["severity"] not in SERIOUS:
            continue
        name = f"{finding['severity']} {finding['id']} in {package['name']} {package['version']}"
        fixes = finding["fix"]["versions"]
        expires = until.get((finding["id"], package["name"]))
        if fixes:
            found.append(f"{name}: fixed in {', '.join(fixes)}")
        elif expires is None:
            found.append(f"{name}: no fix yet. Record why it is acceptable and until when, or remove the package")
        elif expires < today:
            found.append(f"{name}: its exception ended on {expires}")
    return sorted(set(found))


def main(accepted, folders):
    stop = []
    exceptions = json.loads(pathlib.Path(accepted).read_text())
    matches = []
    for folder in map(pathlib.Path, folders):
        # A scanner that recognised nothing has found nothing, which must not look like a clean result.
        contents = json.loads((folder / "contents.json").read_text()).get("components", [])
        names = {c["name"] for c in contents if c["type"] == "library"}
        print(f"{folder.name}: {len(names)} packages")
        expected = (folder / "expected.txt").read_text().split()
        stop += [f"{folder.name}: {name} was not recognised, so the scan is incomplete" for name in expected if name not in names]
        matches += json.loads((folder / "matches.json").read_text())["matches"]
    stop += problems(matches, exceptions, datetime.datetime.now(datetime.timezone.utc).date())
    current = {(m["vulnerability"]["id"], m["artifact"]["name"]) for m in matches}
    for entry in exceptions:
        if (entry.get("id"), entry.get("package")) not in current:
            print(f"No longer found, remove the exception: {entry.get('id')} in {entry.get('package')}")
    print("\n".join(stop) or "No serious finding without an exception")
    return 1 if stop else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2:]))
