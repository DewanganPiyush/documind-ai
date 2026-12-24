package com.documind.document;

import java.time.OffsetDateTime;

/**
 * Identity of a PostgreSQL backend session captured at the start of an upload transaction, used to check
 * {@code pg_stat_activity} if the commit confirmation is lost (docs/architecture.md, §3.6.1).
 */
public record PgSessionIdentity(int pid, OffsetDateTime backendStart) {
}
