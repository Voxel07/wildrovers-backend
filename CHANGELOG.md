# Changelog

All notable changes to the Wild Rovers backend. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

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
