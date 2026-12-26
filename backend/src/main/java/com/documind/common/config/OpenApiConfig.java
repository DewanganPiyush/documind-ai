package com.documind.common.config;

import com.documind.auth.AuthEndpoints;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI metadata and per-operation JWT security configuration for Swagger UI.
 *
 * <p>Attaches {@code bearerAuth} only to protected operations so public {@code POST /api/v1/auth/register} and
 * {@code POST /api/v1/auth/login} remain unauthenticated in the generated OpenAPI specification.
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    static final String BEARER_SCHEME = "bearerAuth";

    @Bean
    OpenAPI documindOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("DocuMind AI API")
                        .version("v1")
                        .description("Upload PDF documents and ask questions about them (RAG with cited sources)."))
                .components(new Components().addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")));
    }

    /** Marks every operation except public register and login as requiring {@code bearerAuth}. */
    @Bean
    OpenApiCustomizer bearerAuthOperationCustomizer() {
        return openApi -> {
            if (openApi.getPaths() == null) {
                return;
            }
            openApi.getPaths().forEach((path, pathItem) ->
                    pathItem.readOperationsMap().forEach((method, operation) -> {
                        if (!isPublicAuthOperation(path, method)) {
                            operation.addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
                        }
                    }));
        };
    }

    private static boolean isPublicAuthOperation(String path, PathItem.HttpMethod method) {
        return method == PathItem.HttpMethod.POST
                && (AuthEndpoints.REGISTER_PATH.equals(path) || AuthEndpoints.LOGIN_PATH.equals(path));
    }
}
