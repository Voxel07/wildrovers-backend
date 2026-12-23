package model.Forum.Orders;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import model.User;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/** How many pieces of one item a member ordered, and whether that is paid. One row per item and member. */
@Entity
@Table(name = "FORUM_ORDER_ENTRIES",
        uniqueConstraints = @UniqueConstraint(name = "UK_FORUM_ORDER_ENTRY_ITEM_USER", columnNames = { "item_id", "user_id" }),
        indexes = {
                @Index(name = "IDX_FORUM_ORDER_ENTRIES_ORDER", columnList = "order_id"),
                @Index(name = "IDX_FORUM_ORDER_ENTRIES_USER", columnList = "user_id") })
public class OrderEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The order of the item, kept here so an order's entries load in one query. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private CollectiveOrder collectiveOrder;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "item_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private OrderItem item;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private User user;

    @Column(name = "quantity", nullable = false)
    private Integer quantity;

    @Column(name = "paid", nullable = false)
    private Boolean paid = false;

    /** When the entry was marked as paid (epoch ms). */
    @Column(name = "paid_at")
    private Long paidAt;

    /** When the organizer handed the item out to the member (epoch ms); null while not handed out. */
    @Column(name = "handed_out_at")
    private Long handedOutAt;

    /** When the member confirmed having received it (epoch ms); null until then. */
    @Column(name = "received_at")
    private Long receivedAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public CollectiveOrder getCollectiveOrder() { return collectiveOrder; }
    public void setCollectiveOrder(CollectiveOrder collectiveOrder) { this.collectiveOrder = collectiveOrder; }

    public OrderItem getItem() { return item; }
    public void setItem(OrderItem item) { this.item = item; }

    public User getUser() { return user; }
    public void setUser(User user) { this.user = user; }

    public Integer getQuantity() { return quantity; }
    public void setQuantity(Integer quantity) { this.quantity = quantity; }

    public Boolean getPaid() { return paid; }
    public void setPaid(Boolean paid) { this.paid = paid; }

    public Long getPaidAt() { return paidAt; }
    public void setPaidAt(Long paidAt) { this.paidAt = paidAt; }

    public Long getHandedOutAt() { return handedOutAt; }
    public void setHandedOutAt(Long handedOutAt) { this.handedOutAt = handedOutAt; }

    public Long getReceivedAt() { return receivedAt; }
    public void setReceivedAt(Long receivedAt) { this.receivedAt = receivedAt; }

    public Long getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Long updatedAt) { this.updatedAt = updatedAt; }
}
