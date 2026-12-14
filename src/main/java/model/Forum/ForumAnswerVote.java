package model.Forum;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import model.User;

/**
 * One like or dislike of an answer; one vote per user and answer. The rows go with their answer
 * or user in the database (ON DELETE CASCADE), so the many bulk deletes of answers need no extra step.
 */
@Entity
@Table(name = "FORUM_ANSWER_VOTES", uniqueConstraints = @jakarta.persistence.UniqueConstraint(
        name = "UK_FORUM_ANSWER_VOTES_USER_ANSWER", columnNames = { "user_id", "answer_id" }),
        indexes = @jakarta.persistence.Index(name = "IDX_FORUM_ANSWER_VOTES_ANSWER", columnList = "answer_id"))
public class ForumAnswerVote {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "answer_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private ForumAnswer answer;

    @Column(name = "vote_type", nullable = false, length = 10)
    private String voteType; // "LIKE" or "DISLIKE"

    public Long getId() { return id; }
    public User getUser() { return user; }
    public void setUser(User user) { this.user = user; }
    public ForumAnswer getAnswer() { return answer; }
    public void setAnswer(ForumAnswer answer) { this.answer = answer; }
    public String getVoteType() { return voteType; }
    public void setVoteType(String voteType) { this.voteType = voteType; }
}
