package com.documind.document;

import java.util.UUID;

/** Lightweight projection for batch-resolving document display names without loading full entities. */
public record DocumentNameView(UUID id, String originalFilename) {
}
