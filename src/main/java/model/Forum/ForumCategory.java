package model.Forum;
// Datentypen
import java.util.List;
import java.util.ArrayList;
//Datenbank Gedöns
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Column;
import jakarta.persistence.FetchType;
import jakarta.persistence.CascadeType;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;

// helper
import helper.Deserialization;
//Models
import model.User;



//Security
@Entity
// Only changed columns are written, so edits never overwrite counters updated atomically in SQL.
@org.hibernate.annotations.DynamicUpdate
@Table(name = "FORUM_CATEGORY")
public class ForumCategory {

    @Id
    @SequenceGenerator(name = "fCategorySeq", sequenceName = "ZSEQ_fCategory_ID", allocationSize = 1, initialValue = 1)
    @GeneratedValue(generator = "fCategorySeq")

    @Column(name = "id", unique = true)
    private Long id;

    @NotBlank(message = "Category is required")
    @Size(min = 4, max = 35, message = "Der Name der Kategorie muss 4 bis 35 Zeichen lang sein.")
    @Column(name = "category", unique = true)
    private String category;

    @Column(name = "creationDate")
    private Long creationDate;

    @Column(name = "topicCount", columnDefinition = "bigint default 0")
    private Long topicCount;

    @tools.jackson.databind.annotation.JsonDeserialize(using = Deserialization.class)
    @Digits(integer = 10, fraction = 0, message = "Position muss eine Nummer sein")
    @Min(value = 0, message = "Position must be at least 0")
    @Column(name = "position", columnDefinition = "bigint default 0")
    private Long position;

    /** Lowest role that may read the category; required (migration 2026-12-19_forum_category_visibility_not_null). */
    @Column(name = "visibility", nullable = false)
    private String visibility;

    /**
     * Minimum role that may create topics and posts here (e.g. Vorstand for announcements).
     * Null: everyone who can read the category. Answers only need read access.
     */
    @Column(name = "post_role", length = 20)
    private String postRole;

    //relationships
    // Lazy: topics and posts load their category for name and visibility, never its creator. Category lists fetch it.
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name ="user_id", referencedColumnName="id")
    private User creator;

    @JsonIgnore
    @OneToMany(mappedBy="category",cascade = {CascadeType.ALL},fetch=FetchType.LAZY)
    private List<ForumTopic> topics = new ArrayList<>();

    /** Jackson 3 would otherwise bind JSON through the convenience constructor. */
    @com.fasterxml.jackson.annotation.JsonCreator
    public ForumCategory(){}

    public ForumCategory(String category, Long creationDate, Long topicCount, Long position, String visibility, User creator,
            List<ForumTopic> topics) {
        this.category = category;
        this.creationDate = creationDate;
        this.topicCount = topicCount;
        this.position = position;
        this.visibility = visibility;
        this.creator = creator;
        this.topics = topics;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }
    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public Long getPosition() {
        return position;
    }

    public void setPosition(Long order) {
        this.position = order;
    }

    public Long getCreationDate() {
        return creationDate;
    }

    public void setCreationDate(long creationDate) {
        this.creationDate = creationDate;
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

    public void setCreator(User creator) {
        this.creator = creator;
    }

    @JsonIgnore
    public List<ForumTopic> getTopics() {
        return topics;
    }

    @JsonIgnore
    public void setTopics(List<ForumTopic> topics) {
        this.topics = topics;
    }

    public void setTopicCount(Long topicCount){
        this.topicCount = topicCount;
    }

    public Long getTopicCount() {
        return topicCount;
    }

    public String getVisibility() {
        return visibility;
    }

    public void setVisibility(String visibility) {
        this.visibility = visibility;
    }



    public String getPostRole() {
        return postRole;
    }

    public void setPostRole(String postRole) {
        this.postRole = postRole;
    }

    /** Whether a user with this role may read the category; hidden ones look missing. */
    public boolean isVisibleTo(String role) {
        return model.Users.Roles.hasRequiredRole(role,
                visibility == null || visibility.isBlank() ? model.Users.Roles.VSISITOR : visibility);
    }

    /** The role needed to create topics and posts: the post role, but never below the visibility. */
    public String effectivePostRole() {
        String read = visibility == null || visibility.isBlank() ? model.Users.Roles.VSISITOR : visibility;
        if (postRole == null || postRole.isBlank()) return read;
        return model.Users.Roles.hasRequiredRole(postRole, read) ? postRole : read;
    }
}
