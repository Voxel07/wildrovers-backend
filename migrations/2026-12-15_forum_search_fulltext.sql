-- MariaDB 10.5+. Safe to re-run. Full-text indexes for the forum search.
-- Without them the backend falls back to scanning every post and answer with LIKE '%word%',
-- which saturates the database at a few hundred requests per second (docs/benchmark-native-vs-jvm.md).
-- With them a search word must start a word in the text (prefix match): "abend" no longer finds
-- "Grillabend". Words shorter than 3 characters or InnoDB stopwords still use the LIKE scan.
CREATE FULLTEXT INDEX IF NOT EXISTS FT_FORUM_POSTS_SEARCH ON FORUM_POSTS (search_text);
CREATE FULLTEXT INDEX IF NOT EXISTS FT_FORUM_ANSWERS_SEARCH ON FORUM_ANSWERS (search_text);
