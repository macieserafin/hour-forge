package pl.macieserafin.hourforge.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequestMapping("/api/auth/email-verification")
public class EmailVerificationController {
    public static final String WRONG_PASSWORD = "WRONG_PASSWORD";

    private final EmailVerificationService verification;

    public EmailVerificationController(EmailVerificationService verification) {
        this.verification = verification;
    }

    /** 200 with the address to sign in with; 400 for a dead link, or with {"code":"WRONG_PASSWORD"}. */
    @PostMapping("/confirm")
    public ResponseEntity<Map<String, String>> confirm(@RequestBody ConfirmRequest request, HttpServletRequest http) {
        return verification.confirm(request.token(), request.password(), http.getRemoteAddr())
                .map(email -> ResponseEntity.ok(Map.of("email", email)))
                .orElseGet(() -> ResponseEntity.badRequest().body(Map.of("code", WRONG_PASSWORD)));
    }

    @PostMapping("/resend")
    public ResponseEntity<Void> resend(@RequestBody ResendRequest request, HttpServletRequest http) {
        verification.resendByEmail(request.email(), http.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }

    public record ConfirmRequest(@NotBlank @Size(max = 128) String token, String password) {
        @Override
        public String toString() {
            return "ConfirmRequest[redacted]";
        }
    }

    public record ResendRequest(@Size(max = 255) String email) {
    }
}
