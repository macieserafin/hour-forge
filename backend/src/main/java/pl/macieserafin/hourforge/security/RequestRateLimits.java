package pl.macieserafin.hourforge.security;

import org.springframework.stereotype.Component;

import java.util.UUID;

/** Limits how often accounts and resources can be created; exceeding a limit results in HTTP 429. */
@Component
public class RequestRateLimits {
    private final RateLimiter limiter;
    private final RateLimitProperties limits;

    public RequestRateLimits(RateLimiter limiter, RateLimitProperties limits) {
        this.limiter = limiter;
        this.limits = limits;
    }

    public void registration(String ip) { acquire("registration:" + ip, limits.registration()); }

    /** Every start of a Google sign-in and every return from Google counts, per client address. */
    public void googleSignIn(String ip) { acquire("google-sign-in:" + ip, limits.googleSignIn()); }

    public void teamCreation(UUID userId) { acquire("team-creation:" + userId, limits.teamCreation()); }

    public void invitationCreation(UUID userId) { acquire("invitation-creation:" + userId, limits.invitationCreation()); }

    public void invitationEmail(UUID userId) { acquire("invitation-email:" + userId, limits.invitationEmail()); }

    public void projectCreation(UUID userId) { acquire("project-creation:" + userId, limits.projectCreation()); }

    public void reportExport(UUID userId) { acquire("report-export:" + userId, limits.reportExport()); }

    public void jiraAuthorize(UUID userId) { acquire("jira-authorize:" + userId, limits.jiraAuthorize()); }

    /** Profile pictures and team logos together: decoding a picture is the most memory one request can ask for. */
    public void pictureUpload(UUID userId) { acquire("picture-upload:" + userId, limits.pictureUpload()); }

    public void jiraSearch(UUID userId) { acquire("jira-search:" + userId, limits.jiraSearch()); }

    private void acquire(String key, RateLimitProperties.Limit limit) {
        limiter.tryAcquire(key, limit).ifPresent(retryAfter -> { throw new TooManyRequestsException(retryAfter); });
    }
}
