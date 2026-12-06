package model;

import java.math.BigDecimal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The yearly fee collection of one year: the amount and the forum post (in the Mitgliedsbeiträge
 * topic) that shows the list of members. Whether a member has paid is the {@link YearlyFee} of
 * that year; a member's own report waits as a {@link FeeClaim} until Vorstand or Admin approve it.
 */
@Entity
@Table(name = "FEE_ROUND")
public class FeeRound {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "fee_year", nullable = false, unique = true)
    private Integer feeYear;

    /** The fee per member; the suggested amount when a payment is approved. */
    @Column(name = "amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    /** The post that shows this year's list; null when the post was deleted. Kept without a foreign key. */
    @Column(name = "forum_post_id", unique = true)
    private Long forumPostId;

    @Column(name = "created_by_name", nullable = false, length = 100)
    private String createdByName;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Integer getFeeYear() { return feeYear; }
    public void setFeeYear(Integer feeYear) { this.feeYear = feeYear; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public Long getForumPostId() { return forumPostId; }
    public void setForumPostId(Long forumPostId) { this.forumPostId = forumPostId; }

    public String getCreatedByName() { return createdByName; }
    public void setCreatedByName(String createdByName) { this.createdByName = createdByName; }

    public Long getCreatedAt() { return createdAt; }
    public void setCreatedAt(Long createdAt) { this.createdAt = createdAt; }
}
