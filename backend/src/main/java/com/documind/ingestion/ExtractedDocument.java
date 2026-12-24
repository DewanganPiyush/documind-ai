package com.documind.ingestion;

import java.util.List;
import java.util.Objects;

/** Result of page-by-page PDF text extraction. */
public record ExtractedDocument(int pageCount, List<ExtractedPage> pages) {

    public ExtractedDocument {
        if (pageCount < 1) {
            throw new IllegalArgumentException("pageCount must be >= 1");
        }
        Objects.requireNonNull(pages, "pages must not be null");
        pages = List.copyOf(pages);
        if (pages.size() != pageCount) {
            throw new IllegalArgumentException("pages size must match pageCount");
        }
    }
}
