package model.Forum;

import model.User;
import java.util.List;
import java.util.ArrayList;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import jakarta.json.bind.annotation.JsonbTransient;
import jakarta.persistence.CascadeType;
import com.fasterxml.jackson.annotation.JsonIgnore;


@Entity
// Only changed columns are written, so edits never overwrite counters updated atomically in SQL.
@org.hibernate.annotations.DynamicUpdate
// Topic pages list posts newest first and the forum overview needs the newest post per topic;
// profile statistics count and date posts per author.
@Table(name = "FORUM_POSTS", indexes = {
        @jakarta.persistence.Index(name = "IDX_FORUM_POSTS_TITLE", columnList = "title"),
        @jakarta.persistence.Index(name = "IDX_FORUM_POSTS_TOPIC_ACTIVITY", columnList = "topic_id, pinned, last_activity_at, id"),
        @jakarta.persistence.Index(name = "IDX_FORUM_POSTS_TOPIC_CREATED", columnList = "topic_id, creationDate, id"),
        @jakarta.persistence.Index(name = "IDX_FORUM_POSTS_USER_CREATED", columnList = "user_id, creationDate") })
public class ForumPost {
    @Id
    @SequenceGenerator(name = "forumPostSeq", sequenceName = "ZSEQ_fPost_ID", allocationSize = 1, initialValue = 1)
    @GeneratedValue(generator = "forumPostSeq")

    @Column(name = "id", unique = true)
    private Long id;

    @Column(name = "title")
    private String title;

    @Column(name = "content",columnDefinition = "LONGTEXT")
    private String content;

    @Column(name = "creationDate")
    private Long creationDate;

    @Column(name = "editDate")
    private Long editDate;

    @Column(name = "views")
    private Long views;

    /**
     * When content shown with the post changed without the post itself being edited, e.g. the fee
     * list of a Mitgliedsbeiträge post (epoch ms). Read markers older than this count as unread.
     */
    @JsonIgnore
    @JsonbTransient
    @Column(name = "content_changed_at")
    private Long contentChangedAt;

    /**
     * When the post or its discussion last moved (epoch ms): its creation, then every new answer.
     * Topic pages sort by it, and read markers older than it count as unread.
     */
    @Column(name = "last_activity_at")
    private Long lastActivityAt;

    /** Pinned posts are listed first in their topic. Set by moderators only. */
    @Column(name = "pinned", nullable = false, columnDefinition = "boolean default false")
    private boolean pinned;

    /** Locked posts take no new answers, except from moderators. Set by moderators only. */
    @Column(name = "locked", nullable = false, columnDefinition = "boolean default false")
    private boolean locked;

    /** Title and content as plain text for the forum search; kept in step by the setters. */
    @JsonIgnore
    @JsonbTransient
    @Column(name = "search_text", columnDefinition = "LONGTEXT")
    private String searchText;

    @Column(name = "likes", columnDefinition = "bigint default '0'")
    private Long likes;

    @Column(name = "dislikes", columnDefinition = "bigint default '0'")
    private Long dislikes;

    @Column(name = "answerCount", columnDefinition = "bigint default '0'")
    private Long answerCount;

    @ManyToOne(fetch=FetchType.EAGER)
    @JoinColumn(name ="user_id", referencedColumnName="id")
    private User creator;

    @JsonIgnore
    @JsonbTransient
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name="topic_id", referencedColumnName="id")
    private ForumTopic topic;

    @JsonIgnore
    @JsonbTransient
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name = "editor_id",referencedColumnName = "id")
    private User editor;

    @JsonIgnore
    @JsonbTransient
    @OneToMany(mappedBy="post",cascade = {CascadeType.ALL},fetch = FetchType.LAZY )
    private List<ForumAnswer> answers = new ArrayList<>();


    @OneToMany(mappedBy = "post", cascade = {CascadeType.ALL}, fetch = FetchType.LAZY, orphanRemoval = true)
    private List<model.Forum.Polls.Polls> polls = new ArrayList<>();

    @jakarta.persistence.Transient
    private boolean viewed;

    /** The current reader's vote ("LIKE", "DISLIKE" or null); filled for the single-post request. */
    @jakarta.persistence.Transient
    private String myVote;

    public String getMyVote() {
        return myVote;
    }

    public void setMyVote(String myVote) {
        this.myVote = myVote;
    }


    public ForumPost(){}

    public ForumPost(String title, String content, Long creationDate, Long editDate, Long likes,
            Long dislikes) {
        this.title = title;
        this.content = content;
        this.creationDate = creationDate;
        this.editDate = editDate;
        this.likes = likes;
        this.dislikes = dislikes;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
        refreshSearchText();
    }

    @jakarta.json.bind.annotation.JsonbTypeSerializer(tools.ForumContentSerializer.class)
    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
        refreshSearchText();
    }

    private void refreshSearchText() {
        // Titles written before 2026-12-14 may still hold entities; searchText decodes them.
        String head = tools.HtmlSanitizer.searchText(title);
        String body = tools.HtmlSanitizer.searchText(content);
        this.searchText = (head + " " + body).trim();
    }

    @JsonIgnore
    @JsonbTransient
    public String getSearchText() {
        return searchText;
    }

    public Long getLastActivityAt() {
        return lastActivityAt;
    }

    public void setLastActivityAt(Long lastActivityAt) {
        this.lastActivityAt = lastActivityAt;
    }

    public boolean isPinned() {
        return pinned;
    }

    public void setPinned(boolean pinned) {
        this.pinned = pinned;
    }

    public boolean isLocked() {
        return locked;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
    }

    public Long getCreationDate() {
        return creationDate;
    }

    public void setCreationDate(Long creationDate) {
        this.creationDate = creationDate;
    }

    public Long getEditDate() {
        return editDate;
    }

    public void setEditDate(Long editDate) {
        this.editDate = editDate;
    }

    public Long getLikes() {
        return likes;
    }

    public void setLikes(Long likes) {
        this.likes = likes;
    }

    public Long getDislikes() {
        return dislikes;
    }

    public void setDislikes(Long dislikes) {
        this.dislikes = dislikes;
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

    public String getCreatorPhotoUrl() {
        return creator != null ? creator.getPhotoUrl() : null;
    }

    public void setCreator(User creator) {
        this.creator = creator;
    }
    @JsonIgnore
    @JsonbTransient
    public User getEditor() {
        return editor;
    }

    @JsonIgnore
    @JsonbTransient
    public void setEditor(User editor) {
        this.editor = editor;
    }
    @JsonIgnore
    @JsonbTransient
    public List<ForumAnswer> getAnswers() {
        return answers;
    }

    public void incAnswerCount(){
        this.answerCount ++;
    }
    public void decAnswerCount(){
        this.answerCount --;
    }

    @JsonIgnore
    @JsonbTransient
    public void setAnswers(List<ForumAnswer> answers) {
        this.answers = answers;
    }
    @JsonIgnore
    @JsonbTransient
    public ForumTopic getTopic() {
        return topic;
    }

    @JsonIgnore
    @JsonbTransient
    public void setTopic(ForumTopic topic) {
        this.topic = topic;
    }

    public boolean isViewed() {
        return viewed;
    }

    public void setViewed(boolean viewed) {
        this.viewed = viewed;
    }

    public Long getTopicId() {
        return topic != null ? topic.getId() : null;
    }

    public String getTopicName() {
        return topic != null ? topic.getTopic() : null;
    }

    public Long getCategoryId() {
        return (topic != null && topic.getCategory() != null) ? topic.getCategory().getId() : null;
    }

    public String getCategoryName() {
        return (topic != null && topic.getCategory() != null) ? topic.getCategory().getCategory() : null;
    }

    public Long getAnswerCount() {
        return answerCount;
    }

    public void setAnswerCount(Long answerCount) {
        this.answerCount = answerCount;
    }
    public Long getViews() {
        return views;
    }

    public void setViews(Long views) {
        this.views = views;
    }

    @JsonIgnore
    @JsonbTransient
    public Long getContentChangedAt() {
        return contentChangedAt;
    }

    public void setContentChangedAt(Long contentChangedAt) {
        this.contentChangedAt = contentChangedAt;
    }

    @jakarta.json.bind.annotation.JsonbTypeSerializer(tools.ForumPollsSerializer.class)
    public List<model.Forum.Polls.Polls> getPolls() {
        return polls;
    }

    public void setPolls(List<model.Forum.Polls.Polls> polls) {
        this.polls = polls;
    }
}
