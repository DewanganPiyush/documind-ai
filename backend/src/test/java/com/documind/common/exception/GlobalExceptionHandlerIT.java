package com.documind.common.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.common.web.TraceIdFilter;
import com.documind.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Error responses of the running application, including the Spring Security 401/403 (tests #11, #12). */
@AutoConfigureMockMvc
class GlobalExceptionHandlerIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Test
    void anonymousRequestToAProtectedPathIsAProblemDetail401() throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/documents"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.title").value("Unauthorized"))
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"))
                .andExpect(jsonPath("$.instance").value("/api/v1/documents"))
                .andExpect(jsonPath("$.properties").doesNotExist())
                .andReturn();

        assertTraceIdMatchesHeader(result);
    }

    @Test
    void authenticatedRequestToAnUnknownRouteIsAProblemDetail404() throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/does-not-exist").with(user("user").roles("USER")))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"))
                .andReturn();

        assertTraceIdMatchesHeader(result);
        assertThat(result.getResponse().getContentAsString()).doesNotContain("static resource");
    }

    @Test
    void authenticatedButForbiddenIsAProblemDetail403() throws Exception {
        MvcResult result = mvc.perform(get("/actuator/env").with(user("user").roles("USER")))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.instance").value("/actuator/env"))
                .andReturn();

        assertTraceIdMatchesHeader(result);
    }

    @Test
    void errorResponsesNeverContainStackTracesOrExceptionNames() throws Exception {
        for (String path : new String[] {"/api/v1/documents", "/actuator/heapdump"}) {
            String body = mvc.perform(get(path)).andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain("trace\":", "exception", "Exception", "\tat ");
        }
    }

    private void assertTraceIdMatchesHeader(MvcResult result) throws Exception {
        String header = result.getResponse().getHeader(TraceIdFilter.TRACE_ID_HEADER);
        JsonNode body = jsonMapper.readTree(result.getResponse().getContentAsString());
        assertThat(header).matches("[0-9a-f]{16}");
        assertThat(body.get("traceId").asString()).isEqualTo(header);
        assertThat(body.get("timestamp").asString()).isNotBlank();
    }
}
