# Changelog

## Unreleased (after 0.3.7)

### Before deploying
- Apply `migrations/2026-12-10_audit_fixes.sql`. It adds indexes and trims packing-list names and event
  titles.
- Production refuses to start if `AUTH_SESSION_ENCRYPTION_KEY`, `NOTIFICATION_WEBHOOK_ENCRYPTION_KEY` or
  `FORUM_IMAGE_SIGNING_KEY` is shorter than 32 characters or still the `.env.example` placeholder.
- `MAILER_START_TLS` now defaults to `REQUIRED` in production, unless SSL/TLS is used.
- Run exactly one backend instance per database and uploads directory.
- Use a dedicated database user instead of `root` (see the README).

### Security
- Forum HTML keeps only the Quill formatting classes and the `color`, `background-color` and
  `text-align` styles. Overlay and phishing markup is removed.
- Fixed a ReDoS in the image extraction of forum posts. A regex is replaced by a linear scanner.
- Votes on posts in categories the user cannot see now return 404.
- Login limits count only failures, keyed by account and IP, so attackers can no longer lock other
  users out.
- Account mails are limited to 2 per recipient, mail type and hour.
- Usernames are 3–50 characters with no `@`. Login matches the email only when the input contains `@`.
- Passwords are hashed with bcrypt cost 12. Older hashes are upgraded on the next login. A password
  reset during an ongoing login now rejects that login.
- The verification code is stored hashed. Code checks are serialised with a row lock.
- Logout revokes the access token immediately: a new `sid` claim, checked against a revoked-session
  cache.
- Webhook errors no longer reveal DNS or IP details. Webhook delivery has a 15 s overall deadline and
  runs in parallel per user.
- JSON responses are sent with `Cache-Control: private, no-store`.
- Album URLs are shown only to Frischling and above.
- Creators who are not moderators can delete only empty categories and topics.
- Poll anonymity cannot be turned off after the first vote.
- Only the board can post in the FEES topic.
- Blocked users are hidden from `/user/members`.
- New option `APP_OIDC_AUTO_LINK_BY_EMAIL` (default `true`) controls OIDC account linking by email.
- The dev JWT keys are no longer packaged. Dev mode reads them from `src/dev/resources`.
- Security events are also logged to the console.
- Attendee names are masked when the viewer's role cannot be determined.

### Performance
- bcrypt and image processing no longer run while a DB transaction is open. Files are cleaned up and
  editor uploads restored when a save fails.
- New indexes for notification polling, the forum feed, yearly fees, reset tokens and packing lists.
  Packing lists are matched by plain equality.
- A nightly purge removes notifications older than 180 days (`NOTIFICATION_RETENTION_DAYS`). Webhook
  polling runs every 15 s instead of every 5 s.
- The forum image quota is a running total instead of a directory walk per upload.
- Calendar sync runs in a background worker instead of the request thread.
- Treasury balances are computed in SQL. Poll votes use `COUNT`/`EXISTS` queries.
- Photos and images support `ETag`/`Last-Modified` and 304 responses. CORS preflights are cached for
  1 h.
- Configuration changes:
  - DB pool 16/2.
  - Hibernate batch size 32.
  - OTel sampling 10 %.
  - Native heap `-Xmx640m`.
  - OpenObserve memory limit 512m.
- Large images are decoded subsampled.

### Other
- Plain-text fields are stored as text, not HTML-encoded, so `&` no longer shows as `&amp;`. These
  fields are names, category names, poll texts, notes, packing names and event titles.
- Poll texts are limited to 255 characters. Forum posts are limited to 200,000 characters.
