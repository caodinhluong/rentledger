package dev.rentledger.repo;

import dev.rentledger.entity.Building;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface BuildingRepository extends JpaRepository<Building, UUID> {
    /** The first one is what a new session shows. */
    List<Building> findAllByOrderByCreatedAtAsc();
}
