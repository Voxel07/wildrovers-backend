package model.Forum.Orders;

import java.math.BigDecimal;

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

    @Column(name = "position", nullable = false)
    private Integer position = 0;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public CollectiveOrder getCollectiveOrder() { return collectiveOrder; }
    public void setCollectiveOrder(CollectiveOrder collectiveOrder) { this.collectiveOrder = collectiveOrder; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }

    public Integer getPosition() { return position; }
    public void setPosition(Integer position) { this.position = position; }
}
