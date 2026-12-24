package com.documind.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.support.AbstractIntegrationTest;
import com.documind.support.FakeEmbeddingModel;
import com.documind.support.TestcontainersConfiguration;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Startup embedding validation and profile resolution against the real schema (§4.6, §4.6.1). */
class EmbeddingProfileIT extends AbstractIntegrationTest {

    @Autowired
    ActiveEmbeddingProfile activeProfile;

    @Autowired
    EmbeddingProfileRepository repository;

    @Test
    void startupResolvesTheActiveProfileFromConfiguration() {
        EmbeddingProfile profile = activeProfile.profile();

        assertThat(profile.id()).isNotNull();
        assertThat(profile.provider()).isEqualTo("ollama");
        assertThat(profile.modelName()).isEqualTo("nomic-embed-text");
        assertThat(profile.modelRevision()).isEqualTo(TestcontainersConfiguration.FAKE_REVISION);
        assertThat(profile.dimensions()).isEqualTo(768);
        assertThat(profile.documentPrefix()).isEqualTo("search_document: ");
        assertThat(profile.queryPrefix()).isEqualTo("search_query: ");
    }

    @Test
    void sameConfigurationWithNullRevisionResolvesToTheSameProfile() {
        EmbeddingProfile candidate = new EmbeddingProfile(null, "openai", "text-embedding-3-small", null, 768,
                null, "doc-v1", null, "query-v1");

        long first = repository.findOrCreate(candidate).id();
        long second = repository.findOrCreate(candidate).id();

        assertThat(second).as("NULL revision must not create a new profile on every restart").isEqualTo(first);
    }

    @Test
    void anyChangedComponentCreatesANewProfile() {
        EmbeddingProfile base = new EmbeddingProfile(null, "ollama", "change-test", "sha256:1", 768,
                "search_document: ", "doc-v1", "search_query: ", "query-v1");
        long baseId = repository.findOrCreate(base).id();

        assertThat(repository.findOrCreate(new EmbeddingProfile(null, "ollama", "change-test", "sha256:2", 768,
                "search_document: ", "doc-v1", "search_query: ", "query-v1")).id()).isNotEqualTo(baseId);
        assertThat(repository.findOrCreate(new EmbeddingProfile(null, "ollama", "change-test", null, 768,
                "search_document: ", "doc-v1", "search_query: ", "query-v1")).id()).isNotEqualTo(baseId);
        assertThat(repository.findOrCreate(new EmbeddingProfile(null, "ollama", "change-test", "sha256:1", 768,
                null, "doc-v1", "search_query: ", "query-v1")).id()).isNotEqualTo(baseId);
        assertThat(repository.findOrCreate(new EmbeddingProfile(null, "ollama", "change-test", "sha256:1", 768,
                "search_document: ", "doc-v2", "search_query: ", "query-v1")).id()).isNotEqualTo(baseId);
        assertThat(repository.findOrCreate(base).id()).as("switching back restores the old profile")
                .isEqualTo(baseId);
    }

    @Test
    void schemaMismatchAgainstTheRealColumnFailsStartupValidation() {
        EmbeddingCompatibilityValidator validator = new EmbeddingCompatibilityValidator(
                new FakeEmbeddingModel(1024), repository, (provider, model) -> Optional.empty(),
                new AiProperties("ollama", "openai"),
                new EmbeddingProperties("text-embedding-3-large", 1024, null, null, 32,
                        new EmbeddingProperties.Probe(1, Duration.ZERO)),
                duration -> { });

        assertThatThrownBy(validator::validateAndResolve)
                .isInstanceOf(EmbeddingConfigurationException.class)
                .hasMessageContaining("document_chunks.embedding is 'vector(768)'");
    }

    @Test
    void findByIdAndFindAllByIdsLoadProfilesAndLabels() {
        EmbeddingProfile first = repository.findOrCreate(new EmbeddingProfile(null, "ollama", "lookup-a",
                "sha256:abcdef0123456789", 768, "search_document: ", "doc-v1", "search_query: ", "query-v1"));
        EmbeddingProfile second = repository.findOrCreate(new EmbeddingProfile(null, "openai", "lookup-b",
                null, 768, null, "doc-v1", null, "query-v1"));

        assertThat(repository.findById(first.id())).contains(first);
        assertThat(repository.findById(999_999_999L)).isEmpty();
        assertThat(first.label()).isEqualTo("ollama/lookup-a@sha256:abcdef012345 (768d, doc-v1/query-v1)");

        Map<Long, EmbeddingProfile> found = repository.findAllByIds(List.of(first.id(), second.id(), first.id(),
                999_999_999L));
        assertThat(found).containsOnlyKeys(first.id(), second.id())
                .containsEntry(first.id(), first)
                .containsEntry(second.id(), second);
        assertThat(repository.findAllByIds(List.of())).isEmpty();
    }
}
