# Changelog

All notable changes to the Wild Rovers backend. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Upgrade notes
- **Migration:** back up the database, stop the backend, apply `migrations/2026-12-26_unused_account_data.sql`,
  then start the new version. The file deletes columns and tables for good, and version 0.5.2 does not start
  without them. It removes `USER.password` (an outdated second copy of the password hashes; logins use
  `SECRET.password`), `USER.mentor_id`, `USER.visitedOps` and the tables `PHONE` and `Address`.
- Deploy together with the frontend of the same release.
- `NOTIFICATION_TIME_ZONE` is gone: all times are in Europe/Berlin. The misspelled `SQL_PASSOWRD` is no longer read; the
  password must be in `SQL_PASSWORD`.
- Verification codes requested before the upgrade to hashed codes no longer work. A code is valid for five minutes.

### Changed
- `GET /event` needs `year` and lists events without the names of the participants.
- A request body with an invalid field answers with the same JSON as all other errors (`status`, `code`, `message`)
  and a German message.
- Clear 400 answers instead of an error 500 or silence: forum entries without an id, polls without options, topic names
  outside of 3 to 35 characters when renaming, gallery entries with empty fields.
- `GET /forum/poll/myVotes` answers 401 without a login.
- An event, fee or booking that was saved is no longer answered with an error when only its notification failed.
- When a picture of a post cannot be stored, the post is not saved either, instead of being saved with a broken picture.
- Database errors while reading accounts answer 500 instead of counting as "wrong password", "unpaid" or zero.
- A new Authentik account whose preferred name is an e-mail address gets the part before the `@` as its user name.
- Code: `UserOrm`, the collective orders and the forum images are split into smaller classes, and rules that
  existed several times (votes, permissions, visibility, profile pictures) only once.

### Removed
- Endpoints without a caller: `POST /secrets/auto-verify`, `GET /user`, `DELETE /user/{userId}/posts`, `GET /event/by-post`, and the filters by user, editor
  and title of the forum lists.
- `active` and `yearlyFeePaid` in the account JSON (use `isActive` and `hasPaidCurrentYear`), and `visitedOps`.
- Unused settings, dependencies (commons-io, failsafe, quarkus-security-jpa), entity collections, the old database diagram and the
  second dependency bot configuration in `.github`.

### Fixed
- Two requests at the same moment could send one mail more than the limit allows.
- A new password starting with `$2` set by the board was ignored although the answer was a success.
- An e-mail address changed by the board is checked and trimmed.

## [0.5.2] 26.12.2026

### Upgrade notes
- **Migration:** apply `migrations/2026-12-26_forum_performance.sql` before starting this version. It removes
  unused indexes, widens the one for topic lists and takes news that was already delivered out of the queue.

### Changed
- Forum: a new answer notifies all participants with one check and one query for subscribers instead of separate
  ones per person. Jumping to an answer and showing collective orders no longer load texts they do not need.
- Notifications: delivered news is no longer read again by the delivery jobs. Event messages are, because the weekly
  request to answer needs them.

### Fixed
- Refreshing a login no longer deadlocks with the notifications of a new answer. "Zuletzt online" is now written
  with the next request instead.
- A changed role, a block and "log out everywhere" apply at once. A request at the moment of the change could keep the
  old role and status in use for up to 30 seconds.

## [0.5.1] 24.12.2026

### Added
- Telemetry: SQL statements (without values) in the traces, metrics for the connection pool, the background jobs
  and the caches, and the release as `service.version` instead of always `1.0.0-SNAPSHOT`. Exported traces
  have about 2.6 times as many spans as before.
- `POST /forum/post/view/visitor` counts a view by a visitor without a login.

### Changed
- Views of forum posts and their topics: every opening of the page counts, including reloads and visitors
  without a login, instead of only the first one per user. The same goes for the Teamkasse
  (`POST /treasury/seen`). Who has read what is still tracked per user in `FORUM_POST_VIEWS` and
  `FORUM_TOPIC_VIEWS`. Answering a post or changing a fee list or booking no longer counts as a view.

## [0.5.0] 23.12.2026

### Upgrade notes
- Quarkus 4.0 and Java 25. The database stays MariaDB 12.3 LTS
  (`quarkus.datasource.db-version`); the backend refuses to start against an older server.
- Metrics: the Micrometer-to-OpenTelemetry bridge now reports durations in seconds instead of
  milliseconds. Divide thresholds of OpenObserve panels and alerts on `http.server.requests` and
  other timers by 1000.
- **Migration:** stop the backend, back up the database, apply `migrations/2026-12-22_scan_review_fixes.sql`,
  then start the new backend; it does not start without it (schema validation). Safe to re-run. The file
  - keeps only the newest answer of members who answered the same event more than once, lists them, and
    adds a unique key;
  - adds `NOTIFICATION_RECEIPT.email_attempts`, `FORUM_ORDER_ITEMS.delivered_on` and
    `FORUM_ORDER_ENTRIES.handed_out_at` and `received_at`;
  - turns stored event descriptions into plain text ("Essen &amp; Trinken" becomes "Essen & Trinken");
  - counts likes, dislikes and poll votes again (too high after deleted members);
  - lists members whose membership date may be wrong after a demotion, with a statement to correct
    each one. Check that list by hand; no date is changed.
- Deploy together with the frontend of the same release: with an older frontend, items removed while
  editing a collective order stay in the order.
- **Reverse proxy:** set `TRUSTED_PROXY_COUNT=2` if a CDN (such as Cloudflare) stands in front of your
  reverse proxy. The default is 1. After deploying, log in and check that `USER.lastLoginIp` shows your
  own public address; with a wrong count all visitors share one address and its limits.
- Take over the new `docker-compose.yml`. It passes on settings that had no effect until now (session
  lifetimes, `DB_POOL_MAX`, `OTEL_SAMPLE_RATIO`, all `NOTIFICATION_*`), so check the values in your `.env`.
  Settings that are required anyway (`JWT_KEYS_DIR`, `VITE_OIDC_CLIENT_ID`, `VITE_OIDC_REDIRECT_URI`) are
  now named when they are missing.
- `migrations/2026-10-21_baseline.sql` and `migrations/2026-11-19_notification_actor_fanout.sql` are for new
  servers and old backups; the running database needs neither. Two older files were only renamed so that
  file name order is the right order (`2026-10-22_review_small_fixes.sql`,
  `2026-12-14_update_team_rules_edit.sql`). See `migrations/README.md`.
- `NOTIFICATION_DIGEST_CRON` and `NOTIFICATION_REMINDER_CRON` are gone; delete them from `.env`. They never had an
  effect: the morning mail is due at 06:00.

### Added
- Collective orders: `PUT /forum/order/delivered` marks ordered items as delivered with the day,
  `PUT /forum/order/handout` marks a member's delivered items as handed out (both organizer), and with
  `PUT /forum/order/received` members confirm their delivered items themselves. A new quantity resets
  the handout and receipt marks.

### Changed
- Moderators get a 404 when changing, deleting, pinning, locking or moving something in a category they
  cannot read.
- The last active Admin cannot be deleted, demoted, blocked or deactivated (409). Roles synchronised from
  Authentik are not affected.
- Polls: an option without a text is refused (400). Links may contain `|`, `[]`, umlauts and `_`.
- `GET /event/upcoming` contains events until the day they end is over.
- "Today" for fees, treasury and join dates follows Europe/Berlin instead of UTC.
- Updates and deletes use `createStatement` / `createNativeStatement`; the old methods are marked for
  removal in Hibernate.
- Event descriptions are plain text, like titles. Tags are removed, line breaks stay, and the limit of
  1000 characters counts what was typed. The forum post of an event escapes them.
- `GET /event/for-post/{id}` and the other full event answers contain `myAttendanceStatus`, the reader's
  own answer. Visitors did not get theirs before.
- `POST /auth/refresh`: a browser that never received the answer gets the same new token again for two
  minutes (before: 30 seconds, and without the new token, so the session ended at the next refresh).
  Later use of a replaced token still ends the session.
- Team rules: `POST` and `PUT /rules/versions` accept `basedOn` (`versionNumber`, `updatedAt`) and answer 409
  when someone else changed the rules since.
- Packing lists carry a `revision`. Sent back when saving, a list that changed meanwhile is refused with
  409. Removing items that have pledges or ticks needs `discardPledges`, otherwise 409 `PLEDGES_LOST`.
- Packing templates: pledges of events that are over no longer block smaller quantities or a switch
  between team and personal. Such a switch deletes the old events' ticks of that item.
- Posts with embedded images over 5 MB, more than 10 of them, or unreadable ones are refused with a
  reason (400). The images disappeared silently before.
- JSON is handled by Jackson 3 only (JSON-B and the JSON-P builders are gone). Responses are
  unchanged: null properties are still left out.
- `POST /user` changes only the fields it is sent; missing or null fields keep their value. Before, a
  missing field counted as "false" and could remove a paid fee or a block.
- `POST /forum/order/update` deletes only the items listed in `removedItemIds`. Items the request does
  not mention stay, e.g. ones a member added while the organizer was editing.
- `PUT /forum/order/paid` accepts `seen` (the entries the organizer had on screen) and answers 409
  when the order changed since. A new quantity or price resets the payment mark.
- Deleting a member with "posts" keeps, without the author, what others use: posts with answers, poll
  votes or orders of others, fee lists, posts of events, and the Teamkasse, Mitgliedsbeiträge and
  events topics.
- Deleting an account without "Hard Delete" also clears the old password hash and the dates of registration,
  membership, last login and last activity. Only the Authentik ID stays, so that a login does not
  create the account again.
- Notifications: members who already answered now get a mail when the event changes, asking whether
  their answer still fits. Changes of events that are over are no longer mailed.
- Notifications: a mail that fails is retried with growing delays and given up after 10 failures
  (about three days). Waiting for the mail quota does not count as a failure.
- `PUT /user/me/notifications` keeps the setting of every type the request leaves out.
- `quarkus-bucket4j` 1.1.0 → 4.0.0 (the line for Quarkus 4).
- Releases: the native image is started once on MariaDB before it is published, with a database built from
  the migrations, and its main functions are used (`.github/smoke/smoke_test.py`).
- `.env.example` is a working file now: copy it and adjust the values. The unused `EMAIL_GOOGLE_*`
  settings are gone.
- One password policy (8 to 256 characters, Hibernate Validator `@PasswordPolicy`) for signup,
  password reset and passwords set by the board, with German messages per rule. Passwords set by
  the board were not checked before.

### Removed
- Unused code: address endpoint class and queries, key generator tools, an empty digest job, and ten caches
  that were cleared but never filled. No endpoint is gone.
- Events no longer contain `googleCalendarEventId`; Google Calendar was replaced by the DIY Calendar. The column
  `EVENT.google_calendar_event_id` stays in the database, unused.

### Fixed
- Forum categories: a refused update no longer saves the visibility, and a name in use gets a 409 instead
  of a 500.
- Forum: deleting an answer resets the last activity of its post.
- Notifications: saving the first webhook address failed with a 500, so nobody could set one up.
- Metrics: requests were missing from `http.server.requests` after the first 100 URL patterns; the limit is
  250 now.
- Profile: a motto over 255 characters gets a 400 instead of a 500.
- The verification mail says that the code is valid for 5 minutes and how to get a new one.
- A client could send its own `X-Forwarded-For` entry and so get around every limit per address, e.g. for
  logins, even with `TRUSTED_PROXIES` set correctly. An unset `TRUSTED_PROXIES` trusted every sender.
- An unset `MAILER_START_TLS` stopped the backend from starting instead of meaning `REQUIRED`.
- Tagging an older commit of `master` published nothing while the workflow stayed green. It publishes now,
  and a tag that is not on `master` fails.
- The migrations alone could not build the database: two columns of `NOTIFICATION_ITEM` and the tables from
  before October were in no file.
- Changing an answer to someone else's event was saved but answered with a 500.
- A double click could store two answers of one member to an event.
- Deleting a member with "events" now removes them like a single deletion: calendar entry,
  announcement and poll link go too, and coming events are reported as cancelled.
- Deleting a member failed (500) when they had notification settings, and a failed deletion could be
  saved in part. Notification settings and the webhook now go with the account; pictures are removed
  only after the deletion is saved. Answer, post, topic, like and vote counts are corrected.
- A fee booked in the Teamkasse can no longer be unmarked in the user management or booked a second
  time through the fee list (409).
- A short demotion no longer frees a member from the running year's fee.
- Bookings of deleted members can be edited and keep the member's name.
- Moderators can add and delete polls on posts whose author was deleted.
- Event mails and webhooks carry the date the event has when they are sent, not the one it had when
  the change was recorded.
- The weekly request to answer stops when the event is deleted, and an edited event no longer starts
  a second weekly series.
- One failing address, a switched-off channel or a paused webhook no longer holds up the
  notifications of everyone else.
- `@Max Mustermann` notifies Max Mustermann, not a member called Max.
- A webhook paused after repeated failures works again as soon as its address is saved or a test
  succeeds, and gets the news that waited meanwhile. Before, it stayed paused for up to 24 hours.
- "Neuigkeiten als gelesen" also covers news waiting for the next morning mail.
- Request bodies can no longer set relations that responses already hid: a user's address, phones
  and forum lists, the user and post of votes and views, a gallery's creator, a phone's user.

### Development
- The tests also run on MariaDB (`-Dquarkus.test.profile=test,mariadb`, see README), including the
  full-text search, which H2 cannot test.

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
  - `migrations/2026-12-14_update_team_rules_edit.sql` adds `TEAM_RULES_VERSION.updated_at` and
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
