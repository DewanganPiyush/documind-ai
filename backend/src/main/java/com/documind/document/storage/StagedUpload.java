package com.documind.document.storage;

/**
 * Metadata for a validated PDF held in temporary staging storage before promotion to permanent storage.
 *
 * @param stagingId server-generated staging identifier (never derived from the uploaded filename)
 * @param sizeBytes exact number of bytes written
 * @param sha256Hex lower-case 64-character SHA-256 hex digest computed while streaming
 */
public record StagedUpload(String stagingId, long sizeBytes, String sha256Hex) {
}
