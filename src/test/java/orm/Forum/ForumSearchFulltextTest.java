package orm.Forum;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The boolean-mode expression only requires words that InnoDB indexes. */
class ForumSearchFulltextTest {

    @Test
    void indexableWordsBecomeRequiredPrefixes() {
        assertEquals("+grillabend* +zelt*", ForumSearchOrm.fulltextExpression(ForumSearchOrm.searchTerms("Grillabend  Zelt")));
        assertEquals("+über*", ForumSearchOrm.fulltextExpression(List.of("über")));
    }

    @Test
    void shortWordsStopwordsAndPunctuationAreLeftToLike() {
        assertEquals("+kohle*", ForumSearchOrm.fulltextExpression(List.of("am", "the", "e-mail", "kohle", "zelt,")));
        assertNull(ForumSearchOrm.fulltextExpression(List.of("am", "with", "+x*")));
    }
}
