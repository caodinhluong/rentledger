package dev.rentledger.repo;

import dev.rentledger.entity.JournalEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface JournalEntryRepository extends JpaRepository<JournalEntry, UUID> {
    List<JournalEntry> findByBuildingIdOrderByPostedAtDesc(UUID buildingId);
}
