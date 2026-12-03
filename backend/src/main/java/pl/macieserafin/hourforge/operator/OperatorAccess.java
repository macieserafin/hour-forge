package pl.macieserafin.hourforge.operator;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import pl.macieserafin.hourforge.user.User;
import pl.macieserafin.hourforge.user.UserRepository;
import pl.macieserafin.hourforge.user.EmailAddress;
import pl.macieserafin.hourforge.security.AppUserPrincipal;
import pl.macieserafin.hourforge.twofactor.TwoFactorService;
import pl.macieserafin.hourforge.logging.SecurityEvents;

import java.io.Serializable;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Who runs this instance: only the accounts whose (confirmed) addresses are listed in {@code OPERATOR_EMAILS}. There
 * is no way to become an operator from inside the application. The address is read from the database on every check,
 * so a changed address or a removed listing takes effect at once.
 */
@Component
public class OperatorAccess {
    private static final String STEP_UP = OperatorAccess.class.getName() + ".stepUp";
    private static final Duration WINDOW = Duration.ofMinutes(5);

    public record AccessStatus(boolean enrolled, long validForSeconds) {
    }

    private record StepUp(UUID userId, Integer sessionVersion, Instant expiresAt) implements Serializable {
    }

    private final Set<String> emails;
    private final UserRepository users;
    private final TwoFactorService twoFactor;
    private final Clock clock;

    public OperatorAccess(@Value("${app.operator.emails:}") String emails, UserRepository users,
                          TwoFactorService twoFactor, Clock clock) {
        this.emails = Arrays.stream(emails.split(","))
                .map(EmailAddress::normalize)
                .filter(email -> !email.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        this.users = users;
        this.twoFactor = twoFactor;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public boolean isOperator(UUID userId) {
        return users.findById(userId).map(this::isOperator).orElse(false);
    }

    public boolean isOperator(User user) {
        return user.isEmailVerified() && user.getDeletedAt() == null && !user.isBlocked()
                && emails.contains(EmailAddress.normalize(user.getEmail()));
    }

    private void require(UUID userId) {
        if (!isOperator(userId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    public AccessStatus status(AppUserPrincipal principal, HttpServletRequest request) {
        require(principal.getUserId());
        var enrolled = twoFactor.isEnabled(principal.getUserId());
        var session = request.getSession(false);
        if (enrolled && session != null && session.getAttribute(STEP_UP) instanceof StepUp proof
                && proof.userId().equals(principal.getUserId())
                && Objects.equals(proof.sessionVersion(), principal.getSessionVersion())) {
            long seconds = Duration.between(clock.instant(), proof.expiresAt()).toSeconds();
            return new AccessStatus(true, Math.max(0, seconds));
        }
        return new AccessStatus(enrolled, 0);
    }

    public AccessStatus verify(AppUserPrincipal principal, HttpServletRequest request, String code) {
        var userId = principal.getUserId();
        require(userId);
        var session = request.getSession(false);
        if (session == null || principal.getSessionVersion() == null || !twoFactor.isEnabled(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (!twoFactor.verifyAuthenticator(userId, code)) {
            SecurityEvents.record("operator.verification-failed", userId);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid authenticator code");
        }
        request.changeSessionId();
        session.setAttribute(STEP_UP, new StepUp(userId, principal.getSessionVersion(), clock.instant().plus(WINDOW)));
        SecurityEvents.record("operator.verified", userId);
        return new AccessStatus(true, WINDOW.toSeconds());
    }

    public void requireFresh(AppUserPrincipal principal, HttpServletRequest request) {
        if (status(principal, request).validForSeconds() <= 0) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }
}
