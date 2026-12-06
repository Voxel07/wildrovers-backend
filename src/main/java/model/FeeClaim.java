package model;

import java.time.LocalDate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * A member's report that they paid the fee of a year. It waits (PENDING) until Vorstand or Admin
 * approve it, which books the payment in the Teamkasse and marks the fee as paid; the claim is
 * then removed. A rejected claim stays (REJECTED, with the reason) until the member reports again.
 */
@Entity
@Table(name = "FEE_CLAIM", uniqueConstraints = @UniqueConstraint(
        name = "uk_fee_claim_year_user", columnNames = { "fee_year", "user_id" }))
public class FeeClaim {

    public static final String PENDING = "PENDING";
    public static final String REJECTED = "REJECTED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "fee_year", nullable = false)
    private Integer feeYear;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private User user;

    @Column(name = "status", nullable = false, length = 10)
    private String status;

    /** BANK or PAYPAL: where the member says the money went. */
    @Column(name = "account", nullable = false, length = 10)
    private String account;

    /** When the member says they paid. */
    @Column(name = "paid_on", nullable = false)
    private LocalDate paidOn;

    @Column(name = "note", length = 255)
    private String note;

    @Column(name = "claimed_at", nullable = false)
    private Long claimedAt;

    @Column(name = "decided_by_name", length = 100)
    private String decidedByName;

    @Column(name = "decided_at")
    private Long decidedAt;

    @Column(name = "reject_reason", length = 255)
    private String rejectReason;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Integer getFeeYear() { return feeYear; }
    public void setFeeYear(Integer feeYear) { this.feeYear = feeYear; }

    public User getUser() { return user; }
    public void setUser(User user) { this.user = user; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getAccount() { return account; }
    public void setAccount(String account) { this.account = account; }

    public LocalDate getPaidOn() { return paidOn; }
    public void setPaidOn(LocalDate paidOn) { this.paidOn = paidOn; }

    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }

    public Long getClaimedAt() { return claimedAt; }
    public void setClaimedAt(Long claimedAt) { this.claimedAt = claimedAt; }

    public String getDecidedByName() { return decidedByName; }
    public void setDecidedByName(String decidedByName) { this.decidedByName = decidedByName; }

    public Long getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Long decidedAt) { this.decidedAt = decidedAt; }

    public String getRejectReason() { return rejectReason; }
    public void setRejectReason(String rejectReason) { this.rejectReason = rejectReason; }
}
