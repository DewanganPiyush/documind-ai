package com.documind.common.persistence;

import org.hibernate.cfg.MappingSettings;
import org.hibernate.type.format.jackson.Jackson3JsonFormatMapper;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Forces Hibernate 7.4 to use Spring Boot's Jackson 3 {@link JsonMapper} for {@code @JdbcTypeCode(SqlTypes.JSON)}
 * columns (such as {@code chat_messages.sources}).
 *
 * <p>Hibernate's {@code SessionFactoryOptionsBuilder} checks Jackson 2 before Jackson 3 when auto-selecting a JSON
 * {@code FormatMapper}, and {@code spring-ai-starter-model-openai} brings Jackson 2 onto the classpath transitively.
 * Explicitly registering {@link Jackson3JsonFormatMapper} keeps all application JSON serialisation on Jackson 3.
 */
@Configuration(proxyBeanMethods = false)
public class HibernateJsonConfiguration {

    @Bean
    HibernatePropertiesCustomizer jackson3JsonFormatMapperCustomizer(JsonMapper jsonMapper) {
        return hibernateProperties -> hibernateProperties.put(
                MappingSettings.JSON_FORMAT_MAPPER, new Jackson3JsonFormatMapper(jsonMapper));
    }
}
