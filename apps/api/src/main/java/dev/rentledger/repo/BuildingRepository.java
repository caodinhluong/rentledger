package dev.rentledger.repo;

import dev.rentledger.entity.Building;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BuildingRepository extends JpaRepository<Building, UUID> {
    /** The first one is what a new session shows. */
    List<Building> findByOrganizationIdOrderByCreatedAtAsc(UUID organizationId);

    /** For a new invoice: its account and prices stay as they are until the invoice is there. */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT b FROM Building b WHERE b.id = :id")
    Optional<Building> findByIdForShare(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Building b WHERE b.id = :id")
    Optional<Building> findByIdForUpdate(@Param("id") UUID id);
}
