package model;

import java.math.BigDecimal;
import java.time.LocalDate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

/**
 * One money movement of the team cash: a member fee or donation coming in, an investment or
 * expense going out, or a transfer between the team's bank account and PayPal. The amount is
 * always positive; {@link #direction} gives the sign.
 * <p>
 * The member involved ({@code party}) and the Vorstand/Admin who entered the booking are stored
 * as id plus a copy of the name, without a foreign key, so deleting an account never changes
 * or removes bookings. {@code partyUserId} is null when the other side is not a forum member
 * (a shop, an outside donor); both party fields are null for transfers. A spending with
 * {@link #directPayment} went straight to a shop or seller, named in {@code partyName}, rather
 * than to a person.
 */
@Entity
@Table(name = "TREASURY_ENTRY", indexes = @Index(name = "ix_treasury_entry_date", columnList = "entry_date, id"))
public class TreasuryEntry {

    public static final String IN = "IN";
    public static final String OUT = "OUT";
    /** Money moved from {@link #account} to {@link #toAccount}; neither income nor spending. */
    public static final String TRANSFER = "TRANSFER";

    public static final String BANK = "BANK";
    public static final String PAYPAL = "PAYPAL";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "direction", nullable = false, length = 8)
    private String direction;

    /** BANK or PAYPAL. For a transfer, the account the money left. */
    @Column(name = "account", nullable = false, length = 10)
    private String account;

    /** Transfers only: the account the money went to. */
    @Column(name = "to_account", length = 10)
    private String toAccount;

    @Column(name = "amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "entry_date", nullable = false)
    private LocalDate date;

    @Column(name = "category", nullable = false, length = 20)
    private String category;

    @Column(name = "description", nullable = false, length = 255)
    private String description;

    /** Member fees only: the year the fee is for. */
    @Column(name = "fee_year")
    private Integer feeYear;

    /**
     * True when saving this booking marked the member's yearly fee as paid. Only then does
     * deleting it remove the mark again (a mark set by hand in the user management stays).
     */
    @Column(name = "fee_marked", nullable = false)
    private boolean feeMarked;

    @Column(name = "party_user_id")
    private Long partyUserId;

    @Column(name = "party_name", length = 100)
    private String partyName;

    /** Spending only: paid directly to the shop or seller in {@code partyName} (e.g. where an order was placed). */
    @Column(name = "direct_payment", nullable = false)
    private boolean directPayment;

    @Column(name = "recorded_by_id")
    private Long recordedById;

    @Column(name = "recorded_by_name", nullable = false, length = 100)
    private String recordedByName;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    /** When the booking was last edited (epoch ms); null when it never was. */
    @Column(name = "updated_at")
    private Long updatedAt;

    /** Vorstand/Admin who last edited it, as a copy of the name. */
    @Column(name = "updated_by_name", length = 100)
    private String updatedByName;

    /** Receipts (Belege) of this booking, oldest first; filled by TreasuryOrm when listing. */
    @Transient
    private java.util.List<TreasuryReceipt.Info> receipts = java.util.List.of();

    public TreasuryEntry() {
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getDirection() { return direction; }
    public void setDirection(String direction) { this.direction = direction; }

    public String getAccount() { return account; }
    public void setAccount(String account) { this.account = account; }

    public String getToAccount() { return toAccount; }
    public void setToAccount(String toAccount) { this.toAccount = toAccount; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public LocalDate getDate() { return date; }
    public void setDate(LocalDate date) { this.date = date; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public Integer getFeeYear() { return feeYear; }
    public void setFeeYear(Integer feeYear) { this.feeYear = feeYear; }

    public boolean isFeeMarked() { return feeMarked; }
    public void setFeeMarked(boolean feeMarked) { this.feeMarked = feeMarked; }

    public Long getPartyUserId() { return partyUserId; }
    public void setPartyUserId(Long partyUserId) { this.partyUserId = partyUserId; }

    public String getPartyName() { return partyName; }
    public void setPartyName(String partyName) { this.partyName = partyName; }

    public boolean isDirectPayment() { return directPayment; }
    public void setDirectPayment(boolean directPayment) { this.directPayment = directPayment; }

    public Long getRecordedById() { return recordedById; }
    public void setRecordedById(Long recordedById) { this.recordedById = recordedById; }

    public String getRecordedByName() { return recordedByName; }
    public void setRecordedByName(String recordedByName) { this.recordedByName = recordedByName; }

    public Long getCreatedAt() { return createdAt; }
    public void setCreatedAt(Long createdAt) { this.createdAt = createdAt; }

    public Long getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Long updatedAt) { this.updatedAt = updatedAt; }

    public String getUpdatedByName() { return updatedByName; }
    public void setUpdatedByName(String updatedByName) { this.updatedByName = updatedByName; }

    public java.util.List<TreasuryReceipt.Info> getReceipts() { return receipts; }
    public void setReceipts(java.util.List<TreasuryReceipt.Info> receipts) { this.receipts = receipts; }
}
