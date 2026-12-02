package pl.macieserafin.hourforge.security.unit;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import pl.macieserafin.hourforge.security.LoginAttemptService;
import pl.macieserafin.hourforge.security.RateLimitProperties;
import pl.macieserafin.hourforge.security.RateLimiter;
import pl.macieserafin.hourforge.user.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static pl.macieserafin.hourforge.support.UnitFixtures.*;

@ExtendWith(MockitoExtension.class)
class LoginAttemptServiceTest {
    @Mock UserRepository users;
    @Mock RateLimitProperties limits;
    private LoginAttemptService attempts;

    @BeforeEach
    void setup() {
        var window = Duration.ofMinutes(15);
        when(limits.loginAccountIp()).thenReturn(new RateLimitProperties.Limit(2, window, window));
        when(limits.loginAccount()).thenReturn(new RateLimitProperties.Limit(4, window, window));
        when(limits.loginIp()).thenReturn(new RateLimitProperties.Limit(20, window, window));
        attempts = new LoginAttemptService(new RateLimiter(CLOCK), limits, users);
    }

    @Test
    void spellingsResolvedToOneAccountShareFailuresAndTheSuccessReset() {
        var account = user();
        when(users.findByEmailIgnoreCase("first@example.test")).thenReturn(Optional.of(account));
        when(users.findByEmailIgnoreCase("second@example.test")).thenReturn(Optional.of(account));
        attempts.recordFailure("first@example.test", "ip");
        attempts.recordFailure("second@example.test", "ip");
        assertThat(attempts.blockedFor("first@example.test", "ip")).isPresent();
        assertThat(attempts.blockedFor("second@example.test", "ip")).isPresent();

        attempts.recordSuccess("second@example.test", "ip");
        assertThat(attempts.blockedFor("first@example.test", "ip")).isEmpty();
    }

    @Test
    void accountFailuresAreSharedAcrossSpellingsAndIpAddresses() {
        var account = user();
        when(users.findByEmailIgnoreCase("first@example.test")).thenReturn(Optional.of(account));
        when(users.findByEmailIgnoreCase("second@example.test")).thenReturn(Optional.of(account));
        for (int i = 0; i < 4; i++) {
            attempts.recordFailure(i % 2 == 0 ? "first@example.test" : "second@example.test", "ip-" + i);
        }
        assertThat(attempts.blockedFor("second@example.test", "new-ip")).isPresent();
        attempts.recordSuccess("first@example.test", "new-ip");
        assertThat(attempts.blockedFor("first@example.test", "another-ip")).isPresent();
    }

    @Test
    void theAccountsOwnKnownBrowserIsNotBlockedByFailuresFromElsewhere() {
        var account = user();
        var other = user();
        when(users.findByEmailIgnoreCase("owner@example.test")).thenReturn(Optional.of(account));
        for (int i = 0; i < 4; i++) attempts.recordFailure("owner@example.test", "ip-" + i);

        assertThat(attempts.blockedFor("owner@example.test", "new-ip")).isPresent();
        assertThat(attempts.blockedFor("owner@example.test", "new-ip", Optional.of(other.getId()))).isPresent();
        assertThat(attempts.blockedFor("owner@example.test", "new-ip", Optional.of(account.getId()))).isEmpty();
    }

    @Test
    void wrongPasswordsOnTheKnownBrowserStillMeetTheLimitOfThatBrowsersAddress() {
        var account = user();
        when(users.findByEmailIgnoreCase("owner@example.test")).thenReturn(Optional.of(account));
        var known = Optional.of(account.getId());
        attempts.recordFailure("owner@example.test", "home", known);
        attempts.recordFailure("owner@example.test", "home", known);

        assertThat(attempts.blockedFor("owner@example.test", "home", known)).isPresent();
        // They did not count toward the account: a stranger elsewhere is not blocked by them either.
        attempts.recordFailure("owner@example.test", "elsewhere");
        assertThat(attempts.blockedFor("owner@example.test", "elsewhere-2")).isEmpty();
    }

    @Test
    void unknownAddressesKeepTheirOwnNormalizedLimit() {
        attempts.recordFailure("  UNKNOWN@example.test  ", "ip");
        attempts.recordFailure("unknown@example.test", "ip");
        assertThat(attempts.blockedFor("Unknown@Example.Test", "ip")).isPresent();
        assertThat(attempts.blockedFor("someone-else@example.test", "ip")).isEmpty();
    }

    @Test
    void theLogNamesAnAccountByItsIdAndNeverRepeatsWhatWasTyped() {
        var account = user();
        org.mockito.Mockito.lenient().when(users.findByEmailIgnoreCase(org.mockito.ArgumentMatchers.anyString())).thenReturn(Optional.empty());
        when(users.findByEmailIgnoreCase("known@example.test")).thenReturn(Optional.of(account));
        var logger = (Logger) LoggerFactory.getLogger(LoginAttemptService.class);
        var logged = new ListAppender<ILoggingEvent>();
        logged.start();
        logger.addAppender(logged);
        try {
            // A password typed into the address field must not reach the log.
            attempts.recordFailure("Secret-Password-2026", "ip");
            attempts.recordFailure("known@example.test", "ip");
            attempts.recordFailure("known@example.test", "ip");
        } finally {
            logger.detachAppender(logged);
        }

        var lines = logged.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(lines).isNotEmpty().noneMatch(line -> line.contains("Secret-Password-2026") || line.contains("known@example.test"));
        assertThat(lines.get(0)).contains("account=unknown");
        assertThat(lines.get(1)).contains("account=user:" + account.getId());
        assertThat(lines).anyMatch(line -> line.startsWith("Login temporarily blocked") && line.contains("user:" + account.getId()));
    }
}
