package dev.rentledger.repo;

import dev.rentledger.entity.UnitLease;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UnitLeaseRepository extends JpaRepository<UnitLease, UUID> {
    List<UnitLease> findByBuildingIdOrderByUnitCodeAsc(UUID buildingId);

    List<UnitLease> findByBuildingIdAndActiveTrueOrderByUnitCodeAsc(UUID buildingId);

    List<UnitLease> findByBuildingIdAndUnitCodeOrderByUnitCodeAsc(UUID buildingId, String unitCode);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT l FROM UnitLease l WHERE l.id = :id")
    Optional<UnitLease> findByIdForUpdate(@Param("id") UUID id);
}
