package model.Rules;

import java.util.List;

/**
 * The text of one rules version: general rules (title and text) and the bylaws (a section heading
 * such as "§3 Erwerb der Mitgliedschaft" and its paragraphs). Plain text only.
 */
@io.quarkus.runtime.annotations.RegisterForReflection
public record TeamRulesContent(List<GeneralRule> general, List<Bylaw> bylaws) {

    @io.quarkus.runtime.annotations.RegisterForReflection
    public record GeneralRule(String title, String text) { }

    @io.quarkus.runtime.annotations.RegisterForReflection
    public record Bylaw(String section, List<String> paragraphs) { }
}
