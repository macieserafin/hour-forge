package pl.macieserafin.hourforge.jobs;

import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pl.macieserafin.hourforge.auth.EmailTokenRepository;
import pl.macieserafin.hourforge.auth.UserCredentialRepository;
import pl.macieserafin.hourforge.identity.UserIdentityRepository;
import pl.macieserafin.hourforge.invitation.TeamInviteRepository;
import pl.macieserafin.hourforge.jira.OAuthStateRepository;
import pl.macieserafin.hourforge.session.LoginEventRepository;
import pl.macieserafin.hourforge.session.KnownDeviceRepository;
import pl.macieserafin.hourforge.timeentry.CopyDayOperationRepository;
import pl.macieserafin.hourforge.user.UserRepository;

/** Removes data that has outlived its purpose: unconfirmed accounts, spent one-time tokens, stale invitations and old sign-ins. */
@Service
public class RetentionService {
    public record Purged(int accounts, int tokens, int oauthStates, int invitations, int logins, int devices) {
    }

    private final JobsProperties properties;
    private final UserRepository users;
    private final UserCredentialRepository credentials;
    private final EmailTokenRepository tokens;
    private final OAuthStateRepository oauthStates;
    private final TeamInviteRepository invitations;
    private final LoginEventRepository logins;
    private final CopyDayOperationRepository copyDayRequests;
    private final UserIdentityRepository identities;
    private final KnownDeviceRepository devices;

    public RetentionService(JobsProperties properties, UserRepository users, UserCredentialRepository credentials,
                            EmailTokenRepository tokens, OAuthStateRepository oauthStates, TeamInviteRepository invitations,
                            LoginEventRepository logins, CopyDayOperationRepository copyDayRequests,
                            UserIdentityRepository identities, KnownDeviceRepository devices) {
        this.identities = identities;
        this.copyDayRequests = copyDayRequests;
        this.properties = properties;
        this.users = users;
        this.credentials = credentials;
        this.tokens = tokens;
        this.oauthStates = oauthStates;
        this.invitations = invitations;
        this.logins = logins;
        this.devices = devices;
    }

    @Transactional
    public Purged purge(Instant now) {
        int accounts = 0;
        for (var id : users.findUnconfirmedIdsCreatedBefore(now.minus(properties.unconfirmedAccountAge()))) {
            // The confirmation tokens of the account go with it, before the tokens are swept by age.
            tokens.deleteByUserId(id);
            logins.deleteByUserId(id);
            credentials.deleteByUserId(id);
            // A linked Google account has no cascade: left behind, it would stop the whole purge.
            identities.deleteAllByUserId(id);
            users.deleteById(id);
            accounts++;
        }
        users.flush();
        int spent = tokens.deleteSpent(now.minus(properties.spentTokenAge()));
        int states = oauthStates.deleteExpired(now.minus(properties.spentTokenAge()));
        copyDayRequests.deleteOlderThan(now.minus(properties.spentTokenAge()));
        int stale = invitations.deleteStale(now.minus(properties.staleInvitationAge()));
        int oldLogins = logins.deleteOlderThan(now.minus(properties.loginHistoryAge()));
        return new Purged(accounts, spent, states, stale, oldLogins, devices.deleteExpired(now));
    }
}
