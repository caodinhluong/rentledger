package dev.rentledger.service;

import dev.rentledger.config.RentLedgerProperties;
import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.security.AuthPrincipal;
import dev.rentledger.security.AuthService;
import dev.rentledger.security.OrganizationGuard;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The transfers that SePay (sepay.vn) reads from the bank account of a landlord. Every landlord has an address and a key
 * of their own, and what arrives there can only pay invoices of this landlord.
 * Contract: https://developer.sepay.vn/en/sepay-webhooks/tich-hop-webhook and .../xac-thuc
 */
@Service
public class SepayConnections {

    public record Connection(UUID id, Instant createdAt, Instant lastMessageAt) {}

    public record NewConnection(UUID id, String secretKey) {}

    /** Only what is needed here. subAccount is the virtual account, or a mark in the memo that looks like one. */
    record Transfer(
            @NotNull Long id,
            String gateway,
            @NotBlank String accountNumber,
            String subAccount,
            String content,
            @NotNull @Pattern(regexp = "in|out") String transferType,
            @NotNull @PositiveOrZero @Max(1_000_000_000_000L) Long transferAmount
    ) {}

    private final JdbcClient jdbc;
    private final RentLedgerProperties props;
    private final WebhookBody body;
    private final BankAccounts accounts;
    private final ReconciliationService reconciliation;
    private final AuthService authService;

    public SepayConnections(JdbcClient jdbc, RentLedgerProperties props, WebhookBody body,
                            BankAccounts accounts, ReconciliationService reconciliation, AuthService authService) {
        this.jdbc = jdbc;
        this.props = props;
        this.body = body;
        this.accounts = accounts;
        this.reconciliation = reconciliation;
        this.authService = authService;
    }

    public Optional<Connection> of(UUID organizationId) {
        return jdbc.sql("SELECT id, created_at, last_message_at FROM sepay_connections WHERE organization_id = ?").param(organizationId)
                .query((rs, n) -> new Connection(rs.getObject("id", UUID.class), rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        Optional.ofNullable(rs.getObject("last_message_at", OffsetDateTime.class)).map(OffsetDateTime::toInstant).orElse(null)))
                .optional();
    }

    /** The address and key from before stop working. */
    @Transactional
    public NewConnection connect(AuthPrincipal actor) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO sepay_connections (organization_id, id) VALUES (?, ?)
                ON CONFLICT (organization_id) DO UPDATE SET id = excluded.id, created_at = now(), last_message_at = NULL""")
                .params(actor.organizationId(), id).update();
        authService.recordAudit(actor, "sepay.connected", "sepay_connection", id.toString(), "New address and key");
        return new NewConnection(id, secretKey(id));
    }

    @Transactional
    public void disconnect(AuthPrincipal actor) {
        jdbc.sql("DELETE FROM sepay_connections WHERE organization_id = ? RETURNING id").param(actor.organizationId()).query(UUID.class).optional()
                .ifPresent(id -> authService.recordAudit(actor, "sepay.disconnected", "sepay_connection", id.toString(), "The address stopped working"));
    }

    /** Derived, so that a copy of the database does not contain it. 32 characters are 128 bits. */
    private String secretKey(UUID id) {
        return VietQrGenerator.computeHmacSha256("sepay:" + id, props.webhookSecret()).substring("sha256=".length()).substring(0, 32);
    }

    /**
     * SePay says to refuse a timestamp that is more than five minutes off, and does not say whether a retry gets a new one.
     * Its retries take half an hour, so a check could lose rent. Without it nothing is lost: a message that comes again counts once.
     */
    public void receive(UUID connectionId, String signature, String timestamp, String rawBody) {
        UUID landlord = jdbc.sql("SELECT organization_id FROM sepay_connections WHERE id = ?").param(connectionId).query(UUID.class).optional()
                .orElseThrow(() -> new OrganizationGuard.NotFoundException("SePay connection"));
        if (!VietQrGenerator.verifyHmacSha256(timestamp + "." + rawBody, signature, secretKey(connectionId))) {
            throw new SecurityException("Invalid SePay signature. Choose HMAC-SHA256 and enter the key of this connection");
        }
        Transfer transfer = body.read(rawBody, Transfer.class);
        // "Test send" has the id 0 and an invented amount
        if (transfer.id() > 0 && transfer.transferAmount() > 0 && "in".equals(transfer.transferType())) {
            reconciliation.reconcileReportedTransfer(new ReconciliationService.BankWebhookPayload(
                    // SePay numbers all its customers together, but a landlord can sign any number with their own key
                    "SEPAY-" + landlord.toString().substring(0, 8).toUpperCase() + "-" + transfer.id(),
                    transfer.gateway() == null ? null : transfer.gateway().substring(0, Math.min(transfer.gateway().length(), 50)),
                    transfer.transferAmount(), transfer.content(), accountOf(transfer, landlord)), landlord);
        }
        jdbc.sql("UPDATE sepay_connections SET last_message_at = now() WHERE id = ?").param(connectionId).update();
    }

    /** The QR code of a building names the virtual account or the real one, whichever the landlord entered. */
    private String accountOf(Transfer transfer, UUID landlord) {
        return Stream.of(Optional.ofNullable(transfer.subAccount()).orElse("").trim(), transfer.accountNumber().trim())
                .filter(no -> !no.isEmpty() && accounts.belongsTo(no, landlord))
                .findFirst().orElse(transfer.accountNumber().trim());
    }
}
