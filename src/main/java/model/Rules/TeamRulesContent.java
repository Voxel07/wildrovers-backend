package model.Rules;

import java.util.List;

/**
 * The text of one rules version: general rules (title and text) and the bylaws (a section heading
 * and its paragraphs). Plain text only. Bylaw numbers (§5, §5.1) follow from the order and level
 * of the sections; versions from before that store the number in the heading ("§3 Erwerb …").
 */
@io.quarkus.runtime.annotations.RegisterForReflection
public record TeamRulesContent(List<GeneralRule> general, List<Bylaw> bylaws) {

    @io.quarkus.runtime.annotations.RegisterForReflection
    public record GeneralRule(String title, String text) { }

    /**
     * One bylaw section. {@code id} keeps it recognisable across versions when its number changes
     * (null on old versions); {@code level} is 0 for §5, 1 for §5.1, 2 for §5.1.1 (null means 0).
     */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record Bylaw(String id, String section, Integer level, List<String> paragraphs) { }
}
