package com.documind.ingestion;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * Deterministic, character-based recursive boundary splitter with exact PDF page-span attribution
 * (docs/architecture.md, §3.5).
 *
 * <p>Each page is cleaned individually and appended with exact {@code [startOffset, endOffset)} source-position
 * spans (excluding inter-page separators). Blank pages are skipped without renumbering subsequent pages.
 * Split preference order: paragraph break → line break → sentence end → word boundary → character fallback.
 */
@Component
public class TextChunker {

    private static final String PAGE_SEPARATOR = "\n\n";

    private final int chunkSize;
    private final int chunkOverlap;
    private final TextCleaner cleaner;

    public TextChunker(ChunkingProperties properties, TextCleaner cleaner) {
        Objects.requireNonNull(properties, "properties must not be null");
        this.cleaner = Objects.requireNonNull(cleaner, "cleaner must not be null");
        if (properties.size() <= 0) {
            throw new IllegalArgumentException("chunk size must be positive");
        }
        if (properties.overlap() < 0 || properties.overlap() >= properties.size()) {
            throw new IllegalArgumentException("chunk overlap must be >= 0 and < chunk size");
        }
        this.chunkSize = properties.size();
        this.chunkOverlap = properties.overlap();
    }

    public List<TextChunk> chunk(ExtractedDocument document) {
        Objects.requireNonNull(document, "document must not be null");
        return chunkPages(document.pages());
    }

    public List<TextChunk> chunkPages(List<ExtractedPage> pages) {
        Objects.requireNonNull(pages, "pages must not be null");
        if (pages.isEmpty()) {
            return List.of();
        }

        // Clean per page and record exact source offsets for each non-empty page's own content
        StringBuilder stream = new StringBuilder();
        List<PageSpan> pageSpans = new ArrayList<>();
        for (ExtractedPage page : pages) {
            String cleaned = cleaner.clean(page.text());
            if (cleaned.isEmpty()) {
                continue;
            }
            if (!stream.isEmpty()) {
                stream.append(PAGE_SEPARATOR);
            }
            int spanStart = stream.length();
            stream.append(cleaned);
            int spanEnd = stream.length();
            pageSpans.add(new PageSpan(page.pageNumber(), spanStart, spanEnd));
        }

        if (stream.isEmpty()) {
            return List.of();
        }

        String text = stream.toString();
        int totalLength = text.length();
        List<TextChunk> chunks = new ArrayList<>();
        int start = 0;
        int previousEnd = 0;
        int chunkIndex = 0;

        while (start < totalLength) {
            start = skipLeadingWhitespace(text, start, totalLength);
            if (start >= totalLength) {
                break;
            }

            int maxEnd = Math.min(start + chunkSize, totalLength);
            int end;
            if (maxEnd == totalLength) {
                end = totalLength;
            } else {
                int minEnd = Math.max(previousEnd, start + chunkOverlap);
                end = findSplitPoint(text, minEnd, maxEnd, start + 1);
            }

            int trimStart = skipLeadingWhitespace(text, start, end);
            int trimEnd = skipTrailingWhitespace(text, trimStart, end);
            if (trimStart < trimEnd) {
                int[] pageRange = resolvePageRange(pageSpans, trimStart, trimEnd);
                String content = text.substring(trimStart, trimEnd);
                chunks.add(new TextChunk(chunkIndex++, content, pageRange[0], pageRange[1], content.length()));
            }

            previousEnd = end;
            if (end >= totalLength) {
                break;
            }

            start = nextChunkStart(text, start, end);
        }

        return List.copyOf(chunks);
    }

    private int findSplitPoint(String text, int minEnd, int maxEnd, int hardFloor) {
        if (minEnd >= maxEnd) {
            return avoidSplittingSurrogatePair(text, maxEnd, hardFloor);
        }

        // 1. Paragraph boundary (\n\n)
        int paragraph = text.lastIndexOf("\n\n", maxEnd - 2);
        if (paragraph > minEnd) {
            return paragraph;
        }

        // 2. Line boundary (\n)
        int line = text.lastIndexOf('\n', maxEnd - 1);
        if (line > minEnd) {
            return line;
        }

        // 3. Sentence boundary ('.', '!', '?' followed by whitespace or end of text)
        for (int i = maxEnd - 1; i >= minEnd; i--) {
            char ch = text.charAt(i);
            if (isSentenceTerminator(ch) && isFollowedByBoundary(text, i + 1)) {
                int split = i + 1;
                if (split > minEnd && split <= maxEnd) {
                    return split;
                }
            }
        }

        // 4. Word boundary (whitespace)
        for (int i = maxEnd - 1; i > minEnd; i--) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }

        // 5. Character fallback (never split a UTF-16 surrogate pair)
        return avoidSplittingSurrogatePair(text, maxEnd, Math.max(hardFloor, minEnd + 1));
    }

    private int nextChunkStart(String text, int currentStart, int currentEnd) {
        if (chunkOverlap == 0) {
            return Math.max(currentEnd, currentStart + 1);
        }
        int candidate = currentEnd - chunkOverlap;
        if (candidate <= currentStart) {
            return currentStart + 1;
        }
        int snapped = candidate;
        // If overlap lands inside a word, advance briefly to the next word start for readable chunks
        if (snapped < currentEnd && !Character.isWhitespace(text.charAt(snapped - 1))
                && !Character.isWhitespace(text.charAt(snapped))) {
            int maxSnap = Math.min(currentEnd - 1, snapped + Math.min(30, Math.max(1, chunkOverlap / 2)));
            int probe = snapped;
            while (probe < maxSnap && !Character.isWhitespace(text.charAt(probe))) {
                probe++;
            }
            if (probe < currentEnd && Character.isWhitespace(text.charAt(probe))) {
                snapped = probe;
            }
        }
        snapped = skipLeadingWhitespace(text, snapped, currentEnd);
        if (snapped <= currentStart || snapped >= currentEnd) {
            return candidate;
        }
        return snapped;
    }

    private static int[] resolvePageRange(List<PageSpan> spans, int chunkStart, int chunkEnd) {
        int pageStart = -1;
        int pageEnd = -1;
        for (PageSpan span : spans) {
            if (span.endOffset() <= chunkStart) {
                continue;
            }
            if (span.startOffset() >= chunkEnd) {
                break;
            }
            if (pageStart == -1) {
                pageStart = span.pageNumber();
            }
            pageEnd = span.pageNumber();
        }
        if (pageStart == -1) {
            throw new IllegalStateException("Chunk range does not overlap any source page span");
        }
        return new int[]{pageStart, pageEnd};
    }

    private static boolean isSentenceTerminator(char ch) {
        return ch == '.' || ch == '!' || ch == '?';
    }

    private static boolean isFollowedByBoundary(String text, int indexAfterPunctuation) {
        return indexAfterPunctuation >= text.length() || Character.isWhitespace(text.charAt(indexAfterPunctuation));
    }

    private static int avoidSplittingSurrogatePair(String text, int split, int floor) {
        if (split < text.length() && split > floor
                && Character.isHighSurrogate(text.charAt(split - 1))
                && Character.isLowSurrogate(text.charAt(split))) {
            return split - 1;
        }
        return split;
    }

    private static int skipLeadingWhitespace(String text, int from, int limit) {
        int i = from;
        while (i < limit && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int skipTrailingWhitespace(String text, int from, int to) {
        int i = to;
        while (i > from && Character.isWhitespace(text.charAt(i - 1))) {
            i--;
        }
        return i;
    }

    private record PageSpan(int pageNumber, int startOffset, int endOffset) {
    }
}
