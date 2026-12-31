"""Runs infra/deploy.sh and the smoke test against a pretended Google Cloud with good and broken releases.

The pretended one knows only the commands and flags the script needs, as Google documents them, and keeps who sees which
release. It cannot show whether the real one grants the rights.
"""
import http.server
import json
import os
import pathlib
import ssl
import subprocess
import sys
import tempfile
import threading
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
OLD = "atlas-1"


def image(kind):
    return f"registry.example/atlas-{kind}@sha256:{'0' * 64}"


def gcloud(home, args):
    """What the program gcloud does. The kind of a release, in the name of its image, says how it is broken."""
    file = home / "state.json"
    s = json.loads(file.read_text())
    words = args[:next((i for i, a in enumerate(args) if a.startswith("--")), len(args))]
    line = " ".join(args)

    def flag(name):
        return args[args.index(name) + 1] if name in args else None

    def tag(name):
        return next((r for r, tags in s["tags"].items() if name in tags), None)

    def untag(name):
        for tags in s["tags"].values():
            if name in tags:
                tags.remove(name)

    def allowed(*names):
        unknown = {a for a in args if a.startswith("--")} - {"--region", "--quiet", *names}
        if unknown:
            sys.exit(f"unknown flags {unknown}")

    if not line.startswith("sql "):
        assert flag("--region") == "europe-west2", line
    failed = False
    if words[:3] == ["run", "services", "describe"]:
        allowed("--format")
        traffic = [{"revisionName": r, "percent": p} for r, p in s["traffic"].items() if p]
        traffic += [{"revisionName": r, "tag": t, "url": s["sites"]["candidate"]} for r, tags in s["tags"].items() for t in tags]
        print(json.dumps({"status": {"url": s["sites"]["people"], "traffic": traffic}}))
        return
    if words[:3] == ["sql", "backups", "create"]:
        allowed("--instance", "--description")
        failed = s["backup_fails"]
    elif words[:3] == ["run", "jobs", "update"]:
        allowed("--image")
        s["jobs"][words[3]] = flag("--image")
    elif words[:3] == ["run", "jobs", "execute"]:
        allowed("--wait")
        assert "--wait" in args, "Otherwise nobody hears of a failure"
        broken = {"atlas-migrate": "migration", "atlas-check": "figures"}[words[3]]
        failed = broken in s["jobs"][words[3]]
    elif words[:2] == ["run", "deploy"]:
        allowed("--image", "--no-traffic", "--tag")
        new = f"atlas-{len(s['revisions']) + 1}"
        s["revisions"][new] = flag("--image")
        s["tags"].setdefault(new, [])
        if "--no-traffic" not in args:
            s["traffic"] = {new: 100}
        untag(flag("--tag"))
        s["tags"][new].append(flag("--tag"))
        failed = "start" in flag("--image")
    elif words[:3] == ["run", "services", "update-traffic"]:
        allowed("--to-revisions", "--to-tags", "--update-tags", "--remove-tags")
        if flag("--to-revisions"):
            name, percent = flag("--to-revisions").split("=")
            assert name in s["revisions"], name
            s["traffic"] = {name: int(percent)}
        if flag("--to-tags"):
            name, percent = flag("--to-tags").split("=")
            s["traffic"] = {tag(name): int(percent)}
        if flag("--update-tags"):
            name, revision = flag("--update-tags").split("=")
            untag(name)
            s["tags"].setdefault(revision, []).append(name)
        if flag("--remove-tags"):
            untag(flag("--remove-tags"))
    else:
        sys.exit(f"unknown command {line}")
    s["log"].append([" ".join(words), s["traffic"]])
    file.write_text(json.dumps(s))
    sys.exit(1 if failed else 0)


class Deploy(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.folder = tempfile.TemporaryDirectory()
        cls.home = home = pathlib.Path(cls.folder.name)
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-keyout", home / "key",
                        "-out", home / "cert", "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost"],
                       check=True, capture_output=True)
        program = home / "gcloud"
        program.write_text(f"#!/bin/sh\nexec '{sys.executable}' '{__file__}' '{home}' \"$@\"\n")
        program.chmod(0o755)
        cls.sites = {who: cls.serve(who) for who in ("people", "candidate")}

    @classmethod
    def serve(cls, who):
        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                s = json.loads((cls.home / "state.json").read_text())
                seen = (next(iter(s["traffic"])) if who == "people"
                        else next(r for r, tags in s["tags"].items() if "candidate" in tags))
                broken = s["revisions"][seen]
                here = cls.sites[who]
                status, headers, body = 200, {"Strict-Transport-Security": "max-age=1"}, "<title>Atlas</title>"
                if self.path == "/v1/me" and "open" not in broken:
                    status, body = 401, "SIGN_IN_REQUIRED"
                elif self.path == "/" and ("page" in broken or "people" in broken and who == "people"):
                    body = "Error"
                elif self.path.startswith("/oauth2"):
                    status = 302
                    headers = {"Location": f"https://login.example/?redirect_uri={here}/login/oauth2/code/atlas",
                               "Set-Cookie": "JSESSIONID=1; Path=/; Secure; HttpOnly"}
                self.send_response(status)
                for h in headers.items():
                    self.send_header(*h)
                self.end_headers()
                self.wfile.write(body.encode())

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(cls.home / "cert", cls.home / "key")
        server.socket = tls.wrap_socket(server.socket, server_side=True)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cls.addClassCleanup(server.server_close)
        cls.addClassCleanup(server.shutdown)
        return f"https://localhost:{server.server_port}"

    @classmethod
    def tearDownClass(cls):
        cls.folder.cleanup()

    def setUp(self):
        self.write(revisions={OLD: image("old")}, traffic={OLD: 100}, tags={}, log=[], backup_fails=False,
                   jobs={f"atlas-{j}": image("old") for j in ("migrate", "check", "command", "example")})

    def write(self, **changes):
        file = self.home / "state.json"
        state = json.loads(file.read_text()) if file.exists() else {}
        file.write_text(json.dumps({**state, "sites": self.sites, **changes}))

    def state(self):
        return json.loads((self.home / "state.json").read_text())

    def run_it(self, *command):
        env = {**os.environ, "PATH": f"{self.home}:{os.environ['PATH']}", "CURL_OPTIONS": f"--cacert {self.home}/cert"}
        env.pop("ATLAS_REGION", None)
        return subprocess.run(command, cwd=ROOT, env=env, capture_output=True, text=True, timeout=60)

    def deploy(self, kind):
        return self.run_it("infra/deploy.sh", image(kind))

    def stays(self, kind, last):
        """The release is refused at this step, and nobody has ever seen it."""
        r = self.deploy(kind)
        s = self.state()
        self.assertNotEqual(0, r.returncode, r.stdout)
        self.assertIn(f"NOT RELEASED. People should see {OLD}", r.stdout)
        self.assertEqual([], [step for step, traffic in s["log"] if traffic != {OLD: 100}])
        self.assertEqual(last, s["log"][-1][0])
        self.assertEqual([], [t for tags in s["tags"].values() for t in tags], "A broken release can still be reached")
        self.assertEqual(image("old"), s["jobs"]["atlas-command"])
        return s

    def test_a_good_release_is_seen_only_after_every_check(self):
        r = self.deploy("good")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        s = self.state()
        self.assertEqual(
            ["sql backups create", "run jobs update atlas-migrate", "run jobs execute atlas-migrate",
             "run jobs update atlas-check", "run jobs execute atlas-check", "run deploy atlas",
             "run services update-traffic atlas", "run services update-traffic atlas",
             "run jobs update atlas-command", "run jobs update atlas-example"],
            [step for step, _ in s["log"]])
        self.assertEqual([{OLD: 100}] * 6 + [{"atlas-2": 100}] * 4, [traffic for _, traffic in s["log"]])
        self.assertEqual({OLD: ["previous"], "atlas-2": []}, s["tags"])
        self.assertEqual({image("good")}, set(s["jobs"].values()))

    def test_a_failed_backup_stops_before_anything_changes(self):
        self.write(backup_fails=True)
        self.assertEqual(image("old"), self.stays("good", "sql backups create")["jobs"]["atlas-migrate"])

    def test_a_failed_migration_starts_nothing(self):
        self.assertEqual([OLD], list(self.stays("migration", "run jobs execute atlas-migrate")["revisions"]))

    def test_a_release_that_calculates_differently_never_starts(self):
        self.assertEqual([OLD], list(self.stays("figures", "run jobs execute atlas-check")["revisions"]))

    def test_a_release_that_does_not_start_is_never_seen(self):
        self.stays("start", "run services update-traffic atlas")

    def test_a_release_without_its_page_is_never_seen(self):
        self.stays("page", "run services update-traffic atlas")

    def test_a_release_that_answers_strangers_is_never_seen(self):
        self.stays("open", "run services update-traffic atlas")

    def test_people_return_if_it_breaks_only_for_them(self):
        r = self.deploy("people")
        s = self.state()
        self.assertNotEqual(0, r.returncode)
        self.assertIn({"atlas-2": 100}, [traffic for _, traffic in s["log"]])
        self.assertEqual({OLD: 100}, s["traffic"])
        self.assertEqual({"atlas-2": []}, s["tags"])

    def test_one_command_goes_back_and_the_next_release_still_works(self):
        said = self.deploy("good").stdout.strip().split("To go back: ")[1]
        self.assertEqual(0, self.run_it(*said.split()).returncode)
        self.assertEqual({OLD: 100}, self.state()["traffic"])
        self.assertEqual(0, self.deploy("better").returncode)
        s = self.state()
        self.assertEqual({"atlas-3": 100}, s["traffic"])
        self.assertEqual({OLD: ["previous"], "atlas-2": [], "atlas-3": []}, s["tags"])

    def test_a_failed_release_does_not_change_where_going_back_leads(self):
        self.deploy("good")
        self.deploy("page")
        s = self.state()
        self.assertEqual({"atlas-2": 100}, s["traffic"])
        self.assertEqual(["previous"], s["tags"][OLD])

    def test_unclear_requests_change_nothing(self):
        self.assertEqual(2, self.run_it("infra/deploy.sh", "registry.example/atlas:latest").returncode)
        self.write(revisions={OLD: image("old"), "atlas-2": image("good")}, traffic={OLD: 50, "atlas-2": 50})
        r = self.deploy("good")
        self.assertNotEqual(0, r.returncode)
        self.assertIn("The traffic is split", r.stderr)
        self.assertEqual([], self.state()["log"])


if __name__ == "__main__":
    gcloud(pathlib.Path(sys.argv[1]), sys.argv[2:])
