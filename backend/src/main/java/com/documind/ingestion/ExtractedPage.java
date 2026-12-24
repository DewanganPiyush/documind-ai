package com.documind.ingestion;

import java.util.Objects;

/**
 * Raw text extracted from a single PDF page with its original 1-based page number preserved.
 * No cleaning, normalization or chunking is applied at extraction time.
 */
public record ExtractedPage(int pageNumber, String text) {

    public ExtractedPage {
        if (pageNumber < 1) {
            throw new IllegalArgumentException("pageNumber must be >= 1");
        }
        Objects.requireNonNull(text, "text must not be null");
    }
}
