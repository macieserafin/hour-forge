package pl.macieserafin.hourforge.session;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import pl.macieserafin.hourforge.security.AppUserPrincipal;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Ends a sign-in a fixed time after it was made, however often it is used. Without it a remembered session that is used
 * every few weeks would last for ever, and so would a copied cookie. Counted from the moment of the sign-in (the
 * device record); a session stored before that record existed counts from its creation.
 */
public class SessionLifetimeFilter extends OncePerRequestFilter {
    private final Clock clock;
    private final Duration maxLifetime;

    public SessionLifetimeFilter(Clock clock, Duration maxLifetime) {
        if (maxLifetime == null || maxLifetime.isNegative() || maxLifetime.isZero()) {
            throw new IllegalArgumentException("app.session.max-lifetime must be positive");
        }
        this.clock = clock;
        this.maxLifetime = maxLifetime;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var session = request.getSession(false);
        if (session != null && authentication != null && authentication.getPrincipal() instanceof AppUserPrincipal) {
            var signedInAt = session.getAttribute(DeviceSessions.SIGNED_IN_AT) instanceof Instant at
                    ? at : Instant.ofEpochMilli(session.getCreationTime());
            if (!clock.instant().isBefore(signedInAt.plus(maxLifetime))) {
                SecurityContextHolder.clearContext();
                session.invalidate();
            }
        }
        chain.doFilter(request, response);
    }
}
