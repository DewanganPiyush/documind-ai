package com.documind.common.web;

import java.util.List;
import org.springframework.data.domain.Page;

/**
 * Standard paginated API response wrapper (docs/api-documentation.md, §6.1).
 *
 * @param content       items on the current page
 * @param page          zero-based page index
 * @param size          requested page size
 * @param totalElements total items across all pages
 * @param totalPages    total number of pages
 * @param last          {@code true} if this is the final page
 */
public record PageResponse<T>(
        List<T> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean last) {

    public PageResponse {
        content = List.copyOf(content);
    }

    public static <T> PageResponse<T> from(Page<T> page) {
        return new PageResponse<>(
                page.getContent(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages(),
                page.isLast());
    }
}
