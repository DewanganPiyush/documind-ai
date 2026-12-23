package com.documind.rag;

/**
 * Immutable identity of an embedding configuration (row of {@code embedding_profiles}).
 * Any change to a component produces a different profile, which flags existing documents for reindexing.
 *
 * @param id                           database id, {@code null} before the profile is persisted
 * @param modelRevision                provider-specific digest; {@code null} when the provider exposes none
 * @param documentPrefix               {@code null} when no prefix is used (empty strings are normalised to null)
 * @param queryPrefix                  {@code null} when no prefix is used
 */
public record EmbeddingProfile(
        Long id,
        String provider,
        String modelName,
        String modelRevision,
        int dimensions,
        String documentPrefix,
        String documentPreprocessingVersion,
        String queryPrefix,
        String queryPreprocessingVersion) {

    /** Version of the text normalisation applied to document chunks before embedding. Bump when it changes. */
    public static final String DOCUMENT_PREPROCESSING_VERSION = "doc-v1";

    /** Version of the text normalisation applied to questions before embedding. Bump when it changes. */
    public static final String QUERY_PREPROCESSING_VERSION = "query-v1";

    public EmbeddingProfile withId(long newId) {
        return new EmbeddingProfile(newId, provider, modelName, modelRevision, dimensions,
                documentPrefix, documentPreprocessingVersion, queryPrefix, queryPreprocessingVersion);
    }

    /** Human-readable label, e.g. {@code ollama/nomic-embed-text@sha256:0a1b2c3d (768d, doc-v1/query-v1)}. */
    public String label() {
        String revision = modelRevision == null ? "" : "@" + shorten(modelRevision);
        return "%s/%s%s (%dd, %s/%s)".formatted(provider, modelName, revision, dimensions,
                documentPreprocessingVersion, queryPreprocessingVersion);
    }

    private static String shorten(String revision) {
        int colon = revision.indexOf(':');
        String algorithm = colon >= 0 ? revision.substring(0, colon + 1) : "";
        String digest = colon >= 0 ? revision.substring(colon + 1) : revision;
        return algorithm + (digest.length() > 12 ? digest.substring(0, 12) : digest);
    }
}
