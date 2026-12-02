package pl.macieserafin.hourforge.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import pl.macieserafin.hourforge.user.EmailAddress;
import pl.macieserafin.hourforge.user.UserRepository;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Throttles failed logins per account and address, per address and per account. The limit per account does not apply on
 * a browser that already signed in to that account (see {@code KnownDevices}): otherwise anybody who knows the address
 * could keep its owner out.
 */
@Service
public class LoginAttemptService {
    private static final Logger log = LoggerFactory.getLogger(LoginAttemptService.class);
    private static final String USER_PREFIX = "user:";

    private final RateLimiter limiter;
    private final RateLimitProperties limits;
    private final UserRepository users;

    public LoginAttemptService(RateLimiter limiter, RateLimitProperties limits, UserRepository users) {
        this.limiter = limiter;
        this.limits = limits;
        this.users = users;
    }

    public Optional<Duration> blockedFor(String email, String ip) {
        return blockedFor(email, ip, Optional.empty());
    }

    /** As above, from a browser that signed in as {@code knownUser} before. */
    public Optional<Duration> blockedFor(String email, String ip, Optional<UUID> knownUser) {
        var account = accountIdentity(email);
        var keys = knownDevice(account, knownUser) ? Stream.of(accountIpKey(account, ip), ipKey(ip))
                : Stream.of(accountIpKey(account, ip), ipKey(ip), accountKey(account));
        return keys.map(limiter::blocked).flatMap(Optional::stream).max(Duration::compareTo);
    }

    public void recordFailure(String email, String ip) {
        recordFailure(email, ip, Optional.empty());
    }

    /** As above; a wrong password on the account's own known browser does not count toward the account's limit. */
    public void recordFailure(String email, String ip, Optional<UUID> knownUser) {
        var account = accountIdentity(email);
        // Never the typed address: people sometimes type their password into that field. An existing account is named
        // by its id; anything else only as "unknown".
        var logged = loggedAccount(account);
        log.info("Failed login: account={}, ip={}", logged, printable(ip));
        boolean blocked = limiter.recordFailure(accountIpKey(account, ip), limits.loginAccountIp());
        blocked |= limiter.recordFailure(ipKey(ip), limits.loginIp());
        if (!knownDevice(account, knownUser)) blocked |= limiter.recordFailure(accountKey(account), limits.loginAccount());
        if (blocked) {
            log.warn("Login temporarily blocked after repeated failures: account={}, ip={}", logged, printable(ip));
        }
    }

    public void recordSuccess(String email, String ip) {
        limiter.reset(accountIpKey(accountIdentity(email), ip));
    }

    private static String accountIpKey(String account, String ip) { return "login:account-ip:" + account + "|" + ip; }

    private static String ipKey(String ip) { return "login:ip:" + ip; }

    private static String accountKey(String account) { return "login:account:" + account; }

    private static String normalize(String email) {
        return email == null ? "" : EmailAddress.normalize(email);
    }

    private static boolean knownDevice(String account, Optional<UUID> knownUser) {
        return knownUser.map(id -> account.equals(USER_PREFIX + id)).orElse(false);
    }

    private static String loggedAccount(String account) {
        return account.startsWith(USER_PREFIX) ? account : "unknown";
    }

    private String accountIdentity(String email) {
        var normalized = normalize(email);
        // The same database comparison identifies the account for both authentication and throttling.
        // Separate prefixes keep arbitrary input from colliding with a user's id.
        return users.findByEmailIgnoreCase(normalized)
                .map(user -> USER_PREFIX + user.getId())
                .orElse("email:" + normalized);
    }

    // Prevents log forging through line breaks and oversized values in user-supplied input.
    private static String printable(String value) {
        var safe = value == null ? "" : value.replaceAll("\\p{Cntrl}", "_");
        return safe.length() > 255 ? safe.substring(0, 255) + "…" : safe;
    }
}
