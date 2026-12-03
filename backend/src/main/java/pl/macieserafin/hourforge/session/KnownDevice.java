package pl.macieserafin.hourforge.session;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A browser that finished a sign-in to the account, known by the hash of its cookie. */
@Entity
@Table(name = "known_devices")
public class KnownDevice {
    @Id
    @Column(name = "token_hash", nullable = false, updatable = false, length = 64)
    private String tokenHash;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "session_version", updatable = false)
    private Integer sessionVersion;

    protected KnownDevice() {
    }

    KnownDevice(String tokenHash, UUID userId, Instant createdAt, Instant expiresAt, int sessionVersion) {
        this.tokenHash = tokenHash;
        this.userId = userId;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
        this.sessionVersion = sessionVersion;
    }
}
