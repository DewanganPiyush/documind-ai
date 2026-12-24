package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TextChunkerTest {

    private final TextCleaner cleaner = new TextCleaner();
    private final TextChunker defaultChunker = new TextChunker(new ChunkingProperties(1000, 200), cleaner);

    @Test
    void shortContentProducesSingleChunk() {
        ExtractedDocument doc = new ExtractedDocument(1, List.of(new ExtractedPage(1, "Annual leave is 24 days.")));

        List<TextChunk> chunks = defaultChunker.chunk(doc);

        assertThat(chunks).containsExactly(
                new TextChunk(0, "Annual leave is 24 days.", 1, 1, 24));
    }

    @Test
    void contentExactlyEqualToChunkSizeProducesSingleChunkWithoutDuplicate() {
        String exact = "a".repeat(1000);
        ExtractedDocument doc = new ExtractedDocument(1, List.of(new ExtractedPage(1, exact)));

        List<TextChunk> chunks = defaultChunker.chunk(doc);

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).charCount()).isEqualTo(1000);
        assertThat(chunks.get(0).content()).isEqualTo(exact);
    }

    @Test
    void prefersParagraphBoundaryOverLineSentenceAndWordBoundaries() {
        TextChunker chunker = new TextChunker(new ChunkingProperties(100, 20), cleaner);
        String p1 = "First paragraph sentence one. First paragraph sentence two."; // 59 chars
        String p2 = "Second paragraph has enough words to push total length comfortably past one hundred chars.";
        String full = p1 + "\n\n" + p2;

        List<TextChunk> chunks = chunker.chunkPages(List.of(new ExtractedPage(1, full)));

        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);
        assertThat(chunks.get(0).content()).isEqualTo(p1);
        assertInvariants(chunks, 100);
    }

    @Test
    void prefersLineBoundaryWhenNoParagraphBreakFits() {
        TextChunker chunker = new TextChunker(new ChunkingProperties(100, 20), cleaner);
        String line1 = "Line one contains fifty characters of plain text!!"; // 50 chars
        String line2 = "Line two pushes this past one hundred characters easily without blank lines.";
        String full = line1 + "\n" + line2;

        List<TextChunk> chunks = chunker.chunkPages(List.of(new ExtractedPage(1, full)));

        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);
        assertThat(chunks.get(0).content()).isEqualTo(line1);
        assertInvariants(chunks, 100);
    }

    @Test
    void prefersSentenceBoundaryAndDoesNotSplitDecimalNumbers() {
        TextChunker chunker = new TextChunker(new ChunkingProperties(100, 20), cleaner);
        String text = "The leave policy grants 24 days per year. The rate is 3.1415926535897932384626433832795028841971 "
                + "and more text follows.";

        List<TextChunk> chunks = chunker.chunkPages(List.of(new ExtractedPage(1, text)));

        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);
        assertThat(chunks.get(0).content()).isEqualTo("The leave policy grants 24 days per year.");
        assertInvariants(chunks, 100);
    }

    @Test
    void prefersWordBoundaryWhenNoSentenceBreakFits() {
        TextChunker chunker = new TextChunker(new ChunkingProperties(100, 20), cleaner);
        String text = "word ".repeat(35).strip();

        List<TextChunk> chunks = chunker.chunkPages(List.of(new ExtractedPage(1, text)));

        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);
        assertThat(chunks.get(0).content()).endsWith("word");
        assertInvariants(chunks, 100);
    }

    @Test
    void fallsBackToCharacterSplitForUnbrokenTokenWithoutSplittingSurrogates() {
        TextChunker chunker = new TextChunker(new ChunkingProperties(100, 20), cleaner);
        String unbrokenAscii = "X".repeat(250);
        List<TextChunk> asciiChunks = chunker.chunkPages(List.of(new ExtractedPage(1, unbrokenAscii)));
        assertThat(asciiChunks.size()).isGreaterThanOrEqualTo(3);
        assertInvariants(asciiChunks, 100);

        // 70 emojis = 140 UTF-16 code units; every split must land cleanly between code points
        String emojis = "😀".repeat(70);
        List<TextChunk> emojiChunks = chunker.chunkPages(List.of(new ExtractedPage(1, emojis)));
        assertThat(emojiChunks.size()).isGreaterThanOrEqualTo(2);
        for (TextChunk chunk : emojiChunks) {
            assertThat(Character.isLowSurrogate(chunk.content().charAt(0))).isFalse();
            assertThat(Character.isHighSurrogate(chunk.content().charAt(chunk.content().length() - 1))).isFalse();
        }
        assertInvariants(emojiChunks, 100);
    }

    @Test
    void maintainsOverlapWithoutDuplicateOnlyChunks() {
        TextChunker chunker = new TextChunker(new ChunkingProperties(120, 30), cleaner);
        String text = "Sentence number one is short. Sentence number two is short. Sentence number three is short. "
                + "Sentence number four is short. Sentence number five is short. Sentence number six is short.";

        List<TextChunk> chunks = chunker.chunkPages(List.of(new ExtractedPage(1, text)));

        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);
        for (int i = 1; i < chunks.size(); i++) {
            String prev = chunks.get(i - 1).content();
            String curr = chunks.get(i).content();
            assertThat(curr).isNotEqualTo(prev);
            assertThat(prev).doesNotContain(curr);
            // At least part of the trailing region of previous chunk overlaps the start of current chunk
            String tail = prev.substring(Math.max(0, prev.length() - 40));
            String head = curr.substring(0, Math.min(curr.length(), 40));
            assertThat(hasNonEmptyOverlap(tail, head)).isTrue();
        }
        assertInvariants(chunks, 120);
    }

    @Test
    void tracksAccuratePageStartAndPageEndAcrossBlankIntermediatePages() {
        TextChunker chunker = new TextChunker(new ChunkingProperties(100, 15), cleaner);
        List<ExtractedPage> pages = List.of(
                new ExtractedPage(1, "Page one intro."),
                new ExtractedPage(2, "   \n\t  "),
                new ExtractedPage(3, "\u0000"),
                new ExtractedPage(4, "Page four body text starts right here and continues."),
                new ExtractedPage(5, "Page five concludes with enough text to force a dedicated later chunk "
                        + "spanning far beyond one hundred characters total."));

        List<TextChunk> chunks = chunker.chunkPages(pages);

        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);
        // First chunk combines page 1 and page 4 (skipping blank pages 2 and 3)
        assertThat(chunks.get(0).pageStart()).isEqualTo(1);
        assertThat(chunks.get(0).pageEnd()).isEqualTo(4);
        // Final chunk comes solely from page 5
        TextChunk last = chunks.get(chunks.size() - 1);
        assertThat(last.pageStart()).isEqualTo(5);
        assertThat(last.pageEnd()).isEqualTo(5);
        assertInvariants(chunks, 100);
    }

    @Test
    void singlePageAndThreePageSpanningChunksGetExactPageRanges() {
        TextChunker chunker = new TextChunker(new ChunkingProperties(120, 20), cleaner);
        List<ExtractedPage> threeShort = List.of(
                new ExtractedPage(1, "One."),
                new ExtractedPage(2, "Two."),
                new ExtractedPage(3, "Three."));
        List<TextChunk> spanning = chunker.chunkPages(threeShort);
        assertThat(spanning).hasSize(1);
        assertThat(spanning.get(0).pageStart()).isEqualTo(1);
        assertThat(spanning.get(0).pageEnd()).isEqualTo(3);

        List<ExtractedPage> separated = List.of(
                new ExtractedPage(1, "Alpha ".repeat(22).strip()),
                new ExtractedPage(2, "Beta ".repeat(26).strip()));
        List<TextChunk> multi = chunker.chunkPages(separated);
        assertThat(multi.get(0).pageStart()).isEqualTo(1);
        assertThat(multi.get(0).pageEnd()).isEqualTo(1);
        assertThat(multi.get(multi.size() - 1).pageStart()).isEqualTo(2);
        assertThat(multi.get(multi.size() - 1).pageEnd()).isEqualTo(2);
    }

    @Test
    void emptyAndAllBlankDocumentsReturnEmptyList() {
        assertThat(defaultChunker.chunkPages(List.of())).isEmpty();
        assertThat(defaultChunker.chunk(new ExtractedDocument(2, List.of(
                new ExtractedPage(1, "   \n  "),
                new ExtractedPage(2, "\u0000\u0007"))))).isEmpty();
    }

    @Test
    void outputIsDeterministic() {
        ExtractedDocument doc = new ExtractedDocument(2, List.of(
                new ExtractedPage(1, "Sentence A. ".repeat(100)),
                new ExtractedPage(2, "Sentence B. ".repeat(100))));

        assertThat(defaultChunker.chunk(doc)).isEqualTo(defaultChunker.chunk(doc));
    }

    @ParameterizedTest
    @CsvSource({"100,0", "100,20", "100,50", "100,80", "250,40", "1000,200"})
    void respectsInvariantsAcrossConfigurations(int size, int overlap) {
        TextChunker chunker = new TextChunker(new ChunkingProperties(size, overlap), cleaner);
        List<ExtractedPage> pages = List.of(
                new ExtractedPage(1, "Paragraph one with several words. ".repeat(15)),
                new ExtractedPage(2, ""),
                new ExtractedPage(3, "Unbroken" + "z".repeat(size + 30) + " end."));

        List<TextChunk> chunks = chunker.chunkPages(pages);

        assertThat(chunks).isNotEmpty();
        assertInvariants(chunks, size);
    }

    @Test
    void enforcesTextChunkAndChunkerInvariants() {
        assertThatThrownBy(() -> new TextChunk(-1, "ok", 1, 1, 2)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TextChunk(0, "   ", 1, 1, 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TextChunk(0, "ok", 0, 1, 2)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TextChunk(0, "ok", 3, 2, 2)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TextChunk(0, "ok", 1, 1, 9)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TextChunker(new ChunkingProperties(100, 100), cleaner))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertInvariants(List<TextChunk> chunks, int maxSize) {
        for (int i = 0; i < chunks.size(); i++) {
            TextChunk chunk = chunks.get(i);
            assertThat(chunk.chunkIndex()).isEqualTo(i);
            assertThat(chunk.content()).isNotBlank();
            assertThat(chunk.charCount()).isEqualTo(chunk.content().length()).isLessThanOrEqualTo(maxSize);
            assertThat(chunk.pageStart()).isGreaterThanOrEqualTo(1);
            assertThat(chunk.pageEnd()).isGreaterThanOrEqualTo(chunk.pageStart());
        }
    }

    private static boolean hasNonEmptyOverlap(String tail, String head) {
        int maxLen = Math.min(tail.length(), head.length());
        for (int len = maxLen; len >= 1; len--) {
            if (tail.endsWith(head.substring(0, len))) {
                return true;
            }
        }
        return false;
    }
}
