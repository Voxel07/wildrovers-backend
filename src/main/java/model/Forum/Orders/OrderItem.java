package model.Forum.Orders;

import java.math.BigDecimal;
import java.time.LocalDate;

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
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/** One thing that can be ordered in a collective order, with an optional price per piece. */
@Entity
@Table(name = "FORUM_ORDER_ITEMS", indexes = @Index(name = "IDX_FORUM_ORDER_ITEMS_ORDER", columnList = "order_id"))
public class OrderItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private CollectiveOrder collectiveOrder;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    /** Price per piece in euro; null when unknown. */
    @Column(name = "price", precision = 10, scale = 2)
    private BigDecimal price;

    /** Optional http(s) link to this item, e.g. its page in the shop. */
    @Column(name = "link", length = 2048)
    private String link;

    @Column(name = "position", nullable = false)
    private Integer position = 0;

    /** Member who added the item to an existing order (no foreign key); null when the organizer created it. */
    @Column(name = "added_by")
    private Long addedBy;

    /** Day the organizer ordered the item at the shop; null while it is not ordered. */
    @Column(name = "ordered_on")
    private LocalDate orderedOn;

    /** Optional http(s) link to follow the shipment of the ordered item. */
    @Column(name = "tracking_link", length = 2048)
    private String trackingLink;

    /** Day the ordered item arrived with the organizer; null while not delivered. */
    @Column(name = "delivered_on")
    private LocalDate deliveredOn;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public CollectiveOrder getCollectiveOrder() { return collectiveOrder; }
    public void setCollectiveOrder(CollectiveOrder collectiveOrder) { this.collectiveOrder = collectiveOrder; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }

    public String getLink() { return link; }
    public void setLink(String link) { this.link = link; }

    public Integer getPosition() { return position; }
    public void setPosition(Integer position) { this.position = position; }

    public Long getAddedBy() { return addedBy; }
    public void setAddedBy(Long addedBy) { this.addedBy = addedBy; }

    public LocalDate getOrderedOn() { return orderedOn; }
    public void setOrderedOn(LocalDate orderedOn) { this.orderedOn = orderedOn; }

    public String getTrackingLink() { return trackingLink; }
    public void setTrackingLink(String trackingLink) { this.trackingLink = trackingLink; }

    public LocalDate getDeliveredOn() { return deliveredOn; }
    public void setDeliveredOn(LocalDate deliveredOn) { this.deliveredOn = deliveredOn; }
}
