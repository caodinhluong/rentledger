package dev.rentledger.service;

import dev.rentledger.entity.JournalEntry;
import dev.rentledger.entity.JournalLine;
import dev.rentledger.repo.JournalEntryRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Immutable Double-Entry Accounting Ledger:
 * Enforces the fundamental invariant SUM(debits) == SUM(credits) before committing any posting.
 */
@Service
public class LedgerService {

    public static final String ACC_CASH = "1100";
    public static final String ACC_AR = "1200";
    public static final String ACC_TENANT_CREDIT = "2100";
    /** Transfers that nobody could match yet. The money is in the bank, but not ours to call income. */
    public static final String ACC_UNIDENTIFIED = "2190";
    public static final String ACC_SECURITY_DEPOSIT = "2200";
    public static final String ACC_RENT_REVENUE = "4100";
    public static final String ACC_UTILITY_REVENUE = "4200";
    public static final String ACC_FEE_REVENUE = "4300";

    public record AccountBalance(String accountCode, String accountName, long totalDebits, long totalCredits, long netBalance) {}
    public record TrialBalance(List<AccountBalance> accounts, long totalDebits, long totalCredits, boolean balanced) {}

    /** What the ledger says minus what invoices, leases and waiting transfers say. The trial balance cannot see such a difference. */
    public record LedgerIntegrity(long receivableDiffVnd, long creditDiffVnd, long depositDiffVnd, long unidentifiedDiffVnd) {
        public boolean isOk() {
            return receivableDiffVnd == 0 && creditDiffVnd == 0 && depositDiffVnd == 0 && unidentifiedDiffVnd == 0;
        }
    }

    private final JournalEntryRepository journalRepo;
    private final JdbcClient jdbc;

    public LedgerService(JournalEntryRepository journalRepo, JdbcClient jdbc) {
        this.journalRepo = journalRepo;
        this.jdbc = jdbc;
    }

    /** One statement, so that a payment in between does not look like a difference. */
    public LedgerIntegrity checkIntegrity(UUID buildingId) {
        return jdbc.sql("""
                WITH ledger AS (
                  SELECT COALESCE(SUM(l.debit_vnd - l.credit_vnd) FILTER (WHERE l.account_code = '1200'), 0) AS receivable,
                         COALESCE(SUM(l.credit_vnd - l.debit_vnd) FILTER (WHERE l.account_code = '2100'), 0) AS credit,
                         COALESCE(SUM(l.credit_vnd - l.debit_vnd) FILTER (WHERE l.account_code = '2200'), 0) AS deposit,
                         COALESCE(SUM(l.credit_vnd - l.debit_vnd) FILTER (WHERE l.account_code = '2190'), 0) AS unidentified
                  FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id WHERE e.building_id = :building
                ), due AS (
                  SELECT COALESCE(SUM(total_amount_vnd - paid_amount_vnd), 0) AS receivable
                  FROM invoices WHERE building_id = :building AND status <> 'VOIDED'
                ), held AS (
                  SELECT COALESCE(SUM(credit_balance_vnd), 0) AS credit, COALESCE(SUM(security_deposit_vnd), 0) AS deposit
                  FROM unit_leases WHERE building_id = :building
                ), waiting AS (
                  SELECT COALESCE(SUM(amount_vnd), 0) AS unidentified
                  FROM bank_webhook_events WHERE building_id = :building AND outcome = 'UNMATCHED'
                )
                SELECT ledger.receivable - due.receivable, ledger.credit - held.credit, ledger.deposit - held.deposit,
                       ledger.unidentified - waiting.unidentified
                FROM ledger, due, held, waiting
                """)
                .param("building", buildingId)
                .query((rs, n) -> new LedgerIntegrity(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)))
                .single();
    }

    public static void assertBalanced(JournalEntry entry) {
        long debits = entry.getLines().stream().mapToLong(JournalLine::getDebitVnd).sum();
        long credits = entry.getLines().stream().mapToLong(JournalLine::getCreditVnd).sum();
        if (debits <= 0 || debits != credits) {
            throw new IllegalStateException(
                    "Unbalanced double-entry journal posting rejected: debits=" + debits + " credits=" + credits
            );
        }
    }

    public JournalEntry postBalanced(JournalEntry entry) {
        assertBalanced(entry);
        return journalRepo.save(entry);
    }

    public TrialBalance computeTrialBalance(UUID buildingId) {
        List<JournalEntry> entries = journalRepo.findByBuildingIdOrderByPostedAtDesc(buildingId);
        Map<String, long[]> agg = new TreeMap<>();
        Map<String, String> names = new HashMap<>();

        for (JournalEntry e : entries) {
            for (JournalLine l : e.getLines()) {
                long[] pair = agg.computeIfAbsent(l.getAccountCode(), k -> new long[2]);
                pair[0] += l.getDebitVnd();
                pair[1] += l.getCreditVnd();
                names.putIfAbsent(l.getAccountCode(), l.getAccountName());
            }
        }

        List<AccountBalance> accounts = new ArrayList<>();
        long grandDebits = 0L;
        long grandCredits = 0L;

        for (var entry : agg.entrySet()) {
            String code = entry.getKey();
            long d = entry.getValue()[0];
            long c = entry.getValue()[1];
            grandDebits += d;
            grandCredits += c;
            // Asset accounts (1xxx) carry debit-normal balance; Liability/Revenue (2xxx/4xxx) credit-normal
            long net = code.startsWith("1") ? (d - c) : (c - d);
            accounts.add(new AccountBalance(code, names.get(code), d, c, net));
        }

        return new TrialBalance(accounts, grandDebits, grandCredits, grandDebits == grandCredits);
    }

    public List<JournalEntry> listJournal(UUID buildingId) {
        return journalRepo.findByBuildingIdOrderByPostedAtDesc(buildingId);
    }
}
