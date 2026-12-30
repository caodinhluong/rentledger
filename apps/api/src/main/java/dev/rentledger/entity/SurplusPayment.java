package dev.rentledger.entity;

import jakarta.persistence.*;

import java.util.UUID;

/** A part of a transfer that paid another invoice of the lease than the one it is matched to. */
@Entity
@Table(name = "surplus_payments")
public class SurplusPayment {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "transfer_id", nullable = false)
    private UUID transferId;

    @Column(name = "invoice_id", nullable = false)
    private UUID invoiceId;

    @Column(name = "amount_vnd", nullable = false)
    private long amountVnd;

    protected SurplusPayment() {}

    public SurplusPayment(UUID transferId, UUID invoiceId, long amountVnd) {
        this.transferId = transferId;
        this.invoiceId = invoiceId;
        this.amountVnd = amountVnd;
    }

    public UUID getInvoiceId() { return invoiceId; }
    public long getAmountVnd() { return amountVnd; }
}
