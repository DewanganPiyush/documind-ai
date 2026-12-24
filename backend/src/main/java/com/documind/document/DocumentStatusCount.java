package com.documind.document;

/** Database aggregation row mapping a {@link DocumentStatus} to its count for one user. */
public record DocumentStatusCount(DocumentStatus status, long count) {
}
