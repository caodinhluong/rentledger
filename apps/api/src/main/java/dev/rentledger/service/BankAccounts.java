package dev.rentledger.service;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Which landlord an account belongs to, because that tells whose money a transfer is. An account stays with its landlord
 * after they changed to another one: tenants go on paying to it, and nobody else may take those transfers.
 * ponytail: the number alone, because the bank does not tell its BIN. Two landlords with the same number at two banks need the BIN here.
 */
@Component
public class BankAccounts {

    private final JdbcClient jdbc;

    public BankAccounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Call it before locking leases, like a transfer does. Two landlords at once wait for each other here. */
    @Transactional
    public void claim(String accountNo, UUID organizationId) {
        lock("pg_advisory_xact_lock", accountNo);
        jdbc.sql("INSERT INTO bank_accounts (account_no, organization_id) VALUES (upper(?), ?) ON CONFLICT DO NOTHING")
                .params(accountNo, organizationId).update();
        if (!ownerOf(accountNo).orElseThrow().equals(organizationId)) {
            throw new IllegalStateException("Another landlord on this server has the account " + accountNo
                    + ". Please check the number, or ask whoever runs the server");
        }
        // What arrived before anybody had this account
        jdbc.sql("UPDATE bank_webhook_events SET organization_id = ? WHERE organization_id IS NULL AND upper(account_no) = upper(?)")
                .params(organizationId, accountNo).update();
    }

    /** For a transfer that arrives. Whoever claims the account at this moment waits, and finds it afterwards. */
    @Transactional
    public Optional<UUID> receiverAt(String accountNo) {
        lock("pg_advisory_xact_lock_shared", accountNo);
        return ownerOf(accountNo);
    }

    public boolean belongsTo(String accountNo, UUID organizationId) {
        return ownerOf(accountNo).filter(organizationId::equals).isPresent();
    }

    private void lock(String kind, String accountNo) {
        jdbc.sql("SELECT " + kind + "(hashtext('account:' || upper(?)))").param(accountNo).query((rs, n) -> n).list();
    }

    private Optional<UUID> ownerOf(String accountNo) {
        return jdbc.sql("SELECT organization_id FROM bank_accounts WHERE account_no = upper(?)").param(accountNo).query(UUID.class).optional();
    }
}
