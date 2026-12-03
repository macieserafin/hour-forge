package pl.macieserafin.hourforge.auth;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import pl.macieserafin.hourforge.mail.MailContent;
import pl.macieserafin.hourforge.mail.Mailer;
import org.springframework.security.crypto.password.PasswordEncoder;
import pl.macieserafin.hourforge.security.LoginAttemptService;
import pl.macieserafin.hourforge.security.RateLimitProperties;
import pl.macieserafin.hourforge.security.RateLimiter;
import pl.macieserafin.hourforge.security.TooManyRequestsException;
import pl.macieserafin.hourforge.user.User;
import pl.macieserafin.hourforge.user.UserRepository;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

@Service
public class EmailVerificationService {
    private final UserRepository users;
    private final EmailTokenService tokens;
    private final Mailer mailer;
    private final RateLimiter limiter;
    private final RateLimitProperties limits;
    private final Clock clock;
    private final UserCredentialRepository credentials;
    private final PasswordEncoder encoder;
    private final LoginAttemptService loginAttempts;

    public EmailVerificationService(UserRepository users, EmailTokenService tokens, Mailer mailer,
                                    RateLimiter limiter,
                                    RateLimitProperties limits, Clock clock, UserCredentialRepository credentials,
                                    PasswordEncoder encoder, LoginAttemptService loginAttempts) {
        this.credentials = credentials;
        this.encoder = encoder;
        this.loginAttempts = loginAttempts;
        this.users = users;
        this.tokens = tokens;
        this.mailer = mailer;
        this.limiter = limiter;
        this.limits = limits;
        this.clock = clock;
    }

    /** Sends a confirmation link to a new, still unconfirmed account. */
    @Transactional
    public void sendConfirmation(User user) {
        if (user.isEmailVerified()) return;
        var token = tokens.issue(user, EmailTokenPurpose.VERIFY_EMAIL, null);
        mailer.send(user.getEmail(), MailContent.builder("Potwierdź adres e-mail w HourForge")
                .title("Potwierdź adres e-mail")
                .preheader("Otwórz link i wpisz hasło ustawione przy rejestracji. Link jest ważny przez 24 godziny.")
                .greeting(user.getDisplayName())
                .paragraph("Dziękujemy za założenie konta w HourForge. Zostało jeszcze potwierdzenie adresu e-mail.")
                .action("Otwórz link (ważny 24 godziny) i wpisz hasło ustawione przy rejestracji:", "Potwierdź adres e-mail",
                        mailer.url("/verify-email/" + token))
                .note("Jeśli to nie Ty zakładałeś konto, zignoruj tę wiadomość.")
                .build());
    }

    /**
     * Confirms the address with the link and the account's password, and returns the address to sign in with; empty when
     * the password is wrong (the link then stays usable). Without the password anyone who set up an account for somebody
     * else's address would get in once its owner clicked the link, thinking it was theirs. Wrong passwords count toward
     * the sign-in limits of the account.
     */
    @Transactional
    public Optional<String> confirm(String rawToken, String password, String ip) {
        var user = tokens.check(rawToken, EmailTokenPurpose.VERIFY_EMAIL).getUser();
        loginAttempts.blockedFor(user.getEmail(), ip).ifPresent(retryAfter -> { throw new TooManyRequestsException(retryAfter); });
        var right = password != null && !password.isEmpty() && password.length() <= 1024
                && credentials.findLockedByUserId(user.getId())
                .filter(UserCredential::hasPassword)
                .filter(credential -> encoder.matches(password, credential.getPasswordHash()))
                .isPresent();
        if (!right) {
            loginAttempts.recordFailure(user.getEmail(), ip);
            return Optional.empty();
        }
        tokens.redeem(rawToken, EmailTokenPurpose.VERIFY_EMAIL);
        if (!user.isEmailVerified()) user.setEmailVerifiedAt(clock.instant());
        return Optional.of(user.getEmail());
    }

    /**
     * Public resend: always looks the same to the caller, whether or not the address belongs to an account,
     * so it cannot be used to discover accounts. Only the per-address limit is silent; the per-IP limit answers 429.
     */
    @Transactional
    public void resendByEmail(String email, String ip) {
        limiter.tryAcquire("email-verification-ip:" + ip, limits.emailVerificationIp())
                .ifPresent(retryAfter -> { throw new TooManyRequestsException(retryAfter); });
        if (email == null || email.isBlank()) return;
        users.findByEmailIgnoreCase(email.strip()).filter(user -> !user.isEmailVerified()).ifPresent(user -> {
            if (limiter.tryAcquire("email-verification:" + user.getId(), limits.emailVerification()).isEmpty()) {
                sendConfirmation(user);
            }
        });
    }

}
