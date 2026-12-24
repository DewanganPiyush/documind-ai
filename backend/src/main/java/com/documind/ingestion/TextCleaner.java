package com.documind.ingestion;

import java.text.Normalizer;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Deterministic text cleaner for raw PDF page output (docs/architecture.md, §3.5).
 *
 * <p>Applies Unicode NFKC normalization, normalizes line endings, strips null and unwanted control characters
 * (which can break PostgreSQL {@code TEXT} columns), rejoins line-wrap hyphenation without touching real
 * compound words, and collapses excessive whitespace while preserving paragraph and line boundaries.
 */
@Component
public class TextCleaner {

    private static final Pattern LINE_WRAP_HYPHEN = Pattern.compile("(?<=\\p{L})-\\h*\\n\\h*(?=\\p{Ll})");
    private static final Pattern HORIZONTAL_WHITESPACE = Pattern.compile("\\h+");
    private static final Pattern SPACES_AROUND_NEWLINE = Pattern.compile(" *\\n *");
    private static final Pattern EXCESS_NEWLINES = Pattern.compile("\\n{3,}");

    public String clean(String rawText) {
        if (rawText == null || rawText.isEmpty()) {
            return "";
        }

        // 1. Unicode NFKC normalization (e.g. ligatures fi/fl, full-width chars, NBSP -> space)
        String normalized = Normalizer.normalize(rawText, Normalizer.Form.NFKC);

        // 2. Normalize line endings and remove null, BOM, soft hyphen, and unwanted ISO control chars
        String filtered = normalizeLineEndingsAndStripControls(normalized);
        if (filtered.isEmpty()) {
            return "";
        }

        // 3. Rejoin words hyphenated across line breaks (preserves inline hyphens, bullets, and paragraph breaks)
        String dehyphenated = LINE_WRAP_HYPHEN.matcher(filtered).replaceAll("");

        // 4. Collapse excessive whitespace while keeping single line breaks and paragraph breaks (\n\n)
        String collapsed = HORIZONTAL_WHITESPACE.matcher(dehyphenated).replaceAll(" ");
        collapsed = SPACES_AROUND_NEWLINE.matcher(collapsed).replaceAll("\n");
        collapsed = EXCESS_NEWLINES.matcher(collapsed).replaceAll("\n\n");
        return collapsed.strip();
    }

    /** Returns new cleaned {@link ExtractedPage} records while leaving the source document untouched. */
    public List<ExtractedPage> cleanPages(ExtractedDocument document) {
        Objects.requireNonNull(document, "document must not be null");
        return document.pages().stream()
                .map(page -> new ExtractedPage(page.pageNumber(), clean(page.text())))
                .toList();
    }

    private static String normalizeLineEndingsAndStripControls(String input) {
        StringBuilder out = new StringBuilder(input.length());
        int length = input.length();
        for (int i = 0; i < length; ) {
            int cp = input.codePointAt(i);
            i += Character.charCount(cp);

            if (cp == '\r') {
                if (i < length && input.charAt(i) == '\n') {
                    i++;
                }
                out.append('\n');
            } else if (cp == '\u2029' || cp == '\u000C') {
                out.append("\n\n");
            } else if (cp == '\u2028') {
                out.append('\n');
            } else if (cp == '\n' || cp == '\t') {
                out.append((char) cp);
            } else if (cp == '\0' || cp == '\uFEFF' || cp == '\u00AD' || Character.isISOControl(cp)) {
                // Dropped intentionally
            } else {
                out.appendCodePoint(cp);
            }
        }
        return out.toString();
    }
}
