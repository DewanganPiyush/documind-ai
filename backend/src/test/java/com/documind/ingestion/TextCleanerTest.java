package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TextCleanerTest {

    private final TextCleaner cleaner = new TextCleaner();

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t\n\r\n  ", "\u0000\u0007\uFEFF\u00AD"})
    void emptyWhitespaceAndControlOnlyInputsReturnEmpty(String input) {
        assertThat(cleaner.clean(input)).isEmpty();
    }

    @Test
    void appliesUnicodeNfkcNormalization() {
        // Ligatures (ﬁ, ﬂ), full-width digits/letters (Ａ１), and non-breaking space (\u00A0)
        assertThat(cleaner.clean("o\uFB03ce\u00A0\uFB02ow \uFF21\uFF11")).isEqualTo("office flow A1");
    }

    @Test
    void removesNullBomSoftHyphenAndIsoControlCharactersWhileKeepingLineBreaks() {
        String raw = "\uFEFFLine\u0000 one\u0007\u001B\nsoft\u00ADhyphen\n\nPara\u0001 two";

        assertThat(cleaner.clean(raw)).isEqualTo("Line one\nsofthyphen\n\nPara two");
    }

    @Test
    void normalizesMixedLineEndingsAndFormFeeds() {
        String raw = "One\r\nTwo\rThree\u2028Four\u2029Five\u000CSix";

        assertThat(cleaner.clean(raw)).isEqualTo("One\nTwo\nThree\nFour\n\nFive\n\nSix");
    }

    @Test
    void rejoinsPdfLineWrapHyphensIncludingConsecutiveWraps() {
        assertThat(cleaner.clean("employ-\nee")).isEqualTo("employee");
        assertThat(cleaner.clean("organiza- \n  tion")).isEqualTo("organization");
        assertThat(cleaner.clean("in-\nter-\nnational")).isEqualTo("international");
    }

    @Test
    void preservesMeaningfulHyphensAndDoesNotJoinUnrelatedLines() {
        assertThat(cleaner.clean("full-time state-of-the-art twenty-one re-entry"))
                .isEqualTo("full-time state-of-the-art twenty-one re-entry");
        assertThat(cleaner.clean("Part One -\nPart Two")).isEqualTo("Part One -\nPart Two");
        assertThat(cleaner.clean("end-\n\nNext")).isEqualTo("end-\n\nNext");
        assertThat(cleaner.clean("New-\nYork")).isEqualTo("New-\nYork");
        assertThat(cleaner.clean("123-\n456")).isEqualTo("123-\n456");
    }

    @Test
    void collapsesExcessiveWhitespaceWhilePreservingParagraphAndLineBoundaries() {
        String raw = "  Title\t\twith   spaces  \n   Line two   \n\n\n\n   Next paragraph.   ";

        assertThat(cleaner.clean(raw)).isEqualTo("Title with spaces\nLine two\n\nNext paragraph.");
    }

    @Test
    void preservesUnicodeMultilingualTextAndPunctuation() {
        String text = "Café €25 — résumé, naïve; \"quote\" (ok)! Привет 東京 αβγ?";

        assertThat(cleaner.clean(text)).isEqualTo(text);
    }

    @Test
    void cleanPagesPreservesPageNumbersIsDeterministicAndDoesNotMutateOriginal() {
        ExtractedPage p1 = new ExtractedPage(1, "employ-\nee\u0000");
        ExtractedPage p2 = new ExtractedPage(2, "   \n\t  ");
        ExtractedPage p3 = new ExtractedPage(3, "Paragraph.\r\n\r\nSecond.");
        ExtractedDocument doc = new ExtractedDocument(3, List.of(p1, p2, p3));

        List<ExtractedPage> cleanedFirst = cleaner.cleanPages(doc);
        List<ExtractedPage> cleanedSecond = cleaner.cleanPages(doc);

        assertThat(cleanedFirst).isEqualTo(cleanedSecond);
        assertThat(cleanedFirst).containsExactly(
                new ExtractedPage(1, "employee"),
                new ExtractedPage(2, ""),
                new ExtractedPage(3, "Paragraph.\n\nSecond."));
        // Original records remain untouched
        assertThat(doc.pages().get(0).text()).isEqualTo("employ-\nee\u0000");
        assertThat(doc.pages().get(1).text()).isEqualTo("   \n\t  ");
        assertThatThrownBy(() -> cleaner.cleanPages(null)).isInstanceOf(NullPointerException.class);
    }
}
