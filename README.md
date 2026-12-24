# WildRovers Backend

This project uses Quarkus, the Supersonic Subatomic Java Framework.

If you want to learn more about Quarkus, please visit its website: https://quarkus.io/ .

## Build requirements

Use JDK 25 and the checked-in Maven wrapper (`./mvnw` or `mvnw.cmd` on Windows).
The wrapper pins Maven 3.9.16, whose bundled libraries avoid the deprecated
`sun.misc.Unsafe` calls made by Maven 3.9.9 on this JDK. `.mvn/jvm.config`
enables native access for Maven's Jansi console library, including when Quarkus
launches the wrapper as a subprocess in dev mode.

## Running the application in dev mode

You can run your application in dev mode that enables live coding using:
```shell script
./mvnw compile quarkus:dev
```

Dev mode signs login tokens with the key pair in `src/dev/resources/` (`devPrivateKey.pem`,
`devPublicKey.pem`). Dev configuration reads these files directly from the checkout;
neither JVM nor native packaged artifacts contain the development keys. Tests use their
own key pair from `src/test/resources`.

> **_NOTE:_**  Quarkus now ships with a Dev UI, which is available in dev mode only at http://localhost:8080/q/dev/.

## Packaging and running the application

The application can be packaged using:
```shell script
./mvnw package
```
It produces the `quarkus-run.jar` file in the `target/quarkus-app/` directory.
Be aware that it’s not an _über-jar_ as the dependencies are copied into the `target/quarkus-app/lib/` directory.

The application is now runnable using `java -jar target/quarkus-app/quarkus-run.jar`.

## Creating a native executable

You can create a native executable using:
```shell script
./mvnw package -Pnative
```

Or, if you don't have GraalVM installed, you can run the native executable build in a container using:
```shell script
./mvnw package -Pnative -Dquarkus.native.container-build=true
```

You can then execute your native executable with: `./target/getting-started-1.0.0-SNAPSHOT-runner`

If you want to learn more about building native executables, please consult https://quarkus.io/guides/maven-tooling.html.

## Running the tests

`./mvnw test` runs on H2 and needs no Docker. To run the same tests on MariaDB, as in production and
including the full-text search, start an empty throwaway server first:

```shell
docker run -d --rm --name wrw-test-db -e MARIADB_ROOT_PASSWORD=test -e MARIADB_DATABASE=wildrovers_test -p 127.0.0.1:33099:3306 mariadb:12.3 --character-set-server=utf8mb4
./mvnw test "-Dquarkus.test.profile=test,mariadb"
docker stop wrw-test-db
```

The tests drop and create the schema: never point them at a database that holds real data.
`MARIADB_TEST_HOST` (`host:port`) and `MARIADB_TEST_DB` select another server or database.

## Building the Docker image

The backend ships only as a native executable. From the backend root, build the
executable and package it, which is what the release CI does:

```shell
./mvnw package -Pnative -DskipTests -Dquarkus.native.container-build=true
docker build -f src/main/docker/Dockerfile.native -t wildrovers-backend .
```

Only Docker and a JDK 25 for Maven are required locally. The container build
uses the UBI 9 Mandrel builder configured in the `native` profile, so the
executable links against the same glibc as the UBI 9 runtime image. That image
runs the executable as user 185 and includes the AWT/ImageIO libraries generated
next to it in `target/`, which image uploads need. Supply the same runtime
environment and mounts as `docker-compose.yml`, including `/work/uploads` and
keys. Logs are not written to a file: they go to the console and, with OTel enabled,
to OpenObserve.

Native compilation needs several GB of memory; set the native-image heap with
`-Dquarkus.native.native-image-xmx=6g` if the default is too small.

To build without a local JDK, `src/main/docker/Dockerfile.native-multistage`
compiles and packages in one Docker build, using its own source allowlist in
`Dockerfile.native-multistage.dockerignore` so local credentials stay out of the
build context:

```shell
docker build -f src/main/docker/Dockerfile.native-multistage -t wildrovers-backend .
```

The GitHub Actions workflow `.github/workflows/build-native.yml` builds the
native executable and publishes the Linux AMD64 image when a tag points to a
commit on `master`, as `ghcr.io/voxel07/wildrovers-backend:<tag>` and
`ghcr.io/voxel07/wildrovers-backend:latest`. A tag on any other commit fails the
workflow.

Before publishing, the workflow starts the image once (`.github/smoke/smoke_test.py`):
MariaDB with a database built from `migrations/`, the environment of
`docker-compose.yml`, then sign-up, login, forum, search, poll, order, event,
packing list, Teamkasse and image uploads. It runs locally too and takes about
half a minute (Docker, Python 3 and openssl needed):

```shell
python .github/smoke/smoke_test.py wildrovers-backend
```

## Database

Production never changes the schema itself. How to set up a new database, which
rights the two database users need and in which order the SQL files are applied is
described in [migrations/README.md](migrations/README.md).

## DIY Calendar

Apply `migrations/2026-12-02_diy_calendar.sql` followed by
`migrations/2026-12-02_diy_calendar_target.sql` before deploying the backend.
Set `DIY_CALENDAR_URL` to the DIY Calendar origin reachable from the backend.
In DIY Calendar, open **Calendars**, choose **API token** on the target
calendar, and copy its ID into `DIY_CALENDAR_ID` and its token into
`DIY_CALENDAR_TOKEN`. The instance's admin token also works. The default ID is `shared`.
Leave the URL and token empty to run without calendar sync.

The first sync also publishes upcoming Wild Rovers events. Changing the
target applies to new calendar links. Already linked events still use their
original calendar and require a credential with access to it. An admin token
can access both calendars. Edits flow from Wild Rovers to DIY Calendar.

## Security configuration

* **Database user.** Run the backend as a dedicated database user that only has
  `SELECT, INSERT, UPDATE, DELETE` on the application database, not as `root`. A second user applies the SQL
  files by hand; [migrations/README.md](migrations/README.md) lists the statements for both.
* **Reverse proxy.** The limits per address (logins, sign-ups, password resets) and the recorded login address
  need the real client address. The backend takes it from `X-Forwarded-For`, but only when the request comes
  from a proxy in `TRUSTED_PROXIES` (default: private networks), and only the entry your own proxy added:
  `TRUSTED_PROXY_COUNT` is 1 with one reverse proxy and 2 with a CDN in front of it. To check it, log in and
  compare `USER.lastLoginIp` with your own public address. Too low a count makes all visitors share one address
  and its limits; too high a count lets clients choose their address.
* **Keys.** In production `AUTH_SESSION_ENCRYPTION_KEY`, `NOTIFICATION_WEBHOOK_ENCRYPTION_KEY` and
  `FORUM_IMAGE_SIGNING_KEY` must each be at least 32 characters and must not be a placeholder from
  `.env.example`; otherwise the backend refuses to start. Generate them with `openssl rand -base64 48`.
* **Authentik e-mail auto-linking.** `APP_OIDC_AUTO_LINK_BY_EMAIL` (default `true`) lets a first Authentik
  login take over an unlinked local account with the same e-mail address. Keep it `true` **only if Authentik
  verifies e-mail addresses** (no self-service e-mail change, no unverified enrollment); otherwise set it to
  `false`: such a login is then refused with 409 and the user has to sign in with the password and ask the
  board to link the account.
* **SMTP.** In production a blank or unset `MAILER_START_TLS` means `REQUIRED`, unless `MAILER_SSL` or
  `MAILER_TLS` is `true` (the connection is then encrypted from the start).
* **Logins and mail.** Only failed password logins count towards the limit (10 per account and client address,
  50 per account across all addresses, per 15 minutes). One address gets at most 2 mails of one type
  (password reset, verification, "account exists", e-mail change) per hour.
* **Passwords.** New password hashes use bcrypt cost 12; older hashes are upgraded at the next successful
  password login. Signup verification codes are stored as a SHA-256 hash (plain six-digit values from before
  the upgrade are still accepted until they expire).
* **Logout.** Access tokens carry the id of their login session (`sid`); logging out revokes that id in
  memory for the lifetime of an access token. Another instance honours the logout when the token expires.

## Performance configuration

* **Migration.** Apply `migrations/2026-12-14_audit_fixes.sql` before deploying: it adds the indexes the
  notification jobs, the forum feed, the yearly fees and the packing-list match use, and trims
  `PACKING_LIST.name` and `EVENT.title` (packing lists are matched to events by plain equality now).
* **Database pool.** `DB_POOL_MAX` (default 16) is the largest number of database connections; the pool keeps
  at least 2. bcrypt, image decoding, webhook DNS checks and calendar calls never hold a connection.
* **Tracing.** `OTEL_SAMPLE_RATIO` (default `0.1`) is the share of requests whose traces are exported. A trace
  contains every SQL statement of the request, without the values.
* **Metrics.** Besides HTTP and process metrics, the backend reports the connection pool (`agroal_*`), the
  background jobs (`scheduled_methods*`) and the caches (`cache_*`).
* **Notification purge.** Every night at 04:30 (Europe/Berlin; `NOTIFICATION_PURGE_CRON`, Quartz syntax)
  notifications older than `NOTIFICATION_RETENTION_DAYS` (default 180) are deleted in batches of 1000.
  Webhook delivery now runs every 15 s by default (`NOTIFICATION_WEBHOOK_DELIVERY_INTERVAL`, was 5 s).
* **Calendar sync.** Saving an event only queues the calendar update; one background worker sends it. The
  scheduler still retries changes that failed.
* **Memory.** The native image runs with `-Xmx640m` inside the 1 GB container limit (`BACKEND_MAX_HEAP` and
  `BACKEND_MEM_LIMIT` in `.env`); OpenObserve is limited to `OPENOBSERVE_MEM_LIMIT` (default 512m).
* **Images.** Photos, profile backgrounds and forum images are sent with `ETag` and `Last-Modified` and answer
  conditional requests with 304. Large uploads are decoded subsampled. The forum image quota is a running
  total kept in memory (re-read from disk by the nightly image cleanup), so run a single backend instance per
  upload volume.

# About this Project
This is the backend for the www.wild-rovers.de homepage. It provides bunch of Rest endpoinst witch are secured by a role based system.

## Functinality
### User Management
### Forum

## Model Structure
The models serve multiple purposes thats why they are structured the following way
```
    @NotBlank(message = "The Password must not be blank or empty") //Hybernate validator
    @Length(min = 3, max=5)

    @Password //Quarkus Security

    @Column(name = "password") //SQL ORM Mapping
    private String password;
```

# Upload storage

See [upload limits, backups and recovery](docs/uploads-backup.md). Apply
`migrations/2026-10-22_review_small_fixes.sql` after the medium-fixes migration and
before deploying this backend: answer `editDate` is now epoch milliseconds and
the unused `FORUM_PICTURE` table is archived and retired. Set
`IMMICH_ALLOWED_HOST` to restrict album links to the exact Immich hostname.


### Single backend instance

Run exactly one backend instance (Java OR Rust, never both and never two replicas)
against a given database and uploads directory at a time. Rate limits, the account
snapshot cache, the revoked-session cache and forum image quota totals are
per-process and are not coordinated between instances.
