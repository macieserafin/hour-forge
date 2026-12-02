package pl.macieserafin.hourforge.session.unit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import pl.macieserafin.hourforge.security.AppUserPrincipal;
import pl.macieserafin.hourforge.session.DeviceSessions;
import pl.macieserafin.hourforge.session.SessionLifetimeFilter;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SessionLifetimeFilterTest {
    private static final String SIGNED_IN_AT = DeviceSessions.class.getName() + ".SIGNED_IN_AT";
    private static final Instant NOW = Instant.parse("2026-12-02T12:00:00Z");
    private final SessionLifetimeFilter filter = new SessionLifetimeFilter(Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofDays(30));

    @AfterEach
    void forget() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aSignInEndsThirtyDaysAfterItWasMadeHoweverOftenItIsUsed() throws Exception {
        var session = signedIn(NOW.minus(Duration.ofDays(30)));

        filter.doFilter(request(session), new MockHttpServletResponse(), new MockFilterChain());

        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void aYoungerSignInStays() throws Exception {
        var session = signedIn(NOW.minus(Duration.ofDays(30)).plusSeconds(1));

        filter.doFilter(request(session), new MockHttpServletResponse(), new MockFilterChain());

        assertThat(session.isInvalid()).isFalse();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    void aSessionWithoutTheSignInRecordCountsFromItsCreation() throws Exception {
        var session = signedIn(null);
        // Measured from the session's own creation time: one day short of the limit, then at the limit.
        var young = new SessionLifetimeFilter(Clock.fixed(Instant.ofEpochMilli(session.getCreationTime()).plus(Duration.ofDays(29)),
                ZoneOffset.UTC), Duration.ofDays(30));
        young.doFilter(request(session), new MockHttpServletResponse(), new MockFilterChain());
        assertThat(session.isInvalid()).isFalse();

        var old = new SessionLifetimeFilter(Clock.fixed(Instant.ofEpochMilli(session.getCreationTime()).plus(Duration.ofDays(30)),
                ZoneOffset.UTC), Duration.ofDays(30));
        old.doFilter(request(session), new MockHttpServletResponse(), new MockFilterChain());
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void anAnonymousSessionIsLeftAlone() throws Exception {
        var session = new MockHttpSession();
        session.setAttribute(SIGNED_IN_AT, NOW.minus(Duration.ofDays(400)));

        filter.doFilter(request(session), new MockHttpServletResponse(), new MockFilterChain());

        assertThat(session.isInvalid()).isFalse();
    }

    @Test
    void refusesALimitThatIsNotPositive() {
        assertThatThrownBy(() -> new SessionLifetimeFilter(Clock.systemUTC(), Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
    }

    private static MockHttpSession signedIn(Instant signedInAt) {
        var session = new MockHttpSession();
        if (signedInAt != null) session.setAttribute(SIGNED_IN_AT, signedInAt);
        var principal = new AppUserPrincipal(UUID.randomUUID(), "person@example.test", "", 1);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        return session;
    }

    private static MockHttpServletRequest request(MockHttpSession session) {
        var request = new MockHttpServletRequest("GET", "/api/me");
        request.setSession(session);
        return request;
    }
}
