package dev.rentledger.service;

import dev.rentledger.entity.Building;
import dev.rentledger.entity.Invoice;
import dev.rentledger.entity.JournalEntry;
import dev.rentledger.entity.UnitLease;
import dev.rentledger.repo.InvoiceRepository;
import dev.rentledger.repo.UnitLeaseRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Credit of a tenant (Account 2100) that pays an invoice (Account 1200), and back. The caller holds the locks of both. */
@Component
public class TenantCredit {

    private final UnitLeaseRepository leaseRepo;
    private final InvoiceRepository invoiceRepo;
    private final LedgerService ledgerService;

    public TenantCredit(UnitLeaseRepository leaseRepo, InvoiceRepository invoiceRepo, LedgerService ledgerService) {
        this.leaseRepo = leaseRepo;
        this.invoiceRepo = invoiceRepo;
        this.ledgerService = ledgerService;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Invoice pay(Invoice inv, UnitLease lease, Building building, long amountVnd, String description) {
        inv.addPayment(amountVnd);
        return move(inv, lease, building, amountVnd, "CREDIT_APPLIED", "-CR", description);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Invoice takeBack(Invoice inv, UnitLease lease, Building building, long amountVnd, String description) {
        inv.takeBackPayment(amountVnd);
        return move(inv, lease, building, -amountVnd, "CREDIT_TAKEN_BACK", "-CRB", description);
    }

    private Invoice move(Invoice inv, UnitLease lease, Building building, long toInvoiceVnd, String type, String ref, String description) {
        lease.setCreditBalanceVnd(lease.getCreditBalanceVnd() - toInvoiceVnd);
        leaseRepo.save(lease);
        inv.setCreditAppliedVnd(inv.getCreditAppliedVnd() + toInvoiceVnd);
        inv.refreshQr(building);

        JournalEntry je = new JournalEntry();
        je.setBuildingId(inv.getBuildingId());
        je.setInvoiceId(inv.getId());
        je.setEventType(type);
        je.setExternalRef(inv.getReferenceCode() + ref);
        je.setDescription(description);
        je.addLine(LedgerService.ACC_TENANT_CREDIT, "Tenant Advance Credit Liability", Math.max(0L, toInvoiceVnd), Math.max(0L, -toInvoiceVnd));
        je.addLine(LedgerService.ACC_AR, "Accounts Receivable", Math.max(0L, -toInvoiceVnd), Math.max(0L, toInvoiceVnd));
        ledgerService.postBalanced(je);
        return invoiceRepo.save(inv);
    }
}
