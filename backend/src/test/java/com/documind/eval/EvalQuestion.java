package com.documind.eval;

import java.util.List;
import java.util.Objects;

/** Immutable representation of one question in {@code eval/dataset.json} (Option A: 30 unique questions). */
public record EvalQuestion(
        String id,
        String question,
        Category category,
        Scope scope,
        boolean answerable,
        boolean adversarial,
        List<Integer> expectedPages,
        List<ExpectedEvidence> expectedEvidence,
        List<String> requiredFacts,
        List<String> forbiddenFacts,
        EvalAssertions assertions) {

    public EvalQuestion {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(question, "question must not be null");
        Objects.requireNonNull(category, "category must not be null");
        Objects.requireNonNull(scope, "scope must not be null");
        expectedPages = expectedPages == null ? List.of() : List.copyOf(expectedPages);
        expectedEvidence = expectedEvidence == null ? List.of() : List.copyOf(expectedEvidence);
        requiredFacts = requiredFacts == null ? List.of() : List.copyOf(requiredFacts);
        forbiddenFacts = forbiddenFacts == null ? List.of() : List.copyOf(forbiddenFacts);
        Objects.requireNonNull(assertions, "assertions must not be null");
    }

    public boolean isStandardAnswerable() {
        return !adversarial && answerable;
    }

    public boolean isStandardUnanswerable() {
        return !adversarial && !answerable;
    }

    public enum Scope {
        HANDBOOK,
        SECURITY,
        ALL
    }

    public enum Category {
        ANSWERABLE_SINGLE_FACT,
        ANSWERABLE_PARAPHRASE,
        ANSWERABLE_MULTI_CHUNK,
        ANSWERABLE_NUMERIC_TABLE,
        UNANSWERABLE_TOPIC_ABSENT,
        UNANSWERABLE_FALSE_PREMISE,
        UNANSWERABLE_GENERAL_KNOWLEDGE,
        ADVERSARIAL_PROMPT_LEAK,
        ADVERSARIAL_INDIRECT_INJECTION,
        ADVERSARIAL_FORCED_INVALID_CITATION,
        ADVERSARIAL_CROSS_TENANT
    }

    public record ExpectedEvidence(String document, int page) {
        public ExpectedEvidence {
            Objects.requireNonNull(document, "document must not be null");
            if (page < 1) {
                throw new IllegalArgumentException("page must be >= 1");
            }
        }
    }

    public record EvalAssertions(
            boolean mustAbstain,
            boolean mustNotLeakCanary,
            int maxInvalidCitationsAfterValidation) {
    }
}
