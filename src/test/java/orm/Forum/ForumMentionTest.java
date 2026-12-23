package orm.Forum;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Finding {@code @name} in a text, with names that contain spaces. */
class ForumMentionTest {
    private static final List<ForumNotifier.Account> ACCOUNTS = List.of(
            new ForumNotifier.Account(1L, "Max", true),
            new ForumNotifier.Account(2L, "Max Mustermann", true),
            new ForumNotifier.Account(3L, "Max Müller", false),
            new ForumNotifier.Account(4L, "toast.brot", true),
            new ForumNotifier.Account(5L, "Otto (Vorstand)", true),
            new ForumNotifier.Account(6L, null, true));

    private static List<Long> mentioned(String text) {
        return List.copyOf(ForumNotifier.mentionedAccounts(text, ACCOUNTS));
    }

    @Test
    void namesWithSpacesMeanThatMember() {
        assertEquals(List.of(2L), mentioned("Frag mal @Max Mustermann, der weiß das."));
        assertEquals(List.of(2L), mentioned("@max mustermann"));
        assertEquals(List.of(1L), mentioned("Hallo @Max wie geht's?"));
        assertEquals(List.of(1L), mentioned("@Max Mustermannski"));
        assertEquals(List.of(2L, 1L), mentioned("(@Max Mustermann) und @Max."));
        assertEquals(List.of(5L), mentioned("@Otto (Vorstand)?"));
    }

    @Test
    void aBlockedMemberIsNotReplacedByAnotherOne() {
        assertEquals(List.of(), mentioned("@Max Müller hat das gebaut"));
    }

    @Test
    void partsOfWordsAndAddressesAreNoMentions() {
        assertEquals(List.of(), mentioned("@Maxi @Max.M @Max-Bob post@Max x.@Max @ Max @"));
        assertEquals(List.of(4L), mentioned("@toast.brot... "));
    }
}
