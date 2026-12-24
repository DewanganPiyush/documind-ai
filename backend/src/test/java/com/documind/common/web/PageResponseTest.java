package com.documind.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

class PageResponseTest {

    @Test
    void mapsNonLastPageWithMetadata() {
        Page<String> page = new PageImpl<>(List.of("a", "b"), PageRequest.of(0, 2), 5);

        PageResponse<String> response = PageResponse.from(page);

        assertThat(response.content()).containsExactly("a", "b");
        assertThat(response.page()).isZero();
        assertThat(response.size()).isEqualTo(2);
        assertThat(response.totalElements()).isEqualTo(5);
        assertThat(response.totalPages()).isEqualTo(3);
        assertThat(response.last()).isFalse();
    }

    @Test
    void mapsLastPageAndEmptyPage() {
        Page<String> lastPage = new PageImpl<>(List.of("e"), PageRequest.of(2, 2), 5);
        Page<String> emptyPage = Page.empty(PageRequest.of(0, 20));

        assertThat(PageResponse.from(lastPage).last()).isTrue();
        assertThat(PageResponse.from(emptyPage))
                .isEqualTo(new PageResponse<>(List.of(), 0, 20, 0, 0, true));
    }
}
