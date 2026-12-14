# Changelog

All notable changes to the Wild Rovers backend. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [0.3.11] 14.12.2026

### Upgrade notes
- Apply all three migrations before deploying. Production uses schema validation, so the backend
  does not start without them. All are safe to re-run.
  - `migrations/2026-12-12_poll_max_votes_link.sql` adds `FORUM_POLLS.max_votes` and
    `FORUM_POLLS.link`.
  - `migrations/2026-12-13_forum_collective_orders.sql` adds the tables `FORUM_ORDERS`,
    `FORUM_ORDER_ITEMS` and `FORUM_ORDER_ENTRIES`.
  - `migrations/2026-12-14_audit_fixes.sql` adds indexes and trims packing-list names and event
    titles.
- Production refuses to start if `AUTH_SESSION_ENCRYPTION_KEY`, `NOTIFICATION_WEBHOOK_ENCRYPTION_KEY` or
  `FORUM_IMAGE_SIGNING_KEY` is shorter than 32 characters or still the `.env.example` placeholder.
- `MAILER_START_TLS` now defaults to `REQUIRED` in production, unless SSL/TLS is used.
- Run exactly one backend instance per database and uploads directory.
- Use a dedicated database user instead of `root` (see the README).

### Added
- Polls can limit how many options one person picks (`maxVotes`, multiple choice only, at least
  2). Leaving it empty means no limit. A vote with more options is rejected with 400. Lowering
  the limit keeps votes already cast; it applies the next time that person votes.
- Polls can carry an optional http(s) `link` with more information (at most 2048 characters).
- Collective orders (Sammelbestellungen) on forum posts, under `/forum/order`:
  - `GET ?post=` lists the orders of a post with items, everyone's quantities and payment
    status. It needs a signed-in user who can see the post (Besucher and up); a hidden post
    answers 404.
  - `POST /create?post=` (post author, Vorstand, Admin), `POST /update`, `DELETE /delete`,
    `POST /close` and `POST /reopen` (`?order=`). Managing an order is allowed to the order's
    creator, the post author, Vorstand and Admin. An order has a title, description, shop link,
    optional deadline and up to 50 items with an optional price. Editing keeps the entries of
    items that stay; removing an item removes its entries.
  - `PUT /entry?order=` sets the caller's quantity for an item (0–99, 0 removes it). Managers can
    also set it for other members.
  - `PUT /paid?order=` marks all of one member's entries as paid or unpaid (managers only).
  - Members cannot change their order after the deadline or after the order was closed (409),
    or change an entry that is already paid (409). Managers still can.
  - Every change is written to the audit log.

### Changed
- Deleting a post, all posts of a topic, or a user account also deletes the related collective
  orders and order entries.

### Fixed
- "Zuletzt online" (`lastSeen`) now follows any authenticated request, including Authentik (OIDC)
  sign-ins, whose bearer tokens never use the app's own session refresh. Before, it stayed at the
  last login for those accounts. Written at most once a minute per account, off the request
  thread.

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
  runs in parallel per user. A delivery that fails without an HTTP answer (refused address, DNS
  failure, timeout, broken connection) now counts as a failed attempt too, so such a webhook is
  paused for a day after 6 failures in a row, like one that keeps answering with an error.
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
  fields are names, category names, poll texts, notes, packing names, event titles and the texts
  of collective orders (tags are stripped there too).
- Poll texts are limited to 255 characters. Forum posts are limited to 200,000 characters.

## [0.3.9] 11.12.2026

### Upgrade notes
- Apply `migrations/2026-12-11_last_seen_special_topic_read_state.sql` before deploying.
  Production uses schema validation, so the backend does not start without it. It adds
  `USER.lastSeen` (filled from `lastLogin`), `FORUM_TOPIC.content_changed_at`,
  `FORUM_POSTS.content_changed_at` and the table `FORUM_TOPIC_VIEWS`.

### Added
- `POST /treasury/seen` marks the Teamkasse as seen by the current user (Frischling and up). The
  first time also counts as a view of the topic.
- Teamkasse bookings (created, changed, deleted, including fee approvals) are announced to forum
  subscribers: forum news e-mail digest and forum webhooks, with the actions `TREASURY_CREATED`,
  `TREASURY_UPDATED` and `TREASURY_DELETED`. Only Frischling and up receive them, or the stricter
  role the category requires.
- `lastSeen` on users: the last login or session refresh (epoch ms). Shown as "zuletzt online" in
  the user management via `GET /user/page`.
- `attendedEvents` (id, title, ISO day, newest first) in `GET /user/me?stats=true`.

### Changed
- Topic lists (`allViewed`) take changes without new posts into account:
  - the Teamkasse is unread after a booking or receipt was added, changed or deleted, until the
    reader opens it;
  - a Mitgliedsbeiträge post is unread again when its fee list changes (payment reported,
    withdrawn, approved or rejected, amount changed, fee booking, "Beitrag bezahlt" switch).
  Whoever made the change keeps it as read. Re-reading a post renews its read marker without
  counting another view.
- Repeated updates of the same item now each produce their own notification (every action ending
  in `UPDATED`, not just `UPDATED`).

### Fixed
- `POST /event/{id}/attendance` answers 409 once the event is over: the day after its end, or the
  day after its start if it has no end, in the team's time zone. Vorstand and Admin still set
  participants with `POST /event/{id}/attendance/{userId}`.
