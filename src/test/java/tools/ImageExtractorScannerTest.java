package tools;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** The linear scanner that replaced BASE64_IMG_PATTERN must find what the regex found, and never take long. */
class ImageExtractorScannerTest {

    /** The pattern the scanner replaced, kept here as the reference for valid input. */
    private static final Pattern OLD_PATTERN = Pattern.compile(
            "<img[^>]+src=\"(data:image/([a-zA-Z+]+);base64,([^\"]+))\"[^>]*>", Pattern.CASE_INSENSITIVE);

    private static List<String> scan(String html) {
        List<String> found = new ArrayList<>();
        ImageExtractor.DataImageTag tag;
        int from = 0;
        while ((tag = ImageExtractor.findDataImageTag(html, from)) != null) {
            found.add(html.substring(tag.start(), tag.end() + 1) + "|" + tag.type() + "|" + tag.data());
            from = tag.end() + 1;
        }
        return found;
    }

    private static List<String> regex(String html) {
        List<String> found = new ArrayList<>();
        Matcher m = OLD_PATTERN.matcher(html);
        while (m.find()) found.add(m.group() + "|" + m.group(2) + "|" + m.group(3));
        return found;
    }

    @Test
    void behavesLikeTheRegexOnValidInput() {
        List<String> inputs = List.of(
                "<p>x</p><img src=\"data:image/png;base64,AAAA\">",
                "<img alt=\"a\" src=\"data:image/jpeg;base64,/9j/4AAQSkZJRg==\" width=\"3\"> text <IMG SRC=\"DATA:IMAGE/GIF;BASE64,R0lG\" />",
                "<img src=\"data:image/svg+xml;base64,PHN2Zz4=\"><img src=\"https://example.com/a.png\"><img\nclass=\"q\"\nsrc=\"data:image/webp;base64,UklG\">",
                "<img src=\"/forum/img/1/full/a.png\"> no data here",
                "<img data-x=\"1\">",
                "plain text without tags",
                "<img src=\"data:image/png;base64,\">",
                "<img src='data:image/png;base64,AAAA'>");
        for (String input : inputs) {
            assertEquals(regex(input), scan(input), input);
        }
    }

    @Test
    void anImageTagWithoutAnythingBetweenNameAndSrcIsNotAMatchLikeBefore() {
        String input = "<imgsrc=\"data:image/png;base64,AAAA\">";
        assertEquals(regex(input), scan(input));
    }

    @Test
    void aMegabyteOfUnclosedImageTagsFinishesQuickly() {
        String hostile = "<img ".repeat(200_000); // 1 MB, no '>' anywhere
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertNull(ImageExtractor.findDataImageTag(hostile, 0)));
    }

    @Test
    void manyTagsAndManySrcMarkersStayLinear() {
        String manyTags = "<img >".repeat(150_000);
        String manySrc = "<img " + "src=\"data:image/png;base64,".repeat(40_000) + ">";
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertNull(ImageExtractor.findDataImageTag(manyTags, 0));
            ImageExtractor.findDataImageTag(manySrc, 0);
        });
        assertNotNull(ImageExtractor.findDataImageTag("<img src=\"data:image/png;base64,QQ==\">", 0));
    }
}
