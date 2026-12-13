package com.dfoi.drfamilyoi.config;

import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.service.UserManagementService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * White-box tests (Report 5, F145–F146): the banned-user gate ({@code BannedUserFilter} with
 * {@code UserManagementService.initBannedUsers / isBanned}) and the GoTrue session check behind
 * {@code RevokedSessionFilter.gotrue}, whose lambda no test reached before.
 */
class SessionGuardsWhiteBoxTest {

    static final String BANNED = "b0000000-0000-4000-8000-000000000001";
    static final String OK = "a0000000-0000-4000-8000-000000000002";

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static SupabaseClients clients(RestClient.Builder builder) {
        return new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    private static void signIn(String subject, String session) {
        Jwt.Builder jwt = Jwt.withTokenValue("user-token").header("alg", "ES256").subject(subject);
        if (session != null) jwt.claim("session_id", session);
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt.build()));
    }

    private static MockHttpServletResponse through(jakarta.servlet.Filter filter, String path) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(new MockHttpServletRequest("GET", path), response, chain);
        if (chain.getRequest() != null) response.setHeader("X-Passed", "1");
        return response;
    }

    // ---------------- F145 · BannedUserFilter + UserManagementService ----------------

    private UserManagementService usersLoaded(String json) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer db = MockRestServiceServer.bindTo(builder).build();
        db.expect(once(), requestTo(org.hamcrest.Matchers.containsString("banned_at=not.is.null")))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
        UserManagementService users = new UserManagementService(clients(builder), mock(FcmClient.class));
        users.initBannedUsers();
        db.verify();
        return users;
    }

    @Test
    void theBannedCacheIsLoadedAtStartupAndSkipsRowsWithoutAnId() {
        UserManagementService users = usersLoaded("[{\"id\":\"" + BANNED + "\"},{\"id\":null}]");
        assertThat(users.isBanned(BANNED)).isTrue();
        assertThat(users.isBanned(OK)).isFalse();
        assertThat(users.isBanned(null)).isFalse();
    }

    @Test
    void aFailedStartupLoadLeavesNobodyBannedInsteadOfCrashing() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer db = MockRestServiceServer.bindTo(builder).build();
        db.expect(once(), requestTo(org.hamcrest.Matchers.containsString("/rest/v1/users")))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        UserManagementService users = new UserManagementService(clients(builder), mock(FcmClient.class));

        users.initBannedUsers();

        assertThat(users.isBanned(BANNED)).isFalse();
    }

    @Test
    void aBannedUserIsRefused403OutsideAdminPaths() throws Exception {
        BannedUserFilter filter = new BannedUserFilter(provider(usersLoaded("[{\"id\":\"" + BANNED + "\"}]")));
        signIn(BANNED, null);

        MockHttpServletResponse refused = through(filter, "/ai/chat");
        assertThat(refused.getStatus()).isEqualTo(403);
        assertThat(refused.getContentAsString()).contains("đã bị cấm");
        assertThat(refused.getHeader("X-Passed")).isNull();

        assertThat(through(filter, "/admin/users").getHeader("X-Passed")).isEqualTo("1");
    }

    @Test
    void otherCallersPass() throws Exception {
        BannedUserFilter filter = new BannedUserFilter(provider(usersLoaded("[{\"id\":\"" + BANNED + "\"}]")));

        signIn(OK, null); // a user who is not banned
        assertThat(through(filter, "/me").getHeader("X-Passed")).isEqualTo("1");

        SecurityContextHolder.clearContext(); // anonymous (webhooks, cron)
        assertThat(through(filter, "/payments/webhook/VNPAY").getHeader("X-Passed")).isEqualTo("1");

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("not-a-jwt", null, java.util.List.of()));
        assertThat(through(filter, "/me").getHeader("X-Passed")).isEqualTo("1");

        signIn(BANNED, null); // the service bean is not available yet
        assertThat(through(new BannedUserFilter(provider(null)), "/me").getHeader("X-Passed")).isEqualTo("1");
    }

    // ---------------- F146 · RevokedSessionFilter.gotrue ----------------

    private RevokedSessionFilter gotrue(HttpStatus answer) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer auth = MockRestServiceServer.bindTo(builder).build();
        auth.expect(once(), requestTo("https://example.supabase.co/auth/v1/user"))
                .andExpect(header("Authorization", "Bearer user-token"))
                .andRespond(answer == HttpStatus.OK ? withSuccess("{}", MediaType.APPLICATION_JSON) : withStatus(answer));
        return RevokedSessionFilter.gotrue(provider(clients(builder)));
    }

    @Test
    void goTrueKnowsTheSessionSoTheRequestPasses() throws Exception {
        signIn(OK, "s-live");
        assertThat(through(gotrue(HttpStatus.OK), "/me").getHeader("X-Passed")).isEqualTo("1");
    }

    @Test
    void goTrueAnswers401Or403SoTheSessionIsRevoked() throws Exception {
        for (HttpStatus status : new HttpStatus[]{HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN}) {
            signIn(OK, "s-gone");
            MockHttpServletResponse r = through(gotrue(status), "/me");
            assertThat(r.getStatus()).as(status.toString()).isEqualTo(401);
            assertThat(r.getHeader("X-Session-Revoked")).isEqualTo("1");
        }
    }

    @Test
    void aGoTrueOutageFailsOpen() throws Exception {
        signIn(OK, "s-unknown");
        assertThat(through(gotrue(HttpStatus.BAD_GATEWAY), "/me").getHeader("X-Passed")).isEqualTo("1");
    }

    @Test
    void withoutSupabaseConfiguredEverySessionIsTrusted() throws Exception {
        signIn(OK, "s-any");
        RevokedSessionFilter filter = RevokedSessionFilter.gotrue(provider(null));
        assertThat(through(filter, "/me").getHeader("X-Passed")).isEqualTo("1");
    }

    @Test
    void aTokenWithoutASessionClaimIsNotChecked() throws Exception {
        signIn(OK, null); // e.g. a service token
        RevokedSessionFilter filter = RevokedSessionFilter.gotrue(provider(null));
        assertThat(through(filter, "/me").getHeader("X-Passed")).isEqualTo("1");
    }
}
