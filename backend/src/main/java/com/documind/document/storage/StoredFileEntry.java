package com.documind.document.storage;

import java.time.Instant;
import java.util.Objects;

/**
 * Snapshot of a stored or staged file entry returned during storage reconciliation scans.
 *
 * @param key          server-generated opaque identifier (e.g. {@code <uuid>.pdf} or {@code <uuid>.part})
 * @param lastModified filesystem last-modified timestamp used for grace-period checks
 */
public record StoredFileEntry(String key, Instant lastModified) {

    public StoredFileEntry {
        Objects.requireNonNull(key, "key must not be null");
        Objects.requireNonNull(lastModified, "lastModified must not be null");
    }
}
