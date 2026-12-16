package model.Forum;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import model.User;

@Entity
// One read marker per user and post.
@Table(name = "FORUM_POST_VIEWS", uniqueConstraints = @jakarta.persistence.UniqueConstraint(
        name = "UK_FORUM_POST_VIEWS_USER_POST", columnNames = { "user_id", "post_id" }))
public class ForumPostView {

    @Id
    @SequenceGenerator(name = "forumPostViewSeq", sequenceName = "ZSEQ_POST_VIEW_ID", allocationSize = 1, initialValue = 1)
    @GeneratedValue(generator = "forumPostViewSeq")
    @Column(name = "id", unique = true)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "post_id")
    private ForumPost post;

    @Column(name = "viewed_at")
    private Long viewedAt;

    public ForumPostView() {
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public User getUser() {
        return user;
    }

    public void setUser(User user) {
        this.user = user;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public ForumPost getPost() {
        return post;
    }

    public void setPost(ForumPost post) {
        this.post = post;
    }

    public Long getViewedAt() {
        return viewedAt;
    }

    public void setViewedAt(Long viewedAt) {
        this.viewedAt = viewedAt;
    }
}
