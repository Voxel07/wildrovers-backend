# Changelog

All notable changes to the Wild Rovers backend. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Upgrade notes
- Apply both migrations before deploying. Production uses schema validation, so the backend does
  not start without them. Both are safe to re-run.
  - `migrations/2026-12-12_poll_max_votes_link.sql` adds `FORUM_POLLS.max_votes` and
    `FORUM_POLLS.link`.
  - `migrations/2026-12-13_forum_collective_orders.sql` adds the tables `FORUM_ORDERS`,
    `FORUM_ORDER_ITEMS` and `FORUM_ORDER_ENTRIES`.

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
