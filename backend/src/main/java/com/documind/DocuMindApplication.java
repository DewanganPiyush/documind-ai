package com.documind;

import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * DocuMind AI backend entry point.
 *
 * <p>{@link UserDetailsServiceAutoConfiguration} is excluded so Spring Boot does not create a default
 * in-memory user with a generated password. Authentication arrives in Phase 3a (JWT).
 *
 * <p>The JVM runs in UTC. All timestamps are stored as {@code TIMESTAMPTZ}, and the PostgreSQL driver sends the
 * JVM time zone when it connects: legacy aliases such as {@code Asia/Calcutta} (Windows "India Standard Time")
 * are rejected by PostgreSQL images that ship without the legacy tz names.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class DocuMindApplication {

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(DocuMindApplication.class, args);
    }
}
