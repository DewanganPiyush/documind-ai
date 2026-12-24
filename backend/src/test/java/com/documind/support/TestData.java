package com.documind.support;

import java.util.UUID;

/** Small helpers shared by integration tests. */
public final class TestData {

    private TestData() {
    }

    /**
     * A unique, already-normalised email. Integration tests share one database, so every test creates its own
     * users instead of truncating tables.
     */
    public static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }
}
