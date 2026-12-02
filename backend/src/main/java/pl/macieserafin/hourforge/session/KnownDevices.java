package pl.macieserafin.hourforge.session;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Browsers that finished a sign-in (OWASP "device cookies"). A run of wrong passwords blocks an account for a while, but
 * not on a browser the person already signed in on, so a stranger who knows the address cannot keep them out. The cookie
 * is random and sent only to the sign-in address; the database keeps its hash. One cookie per browser: the last person
 * who signed in on it.
 */
@Component
public class KnownDevices {
    public static final String COOKIE_NAME = "HF_DEVICE";
    static final String COOKIE_PATH = "/api/auth/login";
    public static final Duration REMEMBER_FOR = Duration.ofDays(180);
    /** Browsers kept per person; the oldest goes first. */
    public static final int PER_PERSON = 10;

    private final KnownDeviceRepository devices;
    private final Clock clock;
    private final boolean secureCookie;
    private final SecureRandom random = new SecureRandom();

    public KnownDevices(KnownDeviceRepository devices, Clock clock,
                        @Value("${server.servlet.session.cookie.secure:false}") boolean secureCookie) {
        this.devices = devices;
        this.clock = clock;
        this.secureCookie = secureCookie;
    }

    /** Marks this browser as one the person signed in on, replacing the cookie it had. */
    @Transactional
    public void remember(HttpServletRequest request, HttpServletResponse response, UUID userId) {
        var now = clock.instant();
        presented(request).ifPresent(devices::deleteById);
        devices.deleteExpired(userId, now);
        var bytes = new byte[32];
        random.nextBytes(bytes);
        var token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        devices.save(new KnownDevice(hash(token), userId, now, now.plus(REMEMBER_FOR)));
        devices.flush();
        var kept = devices.findHashesNewestFirst(userId);
        if (kept.size() > PER_PERSON) devices.deleteAllById(kept.subList(PER_PERSON, kept.size()));
        var cookie = ResponseCookie.from(COOKIE_NAME, token).httpOnly(true).secure(secureCookie).sameSite("Strict")
                .path(COOKIE_PATH).maxAge(REMEMBER_FOR).build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    /** The person this browser signed in as, while that is still remembered. */
    @Transactional(readOnly = true)
    public Optional<UUID> knownUser(HttpServletRequest request) {
        var now = clock.instant();
        return presented(request).flatMap(devices::findById)
                .filter(device -> device.getExpiresAt().isAfter(now))
                .map(KnownDevice::getUserId);
    }

    private static Optional<String> presented(HttpServletRequest request) {
        var cookies = request.getCookies();
        if (cookies == null) return Optional.empty();
        for (Cookie cookie : cookies) {
            var value = cookie.getValue();
            // Only the shape this class writes is looked up; anything else is ignored.
            if (COOKIE_NAME.equals(cookie.getName()) && value != null && value.matches("[A-Za-z0-9_-]{43}")) {
                return Optional.of(hash(value));
            }
        }
        return Optional.empty();
    }

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
