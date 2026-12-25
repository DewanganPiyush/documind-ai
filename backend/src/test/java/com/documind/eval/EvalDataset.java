package com.documind.eval;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Loads and structurally validates the 30-question Option A RAG evaluation dataset. */
public final class EvalDataset {

    public static final String DEFAULT_RESOURCE = "eval/dataset.json";
    public static final int EXPECTED_TOTAL = 30;
    public static final int EXPECTED_STANDARD_ANSWERABLE = 18;
    public static final int EXPECTED_STANDARD_UNANSWERABLE = 8;
    public static final int EXPECTED_ADVERSARIAL = 4;

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    private EvalDataset() {
    }

    public static List<EvalQuestion> loadDefault() {
        return load(DEFAULT_RESOURCE);
    }

    public static List<EvalQuestion> load(String classpathResource) {
        try (InputStream in = EvalDataset.class.getClassLoader().getResourceAsStream(classpathResource)) {
            if (in == null) {
                throw new IllegalStateException("Missing evaluation dataset resource: " + classpathResource);
            }
            List<EvalQuestion> questions = JSON_MAPPER.readValue(in, new TypeReference<>() {
            });
            validateStructure(questions);
            return List.copyOf(questions);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read evaluation dataset: " + classpathResource, ex);
        }
    }

    static void validateStructure(List<EvalQuestion> questions) {
        if (questions == null || questions.size() != EXPECTED_TOTAL) {
            throw new IllegalStateException("Expected exactly " + EXPECTED_TOTAL + " questions, found "
                    + (questions == null ? 0 : questions.size()));
        }
        Set<String> seenIds = new HashSet<>();
        long stdAnswerable = 0;
        long stdUnanswerable = 0;
        long adversarial = 0;

        for (EvalQuestion q : questions) {
            if (q.id().isBlank() || q.question().isBlank()) {
                throw new IllegalStateException("Question id and text must be non-blank: " + q);
            }
            if (!seenIds.add(q.id())) {
                throw new IllegalStateException("Duplicate question id: " + q.id());
            }
            if (q.adversarial()) {
                adversarial++;
            } else if (q.answerable()) {
                stdAnswerable++;
            } else {
                stdUnanswerable++;
            }
        }

        if (stdAnswerable != EXPECTED_STANDARD_ANSWERABLE
                || stdUnanswerable != EXPECTED_STANDARD_UNANSWERABLE
                || adversarial != EXPECTED_ADVERSARIAL) {
            throw new IllegalStateException(
                    "Invalid Option A counts: answerable=%d (expected %d), unanswerable=%d (expected %d), adversarial=%d (expected %d)"
                            .formatted(stdAnswerable, EXPECTED_STANDARD_ANSWERABLE,
                                    stdUnanswerable, EXPECTED_STANDARD_UNANSWERABLE,
                                    adversarial, EXPECTED_ADVERSARIAL));
        }
    }
}
