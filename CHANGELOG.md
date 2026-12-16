# Changelog

All notable changes to the Wild Rovers backend. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Upgrade notes
- Quarkus 4.0 and Java 25. The database must be MariaDB 12.4 or newer: Hibernate ORM 8 targets
  that version (`quarkus.datasource.db-version`) and refuses to start against an older server.
- Metrics: the Micrometer-to-OpenTelemetry bridge now reports durations in seconds instead of
  milliseconds. Divide thresholds of OpenObserve panels and alerts on `http.server.requests` and
  other timers by 1000.

### Changed
- Requests with a blocking signature run on virtual threads instead of the worker pool.
- JSON is handled by Jackson 3 only (JSON-B and the JSON-P builders are gone). Responses are
  unchanged: null properties are still left out.
- `quarkus-bucket4j` 1.1.0 → 4.0.0 (the line for Quarkus 4).
- One password policy (8 to 256 characters, Hibernate Validator `@PasswordPolicy`) for signup,
  password reset and passwords set by the board, with German messages per rule. Passwords set by
  the board were not checked before.

### Fixed
- Request bodies can no longer set relations that responses already hid: a user's address, phones
  and forum lists, the user and post of votes and views, a gallery's creator, a phone's user.

## [0.4.5] 21.12.2026

### Upgrade notes
- Apply `migrations/2026-12-19_treasury_direct_payment.sql` before deploying (schema validation). It
  adds `TREASURY_ENTRY.direct_payment`. Safe to re-run.
- Apply `migrations/2026-12-19_forum_category_visibility_not_null.sql` before deploying. It gives
  every forum category an explicit visibility (`Besucher` where it was empty) and makes the column
  `NOT NULL`. Without it, a category with an empty visibility disappears from the lists. Safe to re-run.
- Removed endpoints (no caller in the frontend): `GET /forum/post/latest`, `GET /forum/post/myVote`
  (the single-post response now carries `myVote`), `GET /forum/poll/hasVoted` (use `myVotes`).

### Added
- Treasury: a spending can be a direct payment to a shop or seller (`directPayment: true` on
  `POST`/`PUT /treasury`, with the shop in `partyName`), e.g. where an order was placed, instead
  of money a member received. Only for `OUT`, and not together with `partyUserId` (400). Bookings
  report `directPayment`.

### Changed
- Forum: missing or malformed input answers 400 instead of 401, so the frontend no longer refreshes
  the session and retries for a bad request. 401 stays for a missing session.
- Forum: categories, topics, posts and answers carry `creatorId`; the frontend checks ownership by
  id instead of by user name.
- Forum: for visitors (not signed in) every topic counts as read (`allViewed: true`), so nothing is
  highlighted as unread for them.
- Forum search moved from `ForumPostOrm` into `ForumSearchOrm`. The response header
  `X-Search-Capped: true` says that the match limit was reached and older results are missing.
- Fewer database round trips (measured under load):
  - Forum lists skip their COUNT query when the page shows the total (a page that is not full).
  - The notifications for one new answer or one set of mentions are written in one transaction
    instead of one per recipient (1.9 instead of 3.6 commits per answer in the benchmark).
  - Reading or voting on a post no longer loads the author of its topic and category (topic and
    category creators are now lazy). The first view of a post no longer loads the whole post.

### Fixed
- New answers no longer fail with "Record has changed since last read" (500) on MariaDB 11.6 and
  later. The backend's own sessions turn `innodb_snapshot_isolation` off
  (`quarkus.datasource.jdbc.new-connection-sql`); older servers skip the statement. Under load about 1 %
  of new answers failed, even with the post row locked.

## [0.4.4] 19.12.2026

### Upgrade notes
- Apply `migrations/2026-12-19_orders_user_profile.sql` before deploying (schema validation). It
  adds `FORUM_ORDERS.allow_member_items`, `FORUM_ORDER_ITEMS.added_by`, `link`, `ordered_on` and
  `tracking_link`, and `USER.joinedOn` and `ribbonColor`. Safe to re-run, also where the earlier
  `2026-12-19_order_member_items.sql` was already applied.

### Added
- Collective orders: the organizer can let members from Frischling up add items to an open order
  (`allowMemberItems` on create and update). New `POST /forum/order/items` appends items;
  `DELETE /forum/order/item` lets a member remove an item they added while nobody else ordered it.
  Orders report `allowMemberItems` and `canAddItems`, items `addedById` and `addedByName`.
- Collective order items take an optional `link` (http/https, e.g. the product page).
- Collective orders: the organizer marks items as ordered at the shop with `PUT /forum/order/ordered`
  (`itemIds`, `ordered`, optional `orderedOn` – today when left out, not in the future – and an
  optional http(s) `trackingLink`); `ordered: false` takes the mark back. Items report `orderedOn`
  and `trackingLink`. Members can no longer change their entries for, or remove, ordered items.
- Every user sets the day they joined the team with `joinedOn` (yyyy-MM-dd) on `POST /user/me/profile`;
  null or left out falls back to the registration date. Not in the future, not before 1900. Reported
  on the user and in `GET /user/members` for team members. Separate from `memberSince` (fee rules).
- Every user sets the banner (ribbon) of their team card with `ribbon` and `ribbonColor` on
  `POST /user/me/profile`. The text is stored as plain text: HTML stripped, control and invisible
  formatting characters and `< >` removed, spaces collapsed; at most 15 characters, else 400. The
  color must be `#rrggbb` (stored in lower case), else 400; null for the default. Both are left out
  or null to remove them. `GET /user/members` reports `ribbonColor` next to `ribbon`. Deleting an
  account clears them and `joinedOn`.
- `GET /user/page` takes an optional `q` (max. 100 characters) that keeps users whose user name,
  first name, last name or full name contains it, ignoring case.

### Changed
- `quarkus-bucket4j` 1.0.7 → 1.1.0.

## [0.4.3] 16.12.2026

### Upgrade notes
- Apply the four migrations before deploying, in this order (schema validation). All are safe to
  re-run. Tested on MariaDB 11.4 and 12.3.
  - `migrations/2026-12-14_forum_activity_moderation_search.sql` adds `FORUM_POSTS.last_activity_at`,
    `pinned`, `locked`, `search_text`, `FORUM_ANSWERS.search_text`, the table `FORUM_ANSWER_VOTES`,
    `FORUM_CATEGORY.post_role`, `NOTIFICATION_ITEM.target_user_id` and `FORUM_POLL_OPTIONS.link`.
    It fills the activity time and search text of existing posts and answers. Read markers without
    a time are set to the migration time.
  - `migrations/2026-12-14_plain_text_titles.sql` decodes HTML entities in stored post titles,
    topic names, gallery titles and locations, event locations, profile phrases, forum and gallery
    notification titles and the search text. The data change runs only once (recorded in the new
    table `DATA_MIGRATIONS`), so re-running it never decodes a value twice.
  - `migrations/2026-12-14_team_rules_versions.sql` adds `TEAM_RULES_VERSION` and stores the rules
    the website showed so far as version 1.
  - `migrations/2026-12-14_team_rules_edit.sql` adds `TEAM_RULES_VERSION.updated_at` and
    `updated_by_name`.
- After the update, posts that got answers since a member last opened them show as unread for
  that member.

### Added
- Forum activity: a new answer moves its post's `lastActivityAt` and makes the post unread for
  everyone who read it before (not for the answer's author). Post lists of a topic are ordered by
  `pinned`, then `lastActivityAt`; summaries carry `lastActivityAt`, `pinned`, `locked`,
  `lastAnswerCreator` and `lastAnswerAt`. A topic's `latestPost` is its most recently active post.
- `POST /forum/post/view` answers `{previousViewedAt}` (200 instead of 204).
  `GET /forum/answer/locate?post=&answer=|since=` gives an answer's position (404 if hidden or
  missing, 204 when nothing was written after `since`).
- Likes on answers: `POST /forum/answer/vote?answer=&type=`; answer lists carry `myVote` and `postId`.
- Moderation (Vorstand, Admin): `POST /forum/post/pin?pinned=`, `/forum/post/lock?locked=` and
  `/forum/post/move?topic=`. Locked posts reject new answers from members (409). Moves keep titles
  unique per topic and update both topics' post counts; posts of the Teamkasse and
  Mitgliedsbeiträge topics cannot be moved.
- `GET /forum/search?q=` searches titles, post texts and answers the reader may see (every word
  must occur, at least 2 characters); one result per post with a snippet and the matching answer.
- `GET /forum/mentions?q=` suggests team members for `@mentions` (signed-in users only).
- Personal notifications, resource type `FORUM_REPLY` ("Antworten & Erwähnungen"): a new answer
  notifies the post's author and everyone who answered before; an `@name` in a post or answer
  notifies that member. Each answer or post notifies a member at most once, also after edits.
- Categories have an optional `postRole`: who may create topics and posts (answers still only need
  read access). Event and fee posts created by the system are not limited by it.
- Poll options have an optional `link` (http/https, at most 2048 characters).
- Versioned team rules under `/rules`: `GET /versions`, `GET /versions/{number}`, `GET /current`
  for Frischling and up; `POST /versions` (Vorstand, Admin) publishes a new version;
  `PUT /versions/{number}` (Vorstand, Admin) corrects a published version in place (same number,
  `updatedAt`/`updatedByName` record the last edit).
- Team rules bylaws keep an optional `id` (stable across versions; letters, digits, `-`, `_`, at
  most 64, unique) and `level` (0 = §5, 1 = §5.1, 2 = §5.1.1; the first section is 0 and a
  section is at most one level below the one before). Older stored versions without them read as
  before; no migration needed.

### Changed
- News mails greet with "seit deinem letzten Besuch auf der Seite ist Folgendes passiert:"
  instead of "seit deiner letzten Mail gibt es … Neuigkeiten" (the mail holds only news not yet
  seen on the site).
- Edits of a post notify forum subscribers at most once per 30 minutes (counted from the post's
  last forum news), instead of on every save.
- Deleting a topic or category deletes its posts the same way as deleting a single post, so fee
  years and events lose their links to them (fee years kept a dangling post id before).

### Fixed
- Notification mails: links keep their colours in mail clients that recolour links ("Ansehen"
  showed pink, the "Zur Website" button text pink on orange, "Benachrichtigungen verwalten" blue).
  The colour also sits on a span inside each link, plus a small `<style>` block for Gmail and
  Apple Mail; the footer link is lighter.
- Forum search: no-break spaces (the editor writes every space as one) count as spaces in the
  search text, so snippets wrap on phones.
- Titles and names (posts, topics, gallery albums and locations, event locations, profile
  phrases) are stored as plain text instead of HTML-encoded. Titles with "&", "@", quotes or emoji
  showed entities such as "&amp;" in the website and in e-mails, and every edit of a post title
  encoded them once more ("&amp;amp;"). The event post escapes the location in its HTML.

### Removed
- Unused forum finder methods.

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
