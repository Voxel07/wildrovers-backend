-- Baseline: the tables as they were before the first migration (2026-10-22). MariaDB 10.5+.
--
-- For a NEW, empty database only: run this file, then every other file in this directory in file
-- name order (see README.md here). An existing database does not need it; running it there changes
-- nothing, because every statement skips what already exists.
--
-- Generated from the entities of that date; do not edit it. Later changes belong in their own files.

SET @wrw_baseline_fk_checks = @@SESSION.foreign_key_checks;
SET SESSION foreign_key_checks = 0;   -- the tables refer to each other

CREATE SEQUENCE IF NOT EXISTS `ZSEQ_ADDRESS_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_ATTENDANCE_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_EVENT_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_GALLERY_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_KEYS_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_POST_VIEW_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_POST_VOTE_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_USER_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_YEARLY_FEE_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_fAnswer_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_fCategory_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_fPollOpt_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_fPoll_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_fPost_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_fTopic_ID` START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE IF NOT EXISTS `ZSEQ_phone_ID` START WITH 1 INCREMENT BY 1 NOCACHE;

CREATE TABLE IF NOT EXISTS `APP_SETTINGS` (
  `signupEnabled` bit(1) NOT NULL,
  `id` bigint(20) NOT NULL,
  PRIMARY KEY (`id`)
);

CREATE TABLE IF NOT EXISTS `Address` (
  `Postcode` bigint(20) DEFAULT NULL,
  `StreetNumber` bigint(20) DEFAULT NULL,
  `id` bigint(20) NOT NULL,
  `userAddress_id` bigint(20) DEFAULT NULL,
  `AddressSupplements` varchar(255) DEFAULT NULL,
  `State` varchar(255) DEFAULT NULL,
  `Street` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UKicbdxt5tforxks6vif0rleq1r` (`userAddress_id`),
  CONSTRAINT `FKcww6812b6dk6xm9dj0mpxpetc` FOREIGN KEY (`userAddress_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `EMAIL_SEND_LOG` (
  `completed_at` bigint(20) DEFAULT NULL,
  `created_at` bigint(20) NOT NULL,
  `id` bigint(20) NOT NULL AUTO_INCREMENT,
  `status` varchar(20) NOT NULL,
  `mail_type` varchar(50) NOT NULL,
  `recipient` varchar(320) NOT NULL,
  PRIMARY KEY (`id`)
);

CREATE TABLE IF NOT EXISTS `EVENT` (
  `creator_id` bigint(20) DEFAULT NULL,
  `event_date` datetime(6) NOT NULL,
  `event_end_date` datetime(6) DEFAULT NULL,
  `id` bigint(20) NOT NULL,
  `description` varchar(1000) DEFAULT NULL,
  `forum_post_url` varchar(255) DEFAULT NULL,
  `google_calendar_event_id` varchar(255) DEFAULT NULL,
  `location` varchar(255) NOT NULL,
  `title` varchar(255) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `FKtf4d7t8x8im8bwa1ivpgnx2jr` (`creator_id`),
  CONSTRAINT `FKtf4d7t8x8im8bwa1ivpgnx2jr` FOREIGN KEY (`creator_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `EVENT_ATTENDANCES` (
  `event_id` bigint(20) DEFAULT NULL,
  `id` bigint(20) NOT NULL,
  `user_id` bigint(20) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `FKc0nrrpt15p5fvdku8jgbg8i7n` (`event_id`),
  KEY `FKanwj9mbkkvln70gpjdto9yc22` (`user_id`),
  CONSTRAINT `FKanwj9mbkkvln70gpjdto9yc22` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`),
  CONSTRAINT `FKc0nrrpt15p5fvdku8jgbg8i7n` FOREIGN KEY (`event_id`) REFERENCES `EVENT` (`id`)
);

CREATE TABLE IF NOT EXISTS `FORUM_ANSWERS` (
  `creationDate` bigint(20) DEFAULT NULL,
  `dislikes` bigint(20) DEFAULT 0,
  `editor_id` bigint(20) DEFAULT NULL,
  `id` bigint(20) NOT NULL,
  `likes` bigint(20) DEFAULT 0,
  `post_id` bigint(20) DEFAULT NULL,
  `user_id` bigint(20) DEFAULT NULL,
  `content` longtext DEFAULT NULL,
  `editDate` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `FKgafyyl2x519eshulqi11q7rhi` (`user_id`),
  KEY `FKiy62kdg5on3pdbbv2uht4gjfd` (`editor_id`),
  KEY `FKiyv4i8atyr2jg6inq4s4ev1fb` (`post_id`),
  CONSTRAINT `FKgafyyl2x519eshulqi11q7rhi` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`),
  CONSTRAINT `FKiy62kdg5on3pdbbv2uht4gjfd` FOREIGN KEY (`editor_id`) REFERENCES `USER` (`id`),
  CONSTRAINT `FKiyv4i8atyr2jg6inq4s4ev1fb` FOREIGN KEY (`post_id`) REFERENCES `FORUM_POSTS` (`id`)
);

CREATE TABLE IF NOT EXISTS `FORUM_CATEGORY` (
  `creationDate` bigint(20) DEFAULT NULL,
  `id` bigint(20) NOT NULL,
  `position` bigint(20) DEFAULT 0 CHECK (`position` >= 0),
  `topicCount` bigint(20) DEFAULT 0,
  `user_id` bigint(20) DEFAULT NULL,
  `category` varchar(35) NOT NULL,
  `visibility` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UKabhw0jkukoixm56f0ntmjq799` (`category`),
  KEY `FKgq6qvx4cmujl97apqffi3xb96` (`user_id`),
  CONSTRAINT `FKgq6qvx4cmujl97apqffi3xb96` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `FORUM_POLLS` (
  `allow_multiple` tinyint(1) DEFAULT 0,
  `anonymous` tinyint(1) DEFAULT 0,
  `id` bigint(20) NOT NULL,
  `post_id` bigint(20) DEFAULT NULL,
  `question` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `FK8htha1ajmby30tr972tffdlae` (`post_id`),
  CONSTRAINT `FK8htha1ajmby30tr972tffdlae` FOREIGN KEY (`post_id`) REFERENCES `FORUM_POSTS` (`id`)
);

CREATE TABLE IF NOT EXISTS `FORUM_POLL_OPTIONS` (
  `id` bigint(20) NOT NULL,
  `poll_id` bigint(20) DEFAULT NULL,
  `votes` bigint(20) DEFAULT 0,
  `option_text` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `FKl6rp2698ijumx966fuvartl7l` (`poll_id`),
  CONSTRAINT `FKl6rp2698ijumx966fuvartl7l` FOREIGN KEY (`poll_id`) REFERENCES `FORUM_POLLS` (`id`)
);

CREATE TABLE IF NOT EXISTS `FORUM_POLL_OPTION_VOTES` (
  `option_id` bigint(20) NOT NULL,
  `user_id` bigint(20) NOT NULL,
  KEY `FK359ta2e9jo5nyiknuc46y7aud` (`user_id`),
  KEY `FKdqhen8fv44w9k5wxddauvenp4` (`option_id`),
  CONSTRAINT `FK359ta2e9jo5nyiknuc46y7aud` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`),
  CONSTRAINT `FKdqhen8fv44w9k5wxddauvenp4` FOREIGN KEY (`option_id`) REFERENCES `FORUM_POLL_OPTIONS` (`id`)
);

CREATE TABLE IF NOT EXISTS `FORUM_POLL_VOTES` (
  `poll_id` bigint(20) NOT NULL,
  `user_id` bigint(20) NOT NULL,
  KEY `FKl5kf5s4cn33d9fto5xl2uf5a1` (`user_id`),
  KEY `FK1q80q45amtqe77r0ewmck7j48` (`poll_id`),
  CONSTRAINT `FK1q80q45amtqe77r0ewmck7j48` FOREIGN KEY (`poll_id`) REFERENCES `FORUM_POLLS` (`id`),
  CONSTRAINT `FKl5kf5s4cn33d9fto5xl2uf5a1` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `FORUM_POSTS` (
  `answerCount` bigint(20) DEFAULT 0,
  `creationDate` bigint(20) DEFAULT NULL,
  `dislikes` bigint(20) DEFAULT 0,
  `editDate` bigint(20) DEFAULT NULL,
  `editor_id` bigint(20) DEFAULT NULL,
  `id` bigint(20) NOT NULL,
  `likes` bigint(20) DEFAULT 0,
  `topic_id` bigint(20) DEFAULT NULL,
  `user_id` bigint(20) DEFAULT NULL,
  `views` bigint(20) DEFAULT NULL,
  `content` longtext DEFAULT NULL,
  `title` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `FK5sufyp89lote4ql6ujc2fs5q5` (`user_id`),
  KEY `FKq95gysr99yt0l1j9krgisq629` (`editor_id`),
  KEY `FKfvjqi4bscm5ob7crreic2oelu` (`topic_id`),
  CONSTRAINT `FK5sufyp89lote4ql6ujc2fs5q5` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`),
  CONSTRAINT `FKfvjqi4bscm5ob7crreic2oelu` FOREIGN KEY (`topic_id`) REFERENCES `FORUM_TOPIC` (`id`),
  CONSTRAINT `FKq95gysr99yt0l1j9krgisq629` FOREIGN KEY (`editor_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `FORUM_POST_VIEWS` (
  `id` bigint(20) NOT NULL,
  `post_id` bigint(20) DEFAULT NULL,
  `user_id` bigint(20) DEFAULT NULL,
  `viewed_at` bigint(20) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `FKdjv6yiaylkp0828qs64577kuq` (`post_id`),
  KEY `FKgx9cl50hrr8e4xgpxdy7b5exi` (`user_id`),
  CONSTRAINT `FKdjv6yiaylkp0828qs64577kuq` FOREIGN KEY (`post_id`) REFERENCES `FORUM_POSTS` (`id`),
  CONSTRAINT `FKgx9cl50hrr8e4xgpxdy7b5exi` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `FORUM_POST_VOTES` (
  `id` bigint(20) NOT NULL,
  `post_id` bigint(20) DEFAULT NULL,
  `user_id` bigint(20) DEFAULT NULL,
  `vote_type` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `FK6v79ukcebdgp8nn4gj5lhudg3` (`post_id`),
  KEY `FKhfyl6ia8upreb7qour2fu3em0` (`user_id`),
  CONSTRAINT `FK6v79ukcebdgp8nn4gj5lhudg3` FOREIGN KEY (`post_id`) REFERENCES `FORUM_POSTS` (`id`),
  CONSTRAINT `FKhfyl6ia8upreb7qour2fu3em0` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `FORUM_TOPIC` (
  `category_id` bigint(20) DEFAULT NULL,
  `creationDate` bigint(20) DEFAULT NULL,
  `id` bigint(20) NOT NULL,
  `postCount` bigint(20) DEFAULT 0,
  `user_id` bigint(20) DEFAULT NULL,
  `views` bigint(20) DEFAULT NULL,
  `topic` varchar(35) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK47ri3y2qgdgh0ixhpsvlys877` (`topic`),
  KEY `FKq9tkkaydi9fgs21npw9jwhdpn` (`category_id`),
  KEY `FKs5twqk0k5pp0s3g3wdaq0nm44` (`user_id`),
  CONSTRAINT `FKq9tkkaydi9fgs21npw9jwhdpn` FOREIGN KEY (`category_id`) REFERENCES `FORUM_CATEGORY` (`id`),
  CONSTRAINT `FKs5twqk0k5pp0s3g3wdaq0nm44` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `GALLERY` (
  `gallery_date` date NOT NULL,
  `creator_id` bigint(20) DEFAULT NULL,
  `id` bigint(20) NOT NULL,
  `location` varchar(255) NOT NULL,
  `title` varchar(255) NOT NULL,
  `url` varchar(255) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `FKgre9p8s5akpgdxwt10ks22dgk` (`creator_id`),
  CONSTRAINT `FKgre9p8s5akpgdxwt10ks22dgk` FOREIGN KEY (`creator_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `NOTIFICATION_ITEM` (
  `requires_response` bit(1) NOT NULL,
  `entity_id` bigint(20) NOT NULL,
  `event_start_at` bigint(20) DEFAULT NULL,
  `id` bigint(20) NOT NULL AUTO_INCREMENT,
  `occurred_at` bigint(20) NOT NULL,
  `required_role` varchar(20) DEFAULT NULL,
  `resource_type` varchar(20) NOT NULL,
  `action_type` varchar(30) NOT NULL,
  `idempotency_key` varchar(180) NOT NULL,
  `title` varchar(500) NOT NULL,
  `target_url` varchar(1500) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_notification_item_key` (`idempotency_key`)
);

CREATE TABLE IF NOT EXISTS `NOTIFICATION_PREFERENCE` (
  `email_enabled` bit(1) NOT NULL,
  `webhook_enabled` bit(1) NOT NULL,
  `id` bigint(20) NOT NULL AUTO_INCREMENT,
  `updated_at` bigint(20) NOT NULL,
  `user_id` bigint(20) NOT NULL,
  `resource_type` varchar(20) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_notification_preference_user_resource` (`user_id`,`resource_type`),
  CONSTRAINT `FKewrfyucymlt3r6smt2k8gsh2d` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `NOTIFICATION_RECEIPT` (
  `email_requested` bit(1) NOT NULL,
  `webhook_attempts` int(11) NOT NULL,
  `webhook_requested` bit(1) NOT NULL,
  `acknowledged_at` bigint(20) DEFAULT NULL,
  `email_last_sent_at` bigint(20) DEFAULT NULL,
  `email_next_attempt_at` bigint(20) DEFAULT NULL,
  `id` bigint(20) NOT NULL AUTO_INCREMENT,
  `item_id` bigint(20) NOT NULL,
  `user_id` bigint(20) NOT NULL,
  `webhook_last_sent_at` bigint(20) DEFAULT NULL,
  `webhook_next_attempt_at` bigint(20) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_notification_receipt_user_item` (`user_id`,`item_id`),
  KEY `FKmv4q88g9hg5c2sfgs45b57c6o` (`item_id`),
  CONSTRAINT `FK8rpcx7guo9967tuj7fq696kty` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`),
  CONSTRAINT `FKmv4q88g9hg5c2sfgs45b57c6o` FOREIGN KEY (`item_id`) REFERENCES `NOTIFICATION_ITEM` (`id`)
);

CREATE TABLE IF NOT EXISTS `PHONE` (
  `id` bigint(20) NOT NULL,
  `user_id` bigint(20) DEFAULT NULL,
  `number` varchar(255) DEFAULT NULL,
  `type` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UKaa2r432ndyld2nai3gdmk5ady` (`number`),
  KEY `FKtbyf36jnq9q992mpecv51e8re` (`user_id`),
  CONSTRAINT `FKtbyf36jnq9q992mpecv51e8re` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `SECRET` (
  `isVerifyed` bit(1) DEFAULT NULL,
  `id` bigint(20) NOT NULL,
  `resetTokenTimestamp` bigint(20) DEFAULT NULL,
  `user_id` bigint(20) DEFAULT NULL,
  `verificationTimestamp` bigint(20) DEFAULT NULL,
  `password` varchar(255) DEFAULT NULL,
  `resetToken` varchar(255) DEFAULT NULL,
  `verificationId` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UKivwuo40f49sc4alkesvps23ag` (`user_id`),
  CONSTRAINT `FKlps16nu58nxq6mee76vpgsxt0` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `USER` (
  `birthday` date DEFAULT NULL,
  `canCreateCategory` tinyint(1) DEFAULT 0,
  `isActive` bit(1) DEFAULT NULL,
  `isBlocked` tinyint(1) DEFAULT 0,
  `tokenVersion` int(11) NOT NULL DEFAULT 0,
  `visitedOps` int(11) DEFAULT NULL,
  `id` bigint(20) NOT NULL,
  `lastLogin` bigint(20) DEFAULT NULL,
  `mentor_id` bigint(20) DEFAULT NULL,
  `regestrationDate` bigint(20) DEFAULT NULL,
  `lastLoginIp` varchar(45) DEFAULT NULL,
  `lastLoginCountry` varchar(100) DEFAULT NULL,
  `password` varchar(256) NOT NULL,
  `oidcIssuer` varchar(512) DEFAULT NULL,
  `backgroundUrl` varchar(255) DEFAULT NULL,
  `email` varchar(255) NOT NULL,
  `firstName` varchar(255) NOT NULL,
  `lastName` varchar(255) NOT NULL,
  `oidcSubject` varchar(255) DEFAULT NULL,
  `photoUrl` varchar(255) DEFAULT NULL,
  `phrase` varchar(255) DEFAULT NULL,
  `ribbon` varchar(255) DEFAULT NULL,
  `role` varchar(255) DEFAULT NULL,
  `userName` varchar(255) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UKoso07pudw19e66bs4yp8hwpux` (`email`),
  UNIQUE KEY `UKh1cxpavnnepxfmkdr1owkpqhk` (`userName`),
  UNIQUE KEY `uq_user_oidc_identity` (`oidcIssuer`,`oidcSubject`),
  KEY `FK5dxontd0n62th35ftwid5c41y` (`mentor_id`),
  CONSTRAINT `FK5dxontd0n62th35ftwid5c41y` FOREIGN KEY (`mentor_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `USER_WEBHOOK` (
  `enabled` bit(1) NOT NULL,
  `failure_count` int(11) NOT NULL,
  `disabled_until` bigint(20) DEFAULT NULL,
  `id` bigint(20) NOT NULL AUTO_INCREMENT,
  `last_failure_at` bigint(20) DEFAULT NULL,
  `last_success_at` bigint(20) DEFAULT NULL,
  `user_id` bigint(20) NOT NULL,
  `verified_at` bigint(20) DEFAULT NULL,
  `last_error` varchar(500) DEFAULT NULL,
  `secret_encrypted` varchar(1024) NOT NULL,
  `url_encrypted` varchar(2048) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_user_webhook_user` (`user_id`),
  CONSTRAINT `FK63oshgy69qvm6l87i5a0nnj8h` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`)
);

CREATE TABLE IF NOT EXISTS `YEARLY_FEE` (
  `fee_year` int(11) NOT NULL,
  `id` bigint(20) NOT NULL,
  `user_id` bigint(20) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `FKjgeu4kmqbtieg4kyd1sg7icoo` (`user_id`),
  CONSTRAINT `FKjgeu4kmqbtieg4kyd1sg7icoo` FOREIGN KEY (`user_id`) REFERENCES `USER` (`id`)
);

SET SESSION foreign_key_checks = @wrw_baseline_fk_checks;
