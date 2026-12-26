package model.Forum.Polls;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Id;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Column;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.CascadeType;
import jakarta.persistence.FetchType;
import jakarta.persistence.SequenceGenerator;
import model.Forum.ForumPost;
import model.User;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.JoinTable;
import java.util.List;
import java.util.ArrayList;
import java.time.LocalDate;
import java.time.ZoneId;

@Entity
@Table(name = "FORUM_POLLS")
public class Polls {
    private static final ZoneId POLL_TIME_ZONE = ZoneId.of("Europe/Berlin");
    public static final int LINK_MAX_LENGTH = 2048;
    @Id
    @SequenceGenerator(name = "forumPollSeq", sequenceName = "ZSEQ_fPoll_ID", allocationSize = 1, initialValue = 1)
    @GeneratedValue(generator = "forumPollSeq")
    @Column(name = "id", unique = true)
    private Long id;

    @Column(name = "question")
    private String question;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "post_id")
    @com.fasterxml.jackson.annotation.JsonIgnore
    private ForumPost post;

    @org.hibernate.annotations.BatchSize(size = 200)
    @OneToMany(mappedBy = "poll", cascade = CascadeType.ALL, fetch = FetchType.LAZY, orphanRemoval = true)
    private List<PollOptions> options = new ArrayList<>();

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(name = "FORUM_POLL_VOTES", joinColumns = @JoinColumn(name = "poll_id"), inverseJoinColumns = @JoinColumn(name = "user_id"))
    @com.fasterxml.jackson.annotation.JsonIgnore
    private List<User> votedUsers = new ArrayList<>();

    @Column(name = "allow_multiple", columnDefinition = "boolean default false")
    private Boolean allowMultiple = false;

    @Column(name = "anonymous", columnDefinition = "boolean default false")
    private Boolean anonymous = false;

    /** Most options one user may choose in a multiple-choice poll; null means no limit. */
    @Column(name = "max_votes")
    private Integer maxVotes;

    /** Optional http(s) link with more information about the poll. */
    @Column(name = "link", length = LINK_MAX_LENGTH)
    private String link;

    @Column(name = "creator_id")
    private Long creatorId;

    @Column(name = "closing_date")
    private LocalDate closingDate;

    @Column(name = "closed_at")
    private Long closedAt;

    @jakarta.persistence.Transient
    private boolean closingDateProvided;

    /** Whether the request named the options: an update without them must not delete them all. */
    @jakarta.persistence.Transient
    private boolean optionsProvided;

    public Long getCreatorId() {
        return creatorId;
    }

    public void setCreatorId(Long creatorId) {
        this.creatorId = creatorId;
    }

    public LocalDate getClosingDate() {
        return closingDate;
    }

    public void setClosingDate(LocalDate closingDate) {
        this.closingDate = closingDate;
        this.closingDateProvided = true;
    }

    public boolean closingDateProvided() {
        return closingDateProvided;
    }

    public Long getClosedAt() {
        return closedAt;
    }

    public void setClosedAt(Long closedAt) {
        this.closedAt = closedAt;
    }

    public boolean isClosed() {
        return closedAt != null || (closingDate != null && closingDate.isBefore(today()));
    }

    public static LocalDate today() {
        return LocalDate.now(POLL_TIME_ZONE);
    }

    public Polls() {
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getQuestion() {
        return question;
    }

    public Boolean getAllowMultiple() {
        return allowMultiple;
    }

    public void setAllowMultiple(Boolean allowMultiple) {
        this.allowMultiple = allowMultiple;
    }

    public Boolean getAnonymous() {
        return anonymous;
    }

    public void setAnonymous(Boolean anonymous) {
        this.anonymous = anonymous;
    }

    public Integer getMaxVotes() {
        return maxVotes;
    }

    public void setMaxVotes(Integer maxVotes) {
        this.maxVotes = maxVotes;
    }

    public String getLink() {
        return link;
    }

    public void setLink(String link) {
        this.link = link;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public ForumPost getPost() {
        return post;
    }

    public void setPost(ForumPost post) {
        this.post = post;
    }

    public List<PollOptions> getOptions() {
        return options;
    }

    public void setOptions(List<PollOptions> options) {
        this.options = options;
        this.optionsProvided = true;
    }

    public boolean optionsProvided() {
        return optionsProvided;
    }

    public List<User> getVotedUsers() {
        return votedUsers;
    }

    public void setVotedUsers(List<User> votedUsers) {
        this.votedUsers = votedUsers;
    }
}
