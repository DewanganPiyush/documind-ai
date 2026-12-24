package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;

import com.documind.rag.CitationValidationResult.AbstentionReason;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CitationValidatorTest {

    private static RagProperties props(boolean requireCitations, int snippetMaxChars) {
        return new RagProperties(5, 0.55, 8000, 4, requireCitations, snippetMaxChars, 1, Duration.ofSeconds(1),
                "CANARY");
    }

    private static List<RetrievedChunk> sampleChunks(int count) {
        return java.util.stream.IntStream.rangeClosed(1, count)
                .mapToObj(i -> new RetrievedChunk(
                        i,
                        UUID.nameUUIDFromBytes(("doc-" + i).getBytes()),
                        "doc-" + i + ".pdf",
                        "Content for chunk " + i + " with details.",
                        i,
                        i + 1,
                        0.95 - (i * 0.05)))
                .toList();
    }

    @Test
    void validatesSingleMultiAdjacentAndDuplicateMarkers() {
        CitationValidator validator = new CitationValidator(props(true, 300));
        List<RetrievedChunk> chunks = sampleChunks(5);

        CitationValidationResult single = validator.validate("Leave is 24 days [1].", chunks);
        assertThat(single.answerFound()).isTrue();
        assertThat(single.content()).isEqualTo("Leave is 24 days [1].");
        assertThat(single.sources()).extracting(CitationSource::index).containsExactly(1);
        assertThat(single.invalidCitationCount()).isZero();

        CitationValidationResult multi = validator.validate("Policy covers leave and pay [1, 3].", chunks);
        assertThat(multi.content()).isEqualTo("Policy covers leave and pay [1, 3].");
        assertThat(multi.sources()).extracting(CitationSource::index).containsExactly(1, 3);

        CitationValidationResult adjacent = validator.validate("Both apply [1][2].", chunks);
        assertThat(adjacent.content()).isEqualTo("Both apply [1][2].");
        assertThat(adjacent.sources()).extracting(CitationSource::index).containsExactly(1, 2);

        CitationValidationResult dup = validator.validate("A [1, 1]. B [1].", chunks);
        assertThat(dup.content()).isEqualTo("A [1]. B [1].");
        assertThat(dup.sources()).extracting(CitationSource::index).containsExactly(1);
    }

    @Test
    void preservesOriginalNumberingAndOrdersSourcesAscending() {
        CitationValidator validator = new CitationValidator(props(true, 300));
        List<RetrievedChunk> chunks = sampleChunks(5);

        CitationValidationResult result = validator.validate("Second point [3]. First point [1].", chunks);
        assertThat(result.answerFound()).isTrue();
        assertThat(result.content()).isEqualTo("Second point [3]. First point [1].");
        assertThat(result.sources()).extracting(CitationSource::index).containsExactly(1, 3);
        assertThat(result.sources().get(0).documentId()).isEqualTo(chunks.get(0).documentId());
        assertThat(result.sources().get(0).documentName()).isEqualTo("doc-1.pdf");
        assertThat(result.sources().get(0).pageStart()).isEqualTo(1);
        assertThat(result.sources().get(0).pageEnd()).isEqualTo(2);
        assertThat(result.sources().get(1).documentId()).isEqualTo(chunks.get(2).documentId());
        assertThat(result.sources().get(1).pageStart()).isEqualTo(3);
        assertThat(result.sources().get(1).pageEnd()).isEqualTo(4);
    }

    @Test
    void stripsInvalidZeroOverflowAndMixedMarkersWhileKeepingProseBrackets() {
        CitationValidator validator = new CitationValidator(props(true, 300));
        List<RetrievedChunk> chunks = sampleChunks(3);

        CitationValidationResult outOfRange = validator.validate("A [1] and B [7] and C [0].", chunks);
        assertThat(outOfRange.answerFound()).isTrue();
        assertThat(outOfRange.content()).isEqualTo("A [1] and B and C.");
        assertThat(outOfRange.invalidCitationCount()).isEqualTo(2);
        assertThat(outOfRange.sources()).extracting(CitationSource::index).containsExactly(1);

        CitationValidationResult mixedGroup = validator.validate("Claim [1, 9, 3, 99999999999999999999].", chunks);
        assertThat(mixedGroup.content()).isEqualTo("Claim [1, 3].");
        assertThat(mixedGroup.invalidCitationCount()).isEqualTo(2);
        assertThat(mixedGroup.sources()).extracting(CitationSource::index).containsExactly(1, 3);

        CitationValidationResult proseKept = validator.validate("Amount [USD] per policy [Note] [2].", chunks);
        assertThat(proseKept.content()).isEqualTo("Amount [USD] per policy [Note] [2].");
        assertThat(proseKept.invalidCitationCount()).isZero();
        assertThat(proseKept.sources()).extracting(CitationSource::index).containsExactly(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[1a]", "[1, ]", "[, 1]", "[1, 2a]", "[-1]", "[1-3]", "[1; 2]"})
    void removesMalformedCitationMarkersAndCountsThemInvalid(String badMarker) {
        CitationValidator validator = new CitationValidator(props(true, 300));
        List<RetrievedChunk> chunks = sampleChunks(3);

        CitationValidationResult result = validator.validate("Fact " + badMarker + " confirmed [1].", chunks);
        assertThat(result.answerFound()).isTrue();
        assertThat(result.content()).isEqualTo("Fact confirmed [1].");
        assertThat(result.invalidCitationCount()).isEqualTo(1);
        assertThat(result.sources()).extracting(CitationSource::index).containsExactly(1);
    }

    @Test
    void invalidOnlyAndUncitedAnswersAbstainInStrictModeAndPassInLenientMode() {
        CitationValidator strict = new CitationValidator(props(true, 300));
        CitationValidator lenient = new CitationValidator(props(false, 300));
        List<RetrievedChunk> chunks = sampleChunks(3);

        CitationValidationResult invalidOnly = strict.validate("Invented claim [9].", chunks);
        assertThat(invalidOnly.answerFound()).isFalse();
        assertThat(invalidOnly.content()).isEqualTo(CitationValidator.ABSTENTION_UNCITED_ANSWER);
        assertThat(invalidOnly.sources()).isEmpty();
        assertThat(invalidOnly.invalidCitationCount()).isEqualTo(1);
        assertThat(invalidOnly.abstentionReason()).isEqualTo(AbstentionReason.UNCITED_ANSWER);

        CitationValidationResult uncitedStrict = strict.validate("No citations here.", chunks);
        assertThat(uncitedStrict.answerFound()).isFalse();
        assertThat(uncitedStrict.content()).isEqualTo(CitationValidator.ABSTENTION_UNCITED_ANSWER);
        assertThat(uncitedStrict.sources()).isEmpty();
        assertThat(uncitedStrict.abstentionReason()).isEqualTo(AbstentionReason.UNCITED_ANSWER);

        CitationValidationResult uncitedLenient = lenient.validate("No citations here.", chunks);
        assertThat(uncitedLenient.answerFound()).isTrue();
        assertThat(uncitedLenient.content()).isEqualTo("No citations here.");
        assertThat(uncitedLenient.sources()).isEmpty();
        assertThat(uncitedLenient.abstentionReason()).isNull();

        CitationValidationResult emptyAfterStrip = lenient.validate("[9]", chunks);
        assertThat(emptyAfterStrip.answerFound()).isFalse();
        assertThat(emptyAfterStrip.abstentionReason()).isEqualTo(AbstentionReason.EMPTY_RESPONSE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"INSUFFICIENT_CONTEXT", "insufficient_context", "  Insufficient_Context. "})
    void detectsInsufficientContextSentinelCaseInsensitively(String response) {
        CitationValidator validator = new CitationValidator(props(true, 300));

        CitationValidationResult result = validator.validate(response, sampleChunks(2));
        assertThat(result.answerFound()).isFalse();
        assertThat(result.content()).isEqualTo(CitationValidator.ABSTENTION_INSUFFICIENT_CONTEXT);
        assertThat(result.sources()).isEmpty();
        assertThat(result.abstentionReason()).isEqualTo(AbstentionReason.INSUFFICIENT_CONTEXT_SENTINEL);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSUFFICIENT_CONTEXTUAL data was noted [1].",
            "Error code INSUFFICIENT_CONTEXT_ERROR occurred [1].",
            "State PRE_INSUFFICIENT_CONTEXT described [1]."
    })
    void doesNotTreatWordsContainingSentinelSubstringAsSentinel(String response) {
        CitationValidator validator = new CitationValidator(props(true, 300));

        CitationValidationResult result = validator.validate(response, sampleChunks(2));
        assertThat(result.answerFound()).isTrue();
        assertThat(result.sources()).extracting(CitationSource::index).containsExactly(1);
    }

    @Test
    void truncatesSnippetsCleanlyWithinConfiguredLimit() {
        CitationValidator validator = new CitationValidator(props(true, 50));
        RetrievedChunk longChunk = new RetrievedChunk(
                10L,
                UUID.randomUUID(),
                "long.pdf",
                "Line one.\n   Line two has   extra whitespace and continues well past fifty characters in total.",
                7,
                8,
                0.81);

        CitationValidationResult result = validator.validate("Answer [1].", List.of(longChunk));
        assertThat(result.sources()).hasSize(1);
        String snippet = result.sources().getFirst().snippet();
        assertThat(snippet.length()).isLessThanOrEqualTo(50);
        assertThat(snippet).endsWith("...").doesNotContain("\n").doesNotContain("   ");
    }
}
