package pl.macieserafin.hourforge.twofactor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import pl.macieserafin.hourforge.auth.AccountMailService;
import pl.macieserafin.hourforge.auth.UserCredentialRepository;
import pl.macieserafin.hourforge.identity.PasswordNotSetException;
import pl.macieserafin.hourforge.jira.TokenCipher;
import pl.macieserafin.hourforge.logging.SecurityEvents;
import pl.macieserafin.hourforge.security.PasswordChangeAttempts;
import pl.macieserafin.hourforge.security.RateLimitProperties;
import pl.macieserafin.hourforge.security.RateLimiter;
import pl.macieserafin.hourforge.security.Tokens;
import pl.macieserafin.hourforge.security.TooManyRequestsException;
import pl.macieserafin.hourforge.user.UserRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Optional two-step sign-in with an authenticator app (TOTP) and one-time backup codes. Turning it on, off and
 * renewing the codes needs the current password; the person is told by e-mail every time.
 */
@Service
public class TwoFactorService {
    private static final Logger log = LoggerFactory.getLogger(TwoFactorService.class);
    static final String ISSUER = "HourForge";
    static final int BACKUP_CODES = 10;
    private static final String CODE_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";

    public record Status(boolean available, boolean enabled, long backupCodesLeft) {
    }

    /** Shown once while setting up: the secret for typing in and the link for the QR code. */
    public record Setup(String secret, String uri) {
    }

    public record BackupCodes(List<String> codes) {
    }

    /** The longest a run of wrong codes blocks the second step. */
    static final java.time.Duration LONGEST_BLOCK = java.time.Duration.ofDays(1);

    private final SecureRandom random = new SecureRandom();
    private final TokenCipher cipher;
    private final UserTwoFactorRepository secrets;
    private final BackupCodeRepository backupCodes;
    private final UserRepository users;
    private final UserCredentialRepository credentials;
    private final PasswordEncoder encoder;
    private final PasswordChangeAttempts passwordAttempts;
    private final RateLimiter limiter;
    private final RateLimitProperties limits;
    private final AccountMailService mail;
    private final Clock clock;

    public TwoFactorService(TwoFactorKeys keys, UserTwoFactorRepository secrets, BackupCodeRepository backupCodes, UserRepository users,
                            UserCredentialRepository credentials, PasswordEncoder encoder, PasswordChangeAttempts passwordAttempts,
                            RateLimiter limiter, RateLimitProperties limits, AccountMailService mail, Clock clock) {
        this.cipher = keys.cipher();
        this.secrets = secrets;
        this.backupCodes = backupCodes;
        this.users = users;
        this.credentials = credentials;
        this.encoder = encoder;
        this.passwordAttempts = passwordAttempts;
        this.limiter = limiter;
        this.limits = limits;
        this.mail = mail;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Status status(UUID userId) {
        var enabled = secrets.isEnabled(userId);
        return new Status(cipher != null, enabled, enabled ? backupCodes.countByUserIdAndUsedAtIsNull(userId) : 0);
    }

    /** Whether signing in needs a code. Stays true without the key, so a lost key locks out instead of opening up. */
    @Transactional(readOnly = true)
    public boolean isEnabled(UUID userId) {
        return secrets.isEnabled(userId);
    }

    /** Starts (or restarts) the setup with a new secret; nothing changes for sign-in until a code confirms it. */
    @Transactional
    public Setup startSetup(UUID userId) {
        requireAvailable();
        var user = users.findById(userId).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        var existing = secrets.findLocked(userId);
        if (existing.filter(UserTwoFactor::isEnabled).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Two-step sign-in is already on");
        }
        var secret = Totp.newSecret();
        var encrypted = cipher.encrypt(secret, context(userId));
        existing.ifPresentOrElse(row -> row.setSecret(encrypted),
                () -> secrets.save(new UserTwoFactor(userId, encrypted, clock.instant())));
        return new Setup(secret, Totp.uri(ISSUER, user.getEmail(), secret));
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public BackupCodes enable(UUID userId, String code, String password) {
        requireAvailable();
        requirePassword(userId, password);
        var row = secrets.findLocked(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Start the setup first"));
        if (row.isEnabled()) throw new ResponseStatusException(HttpStatus.CONFLICT, "Two-step sign-in is already on");
        var step = Totp.verify(secretOf(row), normalize(code), clock.instant(), null);
        if (step.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The code is not valid");
        row.enable(clock.instant());
        row.setLastUsedStep(step.getAsLong());
        var codes = replaceBackupCodes(userId);
        users.findById(userId).ifPresent(user -> mail.sendTwoFactorChanged(user, true));
        SecurityEvents.record("two-factor.enabled", userId);
        return codes;
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public void disable(UUID userId, String password) {
        requirePassword(userId, password);
        if (!secrets.isEnabled(userId)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Two-step sign-in is off");
        remove(userId);
        users.findById(userId).ifPresent(user -> mail.sendTwoFactorChanged(user, false));
        SecurityEvents.record("two-factor.disabled", userId);
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public BackupCodes renewBackupCodes(UUID userId, String password) {
        requirePassword(userId, password);
        if (!secrets.isEnabled(userId)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Two-step sign-in is off");
        SecurityEvents.record("two-factor.backup-codes-renewed", userId);
        return replaceBackupCodes(userId);
    }

    /** Removes the secret and the codes, for example when the account is deleted. */
    @Transactional
    public void remove(UUID userId) {
        backupCodes.deleteByUserId(userId);
        secrets.findById(userId).ifPresent(secrets::delete);
        secrets.flush();
    }

    /**
     * Checks the second step of a sign-in: a current authenticator code (each works once) or an unused backup code.
     * Wrong answers are limited per person.
     */
    @Transactional(noRollbackFor = TooManyRequestsException.class)
    public boolean verifySignIn(UUID userId, String code) {
        return verify(userId, code, true);
    }

    /** Privileged access requires a current authenticator code. Backup codes are for account recovery. */
    @Transactional(noRollbackFor = TooManyRequestsException.class)
    public boolean verifyAuthenticator(UUID userId, String code) {
        return verify(userId, code, false);
    }

    private boolean verify(UUID userId, String code, boolean acceptBackupCode) {
        limiter.blocked(limitKey(userId)).ifPresent(retryAfter -> { throw new TooManyRequestsException(retryAfter); });
        var row = secrets.findLocked(userId).filter(UserTwoFactor::isEnabled);
        var answer = normalize(code);
        if (row.isPresent() && answer != null
                && (matchesAppCode(row.get(), answer) || (acceptBackupCode && usesBackupCode(userId, answer)))) {
            limiter.reset(limitKey(userId));
            return true;
        }
        // Each block in a row lasts twice as long, so guessing over months gets nowhere; the owner is told, because
        // only somebody who knew the password gets this far.
        limiter.recordGrowingFailure(limitKey(userId), limits.twoFactor(), LONGEST_BLOCK).ifPresent(block -> {
            SecurityEvents.record("two-factor.blocked", userId, "minutes", block.toMinutes());
            users.findById(userId).ifPresent(user -> mail.sendTwoFactorGuessed(user, clock.instant()));
        });
        return false;
    }

    private boolean matchesAppCode(UserTwoFactor row, String answer) {
        if (!answer.matches("\\d{6}")) return false;
        if (cipher == null) {
            log.error("Two-step sign-in is on for an account but TWO_FACTOR_ENCRYPTION_KEY is not set: userId={}", row.getUserId());
            return false;
        }
        var step = Totp.verify(secretOf(row), answer, clock.instant(), row.getLastUsedStep());
        step.ifPresent(row::setLastUsedStep);
        return step.isPresent();
    }

    private boolean usesBackupCode(UUID userId, String answer) {
        var hash = Tokens.sha256(answer).getBytes(StandardCharsets.US_ASCII);
        for (var candidate : backupCodes.findByUserIdAndUsedAtIsNull(userId)) {
            if (MessageDigest.isEqual(hash, candidate.getCodeHash().getBytes(StandardCharsets.US_ASCII))) {
                candidate.use(clock.instant());
                return true;
            }
        }
        return false;
    }

    private BackupCodes replaceBackupCodes(UUID userId) {
        backupCodes.deleteByUserId(userId);
        var codes = new ArrayList<String>();
        for (int i = 0; i < BACKUP_CODES; i++) {
            var raw = new StringBuilder();
            for (int j = 0; j < 10; j++) raw.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
            backupCodes.save(new BackupCode(userId, Tokens.sha256(raw.toString())));
            codes.add(raw.substring(0, 5) + "-" + raw.substring(5));
        }
        return new BackupCodes(codes);
    }

    /** Two-step sign-in is for accounts with a password; one without sets a password first. */
    private void requirePassword(UUID userId, String password) {
        passwordAttempts.requireNotBlocked(userId);
        var credential = credentials.findById(userId).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        if (!credential.hasPassword()) throw new PasswordNotSetException();
        if (password == null || password.isEmpty() || password.length() > 1024) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Current password is required");
        }
        if (!encoder.matches(password, credential.getPasswordHash())) {
            passwordAttempts.recordFailure(userId);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Current password is incorrect");
        }
        passwordAttempts.reset(userId);
    }

    private void requireAvailable() {
        if (cipher == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Two-step sign-in is not configured");
    }

    /** Digits or a backup code without spaces and dashes, in lower case; null for anything too long to be either. */
    private static String normalize(String code) {
        if (code == null || code.length() > 32) return null;
        var answer = code.replace(" ", "").replace("-", "").toLowerCase(Locale.ROOT);
        return answer.isEmpty() ? null : answer;
    }

    private static String context(UUID userId) {
        return "two-factor:" + userId;
    }

    private static String limitKey(UUID userId) {
        return "two-factor:" + userId;
    }

    /** Reads the secret and, if an older key wrote it, writes it again with the active key (the row is managed). */
    private String secretOf(UserTwoFactor row) {
        var secret = cipher.decrypt(row.getSecret(), context(row.getUserId()));
        if (cipher.needsRewrap(row.getSecret())) row.setSecret(cipher.encrypt(secret, context(row.getUserId())));
        return secret;
    }

    /**
     * After a key rotation, writes every secret still encrypted with an older key again with the active one, so the old
     * key can be removed after one start. A secret whose key is gone is left as it is and reported.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public int rewrapWithActiveKey() {
        if (cipher == null) return 0;
        int rewritten = 0;
        for (var row : secrets.findAll()) {
            if (!cipher.needsRewrap(row.getSecret())) continue;
            try {
                secretOf(row);
                rewritten++;
            } catch (IllegalArgumentException exception) {
                log.error("Two-step sign-in secret cannot be read with the configured keys (version {}): userId={}",
                        cipher.versionOf(row.getSecret()), row.getUserId());
            }
        }
        if (rewritten > 0) log.info("Two-step sign-in secrets rewritten with key {}: {}", cipher.activeVersion(), rewritten);
        return rewritten;
    }
}
