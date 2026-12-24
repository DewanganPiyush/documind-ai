package com.documind.support;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Registers and logs in users through the real HTTP endpoints, for tests that need a valid access token. */
public final class TestUsers {

    public static final String PASSWORD = "Str0ngPass!";

    private final MockMvc mvc;
    private final JsonMapper jsonMapper;

    public TestUsers(MockMvc mvc, JsonMapper jsonMapper) {
        this.mvc = mvc;
        this.jsonMapper = jsonMapper;
    }

    /** A new user with a unique email, registered and logged in. */
    public LoggedInUser registerAndLogin() throws Exception {
        String email = TestData.uniqueEmail();
        String id = post("/api/v1/auth/register",
                Map.of("fullName", "Test User", "email", email, "password", PASSWORD), 201).get("id").asString();
        return new LoggedInUser(id, email, login(email));
    }

    /** A fresh access token for an existing user (password {@link #PASSWORD}). */
    public String login(String email) throws Exception {
        return post("/api/v1/auth/login", Map.of("email", email, "password", PASSWORD), 200)
                .get("accessToken").asString();
    }

    private JsonNode post(String path, Map<String, String> body, int expectedStatus) throws Exception {
        String response = mvc.perform(MockMvcRequestBuilders.post(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(body)))
                .andExpect(status().is(expectedStatus))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(response);
    }

    /**
     * @param id          user ID as returned by the API
     * @param accessToken a valid token for this user
     */
    public record LoggedInUser(String id, String email, String accessToken) {

        public String bearer() {
            return "Bearer " + accessToken;
        }
    }
}
