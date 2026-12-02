package pl.macieserafin.hourforge.auth.integration;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import pl.macieserafin.hourforge.support.BrowserSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import pl.macieserafin.hourforge.auth.UserCredential;
import pl.macieserafin.hourforge.auth.UserCredentialRepository;
import pl.macieserafin.hourforge.session.KnownDevices;
import pl.macieserafin.hourforge.support.ApiIntegrationTestSupport;
import pl.macieserafin.hourforge.support.PasswordlessAccounts;
import pl.macieserafin.hourforge.user.User;
import pl.macieserafin.hourforge.user.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LoginIT extends ApiIntegrationTestSupport {
    private static final String EMAIL = "login@example.com";
    private static final String PASSWORD = "Test-password-2026";

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired UserCredentialRepository credentials;
    @Autowired PasswordEncoder encoder;
    @Autowired ApplicationContext context;
    @Autowired FindByIndexNameSessionRepository<? extends Session> sessions;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired jakarta.persistence.EntityManager em;

    private User user;

    @BeforeEach
    void createUser() {
        user = fixtures.user(EMAIL, "Login Test");
        credentials.saveAndFlush(new UserCredential(user, encoder.encode(PASSWORD)));
    }

    @Test
    void requiresAuthenticationAndDoesNotEnableSeedingInTestProfile() throws Exception {
        assertThat(context.containsBean("seedUsers")).isFalse();
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/me")).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/me", "/api/me"})
    void csrfLoginSessionAndLogoutFlow(String profilePath) throws Exception {
        var session = new BrowserSession(mvc);
        String token = csrfToken(session);
        String originalSessionId = session.sessionId();
        assertThat(originalSessionId).isNotNull();
        session.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .header("X-CSRF-TOKEN", token)
                        .param("email", EMAIL.toUpperCase()).param("password", PASSWORD))
                .andExpect(status().isNoContent());
        assertThat(session.sessionId()).isNotEqualTo(originalSessionId);

        session.perform(get(profilePath))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(user.getId().toString()))
                .andExpect(jsonPath("$.email").value(EMAIL))
                .andExpect(jsonPath("$.displayName").value("Login Test"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());

        var signedIn = session.cookie();
        session.perform(post("/api/auth/logout")
                        .header("X-CSRF-TOKEN", csrfToken(session)))
                .andExpect(status().isNoContent());
        assertThat(session.sessionId()).isNull();
        mvc.perform(get(profilePath).cookie(signedIn)).andExpect(status().isUnauthorized());
    }

    @Test
    void aSessionNobodySignedInWithLastsHalfAnHourAndASignInGivesItTheNormalLimit() throws Exception {
        var session = new BrowserSession(mvc);
        csrfToken(session);
        assertThat(sessions.findById(session.sessionId()).getMaxInactiveInterval()).isEqualTo(java.time.Duration.ofMinutes(30));

        session.login(EMAIL, PASSWORD).andExpect(status().isNoContent());
        assertThat(sessions.findById(session.sessionId()).getMaxInactiveInterval()).isEqualTo(java.time.Duration.ofHours(8));
        // Asking for a token while signed in does not shorten the session.
        csrfToken(session);
        assertThat(sessions.findById(session.sessionId()).getMaxInactiveInterval()).isEqualTo(java.time.Duration.ofHours(8));
    }

    @Test
    void wrongPasswordAndUnknownEmailReturnSameStatus() throws Exception {
        mvc.perform(post("/api/auth/login").with(csrf())
                        .param("email", EMAIL).param("password", "wrong-password"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").with(csrf())
                        .param("email", "unknown@example.com").param("password", PASSWORD))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsLoginWithoutCsrfOrWithInvalidCsrf() throws Exception {
        mvc.perform(post("/api/auth/login").param("email", EMAIL).param("password", PASSWORD))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/login").with(csrf().useInvalidToken())
                        .param("email", EMAIL).param("password", PASSWORD))
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectsLogoutWithoutCsrfAndKeepsSessionAuthenticated() throws Exception {
        var session = new BrowserSession(mvc);
        session.perform(post("/api/auth/login").with(csrf())
                        .param("email", EMAIL).param("password", PASSWORD))
                .andExpect(status().isNoContent());
        session.perform(post("/api/auth/logout")).andExpect(status().isForbidden());
        session.perform(get("/api/me")).andExpect(status().isOk());
    }

    @Test
    void userWithoutCredentialsCannotLogIn() throws Exception {
        fixtures.user("no-password@example.com", "No password");
        mvc.perform(post("/api/auth/login").with(csrf())
                        .param("email", "no-password@example.com").param("password", PASSWORD))
                .andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {PASSWORD, "", "unused"})
    void anAccountWithoutAPasswordRefusesEveryPasswordLikeAWrongOne(String password) throws Exception {
        var passwordless = PasswordlessAccounts.create(fixtures, credentials, "google-only@example.com", "Google only");
        var wrongPassword = new BrowserSession(mvc).login(EMAIL, "wrong-password-value")
                .andExpect(status().isUnauthorized()).andReturn().getResponse();
        var session = new BrowserSession(mvc);
        var noPassword = session.login("google-only@example.com", password)
                .andExpect(status().isUnauthorized()).andReturn().getResponse();
        // Nothing in the answer tells such an account apart from a wrong password on a password account.
        assertThat(noPassword.getContentAsString()).isEqualTo(wrongPassword.getContentAsString());
        assertThat(noPassword.getContentType()).isEqualTo(wrongPassword.getContentType());
        session.perform(get("/api/me")).andExpect(status().isUnauthorized());
        em.flush();
        assertThat(jdbc.queryForList("select outcome || ':' || method from login_events where user_id = ?", String.class, passwordless.getId()))
                .containsExactly("FAILED:PASSWORD");
        assertThat(credentials.findById(passwordless.getId()).orElseThrow().hasPassword()).isFalse();
    }

    @Test
    void theProfileTellsThatTheAccountHasAPasswordAndNoGoogleAccount() throws Exception {
        var session = new BrowserSession(mvc);
        session.login(EMAIL, PASSWORD).andExpect(status().isNoContent());
        session.perform(get("/api/me")).andExpect(status().isOk())
                .andExpect(jsonPath("$.hasPassword").value(true))
                .andExpect(jsonPath("$.google").value((Object) null));
        em.flush();
        assertThat(jdbc.queryForList("select outcome || ':' || method from login_events where user_id = ?", String.class, user.getId()))
                .containsExactly("SUCCESS:PASSWORD");
    }

    @Test
    void storesOnlyHashAndDoesNotAssignGlobalTeamRoles() throws Exception {
        var credential = credentials.findById(user.getId()).orElseThrow();
        assertThat(credential.getPasswordHash()).isNotEqualTo(PASSWORD);
        assertThat(encoder.matches(PASSWORD, credential.getPasswordHash())).isTrue();
        var session = new BrowserSession(mvc);
        session.perform(post("/api/auth/login").with(csrf())
                        .param("email", EMAIL).param("password", PASSWORD))
                .andExpect(status().isNoContent());
        var securityContext = (org.springframework.security.core.context.SecurityContext)
                sessions.findById(session.sessionId()).getAttribute("SPRING_SECURITY_CONTEXT");
        assertThat(securityContext.getAuthentication().getAuthorities())
                .noneMatch(authority -> authority.getAuthority().startsWith("ROLE_"));
    }

    @Test
    void blocksAnAccountFromOneAddressAfterFiveFailuresEvenWithTheCorrectPassword() throws Exception {
        for (int attempt = 0; attempt < 5; attempt++) {
            login(PASSWORD + attempt, "10.0.0.1").andExpect(status().isUnauthorized());
        }
        login(PASSWORD, "10.0.0.1").andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "900"));
        login(PASSWORD, "10.0.0.2").andExpect(status().isNoContent());
    }

    @Test
    void wrongPasswordsFromElsewhereDoNotKeepTheOwnerOutOfABrowserTheySignedInOn() throws Exception {
        var signedIn = login(PASSWORD, "10.9.0.1").andExpect(status().isNoContent()).andReturn().getResponse();
        var device = signedIn.getCookie(KnownDevices.COOKIE_NAME);
        assertThat(device).isNotNull();
        assertThat(device.isHttpOnly()).isTrue();
        assertThat(device.getPath()).isEqualTo("/api/auth/login");
        assertThat(signedIn.getHeaders("Set-Cookie")).anyMatch(cookie -> cookie.startsWith(KnownDevices.COOKIE_NAME) && cookie.contains("SameSite=Strict"));
        // Only a hash of the cookie is stored.
        assertThat(jdbc.queryForList("select token_hash from known_devices where user_id = ?", String.class, user.getId()))
                .hasSize(1).doesNotContain(device.getValue());

        // Fifty wrong passwords from many addresses, four from each: under every limit but the account's own.
        for (int attempt = 0; attempt < 50; attempt++) {
            login("wrong-" + attempt, "10.8.0." + attempt / 4).andExpect(status().isUnauthorized());
        }
        login(PASSWORD, "10.9.0.2").andExpect(status().isTooManyRequests());
        login(PASSWORD, "10.9.0.2", new jakarta.servlet.http.Cookie(KnownDevices.COOKIE_NAME, "A".repeat(43)))
                .andExpect(status().isTooManyRequests());
        login(PASSWORD, "10.9.0.3", device).andExpect(status().isNoContent());
    }

    @Test
    void successfulLoginResetsFailuresOfThatAccountAndAddress() throws Exception {
        for (int attempt = 0; attempt < 4; attempt++) login("wrong-" + attempt, "10.0.0.3").andExpect(status().isUnauthorized());
        login(PASSWORD, "10.0.0.3").andExpect(status().isNoContent());
        for (int attempt = 0; attempt < 4; attempt++) login("wrong-" + attempt, "10.0.0.3").andExpect(status().isUnauthorized());
        login(PASSWORD, "10.0.0.3").andExpect(status().isNoContent());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\u0001login@example.com\u0002", "\u0000login@example.com\u0000"})
    void charactersTrimmedByTheAuthenticationFilterCannotBypassTheAccountLimit(String input) throws Exception {
        for (int attempt = 0; attempt < 5; attempt++) {
            new BrowserSession(mvc).login(EMAIL, "wrong-password").andExpect(status().isUnauthorized());
        }
        new BrowserSession(mvc).login(input, PASSWORD).andExpect(status().isTooManyRequests());
    }

    @ParameterizedTest
    @CsvSource({
            "'İDA@EXAMPLE.TEST', 'i\u0307da@example.test'",
            "'ΟΣ@EXAMPLE.TEST', 'ος@example.test'",
            "'  legacy@example.test  ', 'LEGACY@EXAMPLE.TEST'"
    })
    void normalizedUnicodeInputAndExistingMixedCaseAddressesStillIdentifyTheirAccount(String input, String stored) throws Exception {
        user.setEmail(stored);
        users.flush();
        var session = new BrowserSession(mvc);
        session.login(input, PASSWORD).andExpect(status().isNoContent());
        session.perform(get("/api/me")).andExpect(jsonPath("$.id").value(user.getId().toString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"vıctim-is@is.test", "victim-iſ@is.test", "victim-is@ıs.test", "victim-is@iſ.test"})
    void similarUnicodeAddressesCannotLogInToTheAsciiAccountOrBypassItsBlock(String unicodeEmail) throws Exception {
        user.setEmail("victim-is@is.test");
        users.flush();
        for (int attempt = 0; attempt < 5; attempt++) {
            new BrowserSession(mvc).login(user.getEmail(), "wrong-password").andExpect(status().isUnauthorized());
        }
        new BrowserSession(mvc).login(user.getEmail(), PASSWORD).andExpect(status().isTooManyRequests());
        // This spelling identifies a different mailbox, not another way into the blocked account.
        new BrowserSession(mvc).login(unicodeEmail, PASSWORD).andExpect(status().isUnauthorized());

        var distinct = fixtures.user(unicodeEmail, "Different mailbox");
        credentials.saveAndFlush(new UserCredential(distinct, encoder.encode(PASSWORD)));
        var session = new BrowserSession(mvc);
        session.login(unicodeEmail, PASSWORD).andExpect(status().isNoContent());
        session.perform(get("/api/me")).andExpect(jsonPath("$.id").value(distinct.getId().toString()));
        new BrowserSession(mvc).login(user.getEmail(), PASSWORD).andExpect(status().isTooManyRequests());
    }

    private ResultActions login(String password, String address, jakarta.servlet.http.Cookie... cookies) throws Exception {
        var session = new BrowserSession(mvc);
        var request = post("/api/auth/login");
        if (cookies.length > 0) request.cookie(cookies);
        return session.perform(request
                .with(sent -> { sent.setRemoteAddr(address); return sent; })
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .header("X-CSRF-TOKEN", csrfToken(session))
                .param("email", EMAIL).param("password", password));
    }

    private String csrfToken(BrowserSession session) throws Exception {
        var response = session.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.headerName").value("X-CSRF-TOKEN"))
                .andReturn().getResponse();
        return JsonPath.read(response.getContentAsString(), "$.token");
    }
}
