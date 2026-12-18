package model;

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

/**
 * A receipt (Beleg) attached to a treasury booking: an uploaded image, re-encoded on the server
 * and stored on disk under {@link #fileName}. The file is served only to team members by
 * GET /treasury/receipts/{id}.
 */
@Entity
@Table(name = "TREASURY_RECEIPT", indexes = @Index(name = "ix_treasury_receipt_entry", columnList = "entry_id, id"))
public class TreasuryReceipt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "entry_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    @com.fasterxml.jackson.annotation.JsonIgnore
    private TreasuryEntry entry;

    /** Server-chosen name of the stored file: a random UUID plus jpg or png. */
    @Column(name = "file_name", nullable = false, length = 64)
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String fileName;

    @Column(name = "width", nullable = false)
    private int width;

    @Column(name = "height", nullable = false)
    private int height;

    @Column(name = "uploaded_by_id")
    private Long uploadedById;

    @Column(name = "uploaded_by_name", nullable = false, length = 100)
    private String uploadedByName;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    public TreasuryReceipt() {
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public TreasuryEntry getEntry() { return entry; }
    public void setEntry(TreasuryEntry entry) { this.entry = entry; }

    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }

    public int getWidth() { return width; }
    public void setWidth(int width) { this.width = width; }

    public int getHeight() { return height; }
    public void setHeight(int height) { this.height = height; }

    public Long getUploadedById() { return uploadedById; }
    public void setUploadedById(Long uploadedById) { this.uploadedById = uploadedById; }

    public String getUploadedByName() { return uploadedByName; }
    public void setUploadedByName(String uploadedByName) { this.uploadedByName = uploadedByName; }

    public Long getCreatedAt() { return createdAt; }
    public void setCreatedAt(Long createdAt) { this.createdAt = createdAt; }

    /** What the ledger lists for a receipt; the image itself is loaded separately. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record Info(Long id, int width, int height, String uploadedByName, Long createdAt) { }

    public Info info() {
        return new Info(id, width, height, uploadedByName, createdAt);
    }

    /** image/jpeg or image/png, from the stored file's extension. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getMediaType() {
        return fileName != null && fileName.endsWith(".png") ? "image/png" : "image/jpeg";
    }
}
