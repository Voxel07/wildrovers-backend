-- Forum and notification performance. Safe to run again. Apply before the backend that needs it.

-- Unread check of the topic list: with content_changed_at the index alone answers the post side.
ALTER TABLE FORUM_POSTS
  DROP INDEX IF EXISTS IDX_FORUM_POSTS_TOPIC_ACTIVITY,
  ADD INDEX IDX_FORUM_POSTS_TOPIC_ACTIVITY (topic_id, pinned, last_activity_at, id, content_changed_at);

-- No query sorts by creation date within a topic any more.
ALTER TABLE FORUM_POSTS DROP INDEX IF EXISTS IDX_FORUM_POSTS_TOPIC_CREATED;

-- Single-column indexes that are the left part of a wider one (the foreign keys use that one).
ALTER TABLE FORUM_POSTS DROP INDEX IF EXISTS FKfvjqi4bscm5ob7crreic2oelu, DROP INDEX IF EXISTS FK5sufyp89lote4ql6ujc2fs5q5;
ALTER TABLE FORUM_ANSWERS DROP INDEX IF EXISTS FKiyv4i8atyr2jg6inq4s4ev1fb, DROP INDEX IF EXISTS FKgafyyl2x519eshulqi11q7rhi;
ALTER TABLE FORUM_POST_VIEWS DROP INDEX IF EXISTS FKgx9cl50hrr8e4xgpxdy7b5exi;
ALTER TABLE FORUM_POST_VOTES DROP INDEX IF EXISTS FKhfyl6ia8upreb7qour2fu3em0;
ALTER TABLE FORUM_TOPIC DROP INDEX IF EXISTS FKq9tkkaydi9fgs21npw9jwhdpn;

-- News that was already delivered leaves the range the delivery jobs poll (event messages stay: the
-- weekly request to answer compares them with each other).
UPDATE NOTIFICATION_RECEIPT r JOIN NOTIFICATION_ITEM i ON i.id = r.item_id SET r.webhook_requested = 0
 WHERE i.resource_type <> 'EVENT' AND r.webhook_requested = 1 AND r.webhook_last_sent_at IS NOT NULL;
UPDATE NOTIFICATION_RECEIPT r JOIN NOTIFICATION_ITEM i ON i.id = r.item_id SET r.email_requested = 0
 WHERE i.resource_type <> 'EVENT' AND r.email_requested = 1 AND r.email_last_sent_at IS NOT NULL;
