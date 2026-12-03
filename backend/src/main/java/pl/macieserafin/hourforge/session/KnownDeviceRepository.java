package pl.macieserafin.hourforge.session;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface KnownDeviceRepository extends JpaRepository<KnownDevice, String> {
    @Query("select d.tokenHash from KnownDevice d where d.userId = :userId order by d.createdAt desc, d.tokenHash")
    List<String> findHashesNewestFirst(UUID userId);

    @Query("""
            select d.userId from KnownDevice d, UserCredential c
            where d.tokenHash = :hash and d.expiresAt > :now
              and d.userId = c.userId and d.sessionVersion = c.sessionVersion
            """)
    Optional<UUID> findCurrentUser(String hash, Instant now);

    @Modifying
    @Query("delete from KnownDevice d where d.expiresAt <= :now or d.sessionVersion is null")
    int deleteExpired(Instant now);
}
