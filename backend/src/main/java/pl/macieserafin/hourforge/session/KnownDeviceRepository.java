package pl.macieserafin.hourforge.session;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface KnownDeviceRepository extends JpaRepository<KnownDevice, String> {
    @Query("select d.tokenHash from KnownDevice d where d.userId = :userId order by d.createdAt desc, d.tokenHash")
    List<String> findHashesNewestFirst(UUID userId);

    @Modifying
    @Query("delete from KnownDevice d where d.userId = :userId and d.expiresAt <= :now")
    int deleteExpired(UUID userId, Instant now);
}
