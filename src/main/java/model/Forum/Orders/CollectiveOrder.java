package model.Forum.Orders;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import model.Forum.ForumPost;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * A collective order (Sammelbestellung) inside a forum post: a list of items that members sign up
 * for with a quantity. The organizer sees what has to be ordered in total and marks who has paid.
 * Deleting the post deletes the order with its items and entries (foreign keys ON DELETE CASCADE).
 */
@Entity
@Table(name = "FORUM_ORDERS", indexes = @Index(name = "IDX_FORUM_ORDERS_POST", columnList = "post_id"))
public class CollectiveOrder {

    private static final ZoneId TIME_ZONE = ZoneId.of("Europe/Berlin");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "post_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private ForumPost post;

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    @Column(name = "description", length = 1000)
    private String description;

    /** Optional http(s) link, e.g. to the shop. */
    @Column(name = "link", length = 2048)
    private String link;

    /** User who created the order (no foreign key: the order stays when the account is deleted). */
    @Column(name = "creator_id")
    private Long creatorId;

    /** Last day members can sign up or change their entries; null for no deadline. */
    @Column(name = "closing_date")
    private LocalDate closingDate;

    /** When the organizer closed the order (epoch ms); null while it is open. */
    @Column(name = "closed_at")
    private Long closedAt;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    /** Signed-in users from Frischling up may add items while the order is open. */
    @Column(name = "allow_member_items", nullable = false)
    private Boolean allowMemberItems = false;

    @OneToMany(mappedBy = "collectiveOrder", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("position ASC, id ASC")
    private List<OrderItem> items = new ArrayList<>();

    public static LocalDate today() {
        return LocalDate.now(TIME_ZONE);
    }

    /** Closed by the organizer or past its deadline: members can no longer change their entries. */
    public boolean isClosed() {
        return closedAt != null || (closingDate != null && closingDate.isBefore(today()));
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public ForumPost getPost() { return post; }
    public void setPost(ForumPost post) { this.post = post; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getLink() { return link; }
    public void setLink(String link) { this.link = link; }

    public Long getCreatorId() { return creatorId; }
    public void setCreatorId(Long creatorId) { this.creatorId = creatorId; }

    public LocalDate getClosingDate() { return closingDate; }
    public void setClosingDate(LocalDate closingDate) { this.closingDate = closingDate; }

    public Long getClosedAt() { return closedAt; }
    public void setClosedAt(Long closedAt) { this.closedAt = closedAt; }

    public Long getCreatedAt() { return createdAt; }
    public void setCreatedAt(Long createdAt) { this.createdAt = createdAt; }

    public boolean isAllowMemberItems() { return Boolean.TRUE.equals(allowMemberItems); }
    public void setAllowMemberItems(Boolean allowMemberItems) { this.allowMemberItems = allowMemberItems; }

    public List<OrderItem> getItems() { return items; }
    public void setItems(List<OrderItem> items) { this.items = items; }
}
