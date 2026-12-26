package model.Forum;


import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.GeneratedValue;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.FetchType;

import jakarta.persistence.ManyToOne;

import model.User;

@Entity
// Answers are paged per post in creation order; profile statistics count and date answers per author.
@Table(name = "FORUM_ANSWERS", indexes = {
        @jakarta.persistence.Index(name = "IDX_FORUM_ANSWERS_POST_CREATED", columnList = "post_id, creationDate, id"),
        @jakarta.persistence.Index(name = "IDX_FORUM_ANSWERS_USER_CREATED", columnList = "user_id, creationDate") })
@org.hibernate.annotations.DynamicUpdate
public class ForumAnswer {

    @Id
    @SequenceGenerator(name = "fAnswerSeq", sequenceName = "ZSEQ_fAnswer_ID", allocationSize = 1, initialValue = 1)
    @GeneratedValue(generator = "fAnswerSeq")

    @Column(name = "id", unique = true)
    private Long id;

    @Column(name = "content", columnDefinition = "LONGTEXT")
    private String content;

    @Column(name = "creationDate")
    private Long creationDate;

    @Column(name = "editDate")
    private Long editDate;

    /** Content as plain text for the forum search; kept in step by {@link #setContent}. */
    @JsonIgnore
    @jakarta.persistence.Basic(fetch = FetchType.LAZY)
    @Column(name = "search_text", columnDefinition = "LONGTEXT")
    private String searchText;

    /** The current reader's vote ("LIKE", "DISLIKE" or null); filled for answer lists. */
    @jakarta.persistence.Transient
    private String myVote;

    @Column(name = "likes", columnDefinition = "bigint default '0'")
    private Long likes;

    @Column(name = "dislikes", columnDefinition = "bigint default '0'")
    private Long dislikes;

    @JsonIgnore
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name="post_id", referencedColumnName="id")
    private ForumPost post;

    @ManyToOne(fetch=FetchType.EAGER)
    @JoinColumn(name ="user_id", referencedColumnName="id")
    private User creator;

    @JsonIgnore
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name = "editor_id",referencedColumnName = "id")
    private User editor;


    /** Jackson 3 would otherwise bind JSON through the convenience constructor. */
    @com.fasterxml.jackson.annotation.JsonCreator
    public ForumAnswer(){}

    public ForumAnswer(String content, Long creationDate, Long editDate, Long likes, Long dislikes) {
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

    @tools.jackson.databind.annotation.JsonSerialize(using = tools.ForumContentSerializer.class)
    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
        this.searchText = tools.HtmlSanitizer.searchText(content);
    }

    @JsonIgnore
    public String getSearchText() {
        return searchText;
    }

    public String getMyVote() {
        return myVote;
    }

    public void setMyVote(String myVote) {
        this.myVote = myVote;
    }

    /** Id of the post this answer belongs to. */
    public Long getPostId() {
        return post != null ? post.getId() : null;
    }

    public Long getCreationDate() {
        return creationDate;
    }

    public void setCreationDate(long creationDate) {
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
    public ForumPost getPost() {
        return post;
    }

    @JsonIgnore
    public void setPost(ForumPost post) {
        this.post = post;
    }

    @JsonIgnore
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
    public User getEditor() {
        return editor;
    }

    @JsonIgnore
    public void setEditor(User editor) {
        this.editor = editor;
    }

}
