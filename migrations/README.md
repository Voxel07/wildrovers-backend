# Database migrations

Production only validates the schema (`schema-management.strategy=validate`), so these files are applied
by hand, before the backend that needs them starts. No tool records which ones ran: every file is safe to
run again.

**Order.** File name order, byte by byte (`LC_ALL=C`), is the right order. Name a new file
`YYYY-MM-DD_what_it_does.sql` and make sure it sorts behind the files it builds on. Put all changes of
one release into one file; do not change files that were already released.

| Situation | Apply |
| --- | --- |
| Upgrade | the files listed under "Upgrade notes" in `CHANGELOG.md` |
| Old backup | every file except `2026-10-21_baseline.sql`, for a backup from October 2026 or later |
| New server | every file, starting with `2026-10-21_baseline.sql` |

Back up the database first (`docs/uploads-backup.md`).

## Database and users

The backend runs with a user that can only read and write rows. A second user applies the migrations; it
needs more than `CREATE, ALTER, INDEX`, because some files use temporary tables, stored procedures,
foreign keys, or drop old tables and keys. As `root`:

```sql
CREATE DATABASE wildrovers CHARACTER SET utf8mb4;
CREATE USER 'wildrovers'@'%' IDENTIFIED BY '<backend password>';
GRANT SELECT, INSERT, UPDATE, DELETE ON wildrovers.* TO 'wildrovers'@'%';
CREATE USER 'wildrovers_migration'@'%' IDENTIFIED BY '<migration password>';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES,
    CREATE TEMPORARY TABLES, CREATE ROUTINE, ALTER ROUTINE, EXECUTE
    ON wildrovers.* TO 'wildrovers_migration'@'%';
```

With the binary log switched on (`log_bin`), `2026-12-14_plain_text_titles.sql` and
`2026-12-22_scan_review_fixes.sql` also need `SET GLOBAL log_bin_trust_function_creators = 1`, or have
to be applied as `root`.

## Applying files

One file, stopping at the first error (do not use `--force`):

```shell
mariadb --default-character-set=utf8mb4 -u wildrovers_migration -p wildrovers < 2026-11-19_notification_actor_fanout.sql
```

All files in order, for a new server (`~/.my.cnf` holds the password):

```shell
export LC_ALL=C
for f in migrations/*.sql; do echo "$f"; mariadb --default-character-set=utf8mb4 wildrovers < "$f" || break; done
```

On a new server, create the forum topic for events first and set its id in `EVENTS_FORUM_TOPIC_ID`. The
first administrator is whoever signs in through Authentik with a group from `APP_OIDC_GROUPS_ADMIN`.

The release pipeline starts from an empty database, applies all files twice with these rights and runs the
new image against the result (`.github/smoke/smoke_test.py`), so a forgotten migration stops the release.
