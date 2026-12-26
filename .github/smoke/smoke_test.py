#!/usr/bin/env python3
"""Starts a backend image the way production does and uses its main functions once.

    python .github/smoke/smoke_test.py <image> [--dump <file.sql>]

With --dump it starts from a copy of a real database (mariadb-dump of the wildrovers database) instead
of an empty one and applies the migrations to it. The file is only read; the copy lives in memory and is
removed at the end. Mails and webhooks are not sent. If the events topic is not number 1, set EVENTS_FORUM_TOPIC_ID.

The unit tests run on the JVM with H2. This covers what they cannot: the native executable, MariaDB,
schema validation, the SQL files in migrations/ on an empty database (each one twice), the rights
documented in migrations/README.md, and docker-compose.yml with only the required settings.

Needs Docker with Compose, Python 3.9+ and openssl. Everything it creates is removed at the end.
"""
import argparse
import base64
import json
import os
import re
import secrets
import shutil
import subprocess
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timedelta
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
MARIADB_IMAGE = "mariadb:12.3"
PROJECT = "wrw-smoke-" + secrets.token_hex(3)
DB = PROJECT + "-mariadb"
NETWORKS = (PROJECT + "-db", PROJECT + "-proxy")      # external in docker-compose.yml, so created here
ORIGIN = "https://wild-rovers.example"
CLIENT_IP = "203.0.113.7"
START_TIMEOUT = 90
# A 64x48 JPEG. Decoding and encoding it needs the native AWT/ImageIO libraries.
JPEG = base64.b64decode("""\
/9j/4AAQSkZJRgABAQEAYABgAAD/2wBDABQODxIPDRQSERIXFhQYHzMhHxwcHz8tLyUzSkFOTUlBSEZSXHZkUldvWEZIZoxob3p9hIWET2ORm4
+AmnaBhH//2wBDARYXFx8bHzwhITx/VEhUf39/f39/f39/f39/f39/f39/f39/f39/f39/f39/f39/f39/f39/f39/f39/f39/f3//wAARCAAw
AEADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhBy
JxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKT
lJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAA
AAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRom
JygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExc
bHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwCOiinxRmVwo/P0rzW7ashJt2QyitGO3jRcbQx7kinGGMjGxfyr
B112OpYWVtzMoqxcW/ljep+XPT0qvW0ZKSujnnBwdmFFFFUSFXrJcRlsck1Rq7ZMNjL3zmsa3wG+Ht7Qs0UUVxHoiEBgQeh4rKrVdgilj0FZVd
WH6nFit0FFFFdJyBTkco4ZeoptFLcE7aovR3aFfn+U/SnG6ix97P4Gs+isXQidCxM0iaecy8YwoPFQ0UVqkoqyMJScndhRRRVCP//Z""")


def run(*args, stdin=None, env=None, check=True):
    result = subprocess.run(args, input=stdin, capture_output=True, env=env, cwd=REPO)
    if check and result.returncode:
        raise SystemExit(f"{' '.join(args[:6])} ... failed:\n{result.stdout.decode(errors='replace')}"
                         f"{result.stderr.decode(errors='replace')}")
    return result.stdout.decode("utf-8", errors="replace")


def sql(statement, user="root", password="", database="wildrovers"):
    data = statement if isinstance(statement, bytes) else statement.encode()
    return run("docker", "exec", "-i", "-e", "MYSQL_PWD=" + password, DB, "mariadb", "-h127.0.0.1", "-u" + user,
               "--default-character-set=utf8mb4", "--skip-column-names", *([database] if database else []),
               stdin=data)


class Client:
    """One browser: keeps the session cookies and sends what the frontend sends."""

    def __init__(self, base):
        self.base, self.cookies = base, {}

    def call(self, method, path, body=None, expect=200, headers=None, raw=False, **query):
        url = path if path.startswith("http") else self.base + path
        if query:
            url += "?" + urllib.parse.urlencode(query, doseq=True)
        request = urllib.request.Request(url, method=method)
        request.add_header("Origin", ORIGIN)
        request.add_header("X-Requested-With", "XMLHttpRequest")
        request.add_header("X-Forwarded-For", CLIENT_IP)
        for name, value in (headers or {}).items():
            request.add_header(name, value)
        if self.cookies:
            request.add_header("Cookie", "; ".join(f"{k}={v}" for k, v in self.cookies.items()))
        if isinstance(body, bytes):
            request.data = body
        elif body is not None:
            request.data = json.dumps(body).encode()
            request.add_header("Content-Type", "application/json")
        try:
            response = urllib.request.urlopen(request, timeout=30)
        except urllib.error.HTTPError as error:
            response = error
        content = response.read()
        allowed = expect if isinstance(expect, tuple) else (expect,)
        if response.status not in allowed:
            raise SystemExit(f"{method} {path}: HTTP {response.status}, expected {expect}\n"
                             + content[:500].decode(errors="replace"))
        for cookie in response.headers.get_all("Set-Cookie") or []:
            name, _, value = cookie.split(";")[0].partition("=")
            self.cookies[name] = value
        if raw:
            return response, content
        try:
            return json.loads(content)
        except ValueError:
            return content.decode(errors="replace")

    def upload(self, path, name, data, content_type):
        boundary = secrets.token_hex(16)
        body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{name}"\r\n'
                f"Content-Type: {content_type}\r\n\r\n").encode() + data + f"\r\n--{boundary}--\r\n".encode()
        return self.call("POST", path, body, expect=(200, 201),
                         headers={"Content-Type": "multipart/form-data; boundary=" + boundary})


def check(condition, message):
    if not condition:
        raise SystemExit("Check failed: " + message)


def step(text):
    print("- " + text, flush=True)


def start_database(root, app, migrate, dump):
    step(f"MariaDB with the migrations on {'the given dump' if dump else 'an empty database'}, each file twice")
    for network in NETWORKS:
        run("docker", "network", "create", network)
    run("docker", "run", "-d", "--name", DB, "--network", NETWORKS[0], "--tmpfs", "/var/lib/mysql",
        "-e", "MARIADB_ROOT_PASSWORD=" + root, MARIADB_IMAGE)
    for _ in range(60):
        if "1" in run("docker", "exec", "-e", "MYSQL_PWD=" + root, DB, "mariadb", "-h127.0.0.1", "-uroot",
                      "-Ne", "SELECT 1", check=False):
            break
        time.sleep(1)
    else:
        raise SystemExit("MariaDB did not start")
    # The statements of migrations/README.md, so that the documented rights are the tested ones.
    readme = (REPO / "migrations/README.md").read_text(encoding="utf-8")
    setup = re.search(r"```sql\n(CREATE DATABASE.*?)```", readme, re.S).group(1)
    sql(setup.replace("<migration password>", migrate).replace("<backend password>", app), "root", root, None)
    files = sorted((REPO / "migrations").glob("*.sql"), key=lambda file: file.name)
    if dump:
        sql(dump.read_bytes(), "root", root)
        files = [file for file in files if not file.name.endswith("_baseline.sql")]
    for _ in range(2):
        for file in files:
            sql(file.read_bytes(), "wildrovers_migration", migrate)
    # A dump may have sign-up switched off, and members' webhooks must not be called.
    sql("UPDATE APP_SETTINGS SET signupEnabled = 1; DELETE FROM USER_WEBHOOK", "root", root)


def compose(env, *args, check=True):
    return run("docker", "compose", "-p", PROJECT, "-f", "docker-compose.yml",
               "-f", ".github/smoke/docker-compose.smoke.yml", "--env-file", str(env), *args, check=check)


def write_settings(work, image, app):
    """Only what .env.example calls required, so that every documented default is used."""
    keys = work / "keys"
    keys.mkdir()
    run("openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048", "-out", str(keys / "privateKey.pem"))
    run("openssl", "pkey", "-in", str(keys / "privateKey.pem"), "-pubout", "-out", str(keys / "publicKey.pem"))
    work.chmod(0o755)      # the container reads the keys as user 185
    keys.chmod(0o755)
    for file in keys.iterdir():
        file.chmod(0o644)
    settings = {
        "SMOKE_IMAGE": image, "SMOKE_PROJECT": PROJECT, "BACKEND_VERSION": "smoke", "FRONTEND_VERSION": "smoke",
        "SQL_URL": f"jdbc:mariadb://{DB}:3306/wildrovers", "SQL_USER": "wildrovers", "SQL_PASSWORD": app,
        "JWT_KEYS_DIR": keys.as_posix(),
        "AUTHENTIK_AUTH_SERVER_URL": "http://localhost:9/application/o/wildrovers/",   # nobody listens there
        "AUTHENTIK_CLIENT_ID": "smoke", "AUTHENTIK_CLIENT_SECRET": secrets.token_hex(16),
        "VITE_OIDC_CLIENT_ID": "smoke-frontend", "VITE_OIDC_REDIRECT_URI": ORIGIN + "/Login",
        "NOTIFICATION_WEBHOOK_ENCRYPTION_KEY": secrets.token_hex(24),
        "FORUM_IMAGE_SIGNING_KEY": secrets.token_hex(24), "AUTH_SESSION_ENCRYPTION_KEY": secrets.token_hex(24),
        "APP_BASE_URL": "https://api.wild-rovers.example", "APP_FRONTEND_URL": ORIGIN, "CORS_ORIGINS": ORIGIN,
        "MAILER_MOCK": "true", "MAILER_FROM": "smoke@example.invalid", "MAILER_HOST": "localhost", "MAILER_PORT": "587",
        "MAILER_USERNAME": "smoke", "MAILER_PASSWORD": "smoke", "MAILER_AUTH_METHODS": "PLAIN LOGIN",
        "OTEL_DISABLED": "true",
    }
    env = work / "smoke.env"
    env.write_text("".join(f"{k}={v}\n" for k, v in settings.items()), encoding="utf-8")
    return env


def start_backend(env):
    step("Backend through docker-compose.yml with the required settings only")
    compose(env, "up", "-d", "--no-deps", "backend")
    port = run("docker", "port", PROJECT + "-backend", "8080").split(":")[-1].strip()
    client = Client("http://127.0.0.1:" + port)
    deadline = time.monotonic() + START_TIMEOUT
    while True:
        try:
            print("  started, version " + client.call("GET", "/version")["version"])
            return client.base
        except (OSError, ValueError):
            running = run("docker", "inspect", "-f", "{{.State.Running}}", PROJECT + "-backend").strip()
            if running != "true" or time.monotonic() > deadline:
                raise SystemExit("The backend did not start")
            time.sleep(1)


def use_backend(base, root, dump):
    def root_sql(statement):
        return sql(statement, "root", root).strip()

    step("Sign-up, login, forwarded address")
    password = "smoke-" + secrets.token_hex(8)
    users = {}
    for name, role in (("smokeadmin", "Admin"), ("smokemember", "Mitglied")):
        Client(base).call("PUT", "/user", {"userName": name, "email": name + "@example.invalid", "password": password,
                                           "firstName": "Smoke", "lastName": role}, expect=201)
        # The code went to a mocked mail; confirm the account and give it its role directly.
        root_sql(f"UPDATE `USER` SET isActive = 1, role = '{role}' WHERE userName = '{name}'; UPDATE SECRET SET isVerifyed = 1")
        users[role] = Client(base)
        # The first entry is what a client could send itself; the reverse proxy appends the real address.
        users[role].call("POST", "/auth/login", {"userName": name, "password": password},
                         headers={"X-Forwarded-For": f"198.51.100.1, {CLIENT_IP}"})
    admin, member = users["Admin"], users["Mitglied"]
    check(member.call("GET", "/user/me")["userName"] == "smokemember", "/user/me shows the signed-in member")
    member.call("POST", "/auth/refresh")
    address = root_sql("SELECT lastLoginIp FROM `USER` WHERE userName = 'smokemember'")
    check(address == CLIENT_IP, f"the login is recorded with the proxy's address entry, got {address}")

    step("Forum: category, topic, image upload, post, answer, vote, search")
    admin.call("PUT", "/forum/category", {"category": "Smoke", "visibility": "Besucher"}, expect=201)
    category = admin.call("GET", "/forum/category", category="Smoke")[0]["id"]
    admin.call("PUT", "/forum/topic", {"topic": "Smoke-Thema"}, expect=201, category=category)
    topic = admin.call("GET", "/forum/topic", category=category)[0]["id"]
    image = member.upload("/forum/img/upload", "bild.jpg", JPEG, "image/jpeg")
    member.call("PUT", "/forum/post", {"title": "Grillabend & Zelten", "content": f'<p>Gaskocher</p><img src="{image["url"]}">'},
                expect=201, topic=topic)
    post_id = member.call("GET", "/forum/post", topic=topic)[0]["id"]
    post = member.call("GET", "/forum/post", post=post_id)[0]
    source = re.search(r'src="([^"]+)"', post["content"]).group(1).replace("&amp;", "&")
    picture = urllib.parse.urlsplit(source)
    response, content = member.call("GET", f"{picture.path}?{picture.query}", raw=True)
    check(response.headers["Content-Type"].startswith("image/") and len(content) > 100, "the image in the post is served")
    admin.call("PUT", "/forum/answer", {"content": "<p>Ich bringe Holzkohle mit.</p>"}, expect=201, post=post["id"])
    member.call("POST", "/forum/post/vote", expect=200, post=post["id"], type="like")
    for word in ("gaskocher", "holzkohle"):
        check(member.call("GET", "/forum/search", q=word), f"the search finds '{word}'")

    step("Poll and collective order")
    poll = member.call("POST", "/forum/poll/create", {"question": "Wohin?", "options": [{"optionText": "Harz"}, {"optionText": "Eifel"}]},
                       expect=201, post=post["id"])
    option = poll["options"][0]["id"]
    admin.call("POST", "/forum/poll/vote", poll=poll["id"], option=option)
    check(admin.call("GET", "/forum/poll/myVotes", poll=poll["id"]) == [option], "the vote is stored")
    member.call("POST", "/forum/order/create", {"title": "Hoodies", "items": [{"name": "Hoodie M", "price": "35.5"}]},
                expect=201, post=post["id"])

    step("Event: creation, RSVP, packing list")
    start = (datetime.now() + timedelta(days=30)).replace(microsecond=0)
    check(dump or topic == 1, f"the first topic of a new database has id 1 (EVENTS_FORUM_TOPIC_ID), got {topic}")
    event = member.call("POST", "/event", {"title": "Smoke-Lager", "location": "Waldplatz", "description": "<p>Test</p>",
                                           "eventDate": start.isoformat()}, expect=201)["id"]
    member.call("POST", f"/event/{event}/attendance", {"status": "YES"})
    attendances = member.call("GET", f"/event/{event}")["attendances"]
    check([a["status"] for a in attendances] == ["YES"], "the RSVP is stored")
    template = member.call("POST", "/packing/templates", {"name": "Lager", "items": [
        {"name": "Generator", "quantity": 1, "shared": True}, {"name": "Schlafsack", "quantity": 1, "shared": False}]})["id"]
    packing = member.call("POST", f"/packing/events/{event}", {"templateId": template})
    item = next(i["id"] for i in packing["lists"][0]["items"] if i["shared"])
    packing = member.call("PUT", f"/packing/events/{event}/items/{item}", {"quantity": 1, "packedQuantity": 1, "fromInventory": False})
    check(packing["lists"][0]["items"], "the packing list is returned")

    step("Teamkasse, photo, and one read of every other area")
    admin.call("POST", "/treasury", {"direction": "OUT", "account": "BANK", "amount": 42.5, "date": datetime.now().date().isoformat(),
                                     "category": "INVESTMENT", "description": "Zelt", "directPayment": True, "partyName": "Shop"},
               expect=(200, 201))
    member.upload("/user/me/photo", "ich.jpg", JPEG, "image/jpeg")
    for path in ("/treasury", "/rules/current", "/rules/versions", "/gallery", "/user/me/notifications", "/user/members",
                 f"/event?year={start.year}", "/event/upcoming", "/event/years", "/packing/inventory", "/packing/assemblies"):
        member.call("GET", path)
    for path in ("/user/page", "/user/forum-activity", "/user/signup-status"):
        admin.call("GET", path)

    step("Login limit with forged X-Forwarded-For entries")
    codes = []
    for n in range(12):
        response, _ = Client(base).call("POST", "/auth/login", {"userName": f"nobody{n}", "password": "wrong-password"},
                                        expect=(401, 404, 429), raw=True,
                                        headers={"X-Forwarded-For": f"198.51.100.{n + 10}, 203.0.113.99"})
        codes.append(response.status)
    check(codes[0] != 429 and codes[-1] == 429, f"forged addresses must not get around the login limit, got {codes}")
    member.call("POST", "/auth/logout", expect=(200, 204))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("image")
    parser.add_argument("--dump", type=lambda name: Path(name).resolve(strict=True))
    options = parser.parse_args()
    root, app, migrate = (secrets.token_hex(12) for _ in range(3))
    work = Path(tempfile.mkdtemp(prefix="wrw-smoke-"))
    env, passed = None, False
    try:
        env = write_settings(work, options.image, app)
        start_database(root, app, migrate, options.dump)
        use_backend(start_backend(env), root, options.dump)
        errors = [line for line in run("docker", "logs", PROJECT + "-backend").splitlines() if " ERROR " in line
                  and "OidcProviderClientImpl" not in line]     # no Authentik here
        check(not errors, "errors in the backend log:\n" + "\n".join(errors[:10]))
        passed = True
        print("Smoke test passed")
    finally:
        if env and not passed:
            logs = subprocess.run(["docker", "logs", PROJECT + "-backend"], capture_output=True)
            lines = (logs.stdout + logs.stderr).decode(errors="replace").splitlines()
            lines = [line for line in lines if not re.match(r"\s+(at |\.\.\. )", line)]     # stack frames
            print("--- backend log ---\n" + "\n".join(lines[-80:]), flush=True)
        if env:
            compose(env, "down", "--volumes", "--timeout", "5", check=False)
        run("docker", "rm", "-f", DB, check=False)
        run("docker", "network", "rm", *NETWORKS, check=False)
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    main()
