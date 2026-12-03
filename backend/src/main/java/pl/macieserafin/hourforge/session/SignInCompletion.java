package pl.macieserafin.hourforge.session;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import pl.macieserafin.hourforge.google.GoogleLinkIntent;
import pl.macieserafin.hourforge.logging.SecurityEvents;
import pl.macieserafin.hourforge.security.AppUserPrincipal;

import java.time.Duration;
import java.util.UUID;

/**
 * The last part of every successful sign-in, after the password or Google and, when it is on, the second step: the session
 * gets its lifetime and device, the browser becomes a known one (see {@link KnownDevices}), and the sign-in is written to the history (which may send the new-device e-mail).
 */
@Component
public class SignInCompletion {
    private final DeviceSessions devices;
    private final LoginHistory logins;
    private final GeoLocator locator;
    private final KnownDevices knownDevices;
    private final Duration sessionTimeout;

    public SignInCompletion(DeviceSessions devices, LoginHistory logins, GeoLocator locator, KnownDevices knownDevices,
                            @Value("${server.servlet.session.timeout:8h}") Duration sessionTimeout) {
        this.knownDevices = knownDevices;
        this.sessionTimeout = sessionTimeout;
        this.devices = devices;
        this.logins = logins;
        this.locator = locator;
    }

    public void complete(HttpServletRequest request, HttpServletResponse response, AppUserPrincipal principal, boolean remembered) {
        complete(request, response, principal, remembered, LoginEvent.Method.PASSWORD);
    }

    /** As above, for a sign-in whose first step was made with {@code method} (the password or Google). */
    public void complete(HttpServletRequest request, HttpServletResponse response, AppUserPrincipal principal, boolean remembered,
                         LoginEvent.Method method) {
        // A new person in this session: nothing they did not start themselves may link Google or sign somebody in.
        GoogleLinkIntent.forgetOnSignIn(request);
        if (remembered) {
            // "Zapamiętaj mnie": idle for up to 30 days, and a cookie that outlives the browser (see SessionConfig).
            request.getSession().setMaxInactiveInterval((int) SessionConfig.REMEMBER_FOR.toSeconds());
            request.setAttribute(SessionConfig.REMEMBER_ATTRIBUTE, Boolean.TRUE);
        } else {
            // The session may have been started with the short limit of an anonymous one (AuthController.csrf).
            request.getSession().setMaxInactiveInterval((int) sessionTimeout.toSeconds());
        }
        var device = DeviceInfo.of(request, locator);
        devices.recordSignIn(request, device, remembered);
        var userId = principal.getUserId();
        if (principal.getSessionVersion() != null) {
            knownDevices.remember(request, response, userId, principal.getSessionVersion());
        }
        logins.recordSuccess(userId, method, device);
        SecurityEvents.record("sign-in.succeeded", userId, "method", method);
    }

    /** A wrong password for the given address (only existing accounts are recorded). */
    public void failPassword(HttpServletRequest request, String email) {
        logins.recordFailure(email, DeviceInfo.of(request, locator));
        // Without the address: a mistyped one may be somebody's password.
        SecurityEvents.record("sign-in.failed", null, "method", LoginEvent.Method.PASSWORD, "step", "password");
    }

    /** A wrong code in the second step, after a right password. */
    public void failSecondStep(HttpServletRequest request, UUID userId) {
        failSecondStep(request, userId, LoginEvent.Method.PASSWORD);
    }

    /** A wrong code in the second step, after a right first step made with {@code method}. */
    public void failSecondStep(HttpServletRequest request, UUID userId, LoginEvent.Method method) {
        logins.recordFailure(userId, method, DeviceInfo.of(request, locator));
        SecurityEvents.record("sign-in.failed", userId, "method", method, "step", "second");
    }
}
