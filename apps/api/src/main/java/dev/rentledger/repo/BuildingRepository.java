package dev.rentledger.repo;

import dev.rentledger.entity.Building;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface BuildingRepository extends JpaRepository<Building, UUID> {}
