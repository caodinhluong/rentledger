package dev.rentledger.service;

import dev.rentledger.entity.Building;
import dev.rentledger.entity.Invoice;
import dev.rentledger.entity.UnitLease;
import dev.rentledger.repo.BuildingRepository;
import dev.rentledger.repo.InvoiceRepository;
import dev.rentledger.repo.UnitLeaseRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Whatever changes the money of a lease or of its invoices locks the lease first and then the invoices.
 * Two transactions that did it the other way round would wait for each other.
 */
@Component
public class LeaseLocks {

    public record Locked(UnitLease lease, Invoice invoice) {}

    private final UnitLeaseRepository leaseRepo;
    private final InvoiceRepository invoiceRepo;
    private final BuildingRepository buildingRepo;

    public LeaseLocks(UnitLeaseRepository leaseRepo, InvoiceRepository invoiceRepo, BuildingRepository buildingRepo) {
        this.buildingRepo = buildingRepo;
        this.leaseRepo = leaseRepo;
        this.invoiceRepo = invoiceRepo;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UnitLease lease(UUID leaseId) {
        return leaseRepo.findByIdForUpdate(leaseId)
                .orElseThrow(() -> new IllegalArgumentException("Lease not found: " + leaseId));
    }

    /** Do not load the invoice before: JPA would hand out that older copy again, lock or not. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Locked invoice(UUID invoiceId) {
        UUID leaseId = invoiceRepo.findLeaseId(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found"));
        UnitLease lease = lease(leaseId);
        return new Locked(lease, invoiceRepo.findByIdForUpdate(invoiceId).orElseThrow());
    }

    /** The oldest month first. The lease must be locked. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Invoice> openInvoices(UnitLease lease) {
        return invoiceRepo.findOpenForUpdate(lease.getId());
    }

    /**
     * To change what is printed on invoices: every lease in the order that a batch uses, and then the building.
     * An invoice for a lease that is newer than the list waits at the building.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Building building(UUID buildingId) {
        leaseRepo.findIdsOfBuilding(buildingId).stream().sorted().forEach(this::lease);
        return buildingRepo.findByIdForUpdate(buildingId)
                .orElseThrow(() -> new IllegalArgumentException("Building not found"));
    }
}
