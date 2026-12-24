package com.documind.document;

/** Processing lifecycle status of a document (matches the CHECK constraint in {@code V1__init_schema.sql}). */
public enum DocumentStatus {
    UPLOADED,
    PROCESSING,
    COMPLETED,
    FAILED
}
