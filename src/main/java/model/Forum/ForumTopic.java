package model.Forum;

import java.util.ArrayList;
import java.util.List;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.persistence.FetchType;
import jakarta.json.bind.annotation.JsonbTransient;
import jakarta.persistence.CascadeType;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import jakarta.persistence.JoinColumn;

import model.User;

@Entity
// Only changed columns are written, so edits never overwrite counters updated atomically in SQL.
@org.hibernate.annotations.DynamicUpdate
// Topic names are unique per category, not across the whole forum.
@Table(name = "FORUM_TOPIC", uniqueConstraints = @jakarta.persistence.UniqueConstraint(
        name = "UK_FORUM_TOPIC_CATEGORY_TOPIC", columnNames = { "category_id", "topic" }),
        indexes = @jakarta.persistence.Index(name = "IDX_FORUM_TOPIC_CATEGORY_CREATED",
                columnList = "category_id, creationDate, id"))
public class ForumTopic {

    /** {@link #specialType} of the Teamkasse topic: it shows the team cash instead of posts. */
    public static final String TREASURY = "TREASURY";
    /**
     * {@link #specialType} of the Mitgliedsbeiträge topic: a normal topic with one post per year
     * that carries that year's fee list (see model.FeeRound).
     */
    public static final String FEES = "FEES";

    @Id
    @SequenceGenerator(name = "fTopicSeq", sequenceName = "ZSEQ_fTopic_ID",allocationSize = 1,initialValue = 1)
    @GeneratedValue(generator = "fTopicSeq")

    @Column(name = "id", unique = true)
    private Long id;

    @NotBlank(message = "Topic is required")
    @Size(min = 3, max = 35, message = "Topic must be between 3 and 35 characters")
    @Column(name = "topic")
    private String topic;

    @Column(name = "creationDate")
    private Long creationDate;

    @Column(name = "postCount", columnDefinition = "bigint default 0")
    private Long postCount;

    @Column(name = "views")
    private Long views;

    /**
     * Null for a normal topic. {@link #TREASURY} for the Teamkasse topic, which holds no posts;
     * {@link #FEES} for the Mitgliedsbeiträge topic.
     * A unique index allows each special type once. Set only when the topic is created.
     */
    @Column(name = "special_type", length = 20, unique = true)
    private String specialType;

    /**
     * Teamkasse topic only: when its bookings last changed (epoch ms). Readers whose topic read
     * marker ({@link ForumTopicView}) is older see the topic as unread. Null: never changed.
     */
    @JsonIgnore
    @JsonbTransient
    @Column(name = "content_changed_at")
    private Long contentChangedAt;

    //relationships
    // Lazy: a post or answer loads its topic for the names, never the topic's creator. Topic lists fetch it.
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name ="user_id", referencedColumnName="id")
    private User creator;

    @JsonIgnore
    @JsonbTransient
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name ="category_id", referencedColumnName="id")
    private ForumCategory category;

    @JsonIgnore
    @JsonbTransient
    @OneToMany(mappedBy = "topic",cascade = {CascadeType.ALL},fetch = FetchType.LAZY)
    private List<ForumPost> posts = new ArrayList<>();

    /**
     * Summary of the most recently active post (newest post or newest answer), filled for topic
     * lists so the UI needs no extra request per topic.
     */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record LatestPost(Long id, String title, String creator, Long creationDate, Long lastActivityAt) { }

    @jakarta.persistence.Transient
    private LatestPost latestPost;

    /** True when the current reader has viewed every post of the topic (null when not computed). */
    @jakarta.persistence.Transient
    private Boolean allViewed;

    public ForumTopic(){}

    public LatestPost getLatestPost() {
        return latestPost;
    }

    public void setLatestPost(LatestPost latestPost) {
        this.latestPost = latestPost;
    }

    public Boolean getAllViewed() {
        return allViewed;
    }

    public void setAllViewed(Boolean allViewed) {
        this.allViewed = allViewed;
    }

    public ForumTopic(String topic, Long creationDate, User creator, ForumCategory category) {
        this.topic = topic;
        this.creationDate = creationDate;
        this.creator = creator;
        this.category = category;
    }

    public Long getPostCount() {
        return postCount;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTopic() {
        return topic;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    public Long getCreationDate() {
        return creationDate;
    }

    public void setCreationDate(long creationDate) {
        this.creationDate = creationDate;
    }
    @JsonIgnore
    @JsonbTransient
    public User getCreatorObj(){
        return creator;
    }
    public String getCreator() {
        return creator != null ? creator.getUserName() : "deleted";
    }

    /** Id of the creator, null for removed accounts; the UI decides ownership by id, not by name. */
    public Long getCreatorId() {
        return creator != null ? creator.getId() : null;
    }

    public void setCreator(User creator) {
        this.creator = creator;
    }
    @JsonIgnore
    @JsonbTransient
    public ForumCategory getCategory() {
        return category;
    }

    @JsonIgnore
    @JsonbTransient
    public void setCategory(ForumCategory category) {
        this.category = category;
    }

    public Long getCategoryId() {
        return category != null ? category.getId() : null;
    }

    public String getCategoryName() {
        return category != null ? category.getCategory() : null;
    }

    /** Minimum role that may create posts in this topic's category (see ForumCategory#effectivePostRole). */
    public String getPostRole() {
        return category != null && org.hibernate.Hibernate.isInitialized(category) ? category.effectivePostRole() : null;
    }
    @JsonIgnore
    @JsonbTransient
    public List<ForumPost> getPosts() {
        return posts;
    }

    @JsonIgnore
    @JsonbTransient
    public void setPosts(List<ForumPost> posts) {
        this.posts = posts;
    }

    public void incPostCount() {
        this.postCount ++;
    }

    public void decPostCount() {
        this.postCount --;
    }

    public void setPostCount(Long postCount){
        this.postCount = postCount;
    }

    public String getSpecialType() {
        return specialType;
    }

    public void setSpecialType(String specialType) {
        this.specialType = specialType;
    }

    @JsonIgnore
    @JsonbTransient
    public Long getContentChangedAt() {
        return contentChangedAt;
    }

    public void setContentChangedAt(Long contentChangedAt) {
        this.contentChangedAt = contentChangedAt;
    }

    public Long getViews() {
        return views;
    }

    public void setViews(Long views) {
        this.views = views;
    }
}
