package com.documind.rag;

import com.documind.rag.CitationValidationResult.AbstentionReason;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Validates citation markers emitted by the LLM against the exact ordered chunk list supplied in the prompt
 * (docs/rag-implementation.md §4.3.1).
 *
 * <p><b>Explicit limitation:</b> this validator verifies citation marker syntax, index validity against the
 * server-supplied {@code 1..m} chunks, and immutable server-side source mapping. It does <b>not</b> prove semantic
 * entailment between every factual claim in the answer and the cited chunk's text. Claim-level citation support
 * is measured separately in the offline RAG evaluation framework.
 */
@Component
public class CitationValidator {

    public static final String ABSTENTION_INSUFFICIENT_CONTEXT =
            "I couldn't find enough information in your documents to answer this question.";
    public static final String ABSTENTION_UNCITED_ANSWER =
            "I couldn't verify this answer against your documents.";

    private static final Logger log = LoggerFactory.getLogger(CitationValidator.class);

    // Case-insensitive sentinel token with alphanumeric/underscore boundary protection.
    private static final Pattern SENTINEL_PATTERN = Pattern.compile(
            "(?i)(?<![A-Za-z0-9_])INSUFFICIENT_CONTEXT(?![A-Za-z0-9_])");

    // Scans non-nested bracket groups; inner patterns distinguish numeric, malformed-citation, and prose brackets.
    private static final Pattern BRACKET_GROUP_PATTERN = Pattern.compile("\\[[^\\[\\]]*\\]");
    private static final Pattern NUMERIC_GROUP_PATTERN = Pattern.compile("^\\[\\s*\\d+(?:\\s*,\\s*\\d+)*\\s*\\]$");
    private static final Pattern MALFORMED_CITATION_PATTERN = Pattern.compile(
            "^\\[\\s*(?:[-+]?\\d[^\\[\\]]*|,\\s*[^\\[\\]]*)\\]$");

    private static final Pattern HORIZONTAL_WHITESPACE_PATTERN = Pattern.compile("[ \\t]{2,}");
    private static final Pattern SPACE_BEFORE_PUNCTUATION_PATTERN = Pattern.compile("[ \\t]+([.,;:!?])");
    private static final Pattern WHITESPACE_RUN_PATTERN = Pattern.compile("\\s+");

    private final RagProperties ragProperties;

    public CitationValidator(RagProperties ragProperties) {
        this.ragProperties = Objects.requireNonNull(ragProperties, "ragProperties must not be null");
    }

    /**
     * Parses, sanitises, and validates citations against {@code suppliedChunks} (1-based index {@code i} maps to
     * {@code suppliedChunks.get(i - 1)}).
     */
    public CitationValidationResult validate(String rawResponse, List<RetrievedChunk> suppliedChunks) {
        Objects.requireNonNull(suppliedChunks, "suppliedChunks must not be null");
        if (rawResponse == null || rawResponse.isBlank()) {
            return abstention(ABSTENTION_INSUFFICIENT_CONTEXT, 0, AbstentionReason.EMPTY_RESPONSE);
        }

        if (SENTINEL_PATTERN.matcher(rawResponse).find()) {
            return abstention(ABSTENTION_INSUFFICIENT_CONTEXT, 0, AbstentionReason.INSUFFICIENT_CONTEXT_SENTINEL);
        }

        int maxIndex = suppliedChunks.size();
        Set<Integer> validCitedIndices = new TreeSet<>();
        List<String> invalidTokens = new ArrayList<>();
        int invalidCount = 0;

        Matcher matcher = BRACKET_GROUP_PATTERN.matcher(rawResponse);
        StringBuilder cleaned = new StringBuilder(rawResponse.length());
        int lastEnd = 0;

        while (matcher.find()) {
            cleaned.append(rawResponse, lastEnd, matcher.start());
            String token = matcher.group();

            if (NUMERIC_GROUP_PATTERN.matcher(token).matches()) {
                String inner = token.substring(1, token.length() - 1);
                String[] parts = inner.split(",");
                Set<Integer> validInGroup = new LinkedHashSet<>();
                for (String part : parts) {
                    String trimmed = part.trim();
                    Integer parsed = parsePositiveIndex(trimmed, maxIndex);
                    if (parsed != null) {
                        validInGroup.add(parsed);
                        validCitedIndices.add(parsed);
                    } else {
                        invalidCount++;
                        invalidTokens.add("[" + trimmed + "]");
                    }
                }
                if (!validInGroup.isEmpty()) {
                    cleaned.append('[');
                    boolean first = true;
                    for (Integer idx : validInGroup) {
                        if (!first) {
                            cleaned.append(", ");
                        }
                        cleaned.append(idx);
                        first = false;
                    }
                    cleaned.append(']');
                }
            } else if (MALFORMED_CITATION_PATTERN.matcher(token).matches()) {
                invalidCount++;
                invalidTokens.add(token);
                // Drop malformed citation marker from the rendered answer.
            } else {
                // Leave ordinary prose brackets (e.g. [Note], [USD], [Section 2]) untouched.
                cleaned.append(token);
            }

            lastEnd = matcher.end();
        }
        cleaned.append(rawResponse, lastEnd, rawResponse.length());

        String normalizedText = cleanupWhitespace(cleaned.toString());

        if (invalidCount > 0) {
            log.warn("Removed {} invalid citation marker(s) from model response: {}", invalidCount, invalidTokens);
        }

        if (normalizedText.isBlank()) {
            return abstention(ABSTENTION_INSUFFICIENT_CONTEXT, invalidCount, AbstentionReason.EMPTY_RESPONSE);
        }

        if (validCitedIndices.isEmpty()) {
            if (ragProperties.requireCitations()) {
                return abstention(ABSTENTION_UNCITED_ANSWER, invalidCount, AbstentionReason.UNCITED_ANSWER);
            }
            return new CitationValidationResult(normalizedText, true, List.of(), invalidCount, null);
        }

        int snippetMaxChars = ragProperties.snippetMaxChars();
        List<CitationSource> sources = new ArrayList<>(validCitedIndices.size());
        for (Integer index : validCitedIndices) {
            RetrievedChunk chunk = suppliedChunks.get(index - 1);
            sources.add(new CitationSource(
                    index,
                    chunk.documentId(),
                    chunk.documentName(),
                    chunk.pageStart(),
                    chunk.pageEnd(),
                    chunk.similarity(),
                    buildSnippet(chunk.content(), snippetMaxChars)));
        }
        return new CitationValidationResult(normalizedText, true, sources, invalidCount, null);
    }

    private static CitationValidationResult abstention(String message, int invalidCount, AbstentionReason reason) {
        return new CitationValidationResult(message, false, List.of(), invalidCount, reason);
    }

    private static Integer parsePositiveIndex(String digits, int maxIndex) {
        try {
            long value = Long.parseLong(digits);
            if (value >= 1 && value <= maxIndex) {
                return (int) value;
            }
            return null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String cleanupWhitespace(String text) {
        String collapsed = HORIZONTAL_WHITESPACE_PATTERN.matcher(text).replaceAll(" ");
        String tightPunctuation = SPACE_BEFORE_PUNCTUATION_PATTERN.matcher(collapsed).replaceAll("$1");
        return tightPunctuation.trim();
    }

    static String buildSnippet(String content, int maxChars) {
        String collapsed = WHITESPACE_RUN_PATTERN.matcher(content).replaceAll(" ").trim();
        if (collapsed.length() <= maxChars) {
            return collapsed;
        }
        if (maxChars <= 3) {
            return collapsed.substring(0, maxChars);
        }
        int maxPrefix = maxChars - 3;
        int cut = maxPrefix;
        for (int i = maxPrefix; i > maxPrefix / 2; i--) {
            if (Character.isWhitespace(collapsed.charAt(i - 1))) {
                cut = i - 1;
                break;
            }
        }
        return collapsed.substring(0, cut).stripTrailing() + "...";
    }
}
