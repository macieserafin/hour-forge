package pl.macieserafin.hourforge.auth;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import pl.macieserafin.hourforge.security.Tokens;
import pl.macieserafin.hourforge.user.User;

import java.time.Clock;

/** Creates and redeems one-time e-mail links. Only a SHA-256 hash of each token is stored. */
@Service
public class EmailTokenService {
    private final EmailTokenRepository tokens;
    private final UserCredentialRepository credentials;
    private final Clock clock;

    public EmailTokenService(EmailTokenRepository tokens, UserCredentialRepository credentials, Clock clock) {
        this.tokens = tokens;
        this.credentials = credentials;
        this.clock = clock;
    }

    /** Issues a new token and invalidates the user's earlier unused tokens of that purpose. */
    @Transactional
    public String issue(User user, EmailTokenPurpose purpose, String newEmail) {
        var now = clock.instant();
        // Entities, not a bulk update, so tokens already loaded in this transaction stay consistent.
        tokens.findByUserIdAndPurposeAndUsedAtIsNull(user.getId(), purpose).forEach(old -> old.markUsed(now));
        var raw = Tokens.random();
        var token = new EmailToken(user, purpose, Tokens.sha256(raw), newEmail, now.plus(purpose.validity()));
        // Reset and address-change links die with the credentials they were issued for.
        if (purpose.boundToCredentials()) {
            credentials.findSessionVersionForEmail(user.getId(), user.getEmail()).ifPresent(token::bindToCredentialVersion);
        }
        tokens.saveAndFlush(token);
        return raw;
    }

    /** Marks the token used and returns it, or rejects unknown, used, expired and wrong-purpose tokens alike. */
    @Transactional
    public EmailToken redeem(String raw, EmailTokenPurpose purpose) {
        var token = check(raw, purpose);
        token.markUsed(clock.instant());
        tokens.flush();
        return token;
    }

    /** As {@link #redeem}, but leaves the token unused: for a link that still needs something else to be right. */
    @Transactional
    public EmailToken check(String raw, EmailTokenPurpose purpose) {
        if (raw == null || raw.isBlank() || raw.length() > 128) throw invalid();
        var token = tokens.findByTokenHash(Tokens.sha256(raw.strip())).orElseThrow(EmailTokenService::invalid);
        if (token.getPurpose() != purpose || token.getUsedAt() != null || !token.getExpiresAt().isAfter(clock.instant())) {
            throw invalid();
        }
        if (purpose.boundToCredentials() && !issuedForCurrentCredentials(token)) throw invalid();
        return token;
    }

    /** Locks the credential row, so a concurrent password change cannot slip in between this check and the redemption. */
    private boolean issuedForCurrentCredentials(EmailToken token) {
        var issuedFor = token.getCredentialVersion();
        return issuedFor != null && credentials.findLockedByUserId(token.getUser().getId())
                .map(credential -> credential.getSessionVersion() == issuedFor).orElse(false);
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "The link is invalid or has expired");
    }
}
