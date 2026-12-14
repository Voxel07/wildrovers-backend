package model.Rules;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One published version of the team rules (Regelwerk): the general rules and the bylaws as JSON
 * ({@link TeamRulesContent}). Every version stays available, so changes between versions can be shown;
 * a published version can still be corrected in place, and the last edit is recorded. The highest
 * number is the current one.
 */
@Entity
@Table(name = "TEAM_RULES_VERSION", uniqueConstraints = @jakarta.persistence.UniqueConstraint(
        name = "UK_TEAM_RULES_VERSION_NUMBER", columnNames = "version_number"))
public class TeamRulesVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "version_number", nullable = false)
    private Integer versionNumber;

    /** Short name, e.g. "Überarbeitung 2019". */
    @Column(name = "label", nullable = false, length = 200)
    private String label;

    /** What changed and why (optional, plain text). */
    @Column(name = "change_note", length = 2000)
    private String changeNote;

    /** When the version takes effect (yyyy-MM-dd, optional). */
    @Column(name = "effective_from")
    private java.time.LocalDate effectiveFrom;

    /** {@link TeamRulesContent} as JSON. */
    @Column(name = "content", nullable = false, columnDefinition = "LONGTEXT")
    private String content;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "created_by_name", length = 100)
    private String createdByName;

    /** Last edit after publishing (epoch ms), null if never edited. */
    @Column(name = "updated_at")
    private Long updatedAt;

    @Column(name = "updated_by_name", length = 100)
    private String updatedByName;

    public Long getId() { return id; }
    public Integer getVersionNumber() { return versionNumber; }
    public void setVersionNumber(Integer versionNumber) { this.versionNumber = versionNumber; }
    public String getLabel() { return label; }
    public void setLabel(String label) { this.label = label; }
    public String getChangeNote() { return changeNote; }
    public void setChangeNote(String changeNote) { this.changeNote = changeNote; }
    public java.time.LocalDate getEffectiveFrom() { return effectiveFrom; }
    public void setEffectiveFrom(java.time.LocalDate effectiveFrom) { this.effectiveFrom = effectiveFrom; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public Long getCreatedAt() { return createdAt; }
    public void setCreatedAt(Long createdAt) { this.createdAt = createdAt; }
    public String getCreatedByName() { return createdByName; }
    public void setCreatedByName(String createdByName) { this.createdByName = createdByName; }
    public Long getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Long updatedAt) { this.updatedAt = updatedAt; }
    public String getUpdatedByName() { return updatedByName; }
    public void setUpdatedByName(String updatedByName) { this.updatedByName = updatedByName; }
}
