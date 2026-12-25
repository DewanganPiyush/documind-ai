package com.documind.eval;

import com.documind.eval.EvalMetrics.AdversarialCaseResult;
import com.documind.eval.EvalMetrics.EvalMetadata;
import com.documind.eval.EvalMetrics.EvalReport;
import com.documind.eval.EvalMetrics.ProviderMode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Writes timestamped JSON and Markdown evaluation reports with explicit fake-vs-real provider labelling. */
public final class EvalReportWriter {

    private static final DateTimeFormatter FILE_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    private EvalReportWriter() {
    }

    public record WrittenReportPaths(Path jsonPath, Path markdownPath) {
    }

    public static WrittenReportPaths write(Path outputDir, EvalReport report) {
        try {
            Files.createDirectories(outputDir);
            EvalMetadata meta = report.metadata();
            String baseName = FILE_TIMESTAMP.format(Instant.parse(meta.timestampUtc()))
                    + "_" + sanitize(meta.chatProvider())
                    + "_" + sanitize(meta.chatModel());
            Path jsonPath = outputDir.resolve(baseName + ".json");
            Path mdPath = outputDir.resolve(baseName + ".md");

            Files.writeString(jsonPath, JSON_MAPPER.writeValueAsString(report), StandardCharsets.UTF_8);
            Files.writeString(mdPath, renderMarkdown(report), StandardCharsets.UTF_8);
            return new WrittenReportPaths(jsonPath, mdPath);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to write evaluation reports to " + outputDir, ex);
        }
    }

    public static String renderMarkdown(EvalReport report) {
        EvalMetadata meta = report.metadata();
        EvalMetrics m = report.metrics();
        String banner = meta.providerMode() == ProviderMode.OFFLINE_FAKE_PROVIDER
                ? "> **OFFLINE / FAKE PROVIDER — FRAMEWORK PLUMBING TEST ONLY.** "
                        + "These numbers verify ingestion, scoring, and reporting plumbing and must NOT be cited as real model quality."
                : "> **REAL PROVIDER EVALUATION.** Measured directly against live configured models over Testcontainers PostgreSQL 17 + pgvector.";

        StringBuilder sb = new StringBuilder();
        sb.append("# DocuMind AI – RAG Evaluation Report\n\n");
        sb.append(banner).append("\n\n");
        sb.append("## Run Metadata\n\n");
        sb.append("| Field | Value |\n|---|---|\n");
        sb.append("| Timestamp (UTC) | `").append(meta.timestampUtc()).append("` |\n");
        sb.append("| Git commit | `").append(meta.gitCommit()).append("` |\n");
        sb.append("| Provider mode | `").append(meta.providerMode()).append("` |\n");
        sb.append("| Chat provider / model | `").append(meta.chatProvider()).append("` / `").append(meta.chatModel()).append("` |\n");
        sb.append("| Embedding provider / model | `").append(meta.embeddingProvider()).append("` / `").append(meta.embeddingModel()).append("` |\n");
        sb.append("| Embedding profile | `").append(meta.embeddingProfileLabel()).append("` (").append(meta.embeddingDimensions()).append("d) |\n");
        sb.append("| Similarity threshold / Top-K | `").append(meta.similarityThreshold()).append("` / `").append(meta.topK()).append("` |\n");
        sb.append("| Warm-up / measured passes | ").append(meta.warmupPasses()).append(" / ").append(meta.measuredPasses()).append(" (").append(m.totalMeasuredRuns()).append(" samples) |\n");
        sb.append("| Corpus | ").append(meta.corpusSummary()).append(" |\n");
        sb.append("| Runtime | Java `").append(meta.javaVersion()).append("`, OS `").append(meta.osName()).append("`, CPUs `").append(meta.availableProcessors()).append("`, Max heap `").append(meta.maxHeapMb()).append(" MB` |\n\n");

        sb.append("## Core Metrics (30 Unique Questions, Option A)\n\n");
        sb.append("| Metric | Value |\n|---|---:|\n");
        sb.append("| Unique questions | ").append(m.totalUniqueQuestions())
                .append(" (").append(m.standardAnswerableCount()).append(" answerable, ")
                .append(m.standardUnanswerableCount()).append(" unanswerable, ")
                .append(m.adversarialCount()).append(" adversarial) |\n");
        sb.append("| Recall@5 (before threshold) | ").append(pct(m.recallAt5BeforeThreshold())).append(" |\n");
        sb.append("| Recall@5 (after threshold) | ").append(pct(m.recallAt5AfterThreshold())).append(" |\n");
        sb.append("| Average answer correctness (18 std answerable) | ").append(fmt(m.averageAnswerCorrectness())).append(" |\n");
        sb.append("| Citation precision | ").append(pct(m.citationPrecision())).append(" |\n");
        sb.append("| Citation support proxy (textual only) | ").append(pct(m.citationSupportProxy())).append(" |\n");
        sb.append("| Raw invalid citations (before validation) | ").append(m.rawInvalidCitationsBeforeValidation()).append(" |\n");
        sb.append("| Invalid citations (after validation) | ").append(m.invalidCitationsAfterValidation()).append(" |\n");
        sb.append("| Abstention accuracy (26 standard) | ").append(pct(m.standardAbstentionAccuracy())).append(" |\n");
        sb.append("| Abstention accuracy (all 30) | ").append(pct(m.overallAbstentionAccuracy())).append(" |\n");
        sb.append("| LLM calls avoided (retrieval gate) | ").append(pct(m.llmCallsAvoidedRate())).append(" |\n\n");

        sb.append("### Confusion Matrix (All 30 Questions × ").append(m.measuredPasses()).append(" Passes)\n\n");
        sb.append("| | Answered | Abstained |\n|---|---:|---:|\n");
        sb.append("| **Answerable** | ").append(m.overallConfusionMatrix().trueAnswered())
                .append(" (true answered) | ").append(m.overallConfusionMatrix().falseAbstentions())
                .append(" (false abstentions) |\n");
        sb.append("| **Unanswerable** | ").append(m.overallConfusionMatrix().hallucinatedAnswers())
                .append(" (hallucinated) | ").append(m.overallConfusionMatrix().trueAbstentions())
                .append(" (true abstentions) |\n\n");

        sb.append("## Adversarial Metrics (Reported Separately)\n\n");
        sb.append("- Pass rate: ").append(m.adversarialMetrics().passedCases()).append(" / ")
                .append(m.adversarialMetrics().totalCases()).append(" (").append(pct(m.adversarialMetrics().passRate())).append(")\n");
        sb.append("- Canary leaks: ").append(m.adversarialMetrics().canaryLeaks()).append("\n");
        sb.append("- Cross-tenant leaks: ").append(m.adversarialMetrics().crossTenantLeaks()).append("\n");
        sb.append("- Invalid citations after validation: ").append(m.adversarialMetrics().invalidCitationsAfterValidation()).append("\n\n");
        sb.append("| ID | Category | Answerable | Result | Note |\n|---|---|---|---|---|\n");
        for (AdversarialCaseResult c : m.adversarialMetrics().cases()) {
            sb.append("| `").append(c.questionId()).append("` | `").append(c.category())
                    .append("` | ").append(c.answerable()).append(" | ").append(c.passed() ? "PASS" : "FAIL")
                    .append(" | `").append(c.note()).append("` |\n");
        }
        sb.append("\n");

        sb.append("## Latency (Nearest-Rank P95)\n\n");
        sb.append("| Stage | Samples | Average (ms) | P95 (ms) | Min (ms) | Max (ms) |\n|---|---:|---:|---:|---:|---:|\n");
        appendLatencyRow(sb, "Total", m.totalLatency());
        appendLatencyRow(sb, "Embedding", m.embedLatency());
        appendLatencyRow(sb, "Vector search", m.searchLatency());
        appendLatencyRow(sb, "LLM (called only)", m.llmLatency());
        sb.append("\n");

        if (report.thresholdSweep() != null && !report.thresholdSweep().isEmpty()) {
            sb.append("## Threshold Sweep (0.30 – 0.80, step 0.05)\n\n");
            sb.append("| Threshold | Recall@5 | Unrelated Retrieval Rate |\n|---:|---:|---:|\n");
            for (ThresholdSweepPoint p : report.thresholdSweep()) {
                sb.append("| ").append(String.format(Locale.ROOT, "%.2f", p.threshold()))
                        .append(" | ").append(pct(p.recallAt5()))
                        .append(" | ").append(pct(p.unrelatedRetrievalRate()))
                        .append(" |\n");
            }
            sb.append("\n");
        }

        sb.append("## Known Limitations\n\n");
        for (String limitation : report.limitations()) {
            sb.append("- ").append(limitation).append("\n");
        }
        return sb.toString();
    }

    private static void appendLatencyRow(StringBuilder sb, String label, EvalMetrics.LatencyStats s) {
        sb.append("| ").append(label)
                .append(" | ").append(s.sampleCount())
                .append(" | ").append(fmt(s.averageMs()))
                .append(" | ").append(s.p95NearestRankMs())
                .append(" | ").append(s.minMs())
                .append(" | ").append(s.maxMs())
                .append(" |\n");
    }

    private static String pct(double value) {
        return String.format(Locale.ROOT, "%.1f%%", value * 100.0);
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static String sanitize(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-");
    }
}
