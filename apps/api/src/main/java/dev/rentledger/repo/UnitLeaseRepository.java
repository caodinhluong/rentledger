package dev.rentledger.repo;

import dev.rentledger.entity.UnitLease;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface UnitLeaseRepository extends JpaRepository<UnitLease, UUID> {
    List<UnitLease> findByBuildingIdOrderByUnitCodeAsc(UUID buildingId);
}
