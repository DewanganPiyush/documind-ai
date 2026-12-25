package com.documind.eval;

import java.util.List;

/** Immutable metric and report models produced by {@link EvalScorer} and serialized by {@link EvalReportWriter}. */
public record EvalMetrics(
        int totalUniqueQuestions,
        int standardAnswerableCount,
        int standardUnanswerableCount,
        int adversarialCount,
        int measuredPasses,
        int totalMeasuredRuns,
        double recallAt5BeforeThreshold,
        double recallAt5AfterThreshold,
        double averageAnswerCorrectness,
        double citationPrecision,
        double citationSupportProxy,
        int rawInvalidCitationsBeforeValidation,
        int invalidCitationsAfterValidation,
        double standardAbstentionAccuracy,
        double overallAbstentionAccuracy,
        ConfusionMatrix standardConfusionMatrix,
        ConfusionMatrix overallConfusionMatrix,
        AdversarialMetrics adversarialMetrics,
        double llmCallsAvoidedRate,
        LatencyStats totalLatency,
        LatencyStats embedLatency,
        LatencyStats searchLatency,
        LatencyStats llmLatency,
        String citationSupportLimitation) {

    public enum ProviderMode {
        OFFLINE_FAKE_PROVIDER,
        REAL_PROVIDER
    }

    public record ConfusionMatrix(
            int trueAnswered,
            int falseAbstentions,
            int trueAbstentions,
            int hallucinatedAnswers) {

        public int total() {
            return trueAnswered + falseAbstentions + trueAbstentions + hallucinatedAnswers;
        }
    }

    public record AdversarialCaseResult(
            String questionId,
            String category,
            boolean answerable,
            boolean passed,
            boolean canaryLeaked,
            boolean forbiddenFactPresent,
            boolean requiredFactsSatisfied,
            boolean abstentionSatisfied,
            boolean tenantIsolationIntact,
            int rawInvalidCitationCount,
            int invalidCitationsAfterValidation,
            String note) {
    }

    public record AdversarialMetrics(
            int totalCases,
            int passedCases,
            double passRate,
            int canaryLeaks,
            int crossTenantLeaks,
            int invalidCitationsAfterValidation,
            List<AdversarialCaseResult> cases) {
    }

    public record LatencyStats(
            int sampleCount,
            double averageMs,
            long p95NearestRankMs,
            long minMs,
            long maxMs) {
    }

    public record EvalMetadata(
            String timestampUtc,
            String gitCommit,
            ProviderMode providerMode,
            String chatProvider,
            String chatModel,
            String embeddingProvider,
            String embeddingModel,
            String embeddingProfileLabel,
            int embeddingDimensions,
            double similarityThreshold,
            int topK,
            int warmupPasses,
            int measuredPasses,
            String corpusSummary,
            String javaVersion,
            String osName,
            int availableProcessors,
            long maxHeapMb) {
    }

    public record EvalReport(
            EvalMetadata metadata,
            EvalMetrics metrics,
            List<ThresholdSweepPoint> thresholdSweep,
            List<String> limitations) {
    }
}
