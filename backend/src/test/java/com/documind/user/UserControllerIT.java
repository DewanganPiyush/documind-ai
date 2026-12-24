package com.documind.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code GET /api/v1/users/me} (docs/api-documentation.md §6.2). */
@AutoConfigureMockMvc
class UserControllerIT extends AbstractIntegrationTest {

    private static final String ME = "/api/v1/users/me";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    private TestUsers testUsers;

    @BeforeEach
    void setUp() {
        testUsers = new TestUsers(mvc, jsonMapper);
    }

    @Test
    void returnsTheCallersProfileWithExactlyThePublicFields() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();

        String response = mvc.perform(get(ME).header("Authorization", user.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(user.id()))
                .andExpect(jsonPath("$.email").value(user.email()))
                .andExpect(jsonPath("$.fullName").value("Test User"))
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        JsonNode body = jsonMapper.readTree(response);
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("id", "fullName", "email", "role", "createdAt");
        assertThat(response).doesNotContain("passwordHash", "tokenVersion", "password", "$2a$");
    }

    @Test
    void withoutATokenItIsAuthenticationRequired() throws Exception {
        mvc.perform(get(ME))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void eachUserOnlyEverSeesTheirOwnProfile() throws Exception {
        LoggedInUser alice = testUsers.registerAndLogin();
        LoggedInUser bob = testUsers.registerAndLogin();

        mvc.perform(get(ME).header("Authorization", alice.bearer())).andExpect(jsonPath("$.id").value(alice.id()));
        mvc.perform(get(ME).header("Authorization", bob.bearer())).andExpect(jsonPath("$.id").value(bob.id()));
    }

    @Test
    void anotherUsersIdInTheRequestIsIgnoredOrNotRouted() throws Exception {
        LoggedInUser alice = testUsers.registerAndLogin();
        LoggedInUser bob = testUsers.registerAndLogin();

        // Query parameters can't change who "me" is
        mvc.perform(get(ME).param("id", bob.id()).param("userId", bob.id())
                        .header("Authorization", alice.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(alice.id()));
        // There is no endpoint that loads a user by ID
        mvc.perform(get("/api/v1/users/" + bob.id()).header("Authorization", alice.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
    }
}
