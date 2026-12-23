package com.documind.rag;

/**
 * The embedding profile resolved and validated at startup. Search and ingestion only use documents embedded with
 * this profile; documents with any other profile are flagged {@code reindexRequired}.
 */
public record ActiveEmbeddingProfile(EmbeddingProfile profile) {

    public long id() {
        return profile.id();
    }
}
