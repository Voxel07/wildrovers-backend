package orm;

import java.util.ArrayList;
import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tools.jackson.databind.json.JsonMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;

import io.opentelemetry.instrumentation.annotations.WithSpan;
import model.Rules.TeamRulesContent;
import model.Rules.TeamRulesVersion;
import tools.HtmlSanitizer;

/** Stores and reads the versions of the team rules. A published version can be corrected in place. */
@ApplicationScoped
public class TeamRulesOrm {
    static final int MAX_ENTRIES = 100;
    static final int MAX_PARAGRAPHS = 30;
    static final int MAX_TITLE = 200;
    static final int MAX_TEXT = 5000;
    static final int MAX_NOTE = 2000;
    /** Deepest bylaw level: 0 = §5, 1 = §5.1, 2 = §5.1.1. */
    static final int MAX_LEVEL = 2;
    private static final java.util.regex.Pattern BYLAW_ID = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,64}");

    @Inject
    EntityManager em;

    /** Quarkus' configured mapper, so stored rules JSON is written like API responses (nulls left out). */
    @Inject
    JsonMapper json;

    /** A version without its text, for the version list. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record VersionSummary(Long id, Integer versionNumber, String label, String changeNote,
            java.time.LocalDate effectiveFrom, Long createdAt, String createdByName, Long updatedAt,
            String updatedByName, boolean current) { }

    /** A version with its text. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record VersionDetail(Long id, Integer versionNumber, String label, String changeNote,
            java.time.LocalDate effectiveFrom, Long createdAt, String createdByName, Long updatedAt,
            String updatedByName, boolean current, TeamRulesContent content) {

        static VersionDetail of(TeamRulesVersion v, boolean current, TeamRulesContent content) {
            return new VersionDetail(v.getId(), v.getVersionNumber(), v.getLabel(), v.getChangeNote(),
                    v.getEffectiveFrom(), v.getCreatedAt(), v.getCreatedByName(), v.getUpdatedAt(),
                    v.getUpdatedByName(), current, content);
        }
    }

    /** Request body for a new version, or for the corrected text of a published one. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record NewVersion(String label, String changeNote, java.time.LocalDate effectiveFrom,
            TeamRulesContent content, BasedOn basedOn) { }

    /**
     * The state the editor started from. A save is refused when the rules changed since, so two
     * editors cannot overwrite each other. Optional: without it nothing is compared.
     */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record BasedOn(Integer versionNumber, Long updatedAt) { }

    /** The rules were changed by someone else since the editor was opened. */
    public static class RulesChangedException extends RuntimeException {
        RulesChangedException(String message) { super(message); }
    }

    private static final String KEEP_TEXT = " Dein Text ist noch nicht gespeichert: Kopiere deine Änderungen, "
            + "schließe den Editor und öffne ihn neu.";

    private static void requireUnchanged(TeamRulesVersion version, BasedOn basedOn) {
        if (basedOn == null || java.util.Objects.equals(version.getUpdatedAt(), basedOn.updatedAt())) return;
        throw new RulesChangedException("Version " + version.getVersionNumber() + " wurde inzwischen von "
                + version.getUpdatedByName() + " geändert." + KEEP_TEXT);
    }

    /** All versions, newest first. */
    @WithSpan
    public List<VersionSummary> listVersions() {
        List<TeamRulesVersion> versions = em.createQuery(
                "SELECT v FROM TeamRulesVersion v ORDER BY v.versionNumber DESC", TeamRulesVersion.class)
                .getResultList();
        Integer newest = versions.isEmpty() ? null : versions.getFirst().getVersionNumber();
        return versions.stream().map(v -> new VersionSummary(v.getId(), v.getVersionNumber(), v.getLabel(),
                v.getChangeNote(), v.getEffectiveFrom(), v.getCreatedAt(), v.getCreatedByName(),
                v.getUpdatedAt(), v.getUpdatedByName(), v.getVersionNumber().equals(newest))).toList();
    }

    /** The version with this number, or the current (newest) one when {@code number} is null. */
    @WithSpan
    public VersionDetail find(Integer number) {
        Integer newest = em.createQuery("SELECT MAX(v.versionNumber) FROM TeamRulesVersion v", Integer.class)
                .getSingleResult();
        if (newest == null) return null;
        int wanted = number != null ? number : newest;
        List<TeamRulesVersion> found = em.createQuery(
                "SELECT v FROM TeamRulesVersion v WHERE v.versionNumber = :number", TeamRulesVersion.class)
                .setParameter("number", wanted).getResultList();
        if (found.isEmpty()) return null;
        TeamRulesVersion v = found.getFirst();
        return VersionDetail.of(v, v.getVersionNumber().equals(newest),
                json.readValue(v.getContent(), TeamRulesContent.class));
    }

    /** Outcome of {@link #clean}: the cleaned version, or the error message for the client. */
    public record CleanResult(NewVersion version, String error) {
        static CleanResult error(String message) { return new CleanResult(null, message); }
    }

    /** Cleans a new version's texts (plain text, trimmed, empty entries dropped) and checks the limits. */
    public static CleanResult clean(NewVersion request) {
        if (request == null || request.content() == null) return CleanResult.error("Es fehlt der Inhalt des Regelwerks.");
        String label = text(request.label());
        if (label.isEmpty()) return CleanResult.error("Bitte gib der Version einen Namen.");
        if (label.length() > MAX_TITLE) return CleanResult.error("Der Name darf höchstens " + MAX_TITLE + " Zeichen lang sein.");
        String note = text(request.changeNote());
        if (note.length() > MAX_NOTE) return CleanResult.error("Die Änderungsnotiz darf höchstens " + MAX_NOTE + " Zeichen lang sein.");

        List<TeamRulesContent.GeneralRule> general = new ArrayList<>();
        for (TeamRulesContent.GeneralRule rule : nonNull(request.content().general())) {
            if (rule == null) continue;
            String title = text(rule.title());
            String body = text(rule.text());
            if (title.isEmpty() && body.isEmpty()) continue;
            if (title.isEmpty()) return CleanResult.error("Jede allgemeine Regel braucht einen Titel.");
            if (title.length() > MAX_TITLE || body.length() > MAX_TEXT) return CleanResult.error("Eine allgemeine Regel ist zu lang.");
            general.add(new TeamRulesContent.GeneralRule(title, body));
        }
        List<TeamRulesContent.Bylaw> bylaws = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (TeamRulesContent.Bylaw bylaw : nonNull(request.content().bylaws())) {
            if (bylaw == null) continue;
            String section = text(bylaw.section());
            List<String> paragraphs = new ArrayList<>();
            for (String paragraph : nonNull(bylaw.paragraphs())) {
                String p = text(paragraph);
                if (p.isEmpty()) continue;
                if (p.length() > MAX_TEXT) return CleanResult.error("Ein Absatz in „" + section + "“ ist zu lang.");
                paragraphs.add(p);
            }
            if (section.isEmpty() && paragraphs.isEmpty()) continue;
            if (section.isEmpty()) return CleanResult.error("Jeder Paragraph braucht eine Überschrift.");
            if (section.length() > MAX_TITLE) return CleanResult.error("Die Überschrift „" + section + "“ ist zu lang.");
            if (paragraphs.size() > MAX_PARAGRAPHS) return CleanResult.error("„" + section + "“ hat zu viele Absätze.");
            // Ids must be simple and unique; others are dropped (the section then has none).
            String id = bylaw.id() != null && BYLAW_ID.matcher(bylaw.id()).matches() && ids.add(bylaw.id()) ? bylaw.id() : null;
            // The first section is a main one, and a section is at most one level below the one before.
            int previousLevel = bylaws.isEmpty() ? -1 : bylaws.getLast().level();
            int level = Math.max(0, Math.min(Math.min(MAX_LEVEL, previousLevel + 1),
                    bylaw.level() == null ? 0 : bylaw.level()));
            bylaws.add(new TeamRulesContent.Bylaw(id, section, level, paragraphs));
        }
        if (general.size() > MAX_ENTRIES || bylaws.size() > MAX_ENTRIES) return CleanResult.error("Das Regelwerk hat zu viele Einträge.");
        if (general.isEmpty() && bylaws.isEmpty()) return CleanResult.error("Das Regelwerk darf nicht leer sein.");
        return new CleanResult(new NewVersion(label, note.isEmpty() ? null : note, request.effectiveFrom(),
                new TeamRulesContent(general, bylaws), request.basedOn()), null);
    }

    private static String text(String value) {
        String plain = HtmlSanitizer.plainText(value);
        return plain == null ? "" : plain.trim();
    }

    private static <T> List<T> nonNull(List<T> list) {
        return list == null ? List.of() : list;
    }

    /** Publishes a cleaned version as the next number. */
    @Transactional
    @WithSpan
    public VersionDetail publish(NewVersion cleaned, String creatorName) {
        // Locks existing versions so two publishers cannot take the same number (the unique key would reject one).
        List<TeamRulesVersion> versions = em.createQuery(
                "SELECT v FROM TeamRulesVersion v ORDER BY v.versionNumber DESC", TeamRulesVersion.class)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        Integer newest = versions.isEmpty() ? null : versions.getFirst().getVersionNumber();
        BasedOn basedOn = cleaned.basedOn();
        if (basedOn != null && newest != null) {
            if (!newest.equals(basedOn.versionNumber())) {
                throw new RulesChangedException("Inzwischen hat " + versions.getFirst().getCreatedByName()
                        + " Version " + newest + " veröffentlicht." + KEEP_TEXT);
            }
            requireUnchanged(versions.getFirst(), basedOn);
        }
        TeamRulesVersion version = new TeamRulesVersion();
        version.setVersionNumber(newest == null ? 1 : newest + 1);
        version.setLabel(cleaned.label());
        version.setChangeNote(cleaned.changeNote());
        version.setEffectiveFrom(cleaned.effectiveFrom());
        version.setContent(json.writeValueAsString(cleaned.content()));
        version.setCreatedAt(System.currentTimeMillis());
        version.setCreatedByName(creatorName);
        em.persist(version);
        em.flush();
        return VersionDetail.of(version, true, cleaned.content());
    }

    /**
     * Replaces the label, note, date and text of the version with this number, keeping its number
     * and publication data; null when there is no such version.
     */
    @Transactional
    @WithSpan
    public VersionDetail update(int number, NewVersion cleaned, String editorName) {
        List<TeamRulesVersion> found = em.createQuery(
                "SELECT v FROM TeamRulesVersion v WHERE v.versionNumber = :number", TeamRulesVersion.class)
                .setParameter("number", number).setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        if (found.isEmpty()) return null;
        TeamRulesVersion version = found.getFirst();
        requireUnchanged(version, cleaned.basedOn());
        version.setLabel(cleaned.label());
        version.setChangeNote(cleaned.changeNote());
        version.setEffectiveFrom(cleaned.effectiveFrom());
        version.setContent(json.writeValueAsString(cleaned.content()));
        version.setUpdatedAt(System.currentTimeMillis());
        version.setUpdatedByName(editorName);
        Integer newest = em.createQuery("SELECT MAX(v.versionNumber) FROM TeamRulesVersion v", Integer.class)
                .getSingleResult();
        return VersionDetail.of(version, version.getVersionNumber().equals(newest), cleaned.content());
    }
}
