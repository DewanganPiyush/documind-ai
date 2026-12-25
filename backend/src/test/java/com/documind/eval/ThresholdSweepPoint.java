package com.documind.eval;

/** One point in the retrieval similarity-threshold sweep (0.30 to 0.80, step 0.05). */
public record ThresholdSweepPoint(
        double threshold,
        double recallAt5,
        double unrelatedRetrievalRate,
        int answerableQuestions,
        int unrelatedQuestions) {
}
