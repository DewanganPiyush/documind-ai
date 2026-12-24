package com.documind.auth;

import static com.documind.support.TestData.uniqueEmail;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.auth.password.BcryptSafePasswordValidator;
import com.documind.support.AbstractIntegrationTest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code POST /api/v1/auth/register} end to end: HTTP, validation, security rules and the real database. */
@AutoConfigureMockMvc
class AuthControllerIT extends AbstractIntegrationTest {

    private static final String REGISTER = "/api/v1/auth/register";
    private static final String PASSWORD = "Str0ngPass!";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Test
    void registrationCreatesAUserAndReturnsTheDocumentedFields() throws Exception {
        String email = uniqueEmail();

        MvcResult result = register(Map.of("fullName", "  Piyush Dewangan ", "email", email.toUpperCase(),
                "password", PASSWORD))
                .andExpect(status().isCreated())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.fullName").value("Piyush Dewangan"))
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andReturn();

        JsonNode body = jsonMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("id", "fullName", "email", "role", "createdAt");
        assertThat(result.getResponse().getContentAsString()).doesNotContain(PASSWORD, "$2a$");

        String hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE email = ?", String.class, email);
        assertThat(hash).startsWith("$2a$10$").isNotEqualTo(PASSWORD);
        assertThat(passwordEncoder.matches(PASSWORD, hash)).isTrue();
    }

    @Test
    void theSameEmailInADifferentCaseIsAConflict() throws Exception {
        String email = uniqueEmail();
        register(Map.of("fullName", "First", "email", email, "password", PASSWORD))
                .andExpect(status().isCreated());

        register(Map.of("fullName", "Second", "email", "  " + email.toUpperCase() + " ", "password", PASSWORD))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("EMAIL_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.status").value(409));

        Integer count = jdbc.queryForObject("SELECT count(*) FROM users WHERE email = ?", Integer.class, email);
        assertThat(count).isEqualTo(1);
    }

    @Test
    void invalidFieldsAreReportedPerFieldWithoutEchoingThePassword() throws Exception {
        String weakPassword = "weakpass";             // no digit

        MvcResult result = register(Map.of("fullName", " A ", "email", "not-an-email", "password", weakPassword))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andReturn();

        JsonNode fieldErrors = jsonMapper.readTree(result.getResponse().getContentAsString()).get("fieldErrors");
        assertThat(fieldErrors.valueStream().map(e -> e.get("field").asString()))
                .containsExactlyInAnyOrder("fullName", "email", "password");
        assertThat(fieldErrors.valueStream().filter(e -> e.get("field").asString().equals("password"))
                .map(e -> e.get("message").asString())).containsExactly(BcryptSafePasswordValidator.NO_DIGIT);
        assertThat(result.getResponse().getContentAsString()).doesNotContain(weakPassword);
    }

    @Test
    void aPasswordOver72BytesIsAValidationErrorNotAServerError() throws Exception {
        String tooLong = "a1b" + "\u20AC".repeat(23) + "x";          // 73 bytes

        register(Map.of("fullName", "Long Password", "email", uniqueEmail(), "password", tooLong))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("password"))
                .andExpect(jsonPath("$.fieldErrors[0].message").value(BcryptSafePasswordValidator.TOO_LONG));
    }

    @Test
    void aPasswordOfExactly72BytesIsAccepted() throws Exception {
        register(Map.of("fullName", "Boundary", "email", uniqueEmail(), "password", "a1b2" + "\uD83D\uDE00".repeat(17)))
                .andExpect(status().isCreated());
    }

    @Test
    void theNfcFormOfThePasswordIsHashed() throws Exception {
        String email = uniqueEmail();

        register(Map.of("fullName", "Unicode", "email", email, "password", "e\u0301bcdefg1"))     // NFD input
                .andExpect(status().isCreated());

        String hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE email = ?", String.class, email);
        assertThat(passwordEncoder.matches("\u00E9bcdefg1", hash)).isTrue();                     // NFC form
    }

    @Test
    void aRoleInTheRequestIsIgnored() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("fullName", "Mallory");
        body.put("email", uniqueEmail());
        body.put("password", PASSWORD);
        body.put("role", "ADMIN");

        register(body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("USER"));
    }

    @Test
    void malformedJsonIsAProblemDetail400() throws Exception {
        mvc.perform(post(REGISTER).contentType(MediaType.APPLICATION_JSON).content("{\"email\":"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_REQUEST"));
    }

    @Test
    void onlyTheExactPostEndpointIsPublic() throws Exception {
        mvc.perform(get(REGISTER))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(post(REGISTER + "/").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(REGISTER + "/extra").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    private ResultActions register(Map<String, ?> body) throws Exception {
        return mvc.perform(post(REGISTER)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(body)));
    }
}
