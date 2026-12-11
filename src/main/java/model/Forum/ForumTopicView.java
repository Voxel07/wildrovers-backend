package model.Forum;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * When a user last opened a topic whose content is not made of posts (the Teamkasse). Compared
 * with {@link ForumTopic#getContentChangedAt()} to tell whether the topic is read. Kept without
 * foreign keys: deleting the topic or the user removes the rows explicitly.
 */
@Entity
@Table(name = "FORUM_TOPIC_VIEWS", uniqueConstraints = @UniqueConstraint(
        name = "UK_FORUM_TOPIC_VIEWS_USER_TOPIC", columnNames = { "user_id", "topic_id" }))
public class ForumTopicView {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "topic_id", nullable = false)
    private Long topicId;

    @Column(name = "viewed_at", nullable = false)
    private Long viewedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public Long getTopicId() { return topicId; }
    public void setTopicId(Long topicId) { this.topicId = topicId; }

    public Long getViewedAt() { return viewedAt; }
    public void setViewedAt(Long viewedAt) { this.viewedAt = viewedAt; }
}
