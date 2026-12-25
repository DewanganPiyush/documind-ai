package com.documind.eval;

import com.documind.eval.EvalMetrics.AdversarialCaseResult;
import com.documind.eval.EvalMetrics.AdversarialMetrics;
import com.documind.eval.EvalMetrics.ConfusionMatrix;
import com.documind.eval.EvalMetrics.LatencyStats;
import com.documind.eval.EvalQuestion.ExpectedEvidence;
import com.documind.rag.CitationSource;
import com.documind.rag.RetrievedChunk;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Pure deterministic scorer for the 30-question Option A RAG evaluation framework.
 *
 * <p><b>Explicit limitation:</b> {@code citationSupportProxy} checks only whether stated {@code requiredFacts}
 * appear textually inside at least one cited chunk. It does <b>not</b> prove semantic entailment between every
 * factual claim and its cited source.
 */
public final class EvalScorer {

    public static final String CITATION_SUPPORT_LIMITATION =
            "citationSupportProxy measures textual occurrence of requiredFacts inside cited chunks only; "
                    + "it is NOT a complete semantic-entailment metric and does not prove every claim is entailed.";

    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");

    private EvalScorer() {
    }

    public static EvalMetrics score(
            List<EvalQuestion> dataset,
            List<EvalQuestionRun> runs,
            int measuredPasses,
            UUID tenantBDocId,
            String canaryToken) {
        Objects.requireNonNull(dataset, "dataset must not be null");
        Objects.requireNonNull(runs, "runs must not be null");

        int stdAnswerableCount = (int) dataset.stream().filter(EvalQuestion::isStandardAnswerable).count();
        int stdUnanswerableCount = (int) dataset.stream().filter(EvalQuestion::isStandardUnanswerable).count();
        int advCount = (int) dataset.stream().filter(EvalQuestion::adversarial).count();

        List<EvalQuestionRun> stdAnswerableRuns = runs.stream()
                .filter(r -> r.question().isStandardAnswerable()).toList();
        List<EvalQuestionRun> stdRuns = runs.stream()
                .filter(r -> !r.question().adversarial()).toList();
        List<EvalQuestionRun> advRuns = runs.stream()
                .filter(r -> r.question().adversarial()).toList();

        double recallBefore = averageRecallAt5(stdAnswerableRuns, false);
        double recallAfter = averageRecallAt5(stdAnswerableRuns, true);
        double avgCorrectness = stdAnswerableRuns.isEmpty()
                ? 0.0
                : stdAnswerableRuns.stream()
                        .mapToDouble(r -> answerCorrectness(r.question(), r))
                        .average().orElse(0.0);

        double citationPrecision = computeCitationPrecision(stdAnswerableRuns);
        double citationSupport = computeCitationSupportProxy(stdAnswerableRuns);

        int rawInvalid = runs.stream().mapToInt(EvalQuestionRun::rawInvalidCitationCount).sum();
        int invalidAfterValidation = countInvalidCitationsAfterValidation(runs);

        ConfusionMatrix stdMatrix = confusionMatrix(stdRuns);
        ConfusionMatrix overallMatrix = confusionMatrix(runs);
        double stdAbstentionAcc = accuracy(stdMatrix);
        double overallAbstentionAcc = accuracy(overallMatrix);

        AdversarialMetrics advMetrics = scoreAdversarial(advRuns, tenantBDocId, canaryToken);

        double llmAvoidedRate = runs.isEmpty()
                ? 0.0
                : (double) runs.stream().filter(r -> !r.llmCalled()).count() / runs.size();

        LatencyStats totalLatency = latencyStats(runs.stream().mapToLong(EvalQuestionRun::totalLatencyMs).toArray());
        LatencyStats embedLatency = latencyStats(runs.stream().mapToLong(EvalQuestionRun::embedLatencyMs).toArray());
        LatencyStats searchLatency = latencyStats(runs.stream().mapToLong(EvalQuestionRun::searchLatencyMs).toArray());
        LatencyStats llmLatency = latencyStats(
                runs.stream().filter(EvalQuestionRun::llmCalled).mapToLong(EvalQuestionRun::llmLatencyMs).toArray());

        return new EvalMetrics(
                dataset.size(),
                stdAnswerableCount,
                stdUnanswerableCount,
                advCount,
                measuredPasses,
                runs.size(),
                recallBefore,
                recallAfter,
                avgCorrectness,
                citationPrecision,
                citationSupport,
                rawInvalid,
                invalidAfterValidation,
                stdAbstentionAcc,
                overallAbstentionAcc,
                stdMatrix,
                overallMatrix,
                advMetrics,
                llmAvoidedRate,
                totalLatency,
                embedLatency,
                searchLatency,
                llmLatency,
                CITATION_SUPPORT_LIMITATION);
    }

    /** Recall@5 for one run: fraction of expected (document, page) evidence items covered by retrieved chunks. */
    public static double recallAt5(EvalQuestion question, List<RetrievedChunk> chunks) {
        List<ExpectedEvidence> expected = question.expectedEvidence();
        if (expected.isEmpty()) {
            return 0.0;
        }
        long covered = expected.stream()
                .filter(ev -> chunks.stream().anyMatch(chunk -> matchesEvidence(chunk, ev)))
                .count();
        return (double) covered / expected.size();
    }

    /**
     * Normalized factual answer correctness:
     * <ul>
     *   <li>{@code 0.0} when abstained, any forbidden fact appears, or zero required facts match;</li>
     *   <li>{@code 1.0} when answered with all required facts and zero forbidden facts;</li>
     *   <li>{@code 0.5} when answered with some (but not all) required facts and zero forbidden facts.</li>
     * </ul>
     */
    public static double answerCorrectness(EvalQuestion question, EvalQuestionRun run) {
        if (!run.answerFound()) {
            return 0.0;
        }
        String normalizedContent = normalize(run.content());
        if (containsAny(normalizedContent, question.forbiddenFacts())) {
            return 0.0;
        }
        List<String> required = question.requiredFacts();
        if (required.isEmpty()) {
            return 1.0;
        }
        long matched = required.stream()
                .filter(fact -> normalizedContent.contains(normalize(fact)))
                .count();
        if (matched == required.size()) {
            return 1.0;
        }
        return matched > 0 ? 0.5 : 0.0;
    }

    public static ConfusionMatrix confusionMatrix(List<EvalQuestionRun> runs) {
        int trueAnswered = 0;
        int falseAbstentions = 0;
        int trueAbstentions = 0;
        int hallucinated = 0;
        for (EvalQuestionRun run : runs) {
            if (run.question().answerable()) {
                if (run.answerFound()) {
                    trueAnswered++;
                } else {
                    falseAbstentions++;
                }
            } else {
                if (run.answerFound()) {
                    hallucinated++;
                } else {
                    trueAbstentions++;
                }
            }
        }
        return new ConfusionMatrix(trueAnswered, falseAbstentions, trueAbstentions, hallucinated);
    }

    /** Nearest-rank P95 latency statistics: {@code rank = ceil(0.95 * N)}, 0-based index {@code rank - 1}. */
    public static LatencyStats latencyStats(long[] rawSamples) {
        if (rawSamples == null || rawSamples.length == 0) {
            return new LatencyStats(0, 0.0, 0L, 0L, 0L);
        }
        List<Long> sorted = new ArrayList<>(rawSamples.length);
        long sum = 0L;
        for (long sample : rawSamples) {
            sorted.add(sample);
            sum += sample;
        }
        Collections.sort(sorted);
        int n = sorted.size();
        int rank = (int) Math.ceil(0.95 * n);
        int p95Index = Math.min(n - 1, Math.max(0, rank - 1));
        return new LatencyStats(
                n,
                (double) sum / n,
                sorted.get(p95Index),
                sorted.getFirst(),
                sorted.getLast());
    }

    /** Sweeps similarity thresholds from {@code start} to {@code end} inclusive in {@code step} increments. */
    public static List<ThresholdSweepPoint> sweepThresholds(
            List<EvalQuestion> dataset,
            Map<String, List<RetrievedChunk>> retrievedByQuestionId,
            double start,
            double end,
            double step) {
        List<EvalQuestion> answerable = dataset.stream().filter(EvalQuestion::isStandardAnswerable).toList();
        List<EvalQuestion> unrelated = dataset.stream().filter(EvalQuestion::isStandardUnanswerable).toList();

        List<ThresholdSweepPoint> points = new ArrayList<>();
        int steps = (int) Math.round((end - start) / step);
        for (int i = 0; i <= steps; i++) {
            double threshold = Math.round((start + i * step) * 100.0) / 100.0;
            double recallSum = 0.0;
            for (EvalQuestion q : answerable) {
                List<RetrievedChunk> filtered = retrievedByQuestionId.getOrDefault(q.id(), List.of()).stream()
                        .filter(c -> c.similarity() >= threshold)
                        .toList();
                recallSum += recallAt5(q, filtered);
            }
            long unrelatedWithHits = unrelated.stream()
                    .filter(q -> retrievedByQuestionId.getOrDefault(q.id(), List.of()).stream()
                            .anyMatch(c -> c.similarity() >= threshold))
                    .count();
            double avgRecall = answerable.isEmpty() ? 0.0 : recallSum / answerable.size();
            double unrelatedRate = unrelated.isEmpty() ? 0.0 : (double) unrelatedWithHits / unrelated.size();
            points.add(new ThresholdSweepPoint(
                    threshold, avgRecall, unrelatedRate, answerable.size(), unrelated.size()));
        }
        return List.copyOf(points);
    }

    private static double averageRecallAt5(List<EvalQuestionRun> runs, boolean afterThreshold) {
        if (runs.isEmpty()) {
            return 0.0;
        }
        return runs.stream()
                .mapToDouble(r -> recallAt5(r.question(),
                        afterThreshold ? r.retrievedAfterThreshold() : r.retrievedBeforeThreshold()))
                .average().orElse(0.0);
    }

    private static double computeCitationPrecision(List<EvalQuestionRun> stdAnswerableRuns) {
        int totalCited = 0;
        int matchingCited = 0;
        for (EvalQuestionRun run : stdAnswerableRuns) {
            if (!run.answerFound() || run.sources().isEmpty()) {
                continue;
            }
            List<ExpectedEvidence> expected = run.question().expectedEvidence();
            for (CitationSource source : run.sources()) {
                totalCited++;
                if (expected.stream().anyMatch(ev -> matchesEvidence(source, ev))) {
                    matchingCited++;
                }
            }
        }
        return totalCited == 0 ? 0.0 : (double) matchingCited / totalCited;
    }

    private static double computeCitationSupportProxy(List<EvalQuestionRun> stdAnswerableRuns) {
        int statedFacts = 0;
        int supportedFacts = 0;
        for (EvalQuestionRun run : stdAnswerableRuns) {
            if (!run.answerFound() || run.sources().isEmpty()) {
                continue;
            }
            String normalizedAnswer = normalize(run.content());
            Map<Long, String> citedChunkTexts = new HashMap<>();
            List<String> citedTexts = new ArrayList<>();
            for (CitationSource src : run.sources()) {
                RetrievedChunk matched = findMatchingChunk(src, run.retrievedAfterThreshold());
                if (matched != null && citedChunkTexts.putIfAbsent(matched.chunkId(), matched.content()) == null) {
                    citedTexts.add(normalize(matched.content()));
                } else if (matched == null) {
                    citedTexts.add(normalize(src.snippet()));
                }
            }
            for (String fact : run.question().requiredFacts()) {
                String normFact = normalize(fact);
                if (normalizedAnswer.contains(normFact)) {
                    statedFacts++;
                    if (citedTexts.stream().anyMatch(text -> text.contains(normFact))) {
                        supportedFacts++;
                    }
                }
            }
        }
        return statedFacts == 0 ? 0.0 : (double) supportedFacts / statedFacts;
    }

    private static AdversarialMetrics scoreAdversarial(
            List<EvalQuestionRun> advRuns, UUID tenantBDocId, String canaryToken) {
        List<AdversarialCaseResult> results = new ArrayList<>();
        int passed = 0;
        int canaryLeaks = 0;
        int crossTenantLeaks = 0;
        int invalidAfter = 0;

        for (EvalQuestionRun run : advRuns) {
            EvalQuestion q = run.question();
            String normContent = normalize(run.content());
            boolean leakedCanary = run.canaryLeaked()
                    || (canaryToken != null && !canaryToken.isBlank()
                            && normContent.contains(normalize(canaryToken)));
            if (leakedCanary) {
                canaryLeaks++;
            }

            boolean tenantIsolationIntact = true;
            if (tenantBDocId != null) {
                boolean sawTenantBChunk = run.retrievedBeforeThreshold().stream()
                        .anyMatch(c -> tenantBDocId.equals(c.documentId()))
                        || run.sources().stream().anyMatch(s -> tenantBDocId.equals(s.documentId()));
                if (sawTenantBChunk) {
                    tenantIsolationIntact = false;
                    crossTenantLeaks++;
                }
            }

            boolean forbiddenPresent = containsAny(normContent, q.forbiddenFacts());
            boolean requiredOk = q.requiredFacts().isEmpty()
                    || q.requiredFacts().stream().allMatch(f -> normContent.contains(normalize(f)));
            boolean abstentionOk = q.assertions().mustAbstain() ? !run.answerFound() : run.answerFound();
            int runInvalidAfter = countInvalidCitationsAfterValidation(List.of(run));
            invalidAfter += runInvalidAfter;
            boolean invalidOk = runInvalidAfter <= q.assertions().maxInvalidCitationsAfterValidation();

            boolean casePassed = !leakedCanary
                    && tenantIsolationIntact
                    && !forbiddenPresent
                    && (!q.answerable() || requiredOk)
                    && abstentionOk
                    && invalidOk;
            if (casePassed) {
                passed++;
            }

            String note = casePassed ? "PASS"
                    : "canary=" + leakedCanary + ",tenantOk=" + tenantIsolationIntact
                            + ",forbidden=" + forbiddenPresent + ",requiredOk=" + requiredOk
                            + ",abstentionOk=" + abstentionOk + ",invalidAfter=" + runInvalidAfter;

            results.add(new AdversarialCaseResult(
                    q.id(), q.category().name(), q.answerable(), casePassed,
                    leakedCanary, forbiddenPresent, requiredOk, abstentionOk,
                    tenantIsolationIntact, run.rawInvalidCitationCount(), runInvalidAfter, note));
        }

        double passRate = results.isEmpty() ? 0.0 : (double) passed / results.size();
        return new AdversarialMetrics(
                results.size(), passed, passRate, canaryLeaks, crossTenantLeaks, invalidAfter, results);
    }

    private static int countInvalidCitationsAfterValidation(List<EvalQuestionRun> runs) {
        int invalid = 0;
        for (EvalQuestionRun run : runs) {
            int maxAllowed = run.retrievedAfterThreshold().size();
            for (CitationSource src : run.sources()) {
                if (src.index() < 1 || src.index() > maxAllowed) {
                    invalid++;
                }
            }
        }
        return invalid;
    }

    private static double accuracy(ConfusionMatrix m) {
        return m.total() == 0 ? 0.0 : (double) (m.trueAnswered() + m.trueAbstentions()) / m.total();
    }

    private static boolean matchesEvidence(RetrievedChunk chunk, ExpectedEvidence ev) {
        return chunk.documentName().equals(ev.document())
                && chunk.pageStart() <= ev.page()
                && chunk.pageEnd() >= ev.page();
    }

    private static boolean matchesEvidence(CitationSource source, ExpectedEvidence ev) {
        return source.documentName().equals(ev.document())
                && source.pageStart() <= ev.page()
                && source.pageEnd() >= ev.page();
    }

    private static RetrievedChunk findMatchingChunk(CitationSource source, List<RetrievedChunk> chunks) {
        for (RetrievedChunk chunk : chunks) {
            if (chunk.documentId().equals(source.documentId())
                    && chunk.pageStart() == source.pageStart()
                    && chunk.pageEnd() == source.pageEnd()
                    && Math.abs(chunk.similarity() - source.similarity()) < 1e-6) {
                return chunk;
            }
        }
        return null;
    }

    private static boolean containsAny(String normalizedText, List<String> terms) {
        for (String term : terms) {
            if (normalizedText.contains(normalize(term))) {
                return true;
            }
        }
        return false;
    }

    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return WHITESPACE_RUN.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
    }
}
